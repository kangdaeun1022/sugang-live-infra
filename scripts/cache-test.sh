#!/usr/bin/env bash
# Static-asset load through the LB, to compare Nginx proxy_cache off vs on (same script, same rate).
# usage: cache-test.sh <label> [rate]   (VPN on; run once before and once after the LB gets the cache config)
# Saves evidence/k6/<date>-<label>.json (k6 summary), .cache.txt (LB log: cache status counts, upstream requests) and .cpu.txt (pod CPU).
set -euo pipefail
cd "$(dirname "$0")/.."
LABEL="${1:?label}"; RATE="${2:-400}"
CONTROL=${CONTROL:-10.0.11.30}; LOADGEN=${LOADGEN:-10.0.10.74}; LB_IP=${LB_IP:-10.0.11.209}
OUT="evidence/k6/$(date +%F)-${LABEL}"
SSHO=(-o BatchMode=yes -o LogLevel=ERROR)
TARGET="ubuntu@${LOADGEN}"; LBVM="ubuntu@${LB_IP}"
REMOTE_DIR="$(ssh -n "${SSHO[@]}" "$TARGET" 'mktemp -d /tmp/sugang-k6.XXXXXX')"
[[ "$REMOTE_DIR" =~ ^/tmp/sugang-k6\.[a-zA-Z0-9]+$ ]]
trap 'ssh -n "${SSHO[@]}" "$TARGET" "rm -rf -- $REMOTE_DIR" 2>/dev/null || true' EXIT
scp -q "${SSHO[@]}" tests/k6/static.js "$TARGET:$REMOTE_DIR/"
before="$(ssh -n "${SSHO[@]}" "$LBVM" 'sudo wc -l < /var/log/nginx/sgl.access.log')"
( ssh -n "${SSHO[@]}" "cloud@${CONTROL}" 'for i in $(seq 1 14); do date +%T; kubectl -n sugang top pods --no-headers; sleep 5; done' > "${OUT}.cpu.txt" 2>&1 ) &
sampler=$!
ssh "${SSHO[@]}" "$TARGET" "k6 run -q -e BASE=http://${LB_IP} -e RATE=${RATE} --summary-export=$REMOTE_DIR/summary.json $REMOTE_DIR/static.js"
wait "$sampler" || true
scp -q "${SSHO[@]}" "$TARGET:$REMOTE_DIR/summary.json" "${OUT}.json"
ssh -n "${SSHO[@]}" "$LBVM" "sudo tail -n +$((before + 1)) /var/log/nginx/sgl.access.log" | awk '
  { total++; if (match($0, /cache=[A-Z-]+/)) c[substr($0, RSTART + 6, RLENGTH - 6)]++
    if ($0 !~ / up=- /) up++ }
  END { printf "requests in LB log: %d\nrequests that reached an app pod (up != -): %d\n", total, up
        for (k in c) printf "cache=%s: %d\n", k, c[k] }' | tee "${OUT}.cache.txt"
python3 - "${OUT}.json" <<'PY'
import json, sys
m = json.load(open(sys.argv[1]))["metrics"]
d = m["http_req_duration"]
print(f"k6: {int(m['http_reqs']['count'])} requests, failed {m['http_req_failed']['value']*100:.2f}%, p95 {d['p(95)']:.1f} ms, avg {d['avg']:.1f} ms")
PY
