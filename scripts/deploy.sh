#!/usr/bin/env bash
# Applies k8s/app.yaml with the DB address from terraform output. Run with VPN on.
set -euo pipefail
cd "$(dirname "$0")/.."
CONTROL_IP="${1:?usage: deploy.sh <control-node-ip>}"
export DB_HOST="$(terraform -chdir=terraform/stack output -raw db_ip)"
envsubst '${DB_HOST}' < k8s/app.yaml | ssh -o BatchMode=yes "cloud@${CONTROL_IP}" 'kubectl apply -f -'
ssh -o BatchMode=yes "cloud@${CONTROL_IP}" 'kubectl -n sugang rollout status deploy/sugang --timeout=180s'
