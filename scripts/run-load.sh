#!/usr/bin/env bash
# One load run: samples node/pod CPU on the control node while k6 runs on the loadgen VM.
# usage: run-load.sh <label> <vus> [extra k6 -e flags...]   (VPN on)
# Saves evidence/k6/<date>-<label>.json (k6 summary) and .cpu.txt (kubectl top samples).
set -euo pipefail
cd "$(dirname "$0")/.."
LABEL="${1:?label}"; VUS="${2:?vus}"; shift 2
# IPs come from terraform output / console; override with env vars after a rebuild.
CONTROL=${CONTROL:-10.0.11.30}; LOADGEN=${LOADGEN:-10.0.10.74}; LB=http://${LB_IP:-10.0.11.209}
OUT="evidence/k6/$(date +%F)-${LABEL}"
SSHO="-o BatchMode=yes -o LogLevel=ERROR"
scp -q $SSHO tests/k6/round-spike.js ubuntu@${LOADGEN}:/home/ubuntu/
# CPU sampler: every 5 s for 4 min, runs in parallel with k6
( ssh $SSHO cloud@${CONTROL} 'for i in $(seq 1 48); do date +%T; kubectl top nodes --no-headers; kubectl -n sugang top pods --no-headers; kubectl -n sugang get hpa --no-headers; echo; sleep 5; done' > "${OUT}.cpu.txt" 2>&1 ) &
SAMPLER=$!
# DB VM and loadgen VM CPU (vmstat: us+sy = busy, id = idle, wa = disk wait). Tells whether the
# bottleneck is the app, the database or the load generator itself.
DB=${DB:-10.0.10.27}
( ssh $SSHO ubuntu@${DB} 'vmstat -n 5 48' > "${OUT}.db-vmstat.txt" 2>&1 ) & DBS=$!
( ssh $SSHO ubuntu@${LOADGEN} 'vmstat -n 5 48' > "${OUT}.loadgen-vmstat.txt" 2>&1 ) & LGS=$!
EXTRA=(); for f in "$@"; do EXTRA+=(-e "$f"); done
ssh $SSHO ubuntu@${LOADGEN} "k6 run -q -e VUS=${VUS} -e BASE=${LB} ${EXTRA[*]:-} --summary-export=/tmp/s.json round-spike.js > /tmp/k6.out 2>&1; tail -48 /tmp/k6.out"
scp -q $SSHO ubuntu@${LOADGEN}:/tmp/s.json "${OUT}.json"
kill $SAMPLER $DBS $LGS 2>/dev/null || true; wait 2>/dev/null || true
# peak busy % (us+sy) per VM, so the report can quote one number
for f in db loadgen; do
  awk -v n="$f" 'NR>2 && $13+$14>m {m=$13+$14} END {printf "peak CPU busy %s: %d%%\n", n, m}' "${OUT}.${f}-vmstat.txt"
done | tee "${OUT}.peak.txt"
echo "saved ${OUT}.json and .cpu.txt, .db-vmstat.txt, .loadgen-vmstat.txt"
