resource "cloudstack_ssh_keypair" "sgl" {
  name       = "sgl-${var.name_prefix}"
  public_key = file(pathexpand(var.ssh_public_key_path))
}

# Managed K8s (CKS): VM creation, kubeadm and Calico are done by the platform.
resource "cloudstack_kubernetes_cluster" "k8s" {
  name               = "k8s-${var.name_prefix}"
  zone               = data.cloudstack_zone.dku.name
  kubernetes_version = var.kubernetes_version_name
  service_offering   = data.cloudstack_service_offering.medium.name
  size               = var.worker_count
  control_nodes_size = 1 # single control plane: accepted SPOF, see report
  network_id         = var.shared_network_id
  noderootdisksize   = 20
  keypair            = cloudstack_ssh_keypair.sgl.name
  description        = "sugang-live final project"
}
