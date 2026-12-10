# 인프라 설계 및 구축 최종 과제: sugang-live on Solid Cloud

학번 32220018, 단국대학교 컴퓨터공학과, 개인 과제

수강신청 "정각 몰림"을 연습하는 웹 서비스(sugang-live)를 Terraform으로 만든 Kubernetes + Nginx LB + MySQL 구성에 올렸다. 그 위에서 200~500명 몰림 부하와 장애 주입, 시점 복구를 직접 측정했다.

- 우선순위: **성능과 확장 1위 / 가용성 2위** (근거: `docs/requirements.md`)
- 앱은 과제 이전에 만든 기존 프로젝트이고 이번 과제의 산출물은 인프라 설계, 구축, 측정과 시나리오 대응이다. 외부 운영 서비스에는 부하를 주지 않았다.
- 보고서: `docs/REPORT.md` (PDF: `docs/REPORT.pdf`)
- 공개 저장소: https://github.com/kangdaeun1022/sugang-live-infra

## 한눈에 보는 결과
| 항목 | 결과 | 원본 |
|---|---|---|
| 500명 정각 몰림 (LB 한도 조치 후) | 요청 14,009건, 실패 0%, 전체 p95 1.94 s, 오픈 1초 1,509 req/s | `evidence/k6/2026-12-10-r3-500vu-lbfix.json` |
| 조치 전 500명 | 실패 6.32% (LB 연결 한도) | `evidence/04-load-baseline.md` |
| S1 파드 삭제 (개선 전 → 후) | 실패 16.34% (31초) → 0.00% | `scenarios/S1-failure.md` |
| S1 워커 노드 불통 | 27,001건 중 1건 실패 (0.004%) | `evidence/s1/` |
| 시점 복구 (PITR) | 복구 행 수가 사고 시점과 일치, RTO 1.5 s (데이터 71 KB 기준) | `evidence/backup/` |
| 정적 분석 | Trivy K8s 14건 → 2건, Gitleaks 0건, TFLint 0건 | `evidence/static/` |
| 남은 병목 | 좌석 한 행 `UPDATE` 직렬화 (신청 p95 3~10 s로 불안정) | `evidence/05-load-tuning.md` |

## 저장소 구조
```
terraform/stack/   전체 스택 (K8s 클러스터, DB VM, LB VM, 부하 생성기 VM)
terraform/smoke/   VM 1대로 하는 생성, 삭제, 재생성 시험
k8s/app.yaml       Deployment, Service, HPA, PDB, NetworkPolicy
app/               sugang-live 소스 (과제 전부터 있던 앱)
scripts/           bootstrap-kubectl, create-secret, deploy, install-addons, run-load, chaos-s1, backup-pitr-test, policy-check
tests/k6/          round-spike.js (정각 몰림), steady.js (고정 요청률)
policy/            Conftest 규칙 (Policy as Code)
.github/workflows/ci.yml   fmt, validate, tflint, trivy, gitleaks, conftest
scenarios/         S1 장애, S2 성장
docs/              requirements, design, operations, security, REPORT
evidence/          측정 원본, 정적 분석 출력, 화면 캡처
ai-log.md          AI 사용 기록 (AI 실수 15건)
THIRD_PARTY.md     외부 구성요소, 버전, 라이선스, 출처
```

## 재현 절차
전제: Solid Cloud 계정, OpenVPN 연결, Docker, Terraform, 컨트롤 노드 SSH 접근. k6가 설치된 부하 생성기는 Terraform이 만든다.

**1. 설정 (비밀은 파일이 아닌 환경변수)**
```bash
cd terraform/stack
cp terraform.tfvars.example terraform.tfvars   # name_prefix, shared_network_id 입력. 이 파일은 .gitignore 대상
export TF_VAR_api_key="..." TF_VAR_secret_key="..." TF_VAR_db_password="..."   # 키체인에서 읽어도 된다
```

**2. 인프라 생성** (약 5분: 클러스터 4분 30초, DB 38초, LB 22초)
```bash
terraform init -input=false
terraform plan -input=false
terraform apply -input=false
```
- CKS 클러스터는 워커 IP를 출력하지 않으니 콘솔의 인스턴스 목록에서 워커 3대 IP를 찾아 `terraform.tfvars`의 `worker_ips`에 넣은 뒤 `terraform apply -replace=cloudstack_instance.lb -input=false`로 LB를 다시 만든다(22초).

**3. 앱 배포** (컨트롤 노드 IP는 콘솔에서 확인)
```bash
./scripts/bootstrap-kubectl.sh <control-ip>  # 새 컨트롤 노드에서 cloud 계정에 kubeconfig와 kubectl 준비 (1회)
./scripts/create-secret.sh <control-ip>     # DB 비밀번호와 쿠키 서명 키로 K8s Secret 생성
./scripts/deploy.sh <control-ip>            # k8s/app.yaml 적용, DB 주소는 terraform output에서
./scripts/install-addons.sh <control-ip>    # metrics-server (HPA에 필요)
```

**4. 검증**
```bash
CONTROL=<control-ip> LOADGEN=<loadgen-ip> LB_IP=<lb-ip> DB=<db-ip> ./scripts/run-load.sh r3-500vu 500
CONTROL=<control-ip> LOADGEN=<loadgen-ip> LB_IP=<lb-ip> WORKER=<worker-ip> ./scripts/chaos-s1.sh pod   # 또는 node
DB=<db-ip> ./scripts/backup-pitr-test.sh
```
결과는 `evidence/k6`, `evidence/s1`, `evidence/backup`에 저장된다.

**5. 정적 분석과 정책**
```bash
terraform -chdir=terraform/stack fmt -check -recursive && terraform -chdir=terraform/stack validate
docker run --rm -v "$PWD/terraform/stack":/data -w /data ghcr.io/terraform-linters/tflint
docker run --rm -v "$PWD":/src aquasec/trivy config /src/terraform/stack
docker run --rm -v "$PWD":/repo zricethezav/gitleaks:latest detect --no-git --source /repo --config /repo/.gitleaks.toml
./scripts/policy-check.sh
```

**6. 정리** (쿼터 반환)
```bash
terraform -chdir=terraform/stack destroy -input=false
```

## 알려진 한계
- 컨트롤 플레인, DB, LB가 각각 1대라서 SPOF다. 이렇게 둔 이유와 복구 방법은 `docs/design.md` 2.5절에 있다.
- 공급자가 워커 IP를 노출하지 않아 Terraform이 알 길이 없다. LB 업스트림은 한 번 수동으로 입력해야 한다.
- 부하 생성기 1 vCPU가 500 VU에서 65~79%까지 올라가서 500명 넘는 규모는 측정하지 못했다.
- 백업은 DB VM 디스크에만 있고 다른 곳으로 복사하는 기능은 아직 만들지 않았다.
- 500 VU 신청 p95가 시험마다 2.9~10.5 s 사이에서 흔들린다. 앱의 한 행 잠금이 병목인데 이번 범위에서는 해결하지 않았다.

## 보안 안내
저장소에는 API 키, 비밀번호, `tfvars`, `tfstate`, kubeconfig가 없다(`.gitignore`, Gitleaks 0건). 시험용 사용자는 생성된 이름을 쓴다. 자세한 내용은 `docs/security.md`에 정리했다.
