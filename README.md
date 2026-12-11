# 인프라 설계 및 구축 최종 과제: sugang-live on Solid Cloud

학번 32220018, 단국대학교 컴퓨터공학과, 개인 과제

수강신청 "정각 몰림"을 연습하는 웹 서비스(sugang-live)를 Terraform으로 만든 Kubernetes + Nginx LB + MySQL 구성에 올렸다. 그 위에서 50~500명 몰림 부하와 장애 주입, 시점 복구를 직접 측정했다.

- 우선순위: **성능과 확장 1위 / 가용성 2위** (근거: `docs/requirements.md`)
- 앱은 과제 이전에 만든 기존 프로젝트이고 이번 과제의 산출물은 인프라 설계, 구축, 측정과 시나리오 대응이다. 외부 운영 서비스에는 부하를 주지 않았다.
- 보고서: `docs/REPORT.md` (PDF: `docs/REPORT.pdf`, 참고용 Word 사본: `docs/REPORT.docx`)
- 시연 영상: `docs/demo.mp4` (4분 19초, 자막. 구성, `terraform plan`, 서비스 접속, 100 VU 부하와 Grafana, 파드 삭제, LB VM 네트워크 단절. 화면의 내부 IP는 가렸고 부하와 장애 장면은 2배속. 영상 속 결과는 다시 실행한 값이라 보고서 수치와 조금 다를 수 있다)
- 공개 저장소: https://github.com/kangdaeun1022/sugang-live-infra

## 구성도
![전체 구성: 사용자와 부하 생성기, Nginx LB 2대(keepalived 가상 IP), CKS 클러스터(컨트롤 1, 워커 3), MySQL VM](evidence/figures/fig-architecture.png)

요청 흐름, 배포 흐름, 시나리오 대응 흐름은 `docs/design.md` 2.1~2.3절에 있다.

## 한눈에 보는 결과
| 항목 | 결과 | 원본 |
|---|---|---|
| S2 50 → 500 VU 재측정 | 전체 HTTP 1,100 → 11,000건 (**10배**), 실패 0 → 0건, 전체 p95 120 ms → 907 ms | `scenarios/S2-growth.md` |
| 500명 정각 몰림 (LB 한도 조치 후) | 요청 14,009건, 실패 0%, 전체 p95 1.94 s, 오픈 1초 1,509 req/s | `evidence/k6/2026-12-10-r3-500vu-lbfix.json` |
| 조치 전 500명 | 실패 6.32% (LB 연결 한도) | `evidence/04-load-baseline.md` |
| S1 파드 삭제 (개선 전 → 후) | 실패 16.34% (31초) → 0.00% | `scenarios/S1-failure.md` |
| S1 워커 노드 불통 | 27,001건 중 1건 실패 (0.004%) | `evidence/s1/` |
| 시점 복구 (PITR) | 같은 VM에서 71.5 KB 덤프·binlog 재생 1.5 s, 두 테이블 행 수 일치 | `evidence/backup/` |
| LB 이중화 | LB 2대와 keepalived 가상 IP. nginx 중지 2회에서 실패 구간 3.5초와 2.3초, LB VM의 네트워크 단절 시험에서 실패 구간 3.0초와 백업 LB의 VIP 소유를 기록했다(VM 전원 차단은 미시험, 단발 실패 6건은 원인 미확인). `lb_vip`를 비우면 LB 1대 구성 | `evidence/failover/` |
| 외부 백업과 복구 VM (Solid Cloud) | 부하 생성기 VM에 binlog를 실시간 전송해 두고, MySQL을 멈춘 뒤 그 복사본만으로 임시 VM에 복구. 3회 모두 RPO 0.000 s, 유실 0건, RTO 175.2 s, 167.7 s, 175.2 s. 이전 5초 주기 동기화 때는 2회 모두 신청 18건 유실 | `evidence/backup/2026-12-11-1628-offsite-restore.txt`, `-1635-`, `-1640-`, 이전: `2026-12-10-offsite-restore-run1.txt`, `-run2.txt` |
| 새 DB·앱 복구 리허설 | 로컬 더미 데이터 기준 정상 응답 21.23초, 백업 시점 차이 2.58초, 백업 이후 쓰기 1건 유실 | `evidence/backup/2026-12-10-external-restore.txt` |
| 비교 운영 비용 | AWS Lightsail 공식 월 정가 기준 VM 7대 $144/월 | `docs/operations.md` 4.5절 |
| 정적 분석 | Trivy K8s 14건 → 2건, Gitleaks 0건, TFLint 0건 | `evidence/static/` |
| 남은 병목 | 좌석 한 행 `UPDATE` 직렬화 (500 VU 신청 p95 1.68~10.5 s) | `evidence/05-load-tuning.md` |

## 저장소 구조
```
terraform/stack/   전체 스택 (K8s 클러스터, DB VM, LB VM, 부하 생성기 VM)
terraform/smoke/   VM 1대로 하는 생성, 삭제, 재생성 시험
k8s/app.yaml       Deployment, Service, HPA, PDB, NetworkPolicy
app/               sugang-live 소스 (과제 전부터 있던 앱)
scripts/           bootstrap-kubectl, create-secret, deploy, install-addons, run-load, chaos-s1, backup-pitr-test, restore-drill, offsite-restore-drill, lb-failover-test, policy-check, monitoring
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

Solid Cloud 계정, OpenVPN 연결, Docker, Terraform, `envsubst`와 컨트롤 노드 SSH 접근이 필요하다. k6가 설치된 부하 생성기는 Terraform이 만든다. 아래 명령은 저장소 루트에서 실행한다.

**1. 설정**

```bash
cp terraform/stack/terraform.tfvars.example terraform/stack/terraform.tfvars
# terraform.tfvars에 name_prefix, shared_network_id 등을 입력한다.
printf 'Solid Cloud API key: '; read -rs TF_VAR_api_key; printf '\n'
printf 'Solid Cloud secret key: '; read -rs TF_VAR_secret_key; printf '\n'
printf 'MySQL password: '; read -rs TF_VAR_db_password; printf '\n'
export TF_VAR_api_key TF_VAR_secret_key TF_VAR_db_password
```

**2. 인프라 생성**

```bash
terraform -chdir=terraform/stack init -input=false
terraform -chdir=terraform/stack plan -input=false
terraform -chdir=terraform/stack apply -input=false
```

콘솔에서 워커 IP를 확인해 `terraform/stack/terraform.tfvars`의 `worker_ips`에 입력하고, `lb_vip`에 공유 네트워크의 미사용 주소를 적는다(비우면 LB 1대 구성). 처음 배포했거나 워커 IP나 `lb_vip`가 바뀐 경우 LB를 다시 만든다. 두 번째 LB가 같은 설정을 받아야 하므로 둘 다 교체한다. LB 1대 구성이면 첫 옵션만 쓴다.

```bash
terraform -chdir=terraform/stack apply -replace=cloudstack_instance.lb -replace='cloudstack_instance.lb2[0]' -input=false
```

DB는 데이터를 지키려고 다시 만들지 않는다(`ignore_changes = [user_data]`). 처음 만들 때 `worker_ips`가 비어 있었다면 DB의 3306은 10.0.0.0/16에 열려 있으니, 아래 스크립트로 워커와 부하 생성기만 허용하게 좁힌다. SSH는 `admin_cidr`(기본 10.0.0.10/32, VPN 게이트웨이)에서만 받는다.

```bash
./scripts/db-firewall.sh
```

**3. 앱 배포**

콘솔에서 컨트롤 노드 IP를 확인한다.

```bash
printf 'Control node IP: '; read -r CONTROL
./scripts/bootstrap-kubectl.sh "$CONTROL"  # 새 노드에서 1회
./scripts/create-secret.sh "$CONTROL"
./scripts/deploy.sh "$CONTROL"
./scripts/install-addons.sh "$CONTROL"
./scripts/monitoring.sh "$CONTROL"  # 선택: Prometheus와 Grafana
```

**4. 검증**

```bash
LOADGEN="$(terraform -chdir=terraform/stack output -raw loadgen_ip)"
LB_IP="$(terraform -chdir=terraform/stack output -raw lb_vip)"  # 가상 IP
[ -n "$LB_IP" ] || LB_IP="$(terraform -chdir=terraform/stack output -raw lb_ip)"  # LB 1대 구성
DB="$(terraform -chdir=terraform/stack output -raw db_ip)"
export CONTROL LOADGEN LB_IP DB
RUN_ID="$(date +%H%M%S)"
S2_FIXED=1 ./scripts/run-load.sh "s2-${RUN_ID}-50vu" 50
S2_FIXED=1 ./scripts/run-load.sh "s2-${RUN_ID}-500vu" 500
./scripts/chaos-s1.sh pod
./scripts/lb-failover-test.sh  # LB 2대일 때만
./scripts/backup-pitr-test.sh
```

결과는 `evidence/k6`, `evidence/s1`, `evidence/failover`, `evidence/backup`에 저장된다. 워커 불통 시험을 재현할 때는 `WORKER`에 대상 워커 IP를 지정해 내보낸 뒤 `./scripts/chaos-s1.sh node`를 실행한다.

캐시·S1 시험은 이중화 구성에서 HTTP 요청을 VIP에 보내고, 로그 수집용 SSH는 Terraform 출력의 각 LB 물리 IP로 접속한다. 주소를 직접 지정할 때는 `LB_VIP`, `LB1_IP`, `LB2_IP`를 사용한다.

S2는 라운드 생성만 별도 k6 실행으로 준비한다. 계측 실행은 참가자마다 HTTP 요청 22건을 보내며, 50 VU와 500 VU에서 각각 1,100건과 11,000건인지 k6가 검증한다.

새 DB와 앱 복구를 연습하려면 `mysql:8.0`과 `kangdaeun/sugang-live:0.2.0` 이미지를 받은 뒤 `./scripts/restore-drill.sh`를 실행한다. 리허설은 로컬 Docker와 더미 데이터에서 수행된다.

Solid Cloud에서 외부 백업과 복구 VM 시험을 하려면 키를 Keychain에서 불러온 터미널에서 `./scripts/offsite-restore-drill.sh`를 실행한다. DB VM의 덤프를 부하 생성기 VM에 복사하고 binlog를 실시간으로 전송한다. 쓰기 중에 DB의 MySQL을 멈추고, `terraform/restore`로 임시 VM을 만들어 그 복사본만으로 복구한다. 결과는 `evidence/backup/<날짜-시각>-offsite-restore.txt`에 저장된다. 스크립트는 `plan`이 임시 VM 한 대 추가인지 확인하고, 전송 프로세스가 뜨지 않으면 MySQL 중지 전에 종료한다. 복구를 마치면 원본 MySQL을 다시 켜서 행 수를 대조하고, 임시 VM과 복제 전용 계정을 지운다.

**5. 정적 분석과 정책**
```bash
terraform -chdir=terraform/stack fmt -check -recursive && terraform -chdir=terraform/stack validate
docker run --rm -v "$PWD/terraform/stack":/data -w /data ghcr.io/terraform-linters/tflint
docker run --rm -v "$PWD":/src aquasec/trivy config /src/terraform/stack
docker run --rm -v "$PWD/k8s":/src:ro aquasec/trivy config /src
docker run --rm -v "$PWD":/repo:ro -w /repo zricethezav/gitleaks:latest git --redact --config .gitleaks.toml .
./scripts/policy-check.sh
```

ZIP에서 풀어 확인할 때는 Gitleaks 명령의 `git`을 `dir`로 바꾸면 파일 자체를 검사한다.

**6. 정리** (쿼터 반환)
```bash
terraform -chdir=terraform/stack destroy -input=false
```

## 알려진 한계
- 컨트롤 플레인과 DB가 각각 1대라서 SPOF다. LB는 2대와 keepalived 가상 IP로 한 대 장애를 견디지만 두 VM이 같은 네트워크에 있고 가상 IP는 공유 /16의 미사용 주소를 직접 골라야 한다. 이유와 복구 방법은 `docs/design.md` 2.5절에 있다.
- 공급자가 워커 IP를 노출하지 않아 Terraform이 알 길이 없다. LB 업스트림은 한 번 수동으로 입력해야 한다.
- 부하 생성기 1 vCPU가 500 VU에서 65~79%까지 올라가서 500명 넘는 규모는 측정하지 못했다.
- 외부 백업 복사는 시험 스크립트로만 하고 상시 예약 작업은 만들지 않았다.
- 500 VU 신청 p95가 시험마다 1.68~10.5 s 사이에서 흔들린다. 앱의 한 행 잠금이 병목인데 이번 범위에서는 해결하지 않았다.

## 보안 안내
저장소에는 API 키, 비밀번호, `tfvars`, `tfstate`, kubeconfig가 없다(`.gitignore`, Gitleaks 0건). 시험용 사용자는 생성된 이름을 쓴다. 자세한 내용은 `docs/security.md`에 정리했다.
