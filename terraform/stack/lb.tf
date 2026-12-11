# Front door: Nginx on a VM forwards to every worker NodePort, with passive health checks.
resource "cloudstack_instance" "lb" {
  name             = "lb-${var.name_prefix}"
  display_name     = "lb-${var.name_prefix}"
  service_offering = data.cloudstack_service_offering.small.id
  network_id       = var.shared_network_id
  template         = data.cloudstack_template.ubuntu.id
  zone             = data.cloudstack_zone.dku.name
  root_disk_size   = 20
  expunge          = true

  user_data = templatefile("${path.module}/templates/lb.cloud-init.tftpl", {
    ssh_public_key = trimspace(file(pathexpand(var.ssh_public_key_path)))
    upstreams      = length(var.worker_ips) > 0 ? var.worker_ips : [cloudstack_kubernetes_cluster.k8s.ip_address]
    nodeport       = var.nodeport
    admin_cidr     = var.admin_cidr
    vip            = var.lb_vip
    priority       = 150
  })
}

# Second LB for the single-point-of-failure fix. Exists only when lb_vip is set.
resource "cloudstack_instance" "lb2" {
  count            = var.lb_vip != "" ? 1 : 0
  name             = "lb2-${var.name_prefix}"
  display_name     = "lb2-${var.name_prefix}"
  service_offering = data.cloudstack_service_offering.small.id
  network_id       = var.shared_network_id
  template         = data.cloudstack_template.ubuntu.id
  zone             = data.cloudstack_zone.dku.name
  root_disk_size   = 20
  expunge          = true

  user_data = templatefile("${path.module}/templates/lb.cloud-init.tftpl", {
    ssh_public_key = trimspace(file(pathexpand(var.ssh_public_key_path)))
    upstreams      = length(var.worker_ips) > 0 ? var.worker_ips : [cloudstack_kubernetes_cluster.k8s.ip_address]
    nodeport       = var.nodeport
    admin_cidr     = var.admin_cidr
    vip            = var.lb_vip
    priority       = 100
  })
}
