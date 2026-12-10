# Smoke test: one VM. Proves apply -> destroy -> apply works before building the full stack.
resource "cloudstack_instance" "smoke" {
  name             = "smoke-${var.name_prefix}"
  display_name     = "smoke-${var.name_prefix}"
  service_offering = data.cloudstack_service_offering.small.id
  network_id       = var.shared_network_id
  template         = data.cloudstack_template.ubuntu.id
  zone             = data.cloudstack_zone.dku.name
  root_disk_size   = 20
  expunge          = true # frees quota immediately on destroy

  user_data = templatefile("${path.module}/templates/cloud-init.tftpl", {
    role            = "smoke"
    packages        = ["curl"]
    ssh_public_keys = var.ssh_public_keys
  })
}
