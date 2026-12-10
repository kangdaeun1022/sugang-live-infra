#!/usr/bin/env bash
# Backup + point-in-time recovery drill on the DB VM. Non-destructive: restores into sugang_pitr.
# Notes: mysqlbinlog applies --database AFTER --rewrite-db (so filter on the new name); restore sessions run with sql_log_bin=0 so the drill does not pollute the binlog.
# Steps: full dump (with binlog position) -> write load -> note T_bad -> restore dump + replay binlog to T_bad -> compare.
# usage: backup-pitr-test.sh   (VPN on). Output: evidence/backup/<date>-pitr.txt
set -euo pipefail
cd "$(dirname "$0")/.."
DB=${DB:-10.0.10.27}; SSHO="-o BatchMode=yes -o LogLevel=ERROR"; mkdir -p evidence/backup
OUT="evidence/backup/$(date +%F)-pitr.txt"
sq() { ssh $SSHO ubuntu@${DB} "sudo mysql -N -e \"$1\""; }
{
echo "== 1. full backup"
ssh $SSHO ubuntu@${DB} 'sudo mkdir -p /var/backups/sugang && s=$(date +%s.%N)
  sudo bash -c "mysqldump --single-transaction --source-data=2 --routines --triggers --databases sugang_live | gzip > /var/backups/sugang/full.sql.gz"
  e=$(date +%s.%N); echo "backup seconds: $(echo "$e - $s" | bc)"; ls -l /var/backups/sugang/full.sql.gz | awk "{print \"size bytes:\", \$5}"
  zcat /var/backups/sugang/full.sql.gz | grep -m1 "CHANGE MASTER TO"'
echo "rows at backup:"; sq "SELECT 'application',COUNT(*) FROM sugang_live.live_application UNION SELECT 'participant',COUNT(*) FROM sugang_live.live_participant"
echo "== 2. writes after the backup (50 VU round)"
./scripts/run-load.sh pitr-writes 50 2>&1 | grep -E "http_req_failed|saved" || true
T_BAD=$(ssh $SSHO ubuntu@${DB} "sudo mysql -N -e \"SELECT DATE_FORMAT(NOW(),'%Y-%m-%d %H:%i:%s')\"")
echo "== 3. T_bad (simulated accident time, server tz +09:00): $T_BAD"
echo "rows at T_bad (truth):"; sq "SELECT 'application',COUNT(*) FROM sugang_live.live_application UNION SELECT 'participant',COUNT(*) FROM sugang_live.live_participant"
echo "== 4. restore to T_bad into sugang_pitr"
ssh $SSHO ubuntu@${DB} "bash -s -- '$T_BAD'" <<'REMOTE'
set -e
T_BAD="$1"; s=$(date +%s.%N)
SRC=$(zcat /var/backups/sugang/full.sql.gz | grep -m1 'CHANGE MASTER TO')
FILE=$(echo "$SRC" | sed -E "s/.*MASTER_LOG_FILE='([^']+)'.*/\1/")
POS=$(echo "$SRC" | sed -E 's/.*MASTER_LOG_POS=([0-9]+).*/\1/')
echo "binlog start: $FILE $POS"
sudo mysql -e 'SET sql_log_bin=0; DROP DATABASE IF EXISTS sugang_pitr; CREATE DATABASE sugang_pitr'
(echo 'SET sql_log_bin=0;'; zcat /var/backups/sugang/full.sql.gz | sed 's/`sugang_live`/`sugang_pitr`/g; /^CREATE DATABASE/d; /^USE /d') | sudo mysql sugang_pitr
m=$(date +%s.%N); echo "dump restored seconds: $(echo "$m - $s" | bc)"
sudo bash -c "cd /var/lib/mysql && (echo \"SET sql_log_bin=0;\"; mysqlbinlog --rewrite-db='sugang_live->sugang_pitr' --database=sugang_pitr --start-position=$POS --stop-datetime='$T_BAD' \$(ls binlog.0* | awk -v f=$FILE '\$0>=f')) | mysql"
e=$(date +%s.%N); echo "RTO total seconds (dump + binlog replay): $(echo "$e - $s" | bc)"
REMOTE
echo "rows restored:"; sq "SELECT 'application',COUNT(*) FROM sugang_pitr.live_application UNION SELECT 'participant',COUNT(*) FROM sugang_pitr.live_participant"
sq "SET sql_log_bin=0; DROP DATABASE sugang_pitr"
} 2>&1 | tee "$OUT"
