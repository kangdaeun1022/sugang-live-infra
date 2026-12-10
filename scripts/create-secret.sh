#!/usr/bin/env bash
# Creates the K8s Secret from TF_VAR_db_password. Run in YOUR terminal (VPN on).
# Values travel over ssh stdin only: never in argv, files or the repo.
set -euo pipefail
: "${TF_VAR_db_password:?set it first (from Keychain)}"
CONTROL_IP="${1:?usage: create-secret.sh <control-node-ip>}"
COOKIE="$(openssl rand -hex 32)"
printf 'DB_PASSWORD=%s\nAPP_COOKIE_SECRET=%s\n' "$TF_VAR_db_password" "$COOKIE" |
  ssh -o BatchMode=yes "cloud@${CONTROL_IP}" \
    'kubectl create namespace sugang --dry-run=client -o yaml | kubectl apply -f - >/dev/null &&
     kubectl -n sugang create secret generic sugang-secret --from-env-file=/dev/stdin --dry-run=client -o yaml | kubectl apply -f -'
