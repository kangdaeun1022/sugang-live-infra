# Full stack apply (CKS cluster + MySQL VM + Nginx LB VM)

Date: 2026-12-10. Terraform root: terraform/stack. Provider cloudstack ~> 0.5.0.

| Step | Result | real |
|---|---|---|
| plan | 4 to add | - |
| apply | cluster 4m31s, db 38s, lb 22s | 4 m 53 s |
| replace lb (user_data changed) | 1 added, 1 destroyed | 37.9 s |

Verified after apply
- kubectl get nodes: 1 control + 3 workers, all Ready, v1.32.5, containerd 1.7.18
- DB VM: cloud-init done, MySQL 8.0.46, time_zone +09:00, log_bin on, user sugang@10.0.%, ufw 22 and 3306 (10.0.0.0/16)
- LB VM: nginx_status HTTP 200 through the VPN

Problems met (for the report and ai-log.md)
1. DB root_disk_size 30 in code, CloudStack reports 20: plan showed "forces replacement". Fixed the code to 20.
2. Cluster ip_address is empty on the Shared Network, so the LB upstream was empty. Worker IPs are now passed via worker_ips.
3. Changing user_data in place does not re-run cloud-init: LB must be replaced (-replace).
4. VPN dropped: ping, ssh and curl all timed out while the console still showed Running. Check ping first.
5. A copy of admin.conf in /tmp was left world-readable after a failed cleanup. Removed at once.
