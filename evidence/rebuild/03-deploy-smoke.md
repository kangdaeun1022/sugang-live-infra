# 재생성 후 배포와 스모크 (2026-12-10)
- 클러스터: 노드 4대 Ready (control 1 + worker 3), v1.32.5
- bootstrap-kubectl.sh, install-addons.sh (35 s), create-secret.sh + deploy.sh (rollout 3/3)
- /battle 200 확인
- k6 50 VU: fail 0, p95 311 ms, 1,209 req (evidence/k6/2026-12-10-rebuild-smoke50.json)
- k6 200 VU: fail 0, p95 389 ms, 6,655 req (evidence/k6/2026-12-10-rebuild-200.json)
