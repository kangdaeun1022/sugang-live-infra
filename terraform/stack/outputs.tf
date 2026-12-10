output "k8s_control_ip" {
  description = "ssh cloud@<this> (VPN required)"
  value       = cloudstack_kubernetes_cluster.k8s.ip_address
}

output "db_ip" {
  value = cloudstack_instance.db.ip_address
}

output "lb_ip" {
  description = "Entry point: http://<this>/ (VPN required)"
  value       = cloudstack_instance.lb.ip_address
}

output "loadgen_ip" {
  description = "ssh ubuntu@<this>, then run k6 from here"
  value       = cloudstack_instance.loadgen.ip_address
}
