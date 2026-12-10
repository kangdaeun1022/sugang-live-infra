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
| SSH | cloud-init에서 `ssh_pwauth: false`, 공개키만 등록 | `terraform/stack/templates/*.tftpl` |
| DB 접근 | MySQL은 `10.0.%` 사용자만 허용하고 ufw로 3306을 10.0.0.0/16에만 연다 | `db.cloud-init.tftpl` |
| LB 노출면 | `/actuator/*`는 404, `/nginx_status`는 10.0.0.0/16만 허용 | `lb.cloud-init.tftpl`, 실측: LB 경유 `/actuator/prometheus` 404 |
| 컨테이너 | non-root(uid 10001), `readOnlyRootFilesystem`, capabilities 전부 drop, `allowPrivilegeEscalation: false`, seccomp RuntimeDefault, 서비스 어카운트 토큰 미마운트 | `k8s/app.yaml`, trivy 14건 → 2건 |
| 네트워크 | NetworkPolicy로 앱 포트 8080 수신을 VM 대역과 클러스터 파드 대역에만 허용 | `k8s/app.yaml` |
| 이미지 | 호스트에서 jar 빌드 후 런타임 이미지만 배포, 비밀 포함 여부를 푸시 전 검사 | `app/Dockerfile.runtime` |
| 앱 쿠키 | HMAC 서명 쿠키, 서명 키는 K8s Secret에서 주입, HttpOnly, SameSite=Lax | `ParticipantCookie` |

VPN에서 서비스 화면은 HTTP 200, LB의 관리 지표 경로는 HTTP 404였다. 실행 중인 DB 방화벽에는 공유망에서만 3306을 허용하는 규칙이 있고, 클러스터에 앱 인그레스 정책이 배포돼 있다. DB SSH는 방화벽에서 별도 관리 대역으로 제한되지 않았다. 검사 결과는 `evidence/static/09-access-runtime.txt`에 있다.

## 7.3 정적 분석
| 도구 | 대상 | 결과 | 조치 |
|---|---|---|---|
| `terraform fmt`, `validate` | `terraform/stack` | 통과 (`01-fmt-validate.txt`) | - |
| TFLint | `terraform/stack` | 지적 0건 (`02-tflint.txt`) | - |
| Trivy config | Terraform 및 Kubernetes | v0.70.0에서 HIGH·CRITICAL 0건 (`08-ci-local.txt`) | CI의 Trivy Action을 v0.36.0 릴리스 커밋에 고정 |
| Trivy config | `k8s/app.yaml` | **14건 (HIGH 3)** → **2건** (`03a-trivy-before.txt` → `03b-trivy-after.txt`) | securityContext, drop ALL, 읽기 전용 루트, seccomp, non-root |
| Checkov | Terraform | CloudStack 공급자 전용 검사가 없어 결과 없음 (`04-checkov-terraform.txt`) | Trivy와 Conftest로 보완 |
| Checkov | `k8s/app.yaml` | 5건 → **2건** (`05-checkov-k8s.txt` → `05b-checkov-k8s-after.txt`) | 토큰 미마운트, `imagePullPolicy: Always`, NetworkPolicy 추가 |
| Gitleaks | 작업 트리 | 처음 4건: 모두 `.terraform/` 안 공급자 문서의 예시 문자열. 제외 설정 후 **0건** (`06-gitleaks.txt`, `.gitleaks.toml`) | 제외 경로 문서화 |
| Conftest | Terraform 변수, K8s 매니페스트 | 통과, 일부러 깨뜨린 사본은 실패 확인 (`07-conftest.txt`) | `scripts/policy-check.sh` |

수용한 잔여 지적 (사유)

| ID | 내용 | 사유 |
|---|---|---|
| KSV-01010 | ConfigMap에 `DB_USERNAME` | 사용자 이름은 비밀이 아니다. 비밀번호는 Secret에 있다. |
| KSV-0125 | 신뢰된 레지스트리가 아님 | 직접 Docker Hub에 공개 게시한 이미지다. 상용에서는 비공개 레지스트리와 서명을 쓴다. |
| CKV_K8S_43 | 이미지가 digest 고정이 아님 | 태그 `0.2.0`은 변경하지 않는다. 상용에서는 digest 고정. |
| CKV_K8S_35 | Secret을 환경변수로 주입 | Spring 설정이 환경변수 기반이다. 파일 마운트는 앱 변경이 필요하다. |

## 7.4 수용 위험
| 위험 | 내용 | 완화 |
|---|---|---|
| Shared Network | 학생 전원이 같은 L2/L3에 있다. 격리를 직접 만들 수 없다. | ufw, SSH 키 전용, NetworkPolicy, MySQL 계정 대역 제한. 단 LB의 80번 포트는 같은 네트워크 모두에 열려 있다. |
| `--kubelet-insecure-tls` | metrics-server가 kubelet 인증서를 검증하지 않는다. 실습 클러스터의 자체 서명 인증서 때문이다(W12 실습서와 같은 옵션). | 실습 환경 한정. 상용은 인증서를 올바르게 구성. |
| 평문 HTTP | TLS 없이 80번 포트만 쓴다. 쿠키 `Secure` 플래그를 끈 상태다(`APP_COOKIE_SECURE=false`). | 폐쇄망(VPN) 한정. 상용은 TLS 종단과 `Secure` 쿠키. |
| 백업 위치 | 덤프와 binlog가 DB VM 디스크에 있다. | 5.3절의 개선안(다른 곳으로 복사). |

## 7.5 사고: API 키 노출
- 사건: 작업 중 키 설정 명령이 담긴 터미널 출력과 키 문자열 하나를 AI 대화창에 붙여넣어 Solid Cloud API 키와 비밀 키가 대화에 노출됐다(두 번). 저장소, 캡처, 제출물에는 들어가지 않았다(Gitleaks 0건).
- 대응: AI가 노출을 즉시 알렸고 이후 키는 Keychain에서 환경변수로만 읽도록 했다. AI는 노출된 값을 인용하거나 사용하지 않았다. 노출된 키의 재발급·폐기 완료 여부는 제출 증빙으로 확인되지 않았다. 회전 후에는 실제 키 값 없이 폐기 시각과 새 키의 정상 동작만 기록한다.
- 재발 방지: 터미널 출력을 AI에게 보여주기 전에 `clear`하고 비밀이 섞일 수 있는 명령은 출력을 걸러 실행한다. Gitleaks와 정책 규칙을 CI에 넣었다(`.github/workflows/ci.yml`).
- 시험 데이터: 부하 시험 사용자는 `u1`~`u500` 생성 이름이다. 실제 개인정보와 실제 비밀은 보안 증거에 쓰지 않았다.
