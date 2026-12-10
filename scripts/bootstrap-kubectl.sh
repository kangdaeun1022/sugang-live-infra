#!/usr/bin/env bash
# One-time step on a fresh CKS control node: give user "cloud" a kubeconfig and kubectl on PATH.
# Run after terraform apply (VPN on): scripts/bootstrap-kubectl.sh <control-node-ip>
set -euo pipefail
CONTROL_IP="${1:?usage: bootstrap-kubectl.sh <control-node-ip>}"
ssh -o BatchMode=yes "cloud@${CONTROL_IP}" '
  sudo ln -sf /opt/bin/kubectl /usr/local/bin/kubectl
  mkdir -p ~/.kube && sudo cp /etc/kubernetes/admin.conf ~/.kube/config && sudo chown "$(id -u):$(id -g)" ~/.kube/config
  kubectl get nodes --no-headers'
