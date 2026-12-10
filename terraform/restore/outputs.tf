output "restore_ip" {
  description = "ssh ubuntu@<this> (VPN required)"
  value       = cloudstack_instance.restore.ip_address
}
