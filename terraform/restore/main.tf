# Temporary recovery VM for the off-site restore drill (scripts/offsite-restore-drill.sh).
# Separate root and state from terraform/stack: planning or destroying this never touches the running stack.
resource "cloudstack_instance" "restore" {
  name             = "restore-${var.name_prefix}"
  display_name     = "restore-${var.name_prefix}"
  service_offering = data.cloudstack_service_offering.medium.id
  network_id       = var.shared_network_id
  template         = data.cloudstack_template.ubuntu.id
  zone             = data.cloudstack_zone.dku.name
  root_disk_size   = 20
  expunge          = true # frees quota immediately on destroy

  user_data = templatefile("${path.module}/templates/restore.cloud-init.tftpl", {
    ssh_public_key = trimspace(file(pathexpand(var.ssh_public_key_path)))
    app_image      = var.app_image
  })
}
