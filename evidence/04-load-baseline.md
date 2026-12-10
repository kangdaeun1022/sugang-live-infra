# 04. Load baseline (before LB tuning)

Env: 3 app pods (250m req / 1 CPU limit), 3 workers (Medium), DB VM (Medium), LB Nginx (Small), loadgen k6 v1.4.0 (Small, 1 vCPU).
Script: `tests/k6/round-spike.js` (round opens at a fixed time, all VUs apply together, 3 refreshes). Runner: `scripts/run-load.sh`.

| Run | VUs | requests | failed | p95 all | p95 play_refresh | apply SUCCESS / FULL | peak DB CPU | peak loadgen CPU |
|---|---|---|---|---|---|---|---|---|
| r3-200vu | 200 | 5609 | 0.00% | 684 ms | 955 ms | 63 / 537 | n/a | n/a |
| r3-200vu-b | 200 | 6609 | 0.00% | 435 ms | 766 ms | 63 / 537 | 4% | 14% |
| r3-500vu | 500 | 12786 | **6.31%** | 632 ms | 1.09 s | 87 / 679 | 29% | 14% |

Raw files: `evidence/k6/2026-12-10-r3-*.json`, `*.cpu.txt` (kubectl top), `*.db-vmstat.txt`, `*.loadgen-vmstat.txt`.

## Finding: bottleneck at 500 VU is the LB, not app/DB
- Node CPU peak 11 %, pod CPU sum ~410m of 3000m, DB 29 %, loadgen 14 %. None saturated.
- k6 log: hundreds of `Post ".../nickname": EOF`, `.../join: EOF`, `.../api/time: EOF` (connection closed by peer).
- A failed `/nickname` leaves the VU without cookie, so its later `apply` returns 401 (259 in LB log). Not an app bug.
- LB `/etc/nginx/nginx.conf`: `worker_connections 768`, `ulimit -n 1024`. A proxied request holds 2 connections, so the LB tops out near 380 concurrent clients.
- Fix (terraform/stack/templates/lb.cloud-init.tftpl): `worker_connections 8192`, `worker_rlimit_nofile 65535`, `LimitNOFILE=65535`.
- Next: apply `-replace=cloudstack_instance.lb`, rerun 500 VU, record after.
