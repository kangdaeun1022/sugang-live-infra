#!/usr/bin/env bash
# Builds the submission zip one level above the repo and verifies it holds no secrets or caches.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="../32220018_강대운_최종과제.zip"
rm -f "$OUT"
zip -r -X -q "$OUT" . \
  -x '.git/*' '*/.terraform/*' '.terraform/*' '*.tfstate' '*.tfstate.*' '*terraform.tfvars' '*.tfplan' '*.plan' \
     '*.env' '.env' '*.pem' '*.key' 'id_*' 'kubeconfig*' '*.ovpn' '*/build/*' 'app/build/*' 'app/.gradle/*' \
     '*/node_modules/*' '*.DS_Store' '.claude/*'
echo "zip: $(du -h "$OUT" | cut -f1)  files: $(unzip -l "$OUT" | tail -1 | awk '{print $2}')"
echo "== forbidden names in zip (expect none):"
unzip -l "$OUT" | awk '{print $4}' | grep -E 'tfstate|terraform\.tfvars$|\.plan$|\.env$|\.pem$|\.key$|kubeconfig|\.ovpn|/\.terraform/' || echo "none"
echo "== secret scan of extracted copy:"
T="$(mktemp -d)"; unzip -q "$OUT" -d "$T"
docker run --rm -v "$T":/repo zricethezav/gitleaks:latest detect --no-git --source /repo --config /repo/.gitleaks.toml --redact 2>&1 | tail -2
rm -rf "$T"
