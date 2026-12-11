# Source from repository-root scripts. LB_IP is for HTTP. LB_LOG_IPS contains physical VM addresses.
lb_output() {
  terraform -chdir=terraform/stack output -raw "$1" 2>/dev/null || true
}

LB1_IP=${LB1_IP:-$(lb_output lb_ip)}
LB2_IP=${LB2_IP:-$(lb_output lb2_ip)}
LB_VIP=${LB_VIP:-$(lb_output lb_vip)}
: "${LB1_IP:?Set LB1_IP to the first load balancer physical IP.}"

LB_IP=${LB_VIP:-${LB_IP:-$LB1_IP}}
LB_LOG_IPS=("$LB1_IP")
if [ -n "$LB2_IP" ]; then
  if [ "$LB_IP" = "$LB1_IP" ] || [ "$LB_IP" = "$LB2_IP" ] || [ "$LB1_IP" = "$LB2_IP" ]; then
    echo "Two load balancers require a distinct HTTP VIP and two physical IPs for SSH." >&2
    return 1
  fi
  LB_LOG_IPS+=("$LB2_IP")
elif [ -n "$LB_VIP" ]; then
  echo "Set LB2_IP to the second load balancer physical IP when a VIP is configured." >&2
  return 1
fi
