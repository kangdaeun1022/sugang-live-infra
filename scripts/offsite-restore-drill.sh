#!/usr/bin/env bash
# Off-site backup and restore drill on Solid Cloud (run by the owner, VPN on).
#   1. A full dump goes from the DB VM to the load generator VM, a different VM. From then on the load
#      generator streams the binary log live (mysqlbinlog --read-from-remote-server --stop-never), so each
#      commit is copied as it happens instead of in periodic batches.
#   2. A k6 write load runs. A marker writer on the DB VM also inserts one row every 0.1 s right up to the
#      outage, so writes are still happening at the moment of the failure.
#   3. MySQL on the DB VM is stopped (simulated loss). From then on only the load generator's copy is used:
#      a temporary VM is created (terraform/restore), dump + binlog are restored, the app is started,
#      and the script waits for HTTP 200.
#   4. The source MySQL is started again and its rows are the truth: rows committed before the stop.
# RTO = completion of the MySQL stop command to the restored app's first HTTP 200 (VM creation included).
# RPO = last marker committed on the source minus last marker in the restored copy (data-loss window),
# together with lost rows per table.
# Needs TF_VAR_api_key and TF_VAR_secret_key in the environment (macOS Keychain, see README). No DB password is needed:
# the source DB is read through root socket auth; the stream user and the recovery DB get random throwaway
# passwords sent over ssh stdin, and the stream user is dropped at the end.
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
APP_IMAGE="${APP_IMAGE:-kangdaeun/sugang-live:0.2.0}"
SSHO=(-o BatchMode=yes -o LogLevel=ERROR -o StrictHostKeyChecking=accept-new -o ConnectTimeout=10)
BACKUP_DIR=/var/backups/sgl-offsite

mkdir -p evidence/backup
OUT="evidence/backup/$(date +%F-%H%M)-offsite-restore.txt"
exec > >(tee "$OUT") 2>&1

work="$(mktemp -d)"
mysql_stop_requested=0
cleanup() {
  [ -n "${writer:-}" ] && kill "$writer" 2>/dev/null || true
  lgssh 'sudo bash -c "[ -f /run/sgl-binlog-stream.pid ] && kill \$(cat /run/sgl-binlog-stream.pid); rm -f /run/sgl-binlog-stream.pid /root/.sgl-repl.cnf"' </dev/null >/dev/null 2>&1 || true
  if [ "$mysql_stop_requested" -eq 1 ]; then
    dbssh 'sudo systemctl start mysql' >/dev/null 2>&1 || true
  fi
  dbssh "sudo mysql -e \"DROP USER IF EXISTS 'sgl_repl'@'$LOADGEN'\"" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

now() { python3 -c 'import time; print(f"{time.time():.3f}")'; }
elapsed() { python3 -c "print(f'{$2 - $1:.1f}')"; }
dbssh() { ssh -n "${SSHO[@]}" "ubuntu@$DB" "$@"; }
lgssh() { ssh "${SSHO[@]}" "ubuntu@$LOADGEN" "$@"; }

echo "== 0. preparation (not timed)"
if [ ! -f terraform/restore/terraform.tfvars ]; then
  grep -E '^(name_prefix|shared_network_id)[[:space:]]*=' terraform/stack/terraform.tfvars > terraform/restore/terraform.tfvars
fi
terraform -chdir=terraform/restore init -input=false -no-color >/dev/null
terraform -chdir=terraform/restore plan -input=false -no-color -var "app_image=$APP_IMAGE" -out=restore.tfplan > "$work/plan.txt"
grep -E '^Plan:' "$work/plan.txt"
grep -q 'Plan: 1 to add, 0 to change, 0 to destroy' "$work/plan.txt" ||
  { echo "Plan is not exactly one added VM. Stop." >&2; exit 1; }
lgssh 'command -v mysqlbinlog >/dev/null || sudo apt-get install -y -qq mysql-server-core-8.0 >/dev/null' </dev/null
dbssh 'sudo mysql -e "CREATE TABLE IF NOT EXISTS sugang_live.drill_marker (id BIGINT AUTO_INCREMENT PRIMARY KEY, at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3))"'
echo "source DB $DB, off-site copy on $LOADGEN (live binlog stream), app image $APP_IMAGE, ${VUS} VU write load"

echo "== 1. full dump to the load generator VM, then start the live binlog stream"
t=$(now)
lgssh "sudo mkdir -p $BACKUP_DIR && sudo find $BACKUP_DIR -mindepth 1 -delete" </dev/null
dbssh 'sudo bash -c "mysqldump --single-transaction --source-data=2 --routines --triggers --databases sugang_live | gzip"' |
  lgssh "sudo tee $BACKUP_DIR/full.sql.gz >/dev/null"
echo "dump seconds: $(elapsed "$t" "$(now)")"
lgssh "sudo sha256sum $BACKUP_DIR/full.sql.gz" </dev/null
repl_pw="$(openssl rand -hex 16)"
printf "CREATE USER IF NOT EXISTS 'sgl_repl'@'%s' IDENTIFIED BY '%s'; GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'sgl_repl'@'%s';\n" \
  "$LOADGEN" "$repl_pw" "$LOADGEN" | ssh "${SSHO[@]}" "ubuntu@$DB" 'sudo mysql'
{
  printf 'PW=%s\nDB=%s\nDIR=%s\n' "$repl_pw" "$DB" "$BACKUP_DIR"
  cat <<'REMOTE'
set -eu
install -m 600 /dev/null /root/.sgl-repl.cnf
printf '[client]\nuser=sgl_repl\npassword=%s\n' "$PW" > /root/.sgl-repl.cnf
file="$(zcat "$DIR/full.sql.gz" | grep -m1 'CHANGE MASTER TO' | sed -E "s/.*MASTER_LOG_FILE='([^']+)'.*/\1/")"
setsid mysqlbinlog --defaults-extra-file=/root/.sgl-repl.cnf --read-from-remote-server --host="$DB" \
  --raw --stop-never --result-file="$DIR/" "$file" </dev/null >/var/log/sgl-binlog-stream.log 2>&1 &
echo $! > /run/sgl-binlog-stream.pid
sleep 2
kill -0 "$(cat /run/sgl-binlog-stream.pid)" || { cat /var/log/sgl-binlog-stream.log; exit 1; }
echo "binlog stream running from $file"
REMOTE
} | lgssh 'sudo bash -s'

echo "== 2. write load (k6) and marker writer, binlog streamed live"
dbssh 'while sudo mysql -e "INSERT INTO sugang_live.drill_marker () VALUES ()" 2>/dev/null; do sleep 0.1; done' &
writer=$!
./scripts/run-load.sh offsite-writes "$VUS" 2>&1 | grep -E "http_req_failed|saved" || true
sleep 5

echo "== 3. outage: stop MySQL on the DB VM while the marker writer is still inserting"
mysql_stop_requested=1
snapshot="$(dbssh 'set -e
m=$(sudo mysql -N -e "SELECT COUNT(*) FROM sugang_live.drill_marker")
echo "$m $(date +%s.%3N)"
sudo systemctl stop mysql')"
read -r pre_mark t_fail <<< "$snapshot"
t0=$(now)
echo "markers counted just before the stop command: $pre_mark"
echo "outage time (DB VM clock, epoch): $t_fail"

echo "== 4. recovery VM from the off-site copy only (source DB is down)"
t=$(now)
terraform -chdir=terraform/restore apply -input=false -no-color restore.tfplan > "$work/apply.txt"
RV="$(terraform -chdir=terraform/restore output -raw restore_ip)"
t_apply=$(now)
echo "terraform apply seconds: $(elapsed "$t" "$t_apply")  (recovery VM $RV)"
# A new VM can reuse an address that an earlier VM had; drop the stale host key so accept-new can take the new one.
ssh-keygen -R "$RV" >/dev/null 2>&1 || true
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
echo "RESTORED_MARK=$(mysql -N -e 'SELECT COUNT(*) FROM sugang_live.drill_marker')"
echo "RESTORED_MARK_LAST=$(mysql -N -e 'SELECT UNIX_TIMESTAMP(MAX(at)) FROM sugang_live.drill_marker')"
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

r() { grep "^$1=" "$work/restore.txt" | cut -d= -f2; }

echo "== 7. truth: start the source MySQL again and count what it had committed"
dbssh 'sudo systemctl start mysql'
mysql_stop_requested=0
truth="$(dbssh 'sudo mysql -N -e "SELECT (SELECT COUNT(*) FROM sugang_live.live_application), (SELECT COUNT(*) FROM sugang_live.live_participant), (SELECT COUNT(*) FROM sugang_live.drill_marker), (SELECT UNIX_TIMESTAMP(MAX(at)) FROM sugang_live.drill_marker)"')"
read -r src_app src_part src_mark src_mark_last <<< "$truth"

echo "== result"
python3 - "$t0" "$t_ok" "$t_fail" "$src_mark_last" "$(r RESTORED_MARK_LAST)" "$src_app" "$(r RESTORED_APP)" \
  "$src_part" "$(r RESTORED_PART)" "$src_mark" "$(r RESTORED_MARK)" "$pre_mark" <<'PY'
import sys
t0, t_ok, t_fail, src_last, res_last = map(float, sys.argv[1:6])
sa, ra, sp, rp, sm, rm, pre = map(int, sys.argv[6:13])
print(f"RTO (MySQL stop completion to restored app HTTP 200, VM creation included): {t_ok - t0:.1f} s")
print(f"RPO (last marker committed on the source minus last marker in the restored copy): {src_last - res_last:.3f} s")
print(f"outage timestamp (taken just before the stop command) minus last committed marker: {t_fail - src_last:.3f} s")
print(f"markers inserted after the pre-stop count, before the stop: {sm - pre}")
print(f"rows on source after restart / restored (application): {sa} / {ra}  lost {sa - ra}")
print(f"rows on source after restart / restored (participant): {sp} / {rp}  lost {sp - rp}")
print(f"rows on source after restart / restored (drill_marker): {sm} / {rm}  lost {sm - rm}")
PY

echo "== cleanup: destroy the recovery VM"
terraform -chdir=terraform/restore destroy -auto-approve -input=false -no-color | tail -2
echo "stream stopped and stream user dropped by the exit trap"
