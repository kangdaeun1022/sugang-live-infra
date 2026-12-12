# 7. 보안

## 7.1 위협 모델
- 보호 대상: Solid Cloud API 키, DB 비밀번호, 앱 쿠키 서명 키, 서비스 가용성. 사용자 개인정보는 닉네임뿐이라 저장 데이터의 민감도는 낮다.
- 공격자: (1) 같은 Shared Network의 다른 학생 VM, (2) 저장소나 캡처에서 키를 줍는 제3자, (3) 앱 입력으로 오는 비정상 요청.
- 전제: 접근은 OpenVPN 안에서만 가능하다. 공인 IP는 없다.

## 7.2 통제
| 영역 | 통제 | 근거 |
|---|---|---|
| 비밀 관리 | API 키와 DB 비밀번호는 macOS Keychain에 두고 `TF_VAR_*` 환경변수로만 전달한다. `*.tfvars`, `*.tfstate`, `*.plan`, kubeconfig, `.env`는 `.gitignore`로 제외한다. | `.gitignore`, `variables.tf` (`sensitive = true`) |
| 정책 강제 | 이름에 key/password/secret/token이 있는 변수는 `sensitive = true`가 아니면 실패하는 Conftest 규칙 | `policy/terraform.rego`, `evidence/static/07-conftest.txt` |
| K8s Secret | `scripts/create-secret.sh`가 환경변수에서 읽어 ssh 표준입력으로 `kubectl create secret`에 전달한다. 파일과 셸 기록에 값이 남지 않는다. | `scripts/create-secret.sh` |
| SSH | cloud-init에서 `ssh_pwauth: false`, 공개키만 등록. DB와 LB VM은 ufw로 SSH를 VPN 게이트웨이(`admin_cidr`, 10.0.0.10/32)에서만 받는다. OpenVPN 접속은 모두 이 주소로 들어오므로 관리 경로는 VPN 하나다. | `terraform/stack/templates/*.tftpl`, `variables.tf` |
| DB 접근 | ufw 기본 차단. 3306은 워커 노드 3대와 부하 생성기(binlog 외부 복사)에서만 받는다. MySQL 계정도 `10.0.%`로 제한 | `db.cloud-init.tftpl`, 실행 중인 DB에는 `scripts/db-firewall.sh`, 실측 `evidence/security/2026-12-11-1556-db-firewall.txt` |
| LB 노출면 | `/actuator/*`는 404, `/nginx_status`는 10.0.0.0/16만 허용 | `lb.cloud-init.tftpl`, 실측: LB 경유 `/actuator/prometheus` 404 |
| 컨테이너 | non-root(uid 10001), `readOnlyRootFilesystem`, capabilities 전부 drop, `allowPrivilegeEscalation: false`, seccomp RuntimeDefault, 서비스 어카운트 토큰 미마운트 | `k8s/app.yaml`, trivy 14건 → 2건 |
| 네트워크 | NetworkPolicy로 앱 포트 8080 수신을 VM 대역과 클러스터 파드 대역에만 허용 | `k8s/app.yaml` |
| 이미지 | 호스트에서 jar 빌드 후 런타임 이미지만 배포, 비밀 포함 여부를 푸시 전 검사 | `app/Dockerfile.runtime` |
| 앱 쿠키 | HMAC 서명 쿠키, 서명 키는 K8s Secret에서 주입, HttpOnly, SameSite=Lax | `ParticipantCookie` |

방화벽 강화 전에는 VPN에서 서비스 화면이 HTTP 200, LB의 관리 지표 경로가 HTTP 404였다. 당시 DB 방화벽은 공유망 전체에 3306을 열어 뒀다. 클러스터에는 앱 인그레스 정책이 적용돼 있었다. 검사 결과는 `evidence/static/09-access-runtime.txt`에 있다.

이후 DB와 LB의 접근을 좁혔다(`evidence/security/2026-12-11-1556-db-firewall.txt`). DB 방화벽은 기본 차단으로 바꾸고 SSH는 VPN 게이트웨이, 3306은 워커 3대와 부하 생성기만 허용했다. 방화벽을 적용한 뒤 부하 생성기에서는 DB 3306번 포트에 접속할 수 있었다. LB VM과 컨트롤 노드의 접속은 차단됐다. LB VM과 부하 생성기에서는 DB 22번 포트에 접속할 수 없었고 VPN을 거친 관리자 접속만 열렸다. 앱 파드의 DB 연결은 워커 3대 주소에서 각각 30개씩 유지됐다. 같은 시점에 가상 IP의 `/battle`은 HTTP 200이었고, 50 VU 부하에서 요청 1,309건이 모두 성공했다(`evidence/k6/2026-12-11-fw-check.json`). 같은 규칙으로 LB 2대를 다시 만들었다. SSH를 제한하고 80번과 VRRP는 그대로 뒀다. 장애 전환 재시험에서 실패 구간 2.6초와 백업 LB의 VIP 소유를 확인했다(`evidence/failover/2026-12-11-1612-lb-failover.txt`).

실행 중인 DB는 다시 만들지 않았다. cloud-init은 처음 한 번만 돌기 때문에 템플릿을 바꿔도 기존 VM에는 반영되지 않는다. 기존 DB에는 `scripts/db-firewall.sh`로 같은 규칙을 적용했다. `db.tf`에는 `ignore_changes = [user_data]`를 두었다. 이 설정은 템플릿 변경 시 데이터를 담고 있는 VM을 갱신 대상에서 제외한다. 적용 뒤 Terraform이 관리하는 범위에서 `terraform plan`은 "No changes"였다. 실행 중인 DB의 UFW 규칙은 앞 문단의 실측 로그로 별도 확인했다.

## 7.3 정적 분석
| 도구 | 대상 | 결과 | 조치 |
|---|---|---|---|
| `terraform fmt`, `validate` | `terraform/stack` | 통과 (`01-fmt-validate.txt`) | - |
| TFLint | `terraform/stack` | 지적 0건 (`02-tflint.txt`) | - |
| TFLint, Trivy config (LB 이중화 뒤 재검사) | `terraform/stack` (`lb2`, keepalived 템플릿, `lb_vip` 포함) | 둘 다 지적 0건 (`11-tflint-lb2.txt`, `12-trivy-lb2.txt`). tfvars와 state를 뺀 복사본을 검사 | - |
| TFLint, Trivy config (방화벽 변경 뒤 재검사) | `terraform/` | 둘 다 지적 0건 | `13-tflint-firewall.txt`, `14-trivy-firewall.txt` |
| Trivy config | Terraform 및 Kubernetes | v0.70.0에서 HIGH·CRITICAL 0건 (`08-ci-local.txt`) | CI의 Trivy Action을 v0.36.0 릴리스 커밋에 고정 |
| Trivy config | `k8s/app.yaml` | **14건 (HIGH 3)** → **2건** (`03a-trivy-before.txt` → `03b-trivy-after.txt`) | securityContext, drop ALL, 읽기 전용 루트, seccomp, non-root |
| Checkov | Terraform | CloudStack 공급자 전용 검사가 없어 결과 없음 (`04-checkov-terraform.txt`) | Trivy와 Conftest로 보완 |
| Checkov | `k8s/app.yaml` | 5건 → **2건** (`05-checkov-k8s.txt` → `05b-checkov-k8s-after.txt`) | 토큰 미마운트, `imagePullPolicy: Always`, NetworkPolicy 추가 |
| Gitleaks | 작업 트리 | 처음 4건: 모두 `.terraform/` 안 공급자 문서의 예시 문자열. 제외 설정 후 **0건** (`06-gitleaks.txt`, `.gitleaks.toml`) | 제외 경로 문서화 |
| Conftest | Terraform 변수, K8s 매니페스트 | 통과, 일부러 깨뜨린 사본은 실패 확인 (`07-conftest.txt`) | `scripts/policy-check.sh` |

![Trivy 정적 분석 결과 캡처. K8s 매니페스트 지적 14건에서 2건, HIGH 3건에서 0건.](../evidence/static/10-trivy-results.png)

캡처에는 `evidence/static/`의 `03a-trivy-before.txt`와 `03b-trivy-after.txt`에서 발췌한 결과 요약을 담았다.

### 수용한 잔여 지적과 사유

| ID | 내용 | 사유 |
|---|---|---|
| KSV-01010 | ConfigMap에 `DB_USERNAME` | 사용자 이름은 비밀이 아니다. 비밀번호는 Secret에 있다. |
| KSV-0125 | 신뢰된 레지스트리가 아님 | 직접 Docker Hub에 공개 게시한 이미지다. 상용에서는 비공개 레지스트리와 서명을 쓴다. |
| CKV_K8S_43 | 이미지가 digest 고정이 아님 | 태그 `0.2.0`은 변경하지 않는다. 상용에서는 digest 고정. |
| CKV_K8S_35 | Secret을 환경변수로 주입 | Spring 설정이 환경변수 기반이다. 파일 마운트는 앱 변경이 필요하다. |

## 7.4 수용 위험
| 위험 | 내용 | 완화 |
|---|---|---|
| Shared Network | 학생 전원이 같은 L2/L3에 있고 별도 관리망을 만들 수 없다. VPN 게이트웨이 주소도 다른 VPN 사용자와 같다. | ufw 기본 차단(DB), SSH는 VPN 게이트웨이만, 3306은 DB 클라이언트만, SSH 키 전용, NetworkPolicy, MySQL 계정 대역 제한. 단 LB의 80번 포트는 서비스 입구라 같은 네트워크 모두에 열려 있다. CKS 노드의 방화벽은 플랫폼이 관리한다. |
| `--kubelet-insecure-tls` | metrics-server가 kubelet 인증서를 검증하지 않는다. 실습 클러스터의 자체 서명 인증서 때문이다(W12 실습서와 같은 옵션). | 실습 환경 한정. 상용은 인증서를 올바르게 구성. |
| 평문 HTTP | TLS 없이 80번 포트만 쓴다. 쿠키 `Secure` 플래그를 끈 상태다(`APP_COOKIE_SECURE=false`). | 폐쇄망(VPN) 한정. 상용은 TLS 종단과 `Secure` 쿠키. |
| 백업 위치 | 덤프와 binlog가 DB VM 디스크에 있고, 시험 동안만 부하 생성기 VM에 덤프 복사와 binlog 실시간 전송을 한다. | 5.3절. 실시간 전송을 상시 서비스(systemd)로 두는 것은 향후 과제. |
