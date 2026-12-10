output "smoke_ip" {
  description = "Connect over VPN: ssh ubuntu@<this>"
  value       = cloudstack_instance.smoke.ip_address
}
