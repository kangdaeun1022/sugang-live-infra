#!/usr/bin/env bash
# Installs Helm (if missing) and metrics-server on the control node, so HPA can read CPU.
# Same chart and flags as the W12 lab. Run with VPN on.
set -euo pipefail
CONTROL_IP="${1:?usage: install-addons.sh <control-node-ip>}"
ssh -o BatchMode=yes "cloud@${CONTROL_IP}" 'bash -s' <<'REMOTE'
set -euo pipefail
if ! command -v helm >/dev/null; then
  curl -fsSL https://raw.githubusercontent.com/helm/helm/main/scripts/get-helm-3 | sudo -E bash >/dev/null
fi
helm repo add metrics-server https://kubernetes-sigs.github.io/metrics-server/ >/dev/null 2>&1 || true
helm repo update >/dev/null
# --kubelet-insecure-tls: kubelet certs on this lab cluster are self-signed. Lab-only; see report (security).
helm upgrade --install metrics-server metrics-server/metrics-server -n kube-system \
  --version 3.14.0 --set 'args={--kubelet-insecure-tls}' >/dev/null
kubectl -n kube-system rollout status deployment/metrics-server --timeout=120s
REMOTE
