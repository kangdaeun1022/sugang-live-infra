#!/usr/bin/env bash
# Installs Prometheus + Grafana (kube-prometheus-stack, pinned) into the cluster through the control node.
# No public exposure: Grafana stays a ClusterIP service; view it with
#   ssh -L 3000:localhost:3000 cloud@<control-ip> 'kubectl -n monitoring port-forward svc/mon-grafana 3000:80'
# Anonymous access is Viewer only, so dashboards open without handling the admin password.
# Remove with: ssh cloud@<control-ip> 'helm -n monitoring uninstall mon'
set -euo pipefail
CONTROL_IP="${1:?usage: monitoring.sh <control-node-ip>}"
CHART_VERSION=96.2.0

VALUES='
alertmanager:
  enabled: false
prometheus:
  prometheusSpec:
    retention: 2d
    resources:
      requests: {cpu: 200m, memory: 512Mi}
grafana:
  grafana.ini:
    auth.anonymous:
      enabled: true
      org_role: Viewer
'

ssh -o BatchMode=yes "cloud@${CONTROL_IP}" bash -s <<EOF
set -euo pipefail
helm repo add prometheus-community https://prometheus-community.github.io/helm-charts >/dev/null 2>&1 || true
helm repo update prometheus-community >/dev/null
echo '${VALUES}' | helm upgrade --install mon prometheus-community/kube-prometheus-stack --version ${CHART_VERSION} \
  -n monitoring --create-namespace --wait --timeout 10m -f -
kubectl -n monitoring get pods | awk '{print \$1, \$2, \$3}'
EOF
