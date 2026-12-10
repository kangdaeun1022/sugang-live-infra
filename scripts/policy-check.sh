#!/usr/bin/env bash
# Policy-as-Code gate (Conftest via Docker). Positive: real files must pass. Negative: broken copies must fail.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"; T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT

ct() {
  docker run --rm --network none -v "$ROOT":/p:ro -v "$T":/t:ro -w /p openpolicyagent/conftest test "$@"
}

expect_rejection() {
  local result
  if result="$(ct "$@" 2>&1)"; then
    printf 'Expected a policy violation, but the test passed.\n' >&2
    return 1
  fi
  printf '%s\n' "$result"
  grep -Eq ' [1-9][0-9]* failures, 0 exceptions' <<<"$result"
}

echo "== terraform variables (expect pass)"; ct --parser hcl2 -p policy/terraform.rego terraform/stack/variables.tf
echo "== k8s manifest (expect pass)";        ct -p policy/k8s.rego k8s/app.yaml
grep -v "limits:" k8s/app.yaml > "$T/bad.yaml"
echo "== k8s without limits (expect FAIL)";  expect_rejection -p policy/k8s.rego /t/bad.yaml
grep -v "sensitive" terraform/stack/variables.tf > "$T/bad.tf"
echo "== terraform without sensitive (expect FAIL)"; expect_rejection --parser hcl2 -p policy/terraform.rego /t/bad.tf
