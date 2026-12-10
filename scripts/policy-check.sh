#!/usr/bin/env bash
# Policy-as-Code gate (Conftest via Docker). Positive: real files must pass. Negative: broken copies must fail.
set -uo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"; T="$(mktemp -d)"
ct() { docker run --rm -v "$ROOT":/p -v "$T":/t -w /p openpolicyagent/conftest test "$@" 2>&1 | tail -3; }
echo "== terraform variables (expect pass)"; ct --parser hcl2 -p policy/terraform.rego terraform/stack/variables.tf
echo "== k8s manifest (expect pass)";        ct -p policy/k8s.rego k8s/app.yaml
grep -v "limits:" k8s/app.yaml > "$T/bad.yaml"
echo "== k8s without limits (expect FAIL)";  ct -p policy/k8s.rego /t/bad.yaml
grep -v "sensitive" terraform/stack/variables.tf > "$T/bad.tf"
echo "== terraform without sensitive (expect FAIL)"; ct --parser hcl2 -p policy/terraform.rego /t/bad.tf
