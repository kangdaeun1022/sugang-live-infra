# 05. Load tuning log (500 VU round-open spike)

All runs: `scripts/run-load.sh`, same k6 script, loadgen 1 vCPU. Raw: `evidence/k6/2026-12-10-*`.

| run | change vs previous | fail % | p95 all (ms) | apply p95 | play_refresh p95 |
|---|---|---|---|---|---|
| r3-200vu | baseline, 3 pods, pool 10 | 0.00 | 684 | 1170 | 955 |
| r3-500vu | same, 500 VU | **6.32** | 632 | 1081 | 1093 |
| (LB fix 1) | LB `worker_connections 768→8192`, nofile 65535 | | | | |
| r3-500vu-lbfix | LB limit raised | **0.00** | 1944 | 2899 | 3802 |
| r3-500vu-pool30 | Hikari pool 10→30, pods restarted | 45.01 | 1662 | - | - |
| (LB fix 2) | LB `max_fails 2→5`, `connect_timeout 1s→3s` | | | | |
| r3-500vu-pool30-lbfix2 | pool 30 + LB fix 2 | 0.00 | 5587 | 10462 | 5243 |
| r6-500vu-prescaled | 6 warm pods (HPA min 6) | 0.00 | 4801 | 6245 | 4653 |
| r6-500vu-conc8 | apply concurrency 8/pod | 0.00 | 3853 | 4631 | 656 |

## Findings
1. **Failure at 500 VU = LB limits, not app/DB** (node CPU <=29 %, DB <=45 %, pods < 1 CPU).
   - Fix 1: Nginx `worker_connections` 768 and 1024 open files capped ~380 concurrent clients. Symptom: k6 `EOF`, 401 on apply (nickname POST lost, no cookie).
   - Fix 2: `max_fails=2` + 1 s connect timeout marked all 3 nodes dead during a connect burst: `no live upstreams` -> 502 cascade (261 502s). Both fixes are in `terraform/stack/templates/lb.cloud-init.tftpl`.
2. **After the LB fix the limit is the app's hot row.** `apply` is a conditional `UPDATE live_seat ... applied_count+1` on one row (everybody picks the same popular course), so requests queue on an InnoDB row lock. DB CPU stays 25-45 %.
   - More pods (3->6, pre-warmed), bigger Hikari pool (10->30) and a per-pod admission limit (8) did not bring apply p95 below ~3 s. Run-to-run spread is large (2.9 s to 10 s), so these three changes are **not proven to help**. Reported as such.
   - Admission limit 8 produced result codes other than SUCCESS/FULL (rejections), so it was reverted to 0.
3. Cold JVM: HPA added pods mid-spike and the new pods hit 813m CPU at once (limit 1 CPU). Pre-scaling before a known open time avoids that, but the measured gain is within noise.
4. Measurement limit: loadgen reached 65-79 % CPU at 500 VU, 1 vCPU. 500 VU is the ceiling of this rig.

## Decision for the report
- Peak sustainable load with 0 % errors and p95 < 2 s: **500 VU (lbfix run, 1944 ms)**; 200 VU p95 435-684 ms.
- Remaining bottleneck: single hot seat row in MySQL. Candidate fixes (not done): per-course seat counter in Redis, queue + batch commit. Listed as future work with trade-off.
- Reverted: apply concurrency (back to 0). Kept: Hikari 30 (no harm, DB 25-45 %).
