#!/usr/bin/env bash
# Local disaster-recovery rehearsal using only synthetic rows and disposable Docker containers.
set -euo pipefail

work="$(mktemp -d)"
suffix="$(basename "$work" | tr -cd 'a-zA-Z0-9' | tr '[:upper:]' '[:lower:]')"
name="sugang-dr-$suffix"
network="$name"
source_db="$name-source-db"
source_app="$name-source-app"
target_db="$name-target-db"
target_app="$name-target-app"
mysql_image="${MYSQL_IMAGE:-mysql:8.0}"
app_image="${APP_IMAGE:-kangdaeun/sugang-live:0.2.0}"
password="$(openssl rand -hex 16)"
cookie_secret="$(openssl rand -hex 32)"

cleanup() {
  docker rm -fv "$source_app" "$source_db" "$target_app" "$target_db" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

timestamp_ns() {
  python3 -c 'import time; print(time.monotonic_ns())'
}
sql() {
  local container="$1"
  shift
  docker exec -i -e "MYSQL_PWD=$password" "$container" mysql -N -uroot sugang_live "$@"
}
start_db() {
  local container="$1"
  docker run --pull never -d --name "$container" --network "$network" \
    -e MYSQL_DATABASE=sugang_live -e MYSQL_USER=sugang \
    -e "MYSQL_PASSWORD=$password" -e "MYSQL_ROOT_PASSWORD=$password" "$mysql_image" >/dev/null
  for _ in $(seq 1 90); do
    if docker exec -e "MYSQL_PWD=$password" "$container" \
      mysql -N -h127.0.0.1 -uroot sugang_live -e 'SELECT 1' >/dev/null 2>&1; then
      return
    fi
    sleep 1
  done
  printf 'MySQL did not become ready.\n' >&2
  return 1
}
start_app() {
  local container="$1" db="$2"
  docker run --pull never -d --name "$container" --network "$network" -p 127.0.0.1::8080 \
    -e "DB_URL=jdbc:mysql://$db:3306/sugang_live?serverTimezone=UTC" \
    -e DB_USERNAME=sugang -e "DB_PASSWORD=$password" -e "APP_COOKIE_SECRET=$cookie_secret" \
    -e ACCESSLOG_ENABLED=false "$app_image" >/dev/null
  docker port "$container" 8080/tcp
}
await_page() {
  local url="$1" expected="${2:-}"
  for _ in $(seq 1 120); do
    if [ "$(curl --noproxy '*' --silent --max-time 2 -o "$work/page" -w '%{http_code}' "$url")" = 200 ] \
      && grep -Fq "$expected" "$work/page"; then
      return
    fi
    sleep 1
  done
  printf 'Expected HTTP 200 and restored content: %s\n' "$url" >&2
  return 1
}

docker network create "$network" >/dev/null
printf 'Drill started (UTC): %s\n' "$(date -u '+%Y-%m-%d %T')"
start_db "$source_db"
docker exec "$source_db" mysql --version
source_address="$(start_app "$source_app" "$source_db")"
await_page "http://$source_address/battle"

sql "$source_db" -e "INSERT INTO practice_set (share_code, title, owner_id) VALUES ('DRREADY1', 'DrSyntheticCheckpoint', '0000000000000001');"
backup_point="$(timestamp_ns)"
docker exec -e "MYSQL_PWD=$password" "$source_db" mysqldump -uroot \
  --single-transaction --no-tablespaces --set-gtid-purged=OFF sugang_live > "$work/backup.sql"
test -s "$work/backup.sql"
printf 'Backup stored outside both DB containers: %s bytes\n' "$(wc -c < "$work/backup.sql" | tr -d ' ')"

sleep 2
sql "$source_db" -e "INSERT INTO practice_set (share_code, title, owner_id) VALUES ('DRLATE01', 'DrSyntheticAfterBackup', '0000000000000001');"
source_snapshot="$(sql "$source_db" -e "SELECT title FROM practice_set WHERE share_code IN ('DRREADY1', 'DRLATE01') ORDER BY id;")"
test "$source_snapshot" = "$(printf 'DrSyntheticCheckpoint\nDrSyntheticAfterBackup')"

outage="$(timestamp_ns)"
printf 'Outage triggered (UTC): %s\n' "$(date -u '+%Y-%m-%d %T')"
docker stop --time 0 "$source_app" "$source_db" >/dev/null
start_db "$target_db"
test "$(sql "$target_db" -e 'SHOW TABLES')" = ''
sql "$target_db" < "$work/backup.sql"
target_address="$(start_app "$target_app" "$target_db")"
await_page "http://$target_address/sets/DRREADY1" DrSyntheticCheckpoint
recovered="$(timestamp_ns)"

target_snapshot="$(sql "$target_db" -e "SELECT title FROM practice_set WHERE share_code IN ('DRREADY1', 'DRLATE01') ORDER BY id;")"
test "$target_snapshot" = 'DrSyntheticCheckpoint'
printf 'Rows before failure: 2; restored rows: 1; writes after the snapshot lost: 1\n'
printf 'Verification: restored course set returned HTTP 200 and expected title\n'
python3 - "$backup_point" "$outage" "$recovered" <<'PY'
import sys
backup, outage, recovered = map(int, sys.argv[1:])
print(f"Recovery point age at outage: {(outage - backup) / 1e9:.2f} seconds")
print(f"Outage to restored application response: {(recovered - outage) / 1e9:.2f} seconds")
PY
