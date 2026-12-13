#!/usr/bin/env bash
# Builds the submission zip one level above the repo and verifies it holds no secrets or caches.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="$(cd .. && pwd)/32220018_강대운_최종과제.zip"
rm -f "$OUT"
# The course requires every file inside a top-level folder named after the student number.
S="$(mktemp -d)"; ln -s "$PWD" "$S/32220018"
(cd "$S" && zip -r -X -q "$OUT" 32220018 \
  -x '32220018/.git/*' '*/.terraform/*' '*.tfstate' '*.tfstate.*' '*terraform.tfvars' '*.tfplan' '*.plan' \
     '*.env' '*.pem' '*.key' '32220018/id_*' '32220018/kubeconfig*' '*.ovpn' '*/build/*' '32220018/app/.gradle/*' \
     '*/node_modules/*' '*.DS_Store' '32220018/.claude/*')
rm -f "$S/32220018"; rmdir "$S"
echo "zip: $(du -h "$OUT" | cut -f1)  files: $(unzip -l "$OUT" | tail -1 | awk '{print $2}')"
echo "== forbidden names in zip (expect none):"
unzip -l "$OUT" | awk '{print $4}' | grep -E 'tfstate|terraform\.tfvars$|\.plan$|\.env$|\.pem$|\.key$|kubeconfig|\.ovpn|/\.terraform/' || echo "none"
echo "== secret scan of extracted copy:"
T="$(mktemp -d)"; unzip -q "$OUT" -d "$T"
docker run --rm -v "$T/32220018":/repo zricethezav/gitleaks:latest detect --no-git --source /repo --config /repo/.gitleaks.toml --redact 2>&1 | tail -2
rm -rf "$T"
