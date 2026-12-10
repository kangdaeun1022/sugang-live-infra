# App deployed on K8s, reached through the Nginx LB

Date: 2026-12-10.

- Image: kangdaeun/sugang-live:0.2.0 (public, linux/amd64). Jar built on the host (JDK 21, 6.9 s), image build + push 2 m 05 s.
- Manifest: k8s/app.yaml (3 replicas, topology spread, CPU request 250m, readiness/liveness, NodePort 30080, HPA 3-6 at 60% CPU).
- Secrets created by scripts/create-secret.sh over ssh stdin. Nothing secret is in the repo.
- Rollout after the DB fix: successfully rolled out, 3/3 Running.

Through the LB (http://10.0.11.209):
| Path | HTTP | time |
|---|---|---|
| / | 200 | 0.71 s (cold) |
| /battle | 200 | 0.95 s (cold) |
| /api/time | 200 | 0.07 s |
| /actuator/health | 200 | 0.05 s, {"status":"UP"} |
| /actuator/prometheus | 200 | exposed -> LB now blocks /actuator/ (fix pending apply) |

Problems met
6. Pods CrashLoopBackOff: "Connection refused" to MySQL. Cause: my 99-sgl.cnf loaded BEFORE mysqld.cnf (alphabetical), so bind-address=127.0.0.1 won. Renamed to zz-sgl.cnf, replaced the DB VM, MySQL listens on 0.0.0.0:3306.
7. After replacing a VM that keeps its IP, ssh reports "host key changed". Expected, removed only that known_hosts entry.
8. /actuator/prometheus was reachable from outside the LB. Blocked in the Nginx template.
9. Two of three pods landed on one node (ScheduleAnyway spread while the old pod was still terminating). To be rebalanced and measured.

After rebuilding the LB with the /actuator block (2026-12-10)
- /actuator/prometheus 404, /actuator/health 404, /api/time 200, / 200, nginx_status 200.
10. A tab without TF_VAR_* env vars made terraform wait for `var.api_key` input; `| tail` hid the prompt (9+ min hang). Use `-input=false`.
