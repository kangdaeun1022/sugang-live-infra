# MySQL runs outside the cluster: one clock (NOW(3)) for all app pods, and
# backup/restore timing is easy to measure.
resource "cloudstack_instance" "db" {
  name             = "db-${var.name_prefix}"
  display_name     = "db-${var.name_prefix}"
  service_offering = data.cloudstack_service_offering.medium.id
  network_id       = var.shared_network_id
  template         = data.cloudstack_template.ubuntu.id
  zone             = data.cloudstack_zone.dku.name
  root_disk_size   = 20 # CloudStack reports 20 for this template; 30 caused a needless replace
  expunge          = true

  user_data = templatefile("${path.module}/templates/db.cloud-init.tftpl", {
    ssh_public_key = trimspace(file(pathexpand(var.ssh_public_key_path)))
    db_password    = var.db_password
    admin_cidr     = var.admin_cidr
    db_clients     = length(var.worker_ips) > 0 ? concat(var.worker_ips, [cloudstack_instance.loadgen.ip_address]) : ["10.0.0.0/16"]
  })

  # cloud-init runs once, so a user_data change would only mark this data-holding VM for update.
  # Firewall changes on a running DB go through scripts/db-firewall.sh instead.
  lifecycle {
    ignore_changes = [user_data]
  }
}
