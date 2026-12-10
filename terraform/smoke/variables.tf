variable "api_url" {
  description = "CloudStack API endpoint of Solid Cloud"
  type        = string
  default     = "https://dku.kloud.zone/client/api"
}

variable "api_key" {
  description = "API key (set via TF_VAR_api_key, never committed)"
  type        = string
  sensitive   = true
}

variable "secret_key" {
  description = "Secret key (set via TF_VAR_secret_key, never committed)"
  type        = string
  sensitive   = true
}

variable "name_prefix" {
  description = "Student ID, used as VM name suffix"
  type        = string
}

variable "shared_network_id" {
  description = "UUID of the Shared Network (console: Network > Guest Networks)"
  type        = string
}

variable "ssh_public_keys" {
  description = "Public keys installed for the ubuntu user (password login is disabled)"
  type        = list(string)
}
