#!/usr/bin/env bash
# S1 fault injection under steady 150 req/s. usage: chaos-s1.sh pod|node   (VPN on)
# pod : delete one app pod at t=30s.   node: worker becomes unreachable on NodePort 30080 (iptables raw/PREROUTING DROP, before kube-proxy DNAT; ssh stays up) at t=45s, restored at t=115s.
# (Stopping containerd was tried first: containers keep running, so it is not a real node failure.)
# Output: evidence/s1/<date>-<mode>.{k6.txt,lb-errors.txt,timeline.txt}
set -euo pipefail
cd "$(dirname "$0")/.."
MODE="${1:?pod|node}"; # Override with env vars after a rebuild (IPs change).
CONTROL=${CONTROL:-10.0.11.30}; LOADGEN=${LOADGEN:-10.0.10.74}; LB=${LB_IP:-10.0.11.221}; WORKER=${WORKER:-10.0.11.169}
SSHO="-o BatchMode=yes -o LogLevel=ERROR"
OUT="evidence/s1/$(date +%F)-${MODE}"; mkdir -p evidence/s1
scp -q $SSHO tests/k6/steady.js ubuntu@${LOADGEN}:/home/ubuntu/
T0=$(ssh $SSHO ubuntu@${LB} 'date +%s')
ssh $SSHO ubuntu@${LOADGEN} "k6 run -q -e BASE=http://${LB} --summary-export=/tmp/steady.json steady.js > /tmp/steady.out 2>&1" &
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
# non-200 per second at the LB, relative to start
ssh $SSHO ubuntu@${LB} "awk -v t0=$T0 '{ts=\$2; gsub(/[\[\]]/,\"\",ts); cmd=\"date -d \"ts\" +%s\"; cmd | getline e; close(cmd); if (e>=t0 && \$6!=200 && \$6!=302) c[e-t0]++} END {for (s in c) print \"t+\"s\"s non-200: \"c[s]}' /var/log/nginx/sgl.access.log | sort -t+ -k2 -n" > "${OUT}.lb-errors.txt" || true
ssh $SSHO cloud@${CONTROL} 'kubectl get nodes --no-headers; kubectl -n sugang get pods --no-headers' | tee -a "${OUT}.timeline.txt"
echo "saved ${OUT}.*"; grep -E "http_req_failed|http_reqs" "${OUT}.k6.txt" || true
