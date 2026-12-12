# 3. 구축과 재현

## 3.1 Terraform 구성
| 파일 | 역할 |
|---|---|
| `terraform/stack/provider.tf` | `cloudstack/cloudstack ~> 0.5.0`, API 주소와 키는 변수 |
| `variables.tf` | 입력 변수. `api_key`, `secret_key`, `db_password`는 `sensitive = true`, `shared_network_id`는 빈 값 검증 |
| `data.tf` | 존(DKU), 템플릿(Ubuntu 24.04), 서비스 오퍼링(Small, Medium) 조회 |
| `cluster.tf` | SSH 키쌍, CKS 클러스터(Kubernetes 1.32.5, 컨트롤 1 + 워커 `worker_count`) |
| `db.tf` | MySQL VM (cloud-init: MySQL 설치, 설정, 사용자, ufw) |
| `lb.tf` | Nginx LB VM, `lb_vip`가 있으면 두 번째 LB와 keepalived 가상 IP (cloud-init: 업스트림, 연결 한도, `/actuator` 차단) |
| `loadgen.tf` | k6 부하 생성기 VM |
| `outputs.tf` | `db_ip`, `lb_ip`, `loadgen_ip`, `k8s_control_ip` |
| `templates/*.tftpl` | 세 VM의 cloud-init |
| `terraform.tfvars.example` | 값을 채울 예시 (실제 `terraform.tfvars`는 `.gitignore`) |

- `name_prefix`로 서비스 이름 앞에 학번을 붙여 같은 계정의 다른 자원과 구분한다.
- VM은 Shared Network에 직접 붙인다(W9 실습 방식). `expunge = true`로 삭제 때 쿼터를 즉시 돌려준다.
- `terraform fmt -check`와 `validate`는 통과한다(`evidence/static/01-fmt-validate.txt`).

## 3.2 재생성 시간

![전체 재생성 단계별 소요 시간. CKS 클러스터가 apply 시간의 대부분이다.](../evidence/figures/fig-rebuild-time.png)

### VM 1대 시험 (`terraform/smoke`, `evidence/01-smoke-cycle.md`)

| 단계 | 시간 |
|---|---|
| apply (1회차) | 22.6 s |
| destroy | 15.9 s |
| apply (재생성) | 22.0 s |
| destroy (최종) | 2 m 16 s |

콘솔 조작 없이 코드만으로 재생성했다. 이 시험에서 IP가 바뀌었다(10.0.11.30 → 10.0.10.27). 재생성 후에는 Terraform 출력이나 환경변수로 스크립트의 기본 IP를 덮어쓴다.

### 전체 스택 (`terraform/stack`, `evidence/02-stack-apply.md`)

| 단계 | 시간 |
|---|---|
| apply (CKS 클러스터 4 m 31 s, DB 38 s, LB 22 s) | 4 m 53 s |
| LB 교체 (`-replace`) | 37.9 s, 이후 22 s |

LB 1대 구성을 대상으로 전체 재생성을 시험했다. REBUILD_RESULT

아래는 재생성 전 클러스터에서 서비스가 응답하는 화면이다. 재생성 뒤에는 같은 경로에서 200 응답을 받고 k6 시험으로 다시 확인했다. 캡처는 `evidence/screens/`에 있으며 주소창과 IP는 담지 않았다.

![재생성 전 서비스 첫 화면](../evidence/screens/service-home.png) ![라운드 화면](../evidence/screens/service-battle.png)

## 3.3 재현 중 막힌 문제
| 문제 | 원인 | 해결 |
|---|---|---|
| 계획이 DB 교체를 요구 (`root_disk_size 30→20`) | 코드는 30, 플랫폼 값은 20 | 코드를 20으로 맞춤 |
| LB 업스트림이 비어 있음 | CKS 클러스터가 Shared Network에서 IP를 출력하지 않음 | `worker_ips` 변수로 받고 `-replace` 한 번 |
| LB 설정 변경이 반영 안 됨 | `user_data`를 바꿔도 cloud-init은 첫 부팅에만 실행 | `terraform apply -replace=cloudstack_instance.lb` |
| MySQL이 127.0.0.1만 수신 | `99-sgl.cnf`가 `mysqld.cnf`보다 먼저 로드되어 덮어씀 | `zz-sgl.cnf`로 이름 변경, DB VM 교체 |
| 파드가 DB에 연결 못 함 | 위와 같은 원인 | `ss -ltn`으로 확인 후 해결 |
| `terraform apply`가 무한 대기 | 환경변수가 없는 탭에서 숨은 입력 프롬프트 | `-input=false`로 즉시 실패 |

각 문제는 `ai-log.md`의 AI 실수 기록과 연결된다.

## 3.4 비밀 관리
키와 비밀번호는 Keychain에서 환경변수로만 전달한다. Terraform 상태 파일에는 값이 남을 수 있어 `*.tfstate`를 `.gitignore`에 두고 제출물에서 제외한다. 앱에서 쓰는 DB 비밀번호와 쿠키 서명 키는 `scripts/create-secret.sh`로 K8s Secret을 만들어 관리한다. 이 값들은 저장소에 두지 않는다.
