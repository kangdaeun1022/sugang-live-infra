#!/usr/bin/env bash
# Off-site backup and restore drill on Solid Cloud (run by the owner, VPN on).
#   1. Full dump + binary logs go from the DB VM to the load generator VM, a different VM.
#   2. A write load runs while the binary logs sync every SYNC_EVERY seconds.
#   3. MySQL on the DB VM is stopped (simulated loss). From then on only the load generator's copy is used:
#      a temporary VM is created (terraform/restore), dump + binlog are restored, the app is started,
#      and the script waits for HTTP 200.
# RTO = completion of the MySQL stop command to the restored app's first HTTP 200 (VM creation included).
# The observed RPO estimate is the interval from the start of the last successful
# off-site sync to the outage timestamp. The age of the last copied event is also reported.
# Needs TF_VAR_api_key and TF_VAR_secret_key in the environment (macOS Keychain, see README). No DB password is needed:
# the source DB is read through root socket auth, the recovery DB gets a random throwaway password over ssh stdin.
# usage: scripts/offsite-restore-drill.sh        Output: evidence/backup/<date-time>-offsite-restore.txt
set -euo pipefail
cd "$(dirname "$0")/.."

: "${TF_VAR_api_key:?load TF_VAR_api_key from Keychain first}"
: "${TF_VAR_secret_key:?load TF_VAR_secret_key from Keychain first}"

tfout() { terraform -chdir=terraform/stack output -raw "$1" 2>/dev/null || true; }
DB="${DB:-$(tfout db_ip)}"
LOADGEN="${LOADGEN:-$(tfout loadgen_ip)}"
[ -n "$DB" ] && [ -n "$LOADGEN" ] || { echo "DB and LOADGEN addresses not found; export DB and LOADGEN." >&2; exit 1; }
VUS="${VUS:-50}"
SYNC_EVERY="${SYNC_EVERY:-5}"
APP_IMAGE="${APP_IMAGE:-kangdaeun/sugang-live:0.2.0}"
SSHO=(-o BatchMode=yes -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new -o ConnectTimeout=10)
BACKUP_DIR=/var/backups/sgl-offsite

mkdir -p evidence/backup
OUT="evidence/backup/$(date +%F-%H%M)-offsite-restore.txt"
exec > >(tee "$OUT") 2>&1

work="$(mktemp -d)"
mysql_stop_requested=0
cleanup() {
  if [ "$mysql_stop_requested" -eq 1 ]; then
    dbssh 'sudo systemctl start mysql' >/dev/null 2>&1 || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT

now() { python3 -c 'import time; print(f"{time.time():.3f}")'; }
elapsed() { python3 -c "print(f'{$2 - $1:.1f}')"; }
dbssh() { ssh -n "${SSHO[@]}" "ubuntu@$DB" "$@"; }
lgssh() { ssh "${SSHO[@]}" "ubuntu@$LOADGEN" "$@"; }

sync_binlogs() {
  dbssh 'sudo mysql -e "FLUSH BINARY LOGS" && sudo bash -c "cd /var/lib/mysql && tar -cf - binlog.0* binlog.index"' |
    lgssh "sudo mkdir -p $BACKUP_DIR && sudo tar -C $BACKUP_DIR -xf -"
}

echo "== 0. preparation (not timed)"
if [ ! -f terraform/restore/terraform.tfvars ]; then
  grep -E '^(name_prefix|shared_network_id)[[:space:]]*=' terraform/stack/terraform.tfvars > terraform/restore/terraform.tfvars
fi
terraform -chdir=terraform/restore init -input=false -no-color >/dev/null
terraform -chdir=terraform/restore plan -input=false -no-color -var "app_image=$APP_IMAGE" -out=restore.tfplan > "$work/plan.txt"
grep -E '^Plan:' "$work/plan.txt"
grep -q 'Plan: 1 to add, 0 to change, 0 to destroy' "$work/plan.txt" ||
  { echo "Plan is not exactly one added VM. Stop." >&2; exit 1; }
echo "source DB $DB, off-site copy on $LOADGEN, app image $APP_IMAGE, sync every ${SYNC_EVERY}s, ${VUS} VU write load"

echo "== 1. full dump to the load generator VM"
t=$(now)
dbssh 'sudo bash -c "mysqldump --single-transaction --source-data=2 --routines --triggers --databases sugang_live | gzip"' |
  lgssh "sudo mkdir -p $BACKUP_DIR && sudo tee $BACKUP_DIR/full.sql.gz >/dev/null"
sync_binlogs
echo "dump + first binlog copy seconds: $(elapsed "$t" "$(now)")"
lgssh "sudo ls -l $BACKUP_DIR | awk 'NR>1{print \$5, \$9}'; sudo sha256sum $BACKUP_DIR/full.sql.gz"

echo "== 2. write load while binlogs sync every ${SYNC_EVERY}s"
stopfile="$work/stop"
sync_log="$work/syncs.txt"
: > "$sync_log"
( while [ ! -e "$stopfile" ]; do
    s0=$(date +%s)
    if sync_binlogs; then echo "sync ok: started $s0, took $(( $(date +%s) - s0 )) s" >> "$sync_log"; else echo "sync failed" >&2; fi
    sleep "$SYNC_EVERY"
  done ) &
loop=$!
./scripts/run-load.sh offsite-writes "$VUS" 2>&1 | grep -E "http_req_failed|saved" || true
touch "$stopfile"
wait "$loop"

last_sync="$(sed -nE 's/^sync ok: started ([0-9]+),.*/\1/p' "$sync_log" | tail -1)"
if [ -z "$last_sync" ]; then
  echo "No successful off-site binlog sync during the write load. Aborting before stopping MySQL." >&2
  exit 1
fi
echo "syncs during the load: $(wc -l < "$sync_log" | tr -d ' '); last three:"
tail -3 "$sync_log"

echo "== 3. outage: record the truth, then stop MySQL on the DB VM"
mysql_stop_requested=1
snapshot="$(dbssh 'set -e
a=$(sudo mysql -N -e "SELECT COUNT(*) FROM sugang_live.live_application")
p=$(sudo mysql -N -e "SELECT COUNT(*) FROM sugang_live.live_participant")
echo "$a $p $(date +%s)"
sudo systemctl stop mysql')"
read -r src_app src_part t_fail <<< "$snapshot"
t0=$(now)
echo "rows at outage (application / participant): $src_app / $src_part"
echo "outage time (DB VM clock, epoch): $t_fail"

echo "== 4. recovery VM from the off-site copy only (source DB is down)"
t=$(now)
terraform -chdir=terraform/restore apply -input=false -no-color restore.tfplan > "$work/apply.txt"
RV="$(terraform -chdir=terraform/restore output -raw restore_ip)"
t_apply=$(now)
echo "terraform apply seconds: $(elapsed "$t" "$t_apply")  (recovery VM $RV)"
for _ in $(seq 1 60); do ssh -n "${SSHO[@]}" "ubuntu@$RV" true 2>/dev/null && break; sleep 5; done
rvssh() { ssh -n "${SSHO[@]}" "ubuntu@$RV" "$@"; }
rvssh 'cloud-init status --wait >/dev/null 2>&1 || true'
rvssh "systemctl is-active mysql docker; sudo docker image inspect $APP_IMAGE >/dev/null && echo image-present"
t_ready=$(now)
echo "ssh and cloud-init ready after (from outage) seconds: $(elapsed "$t0" "$t_ready")"

lgssh "sudo tar -C $BACKUP_DIR -cf - ." | ssh "${SSHO[@]}" "ubuntu@$RV" "sudo mkdir -p $BACKUP_DIR && sudo tar -C $BACKUP_DIR -xf -"
t_copy=$(now)
echo "off-site copy transferred seconds: $(elapsed "$t_ready" "$t_copy")"

echo "== 5. restore dump + binlog, start the app"
pw="$(openssl rand -hex 16)"
cookie="$(openssl rand -hex 32)"
{
  printf 'PW=%s\nCOOKIE=%s\nIMAGE=%s\nDIR=%s\n' "$pw" "$cookie" "$APP_IMAGE" "$BACKUP_DIR"
  cat <<'REMOTE'
set -eu
# no pipefail here: grep -m1 closes the pipe early and zcat would then fail with SIGPIPE
cd "$DIR"
src="$(zcat full.sql.gz | grep -m1 'CHANGE MASTER TO')"
file="$(echo "$src" | sed -E "s/.*MASTER_LOG_FILE='([^']+)'.*/\1/")"
pos="$(echo "$src" | sed -E 's/.*MASTER_LOG_POS=([0-9]+).*/\1/')"
echo "binlog start: $file $pos"
mysql -e "CREATE USER IF NOT EXISTS 'sugang'@'%' IDENTIFIED BY '$PW'"
zcat full.sql.gz | mysql
logs="$(ls binlog.0* | awk -v f="$file" '$0>=f')"
mysqlbinlog --start-position="$pos" $logs | mysql
mysql -e "GRANT ALL ON sugang_live.* TO 'sugang'@'%'"
echo "LAST_EVENT_EPOCH=$(mysqlbinlog $logs | grep '^SET TIMESTAMP=' | tail -1 | sed -E 's/SET TIMESTAMP=([0-9]+).*/\1/')"
echo "RESTORED_APP=$(mysql -N -e 'SELECT COUNT(*) FROM sugang_live.live_application')"
echo "RESTORED_PART=$(mysql -N -e 'SELECT COUNT(*) FROM sugang_live.live_participant')"
docker rm -f sugang >/dev/null 2>&1 || true
docker run -d --name sugang --network host \
  -e "DB_URL=jdbc:mysql://127.0.0.1:3306/sugang_live?serverTimezone=Asia/Seoul&characterEncoding=UTF-8" \
  -e DB_USERNAME=sugang -e "DB_PASSWORD=$PW" -e "APP_COOKIE_SECRET=$COOKIE" \
  -e APP_COOKIE_SECURE=false -e ACCESSLOG_ENABLED=false "$IMAGE" >/dev/null
REMOTE
} | ssh "${SSHO[@]}" "ubuntu@$RV" 'sudo bash -s' | tee "$work/restore.txt"
t_restored=$(now)
echo "restore seconds: $(elapsed "$t_copy" "$t_restored")"

echo "== 6. wait for the restored app"
code=000
for _ in $(seq 1 120); do
  code="$(rvssh 'curl -s -o /dev/null -w "%{http_code}" --max-time 3 http://127.0.0.1:8080/battle' 2>/dev/null || true)"
  [ "$code" = 200 ] && break
  sleep 2
done
t_ok=$(now)
echo "restored app /battle HTTP $code"
[ "$code" = 200 ] || { echo "App did not answer 200. VM left running for inspection: terraform -chdir=terraform/restore destroy" >&2; exit 1; }

last_event="$(grep '^LAST_EVENT_EPOCH=' "$work/restore.txt" | cut -d= -f2)"
res_app="$(grep '^RESTORED_APP=' "$work/restore.txt" | cut -d= -f2)"
res_part="$(grep '^RESTORED_PART=' "$work/restore.txt" | cut -d= -f2)"

echo "== result"
python3 - "$t0" "$t_ok" "$t_fail" "$last_event" "$src_app" "$src_part" "$res_app" "$res_part" "$last_sync" <<'PY'
import sys
t0, t_ok, t_fail, last = map(float, sys.argv[1:5])
sa, sp, ra, rp = map(int, sys.argv[5:9])
last_sync = float(sys.argv[9])
print(f"RTO (MySQL stop completion to restored app HTTP 200, VM creation included): {t_ok - t0:.1f} s")
print(f"Observed RPO estimate (outage minus start of last successful off-site sync): {t_fail - last_sync:.1f} s")
print(f"last recorded event in the copy was {t_fail - last:.1f} s before the outage (includes idle time)")
print(f"rows at outage / restored (application): {sa} / {ra}  lost {sa - ra}")
print(f"rows at outage / restored (participant): {sp} / {rp}  lost {sp - rp}")
PY

echo "== cleanup: destroy the recovery VM"
terraform -chdir=terraform/restore destroy -auto-approve -input=false -no-color | tail -2
echo "source MySQL restarted by the exit trap"
