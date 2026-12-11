# AI log (Claude Code, this project)

## Working rules given to the AI
- Written down in `CLAUDE.md` at the repository root, which the tool reads at the start of every session.
- Specs first: course handout (grading rubric), W9-W14 lab PDFs, existing sugang-live docs.
- Every Terraform change must pass `terraform fmt`, `validate`, then a human-read `plan` before `apply`.
- apply / destroy / -replace are run by me, in my terminal. Secrets only via env vars and macOS Keychain, never pasted to the AI. Exception: for the cache test I told the AI to run the load tests and the LB `-replace` itself; it read the `plan` summary (1 to add, 1 to destroy) first and loaded the keys from the Keychain without printing them.

## What the AI did
Drafted Terraform (cluster, DB VM, LB VM), cloud-init templates, Kubernetes manifests, helper scripts, and read the course PDFs to match their patterns.

## Where the AI was wrong (and how I caught it)
1. First smoke test used an isolated network + port forwarding. The W9 lab uses the Shared Network over VPN. Caught by reading the W9 PDF before any apply; rewrote the code.
2. Read "파일에넣어둠" as "keys are in a file". I meant the W9-W14 lecture PDFs. Caught when the AI could not find any key file; I clarified.
3. DB root_disk_size = 30 in code, but the platform reports 20. `plan` showed "forces replacement" for a VM that did not need it. Fixed the code to 20.
4. Wrote the MySQL override as 99-sgl.cnf. It loads before mysqld.cnf, so bind-address stayed 127.0.0.1 and the pods got "Connection refused". Caught from pod logs + `ss -ltn`; renamed to zz-sgl.cnf.
5. Assumed changing user_data in place would re-run cloud-init. It does not. The Nginx LB kept its broken config until the VM was replaced.
6. Left a world-readable copy of the Kubernetes admin config in /tmp on the control node after a failed cleanup. Noticed from the `rm` error, deleted at once.
7. Blamed the LB first when ssh/curl timed out; the real cause was my VPN being down. `ping` showed 100% loss.
8. Told me to run `terraform apply ... | tail` in a tab without TF_VAR_* env vars. Terraform then waited on a hidden `var.api_key` prompt for 9+ minutes. Found by `ps` (process in S+ state) and the LB VM staying unchanged in the console. Fix: load keys from Keychain in the same command and use `-input=false` so a missing variable fails at once.
9. Guessed the 500-VU failures came from the DB or from the 1-vCPU load generator. Added DB and loadgen CPU sampling first; both were low (DB 29 %, loadgen 14 %). The real cause was Nginx `worker_connections 768` / 1024 open files, found from k6 `EOF` errors and the LB log.
10. Fixed the LB limits and declared the 500-VU problem solved. The next run failed again (502 `no live upstreams`): `max_fails=2` with a 1 s connect timeout took all nodes out at once during a connect burst. Caught by reading the LB error log, not by trusting the previous green run.
11. Added Hikari pool 30, 6 pre-warmed pods and an admission limit as "improvements" without a control run. Repeated runs varied 2.9 s to 10 s on apply p95, so none of them is proven. Wrote them up as not proven (evidence/05) and reverted the admission limit.
12. Ran `sed -i` in macOS style from Linux habit; it failed, and the `&&` chain skipped the deploy, so the "concurrency 8" test ran with the old value 0. Caught by printing the env var inside the pod before measuring.
13. Added a NetworkPolicy that allowed only the VM network 10.0.0.0/16 to port 8080 and called the security fix done after a 200 on `/battle`. At 300 rps 24 % of requests failed: kube-proxy forwards node-to-node hops with a pod/tunnel source address (192.168.0.0/16), which the policy dropped. Caught by the failure rate jump versus the 150 rps run and the LB log (`upstream timed out`). Fix: also allow 192.168.0.0/16; rerun: 0 failures at 300 and 600 rps. Lesson: a single curl is not a test of a network rule.
14. Wrote the first node-failure test as `systemctl stop containerd kubelet`; it reported 0 errors. Containers keep running when containerd stops, so nothing failed. Then dropped NodePort traffic with an iptables INPUT rule: also no effect, because kube-proxy DNATs in PREROUTING before INPUT. Only the `raw/PREROUTING` drop caused a real fault. Both invalid runs are kept in evidence/s1/invalid-*.
15. First point-in-time-recovery run restored the dump but replayed no binlog events and still looked "successful". `mysqlbinlog --database` is applied after `--rewrite-db`, so my filter dropped everything; the drill also polluted its own binlog. Caught by comparing restored row counts with the counts taken at the accident time.

16. Added `proxy_cache_path /var/cache/nginx/sgl` assuming nginx creates the directory. The Ubuntu package has no `/var/cache/nginx`, and nginx creates only the last path component, so after the first LB replacement nginx stayed down (`curl` returned 000). `nginx -t` on the rendered config had passed in Docker because that image has the directory. Caught from the curl result and `journalctl -u nginx` on the LB (`mkdir() failed (2: No such file or directory)`). Fix: `mkdir -p /var/cache/nginx` in the template, then replaced the LB again (33 s) instead of editing the running server.

17. For the second LB the AI wrote the keepalived health check as `/usr/bin/pidof nginx`. Both LB VMs came up with nginx and keepalived active, but neither took the virtual IP: `journalctl -u keepalived` repeated `killall5: usage` because `pidof` is a link to `killall5` and failed under keepalived, so both nodes stayed in fault state. Caught by checking which VM held the VIP instead of trusting `apply complete`. Fix: `systemctl is-active --quiet nginx` as the check, then replaced both LB VMs again (43 s).

18. In the off-site restore drill the AI computed RPO as "last commit in the copy to the outage" and printed 80 s. That interval includes idle time before the outage, so it is not the loss window. Caught because both runs lost the same 18 application rows even with fresh syncs; querying the source DB showed those rows were written about 5 s before the outage, after the last sync started (`evidence/backup/2026-12-10-offsite-restore-analysis.txt`). Fix: RPO is now the outage minus the start of the last successful sync, reported as one observation.

19. The first LB failover run printed only the first and last failed request, so it looked like a 36.8 s failure window. Caught because 22 failed requests at 100 ms intervals cannot fill 36.8 s. The output mixed the real switchover with single unrelated timeouts. Fix: the script groups failures into bursts, and the test was rerun (3.5 s and 2.3 s switchover bursts).

20. After adding the second LB, the AI only changed the default address in the test scripts to the VIP. The scripts also read nginx logs over SSH at that address, so they would read only the VM that held the VIP and miss the other LB's log. I caught it on review and fixed it myself: `scripts/lb-addresses.sh` sends HTTP to the VIP and collects logs from both physical LB addresses (commit `ab198d2`).

21. For the zero-sync case in the restore drill, the AI made the script print `nan` for RPO. That check ran after MySQL had already been stopped, so the outage would happen before the problem was known. I caught it on review and moved the check before the outage: the script now aborts without stopping MySQL when no off-site sync succeeded (commit `2805c0c`).

## How I checked AI output
fmt/validate, plan read line by line, `kubectl get nodes`, pod logs, `ss -ltn` on the DB, curl through the LB, secret scan of the jar before pushing the image.

Codex reran S2 at 50 and 500 VU on the same stack and checked the completed iterations, HTTP counts, application outcomes and p95 against the saved k6 JSON. It also checked the PITR timer boundaries in the script, rendered the PDF, and ran actionlint and the security checks locally.

For the final S2 run, Codex separated round preparation from the measured run, then checked the raw k6 counts and the MySQL seat totals. It compared the VM cost model with the official AWS price and billing pages, and timed an isolated restore from a synthetic backup until the recovered web page was served.
