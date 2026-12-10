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
  description = "Shared Network UUID (same value as terraform/stack)"
  type        = string

  validation {
    condition     = length(trimspace(var.shared_network_id)) > 0
    error_message = "shared_network_id must be set."
  }
}

variable "ssh_public_key_path" {
  description = "Public key installed on the recovery VM"
  type        = string
  default     = "~/.ssh/id_ed25519.pub"
}

variable "app_image" {
  description = "Application image pulled during provisioning"
  type        = string
  default     = "kangdaeun/sugang-live:0.2.0"
}
