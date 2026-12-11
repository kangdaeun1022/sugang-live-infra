#!/usr/bin/env bash
# LB failover test: probe the virtual IP every 100 ms, break the LB that owns the VIP,
# and measure how long requests fail until the other LB takes the address over.
#   FAULT=nginx (default): stop nginx at t=10 s, start it at t=40 s (process failure).
#   FAULT=link: take the VM's network interface down at t=10 s for 30 s (whole-VM failure as seen
#               from the network). A systemd timer inside the VM brings the link back, so no SSH is needed.
# Usage: [FAULT=link] scripts/lb-failover-test.sh [vip] [lb1_ip] [lb2_ip]
# Defaults come from terraform/stack outputs. Needs no secrets.
set -euo pipefail
cd "$(dirname "$0")/.."

TF="terraform -chdir=terraform/stack"
VIP=${1:-$($TF output -raw lb_vip)}
LB1=${2:-$($TF output -raw lb_ip)}
LB2=${3:-$($TF output -raw lb2_ip)}
# accept-new: a replaced LB VM has a new host key; without it the owner check silently reads "none".
SSHO=(-n -o BatchMode=yes -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new)
FAULT=${FAULT:-nginx}
OUT="evidence/failover/$(date +%F-%H%M)-lb-failover$([ "$FAULT" = link ] && echo -link).txt"
mkdir -p evidence/failover

owner() { for h in "$LB1" "$LB2"; do ssh "${SSHO[@]}" "ubuntu@$h" "ip -o -4 addr show ens3" | grep -q "$VIP/" && { echo "$h"; return; }; done; echo none; }

{
  echo "== LB failover test ($FAULT), VIP $VIP, LB VMs $LB1 and $LB2"
  MASTER=$(owner)
  [ "$MASTER" != none ] || { echo "no LB owns the VIP, stop"; exit 1; }
  BACKUP=$LB1; [ "$MASTER" = "$LB1" ] && BACKUP=$LB2
  echo "VIP owner before: $MASTER (backup $BACKUP)"
  # Leave nginx running on the original owner even if the test is interrupted (Ctrl-C, error).
  trap 'ssh "${SSHO[@]}" "ubuntu@$MASTER" "sudo systemctl start nginx" >/dev/null 2>&1 || true' EXIT
  if [ "$FAULT" = link ]; then
    echo "== probe: 70 s, one request per 100 ms; network interface of $MASTER down at t=10 s for 30 s"
  else
    echo "== probe: 70 s, one request per 100 ms; stop nginx on $MASTER at t=10 s, start it again at t=40 s"
  fi
  python3 - "$VIP" "$MASTER" "$BACKUP" "$FAULT" <<'PY'
import subprocess, sys, time, urllib.request
vip, master, backup, fault = sys.argv[1:5]
if fault == "link":
    # --on-active=1 lets this SSH call return before the link goes down.
    BREAK = "sudo systemd-run --on-active=1 --unit=sgl-linkdown /bin/sh -c 'ip link set ens3 down; sleep 30; ip link set ens3 up'"
    REPAIR = None
else:
    BREAK, REPAIR = "sudo systemctl stop nginx", "sudo systemctl start nginx"
ssh = ["ssh", "-n", "-o", "BatchMode=yes", "-o", "LogLevel=ERROR", "-o", "StrictHostKeyChecking=accept-new"]
start = time.time()
stop_at = start_at = None
owner_during = None
rows = []
def run(cmd): subprocess.run(ssh + ["ubuntu@" + master, cmd], check=True, capture_output=True)
def holds(host):
    try:
        r = subprocess.run(ssh + ["ubuntu@" + host, "ip -o -4 addr show ens3"], capture_output=True, text=True, timeout=10)
    except subprocess.TimeoutExpired:
        return False
    return vip + "/" in r.stdout
while time.time() - start < 70:
    t = time.time() - start
    if stop_at is None and t >= 10:
        run(BREAK); stop_at = time.time() - start + (1 if REPAIR is None else 0)
    if start_at is None and t >= 40:
        if REPAIR:
            run(REPAIR)
        start_at = time.time() - start
    if owner_during is None and stop_at is not None and t >= 25:
        owner_during = backup if holds(backup) else (master if holds(master) else "none")
    t0 = time.time()
    try:
        code = urllib.request.urlopen("http://%s/app.css" % vip, timeout=1).status
    except Exception:
        code = 0
    rows.append((t0 - start, time.time() - start, code))
    time.sleep(max(0, 0.1 - (time.time() - t0)))
fails = [r for r in rows if r[2] != 200]
print("requests %d, failed %d" % (len(rows), len(fails)))
bursts = []
# A failed request can take up to the 1 s timeout. Back-to-back timeouts are one outage, so the gap
# is measured from the end of the previous failed request, and a burst ends when its last request ends.
for t, t_end, c in fails:
    if bursts and t - bursts[-1][1] <= 0.5:
        bursts[-1][1] = t_end; bursts[-1][2] += 1
    else:
        bursts.append([t, t_end, 1])
print("fault (%s) began at t=%.1f s" % (fault, stop_at))
for i, (a0, a1, n) in enumerate(bursts, 1):
    print("failure burst %d: t=%.1f s to t=%.1f s (%.1f s, %d failed requests)" % (i, a0, a1, a1 - a0, n))
if not bursts:
    print("no failed request")
print("VIP owner during the failure (t=25 s): %s (fault on %s)" % (owner_during, master))
print(("nginx started again at t=%.1f s" % start_at) if REPAIR else "link restored by the VM timer at about t=%.0f s" % (stop_at + 30))
PY
  echo "VIP owner after: $(owner)"
} 2>&1 | tee "$OUT"
echo "saved $OUT"
