variable "api_url" {
  description = "CloudStack API endpoint"
  type        = string
  default     = "https://dku.kloud.zone/client/api"
}

variable "api_key" {
  description = "API key (TF_VAR_api_key)"
  type        = string
  sensitive   = true
}

variable "secret_key" {
  description = "Secret key (TF_VAR_secret_key)"
  type        = string
  sensitive   = true
}

variable "name_prefix" {
  description = "Student ID, suffix for every resource name"
  type        = string
}

variable "shared_network_id" {
  description = "Shared Network UUID. Must not be empty: an isolated network makes CKS hang in Starting."
  type        = string

  validation {
    condition     = length(trimspace(var.shared_network_id)) > 0
    error_message = "shared_network_id must be set."
  }
}

variable "ssh_public_key_path" {
  description = "Public key installed on every node and VM"
  type        = string
  default     = "~/.ssh/id_ed25519.pub"
}

variable "kubernetes_version_name" {
  type    = string
  default = "Kubernetes_1.32.5_with_Calico"
}

variable "worker_count" {
  description = "K8s worker nodes (Medium, 2 vCPU / 4 GiB each). S2 raises this."
  type        = number
  default     = 3
}

variable "db_password" {
  description = "MySQL password for the app user (TF_VAR_db_password)"
  type        = string
  sensitive   = true
}

variable "admin_cidr" {
  description = "Only source allowed to SSH into the DB and LB VMs. OpenVPN clients reach the shared network through the VPN gateway, so this is that gateway address."
  type        = string
  default     = "10.0.0.10/32"
}

variable "worker_ips" {
  description = "Worker node IPs behind the Nginx LB. Filled after the cluster exists, because the provider does not expose them. Changing it needs both LB VMs replaced."
  type        = list(string)
  default     = []
}

variable "nodeport" {
  description = "NodePort of the ingress/app Service that Nginx forwards to"
  type        = number
  default     = 30080
}

variable "lb_vip" {
  description = "Virtual IP shared by two Nginx LB VMs (keepalived). Empty keeps a single LB. Pick an unused address in the shared network."
  type        = string
  default     = ""
}
