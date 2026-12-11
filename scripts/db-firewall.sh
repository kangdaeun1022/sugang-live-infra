#!/usr/bin/env bash
# Apply the DB firewall to the running DB VM (same rules as templates/db.cloud-init.tftpl).
# cloud-init runs only once, so this is how a rule change reaches an existing DB without replacing it.
#   SSH 22  : only from admin_cidr (the VPN gateway)
#   MySQL   : only from the worker nodes and the load generator
# The new allow rules go in before the old open rules are deleted, so the SSH session is never cut.
# Then it checks: the load generator can open 3306, the LB and control VMs (not DB clients) cannot.
# usage: scripts/db-firewall.sh        Output: evidence/security/<date-HHMM>-db-firewall.txt
set -euo pipefail
cd "$(dirname "$0")/.."

tfout() { terraform -chdir=terraform/stack output -raw "$1" 2>/dev/null || true; }
DB="${DB:-$(tfout db_ip)}"
LOADGEN="${LOADGEN:-$(tfout loadgen_ip)}"
LB="${LB:-$(tfout lb_ip)}"
CONTROL="${CONTROL:-}"
ADMIN="${ADMIN:-10.0.0.10/32}"
WORKERS="${WORKERS:-$(sed -nE 's/^worker_ips[[:space:]]*=[[:space:]]*\[(.*)\].*/\1/p' terraform/stack/terraform.tfvars | tr -d '" ' | tr ',' ' ')}"
[ -n "$DB" ] && [ -n "$LOADGEN" ] && [ -n "$WORKERS" ] || { echo "DB, LOADGEN or worker_ips not found." >&2; exit 1; }
SSHO=(-o BatchMode=yes -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new -o ConnectTimeout=10)

mkdir -p evidence/security
OUT="evidence/security/$(date +%F-%H%M)-db-firewall.txt"
exec > >(tee "$OUT") 2>&1

echo "== rules before"
ssh -n "${SSHO[@]}" "ubuntu@$DB" 'sudo ufw status numbered'

allow=""
for c in $WORKERS $LOADGEN; do allow+="sudo ufw allow from $c to any port 3306 proto tcp; "; done
ssh -n "${SSHO[@]}" "ubuntu@$DB" "set -e
sudo ufw default deny incoming >/dev/null
sudo ufw allow from $ADMIN to any port 22 proto tcp
$allow
sudo ufw --force delete allow 22/tcp || true
sudo ufw --force delete allow from 10.0.0.0/16 to any port 3306 proto tcp || true"

echo "== rules after"
ssh -n "${SSHO[@]}" "ubuntu@$DB" 'sudo ufw status numbered'

probe() { # $1 = label, $2 = ssh target that runs the probe
  if ssh -n "${SSHO[@]}" "$2" "timeout 3 bash -c '</dev/tcp/$DB/3306'" 2>/dev/null; then
    echo "$1 -> DB 3306: open"
  else
    echo "$1 -> DB 3306: blocked"
  fi
}
echo "== checks"
probe "loadgen $LOADGEN (allowed)" "ubuntu@$LOADGEN"
[ -n "$LB" ] && probe "LB $LB (not a DB client)" "ubuntu@$LB"
[ -n "$CONTROL" ] && probe "control $CONTROL (not a DB client)" "cloud@$CONTROL"
echo "app connections to 3306 by source address (must be the worker nodes: $WORKERS):"
ssh -n "${SSHO[@]}" "ubuntu@$DB" "sudo ss -tn state established '( sport = :3306 )' | awk 'NR>1{split(\$4,a,\":\"); print a[1]}' | sort | uniq -c"
