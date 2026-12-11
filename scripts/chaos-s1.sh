#!/usr/bin/env bash
# S1 fault injection under steady 150 req/s. usage: chaos-s1.sh pod|node   (VPN on)
# pod : delete one app pod at t=30s.   node: worker becomes unreachable on NodePort 30080 (iptables raw/PREROUTING DROP, before kube-proxy DNAT; ssh stays up) at t=45s, restored at t=115s.
# (Stopping containerd was tried first: containers keep running, so it is not a real node failure.)
# Output: evidence/s1/<date>-<mode>.{k6.txt,lb-errors.txt,timeline.txt}
set -euo pipefail
cd "$(dirname "$0")/.."
MODE="${1:?pod|node}"; # Override with env vars after a rebuild (IPs change).
CONTROL=${CONTROL:-10.0.11.30}; LOADGEN=${LOADGEN:-10.0.10.74}; WORKER=${WORKER:-10.0.11.169}
source scripts/lb-addresses.sh
SSHO="-o BatchMode=yes -o LogLevel=ERROR"
OUT="evidence/s1/$(date +%F)-${MODE}"; mkdir -p evidence/s1
scp -q $SSHO tests/k6/steady.js ubuntu@${LOADGEN}:/home/ubuntu/
t0=()
for i in "${!LB_LOG_IPS[@]}"; do
  t0[i]="$(ssh -n $SSHO "ubuntu@${LB_LOG_IPS[i]}" 'date +%s')"
  [[ "${t0[i]}" =~ ^[0-9]+$ ]]
done
ssh $SSHO ubuntu@${LOADGEN} "k6 run -q -e BASE=http://${LB_IP} --summary-export=/tmp/steady.json steady.js > /tmp/steady.out 2>&1" &
K6=$!
sleep 45
echo "t=45s inject ($MODE) at $(date +%T)" | tee "${OUT}.timeline.txt"
if [ "$MODE" = pod ]; then
  ssh $SSHO cloud@${CONTROL} 'kubectl -n sugang delete $(kubectl -n sugang get pods -o name | head -1) --wait=false' | tee -a "${OUT}.timeline.txt"
else
  ssh $SSHO cloud@${WORKER} 'sudo /usr/sbin/iptables -t raw -I PREROUTING 1 -p tcp --dport 30080 -j DROP'
  sleep 70
  echo "t=115s restore at $(date +%T)" | tee -a "${OUT}.timeline.txt"
  ssh $SSHO cloud@${WORKER} 'sudo /usr/sbin/iptables -t raw -D PREROUTING -p tcp --dport 30080 -j DROP'
fi
wait $K6 || true
ssh $SSHO ubuntu@${LOADGEN} 'tail -25 /tmp/steady.out' > "${OUT}.k6.txt"
scp -q $SSHO ubuntu@${LOADGEN}:/tmp/steady.json "${OUT}.json"
# Each LB supplies its own clock and log, even when the VIP moves.
log_status=0
{
  for i in "${!LB_LOG_IPS[@]}"; do
    printf '== LB%d ==\n' "$((i + 1))"
    if ! ssh -n $SSHO "ubuntu@${LB_LOG_IPS[i]}" "set -o pipefail; sudo awk -v t0=${t0[i]} '{ts=\$2; gsub(/[\[\]]/,\"\",ts); cmd=\"date -d \"ts\" +%s\"; cmd | getline e; close(cmd); if (e>=t0 && \$6!=200 && \$6!=302) c[e-t0]++} END {for (s in c) print \"t+\"s\"s non-200: \"c[s]}' /var/log/nginx/sgl.access.log | sort -t+ -k2 -n"; then
      printf 'LB%d log collection failed\n' "$((i + 1))"
      log_status=1
    fi
  done
} > "${OUT}.lb-errors.txt"
ssh $SSHO cloud@${CONTROL} 'kubectl get nodes --no-headers; kubectl -n sugang get pods --no-headers' | tee -a "${OUT}.timeline.txt"
echo "saved ${OUT}.*"; grep -E "http_req_failed|http_reqs" "${OUT}.k6.txt" || true
exit "$log_status"
