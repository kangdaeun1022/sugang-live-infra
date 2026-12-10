# Load generator inside the same network. Running k6 from the laptop over the VPN would
# measure the VPN, not the service.
resource "cloudstack_instance" "loadgen" {
  name             = "loadgen-${var.name_prefix}"
  display_name     = "loadgen-${var.name_prefix}"
  service_offering = data.cloudstack_service_offering.small.id
  network_id       = var.shared_network_id
  template         = data.cloudstack_template.ubuntu.id
  zone             = data.cloudstack_zone.dku.name
  root_disk_size   = 20
  expunge          = true

  user_data = templatefile("${path.module}/templates/loadgen.cloud-init.tftpl", {
    ssh_public_key = trimspace(file(pathexpand(var.ssh_public_key_path)))
  })
}
