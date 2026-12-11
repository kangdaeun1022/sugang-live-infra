#!/usr/bin/env bash
# One load run: samples node/pod CPU on the control node while k6 runs on the loadgen VM.
# usage: run-load.sh <label> <vus> [extra k6 -e flags...]   (VPN on)
# Set S2_FIXED=1 to prepare the round separately and measure a fixed request count per VU.
# Saves evidence/k6/<date>-<label>.json (k6 summary) and .cpu.txt (kubectl top samples).
set -euo pipefail
cd "$(dirname "$0")/.."
LABEL="${1:?label}"; VUS="${2:?vus}"; shift 2
# IPs come from terraform output / console; override with env vars after a rebuild.
CONTROL=${CONTROL:-10.0.11.30}; LOADGEN=${LOADGEN:-10.0.10.74}; LB=http://${LB_IP:-10.0.11.221}
OUT="evidence/k6/$(date +%F)-${LABEL}"
SSHO=(-o BatchMode=yes -o LogLevel=ERROR)
TARGET="ubuntu@${LOADGEN}"
REMOTE_DIR="$(ssh -n "${SSHO[@]}" "$TARGET" 'mktemp -d /tmp/sugang-k6.XXXXXX')"
[[ "$REMOTE_DIR" =~ ^/tmp/sugang-k6\.[a-zA-Z0-9]+$ ]]
SAMPLERS=()
cleanup() {
  if [[ -n "${SAMPLERS[0]:-}" ]]; then
    kill "${SAMPLERS[@]}" 2>/dev/null || true
    wait 2>/dev/null || true
  fi
  ssh -n "${SSHO[@]}" "$TARGET" "rm -rf -- '$REMOTE_DIR'" 2>/dev/null || true
}
trap cleanup EXIT
scp -q "${SSHO[@]}" tests/k6/round-spike.js "$TARGET:$REMOTE_DIR/"
# CPU sampler: every 5 s for 4 min, runs in parallel with k6
( ssh -n "${SSHO[@]}" "cloud@${CONTROL}" 'for i in $(seq 1 48); do date +%T; kubectl top nodes --no-headers; kubectl -n sugang top pods --no-headers; kubectl -n sugang get hpa --no-headers; echo; sleep 5; done' > "${OUT}.cpu.txt" 2>&1 ) &
SAMPLERS+=("$!")
# DB VM and loadgen VM CPU (vmstat: us+sy = busy, id = idle, wa = disk wait). Tells whether the
# bottleneck is the app, the database or the load generator itself.
DB=${DB:-10.0.10.27}
( ssh -n "${SSHO[@]}" "ubuntu@${DB}" 'vmstat -n 5 48' > "${OUT}.db-vmstat.txt" 2>&1 ) &
SAMPLERS+=("$!")
( ssh -n "${SSHO[@]}" "$TARGET" 'vmstat -n 5 48' > "${OUT}.loadgen-vmstat.txt" 2>&1 ) &
SAMPLERS+=("$!")

printf -v remote_args '%q ' "$REMOTE_DIR" "$LB" "$VUS" "${S2_FIXED:-0}" "$@"
k6_status=0
ssh "${SSHO[@]}" "$TARGET" "bash -s -- $remote_args" <<'REMOTE' || k6_status=$?
set -euo pipefail
dir=$1
base=$2
vus=$3
fixed=$4
shift 4
args=(-e "BASE=$base" -e "VUS=$vus")
for value in "$@"; do args+=(-e "$value"); done
if [ "$fixed" = 1 ]; then
  if ! k6 run -q --log-format raw --log-output stdout -e "BASE=$base" -e S2_PREPARE=1 "$dir/round-spike.js" > "$dir/prepare.log" 2>&1; then
    tail -20 "$dir/prepare.log" >&2
    exit 1
  fi
  fixture="$(sed -n 's/^S2_FIXTURE://p' "$dir/prepare.log")"
  test -n "$fixture"
  args+=(-e "S2_ROUND=$fixture")
fi
k6 run -q "${args[@]}" --summary-export="$dir/summary.json" "$dir/round-spike.js"
REMOTE
scp -q "${SSHO[@]}" "$TARGET:$REMOTE_DIR/summary.json" "${OUT}.json"
# peak busy % (us+sy) per VM, so the report can quote one number
for f in db loadgen; do
  awk -v n="$f" 'NR>2 && $13+$14>m {m=$13+$14} END {printf "peak CPU busy %s: %d%%\n", n, m}' "${OUT}.${f}-vmstat.txt"
done | tee "${OUT}.peak.txt"
echo "saved ${OUT}.json and .cpu.txt, .db-vmstat.txt, .loadgen-vmstat.txt"
exit "$k6_status"
