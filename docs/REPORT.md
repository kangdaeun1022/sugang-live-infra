# 인프라 설계 및 구축 최종 과제 보고서

**서비스**: sugang-live (수강신청 정각 몰림 연습) on Solid Cloud
**학번 / 학과**: 32220018 / 컴퓨터공학과
**우선순위**: 성능·확장 1위, 가용성 2위
**저장소**: README.md 참조

---

## 0. 요약
- **무엇을 만들었나**: Terraform으로 Kubernetes 클러스터(4노드), Nginx 로드밸런서 VM, MySQL VM, 부하 생성기 VM을 만들고 앱을 배포하는 구성.
- **핵심 측정**:
  - 500명 정각 몰림: LB 연결 한도(768)가 병목이었고 조치 후 실패 6.32% → 0.00%, 전체 p95 1.94 s, 오픈 1초 구간 1,509 req/s.
  - 장애(S1): 파드 1개 구성에서 파드 삭제 시 31초간 실패 16.34% → 파드 3개 이상 + PDB로 0.00%. 노드 불통은 27,001건 중 1건.
  - 복구: 바이너리 로그 시점 복구가 사고 시각의 행 수와 일치(951/3,295), RTO 1.5 초(데이터 71 KB 기준).
  - 정적 분석: Trivy K8s 14건 → 2건, Gitleaks 0건, TFLint 0건.
- **정직하게 적는 한계**: 신청 쓰기가 좌석 한 행에 직렬화돼 500명에서 신청 p95가 시험마다 2.9~10.5 s로 흔들렸고, 앱 변경 없이는 풀지 못했다. 컨트롤 플레인, DB, LB는 단일 장애점이다.
- **앱의 출처**: sugang-live는 과제 이전에 만든 기존 프로젝트다. 평가 대상은 인프라 설계, 구축, 측정, 시나리오 대응이다.



# 1. 기획·요구사항

## 1.1 서비스와 고객
- **서비스**: sugang-live. 수강신청 "정각 몰림"을 연습하는 웹 서비스. 호스트가 과목 세트와 오픈 시각을 정하면, 참가자가 같은 시각에 접속해 신청 속도와 정원 경쟁을 연습한다.
- **고객**: 수강신청 전에 연습하려는 대학생과 과목 세트를 만들어 공유하는 호스트(학생회, 동아리).
- **문제**: 실제 수강신청은 정각 한 시점에 접속이 몰리고 평소 트래픽의 수십 배가 몇 초 안에 들어온다. 연습 서비스도 같은 패턴이라 평균 부하로 사이징하면 오픈 순간에 무너진다.
- **이 과제의 범위**: 앱은 과제 이전에 직접 만든 기존 프로젝트이고(Docker Hub `kangdaeun/sugang-live:0.2.0`), 이번에 새로 만든 것은 **인프라 설계, 구축, 측정, 시나리오 대응**이다. 운영 중인 외부 서비스에는 부하를 주지 않았고 이 과제용 환경에 새로 배포한 사본만 시험했다.

## 1.2 우선순위
| 순위 | 축 | 이유 |
|---|---|---|
| 1 | **성능·확장** | 이 서비스의 가치는 "정각에 몰려도 느려지지 않는 것"이다. 오픈 후 수 초가 전부다. |
| 2 | **가용성** | 라운드는 10분 안팎의 짧은 이벤트다. 그 시간에 장애가 나면 이벤트가 사라진다. 다만 평시 24시간 99.99%는 필요 없다. |
| 후순위 | 보안·규제, 비용효율 | 개인정보는 닉네임뿐이다. 비용은 학생 계정 쿼터가 상한이라 별도 목표로 두지 않고 비용표만 낸다. |

**트레이드오프**: 성능을 올리려고 노드와 파드를 늘리면 비용과 단일 DB 부하가 늘고 가용성을 올리려고 복제본을 늘리면 쓰기 지연이 는다. 이 서비스는 신청 쓰기가 한 행에 몰리므로 파드를 늘려도 쓰기 지연이 줄지 않았다(`evidence/05`). 그래서 확장은 **읽기 경로와 연결 수용량**에 쓰고, 쓰기는 **직렬화 한계를 인정하고 측정값으로 보고**하는 쪽으로 정했다.

## 1.3 정량 요구사항
| 항목 | 목표 | 근거 / 측정 방법 |
|---|---|---|
| 동시 참가자 | 500명 오류 없이 처리, 확장 설계 목표 1,000명 | 연습 라운드 규모 가정. 부하 시험 `round-spike.js` 500 VU |
| 오픈 순간 요청률 | 약 1,500 req/s (500명 기준) | 실측: LB 로그에서 오픈 1초 구간 1,509 req/s (`evidence/05`) |
| 오류율 (SLI) | 5xx와 연결 실패 합 **< 0.1%** | k6 `http_req_failed` |
| 지연 (SLI) | 전체 p95 **< 2 s** (신청·새로고침 포함) | k6 `http_req_duration` |
| 정합성 | 정원 초과 신청 0건, 정원만큼 SUCCESS | k6 `apply_result`: SUCCESS 합이 정원과 일치 |
| 단일 파드 장애 | 사용자 영향 오류 **< 0.1%**, 복구 자동 | 파드 삭제 시험 (`evidence/s1`) |
| 단일 워커 노드 장애 | 오류 **< 0.1%** | 노드 도달 불가 시험 (`evidence/s1`) |
| RPO | **< 1분** (커밋된 쓰기 기준 0에 가깝게) | 바이너리 로그 PITR (`evidence/backup`) |
| RTO | DB 복구 **< 10분** | 복구 시간 실측 |

## 1.4 규모 산정
- 측정 기준: 참가자 1명이 한 라운드에서 보내는 요청 수 약 **28개** (500 VU 시험에서 14,009 요청 ÷ 500명, 대기실 상태 조회 포함).
- 오픈 순간 요청률 = 참가자 수 × 3 req/s (실측 1,509 req/s ÷ 500명). 선형으로 보면 1,000명이면 약 **3,000 req/s**.
- 앱 파드: 파드 1개 CPU 요청 250m, 상한 1 CPU. 읽기 경로(`/api/time`, `/battle`) 600 req/s에서 파드 3~6개가 p95 7 ms, 오류 0 (`evidence/05`).
- DB: 오픈 순간 쓰기는 신청 `UPDATE`가 인기 과목 한 행에 직렬화된다. DB CPU는 25~45%로 여유가 있어도 행 잠금이 한계다(`evidence/05` 2항).
- 연결 수: 프록시는 요청 하나에 연결 2개(클라이언트 측, 업스트림 측)를 쓴다. 동시 500명이면 연결 1,000개 이상이 필요해서 Nginx 기본값(768)으로는 부족했고 8,192로 올렸다. 오픈 시각 한 점에 몰리는 서비스라 **연결 수용량이 첫 병목**이 된다.
- 부하 생성기: k6 한 대(1 vCPU)가 500 VU에서 CPU 65~79%에 닿았다. 이 환경에서 측정 가능한 상한은 약 500 VU다.

## 1.5 범위 밖 (의도적으로 하지 않은 것)
- 다중 리전, 서비스 메시, 외부 관리형 DB. 쿼터(vCPU 16, 메모리 32 GiB)와 기간 안에서 얻는 것이 적다.
- 쓰기 경로 구조 변경(Redis 카운터, 큐 기반 접수). 효과는 예상되지만 앱 로직 변경이라 인프라 과제 범위를 넘는다. 향후 과제로 보고서에 적는다.


# 2. 인프라 설계

## 2.1 구성도
```mermaid
flowchart LR
  U[사용자 / k6 부하 생성기<br/>VPN 안의 Shared Network] -->|HTTP 80| LB[Nginx LB VM<br/>Small 1vCPU/2GiB]
  LB -->|least_conn, NodePort 30080<br/>max_fails=5, next_upstream| W1[워커 1<br/>Medium]
  LB --> W2[워커 2<br/>Medium]
  LB --> W3[워커 3<br/>Medium]
  subgraph CKS[CKS 관리형 Kubernetes 1.32.5 + Calico]
    C[컨트롤 노드 1<br/>Medium]
    W1 --- P1[sugang 파드]
    W2 --- P2[sugang 파드]
    W3 --- P3[sugang 파드]
  end
  P1 & P2 & P3 -->|JDBC 3306<br/>10.0.0.0/16만 허용| DB[(MySQL 8.0 VM<br/>Medium, binlog ON)]
  HPA[HPA 3~6, CPU 60%] -.-> P1
  MS[metrics-server] -.-> HPA
```
- **네트워크**: 모든 VM이 Solid Cloud의 Shared Network(10.0.0.0/16)에 있고 OpenVPN으로 접근한다. 공인 IP와 포트포워딩은 쓰지 않는다. Shared Network는 학생 전원이 공유하므로 L2/L3 격리를 직접 만들 수 없다. 이 위험은 방화벽(ufw), SSH 키 전용, NetworkPolicy로 줄이고 보안 장에서 수용 위험으로 기록한다.
- **Terraform 루트**: `terraform/stack` (K8s 클러스터, DB, LB, loadgen), `terraform/smoke` (VM 한 대로 하는 재생성 시험).
- **K8s 리소스**: Namespace, ConfigMap, Secret(스크립트로 생성, 저장소에 없음), Deployment, Service(NodePort), HPA, PDB, NetworkPolicy (`k8s/app.yaml`).

## 2.2 요청 흐름
```mermaid
sequenceDiagram
  participant B as 브라우저
  participant L as Nginx LB
  participant K as 노드 NodePort(kube-proxy)
  participant A as 앱 파드
  participant D as MySQL
  B->>L: POST /api/rounds/{code}/apply
  L->>K: least_conn으로 노드 선택
  K->>A: 파드 선택(DNAT)
  A->>D: UPDATE live_seat SET applied_count+1 WHERE 여석
  D-->>A: 1행 변경(성공) 또는 0행(정원 초과)
  A-->>B: {"result":"SUCCESS"|"FULL"}
```
`/actuator/*`는 LB에서 404로 막는다(내부 지표는 클러스터 안 수집 경로만 사용).

## 2.3 배포 흐름 (재현 절차)

| 단계 | 명령 | 결과 |
|---|---|---|
| 1 | `terraform apply` (키는 환경변수) | CKS 클러스터 4노드, DB VM(cloud-init이 MySQL 설치), LB VM(cloud-init이 Nginx 설치) |
| 2 | `scripts/bootstrap-kubectl.sh`, `scripts/create-secret.sh` | cloud 계정 kubectl 준비, K8s Secret 생성 (저장소에 없음) |
| 3 | `scripts/deploy.sh` | `k8s/app.yaml` 적용 |
| 4 | `scripts/install-addons.sh` | metrics-server |
| 5 | `scripts/run-load.sh` | 부하 검증 |

## 2.4 장애 흐름과 대응

| 장애 | 대응 | 결과 |
|---|---|---|
| 파드 종료 | ReplicaSet이 새 파드 생성, 나머지 파드가 요청 처리 | 오류 0% |
| 워커 노드 불통 | LB 연결 타임아웃 3 s 후 다음 노드로 재시도 | 오류 0.004% |
| DB VM 상실 | 수동: Terraform으로 VM 재생성 + 덤프와 binlog로 복구 | 복구 수 초, 커밋 유실 0 |
| LB VM 상실 | 수동: `apply -replace` 22 s | 재생성 후 IP 동일 |

## 2.5 SPOF와 수용 위험
| 구성요소 | 개수 | 장애 영향 | 대응 | 판단 |
|---|---|---|---|---|
| 앱 파드 | 3~6 | 없음 (자동 복구) | HPA, PDB, 분산 | 해결 |
| 워커 노드 | 3 | 없음 (LB 우회) | 노드 분산 | 해결 |
| Nginx LB VM | 1 | 전체 중단 | `-replace` 22초로 재생성 | 수용 (이중화는 고정 IP 공유가 필요해 Shared Network에서 어려움) |
| DB VM | 1 | 전체 중단, 데이터는 보존 | binlog PITR, 재생성 스크립트 | 수용 (복제본은 쓰기 지연과 비용 증가) |
| 컨트롤 플레인 | 1 | 새 파드 생성과 스케줄 불가, 기존 파드는 계속 처리 | 클러스터 재생성 | 수용 (HA 컨트롤 플레인은 쿼터 초과) |
| Shared Network | 1 | 학생 전체 공유 | ufw, SSH 키, NetworkPolicy | 수용 위험 |

## 2.6 대안 비교
| 결정 | 선택 | 대안 | 이유 |
|---|---|---|---|
| 워크로드 | Kubernetes(CKS) | VM + Nginx만 | 과목 W11~W14 범위를 쓰고 HPA, 롤링 업데이트, 자기 복구를 실제로 검증할 수 있다. 비용은 컨트롤 노드 1대 추가. |
| 로드밸런서 | Nginx VM | 클러스터 Ingress | LB가 클러스터 밖에 있어 클러스터 장애 때도 오류 응답과 로그를 직접 본다. 연결 한도를 Terraform으로 통제. |
| DB | VM 위 MySQL | 클러스터 안 StatefulSet | 상태를 클러스터 수명과 분리해 클러스터 재생성이 데이터에 닿지 않는다. 디스크 성능이 예측 가능. |
| 확장 방식 | HPA + 노드 수 변수 | 고정 대수 | 정각 몰림은 시점이 알려져 있어 사전 확장도 가능하다(사전 확장은 효과를 입증하지 못함, `evidence/05`). |
| 이미지 | 호스트에서 jar 빌드 후 런타임 이미지만 | 이미지 안에서 Gradle 빌드 | 빌드 시간 단축과 최종 이미지 최소화. |
| 시크릿 | macOS Keychain, 환경변수 `TF_VAR_*`, K8s Secret은 stdin 파이프 | tfvars 파일 | 저장소와 채팅에 키가 남지 않는다. |

## 2.7 캐시 (결정과 근거)
정각 몰림의 읽기는 `/battle`, `/play`, `/api/time`, `/status`가 대부분이지만 `/play`는 사용자 쿠키에 의존하고 `/status`와 `/api/time`은 서버 시각을 담은 `no-store` 응답이다. 이 서비스는 응답이 사용자와 시각에 묶여 있어 프록시 캐시로 얻는 이득이 작다. 읽기 600 req/s에서도 p95 7 ms라 읽기는 병목이 아니었다(`evidence/05`). 그래서 이번에는 Nginx `proxy_cache`를 도입하지 않았다. 병목이 쓰기 경로(좌석 한 행)에 있음을 측정으로 확인했다. 캐시는 읽기가 병목이 되면 정적 자원 경로부터 도입한다.


# 3. 구축과 재현성 (Terraform)

## 3.1 코드 구성
| 파일 | 역할 |
|---|---|
| `terraform/stack/provider.tf` | `cloudstack/cloudstack ~> 0.5.0`, API 주소와 키는 변수 |
| `variables.tf` | 입력 변수. `api_key`, `secret_key`, `db_password`는 `sensitive = true`, `shared_network_id`는 빈 값 검증 |
| `data.tf` | 존(DKU), 템플릿(Ubuntu 24.04), 서비스 오퍼링(Small, Medium) 조회 |
| `cluster.tf` | SSH 키쌍, CKS 클러스터(Kubernetes 1.32.5, 컨트롤 1 + 워커 `worker_count`) |
| `db.tf` | MySQL VM (cloud-init: MySQL 설치, 설정, 사용자, ufw) |
| `lb.tf` | Nginx LB VM (cloud-init: 업스트림, 연결 한도, `/actuator` 차단) |
| `loadgen.tf` | k6 부하 생성기 VM |
| `outputs.tf` | `db_ip`, `lb_ip`, `loadgen_ip`, `k8s_control_ip` |
| `templates/*.tftpl` | 세 VM의 cloud-init |
| `terraform.tfvars.example` | 값을 채울 예시 (실제 `terraform.tfvars`는 `.gitignore`) |

- 서비스 이름에 학번을 접두사로 붙여(`name_prefix`) 같은 계정의 다른 자원과 섞이지 않게 한다.
- VM은 Shared Network에 직접 붙인다(W9 실습 방식). `expunge = true`로 삭제 때 쿼터를 즉시 돌려준다.
- `terraform fmt -check`와 `validate`는 통과한다(`evidence/static/01-fmt-validate.txt`).

## 3.2 생성·삭제·재생성 시간 (실측)

![전체 재생성 단계별 소요 시간. CKS 클러스터가 apply 시간의 대부분이다.](../evidence/figures/fig-rebuild-time.png)

**VM 1대 시험** (`terraform/smoke`, `evidence/01-smoke-cycle.md`)
| 단계 | 시간 |
|---|---|
| apply (1회차) | 22.6 s |
| destroy | 15.9 s |
| apply (재생성) | 22.0 s |
| destroy (최종) | 2 m 16 s |

콘솔 조작 없이 코드만으로 재생성된다. 재생성하면 IP가 바뀐다(10.0.11.30 → 10.0.10.27). 그래서 어떤 설정에도 VM IP를 박지 않고 스크립트는 환경변수나 Terraform 출력에서 받는다.

**전체 스택** (`terraform/stack`, `evidence/02-stack-apply.md`)
| 단계 | 시간 |
|---|---|
| apply (CKS 클러스터 4 m 31 s, DB 38 s, LB 22 s) | 4 m 53 s |
| LB 교체 (`-replace`) | 37.9 s, 이후 22 s |

**전체 재생성 시험** (destroy 후 apply부터 서비스 응답까지): 2026-12-10에 destroy부터 서비스 응답까지 전 구간을 실제로 재생성했다(증거: `evidence/rebuild/`, `evidence/k6/2026-12-10-rebuild-*`).

| 단계 | 소요 | 결과 |
|---|---|---|
| `terraform destroy` | 1 m 24 s | 5개 리소스(클러스터, DB, LB, loadgen, 키 쌍) 삭제 |
| `terraform apply` (빈 상태에서) | 4 m 53 s | 5개 생성: loadgen 37 s, DB 46 s, CKS 4 m 31 s, LB 21 s(클러스터 뒤) |
| `scripts/bootstrap-kubectl.sh` | 수 초 | 컨트롤 노드 cloud 계정에 kubeconfig와 kubectl 준비 |
| `scripts/install-addons.sh` | 35 s | metrics-server 기동 |
| `scripts/create-secret.sh` + `scripts/deploy.sh` | 수 분(롤아웃 3/3 완료) | 앱 파드 3개 Ready |
| k6 50 VU 스모크 | 오류 0%, p95 311 ms | 1,209 요청 |
| k6 200 VU | 오류 0%, p95 389 ms | 6,655 요청 (재생성 전 200 VU: 오류 0%, p95 435~684 ms) |

- destroy 시작부터 서비스 200 응답까지 합계는 약 11~12분이다(사람이 명령을 치는 시간 포함).
- VM 4대의 IP가 재생성 후에도 같았다(DB 10.0.10.27, LB 10.0.11.209, loadgen 10.0.10.74, 컨트롤 10.0.11.30, 워커 .124/.135/.169). 그래서 `worker_ips` 변수를 다시 채울 필요가 없었다. 이 일치는 이번 실측에서만 확인했으며 보장되지 않는다.
- LB 템플릿만으로 `max_fails=5`, `proxy_connect_timeout 3s`, `worker_connections 8192`가 적용됐다(`/etc/nginx/conf.d/sgl.conf`, `nginx.conf`에서 확인). 이전에 서버에서 직접 고친 설정이 코드와 일치함을 확인했다.
- 발견한 재현 공백: 새 CKS 컨트롤 노드에는 cloud 계정의 kubeconfig와 kubectl 경로가 없다. 이전엔 수동으로 했던 단계를 `scripts/bootstrap-kubectl.sh`로 코드화했다.
- LB의 cloud-init 상태는 `error`였다. nginx 패키지 설치 직후 설정 전에 한 번 시작에 실패하지만, 설정 적용 뒤 nginx는 active로 서비스한다(이전 LB 교체 때와 같은 현상).

배포한 서비스가 응답하는 화면이다(`evidence/screens/`, 재생성 전 클러스터에서 찍었고 재생성 후에는 같은 경로에서 200 응답과 k6 시험으로 확인했다). 주소창과 IP는 담지 않았다.

![재생성 후 서비스 첫 화면](../evidence/screens/service-home.png)

![라운드 화면](../evidence/screens/service-battle.png)

## 3.3 재현성에 걸린 문제와 해결
| 문제 | 원인 | 해결 |
|---|---|---|
| 계획이 DB 교체를 요구 (`root_disk_size 30→20`) | 코드는 30, 플랫폼 값은 20 | 코드를 20으로 맞춤 |
| LB 업스트림이 비어 있음 | CKS 클러스터가 Shared Network에서 IP를 출력하지 않음 | `worker_ips` 변수로 받고 `-replace` 한 번 |
| LB 설정 변경이 반영 안 됨 | `user_data`를 바꿔도 cloud-init은 첫 부팅에만 실행 | `terraform apply -replace=cloudstack_instance.lb` |
| MySQL이 127.0.0.1만 수신 | `99-sgl.cnf`가 `mysqld.cnf`보다 먼저 로드되어 덮어씀 | `zz-sgl.cnf`로 이름 변경, DB VM 교체 |
| 파드가 DB에 연결 못 함 | 위와 같은 원인 | `ss -ltn`으로 확인 후 해결 |
| `terraform apply`가 무한 대기 | 환경변수가 없는 탭에서 숨은 입력 프롬프트 | `-input=false`로 즉시 실패 |

각 문제는 `ai-log.md`의 AI 실수 기록과 연결된다.

## 3.4 비밀 처리
키와 비밀번호는 Keychain에서 환경변수로만 전달한다. Terraform 상태 파일에는 값이 남을 수 있어 `*.tfstate`를 `.gitignore`에 두고 제출물에서 제외한다. 앱 비밀(DB 비밀번호, 쿠키 서명 키)은 K8s Secret으로 만들고 저장소에 두지 않는다(`scripts/create-secret.sh`).


# 4. 검증: SLI/SLO, 부하, 장애, 백업·복구

모든 수치의 원본은 `evidence/` 아래 파일이다. 표 옆의 경로로 확인할 수 있다.

## 4.1 SLI/SLO
| SLI | 정의 | SLO | 측정 위치 |
|---|---|---|---|
| 가용성 | 라운드 시간 동안 성공 응답(2xx/3xx) 비율 | **≥ 99.9%** | k6 `http_req_failed`, LB 로그 |
| 지연 | 전체 요청 p95 | **< 2 s** | k6 `http_req_duration` |
| 신청 정합성 | SUCCESS 건수가 정원을 넘지 않음 | **초과 0건** | k6 `apply_result` |
| 복구 | 파드·노드 장애 중 오류율 | **< 0.1%** | `scripts/chaos-s1.sh` |

오류 예산: 500명 한 라운드는 약 14,000 요청(실측)이므로 0.1%는 약 14건이다. 이 한도를 넘으면 해당 라운드는 SLO 위반이다.

## 4.2 부하 시험 결과 (`scripts/run-load.sh`, `tests/k6/round-spike.js`)

![부하 시험별 p95 응답시간. 오류가 난 두 번(빨간색 6.3%, 45%)은 LB 연결 한도와 `max_fails` 설정 때문이었다.](../evidence/figures/fig-load-p95.png)

| 시험 | VU | 요청 | 실패율 | 전체 p95 | 신청 p95 | SUCCESS | SLO |
|---|---|---|---|---|---|---|---|
| 기준선 | 200 | 6,609 | 0.00% | 435 ms | 699 ms | 63 | 충족 |
| 성장 전(LB 기본값) | 500 | 12,786 | 6.32% | 632 ms | 1,081 ms | 87 | **오류 위반** |
| LB 한도 조치 후 | 500 | 14,009 | 0.00% | 1,944 ms | 2,899 ms | 153 | 충족 |
| 이후 반복 시험 3회 | 500 | 11,521~16,009 | 0.00% | 3.9~5.6 s | 4.6~10.5 s | 153 | **지연 위반** |

- 정원 안에서 성공한 신청 수는 반복 시험마다 같았다(200명 63건, 500명 153건). 오류 없이 끝난 시험에서 정원을 넘는 신청은 없었다. 첫 500명 시험(오류 6%)은 닉네임 등록이 끊긴 사용자가 신청하지 못해 87건에 그쳤다.
- **피크 처리량**: 오픈 1초 구간 1,509 req/s(500명). 오류 없이 처리한 최대 규모는 500 VU다.
- **병목**: (1) LB 연결 한도(해결), (2) 좌석 한 행의 `UPDATE` 직렬화(미해결, 앱 변경 필요). 근거와 시험 목록은 `evidence/04`, `evidence/05`.
- 반복성: 같은 500 VU에서도 신청 p95가 2.9~10.5 s로 흔들렸다. 따라서 "p95 < 2 s"는 한 번 달성했고 일관되게 보장하지는 못한다고 보고한다.

읽기 처리량(`tests/k6/steady.js`):
| 요청률 | 실패 | p95 |
|---|---|---|
| 300 req/s | 0 / 18,001 | 9.5 ms |
| 600 req/s | 0 / 36,001 | 7.1 ms |

## 4.3 장애 시험 (S1, `scenarios/S1-failure.md`)


| 구성 | 시험 | 실패율 | 오류 지속 |
|---|---|---|---|
| 파드 1개 | 파드 삭제 | 16.34% | 약 31 s |
| 파드 3~6개 + PDB | 파드 삭제 | 0.00% | 0 s |
| 파드 3~6개 + PDB | 워커 노드 불통 70초 | 0.004% | 단발 1건 |

## 4.4 백업과 복구 (`scripts/backup-pitr-test.sh`, `evidence/backup/`)
방식: `mysqldump --single-transaction --source-data` 전체 덤프 + 바이너리 로그(ROW, 7일 보관) 재생으로 시점 복구. 운영 DB는 건드리지 않고 `sugang_pitr` 복사본에 복구해 비교한다.

| 항목 | 값 |
|---|---|
| 전체 백업 시간 | 0.10 s (덤프 71.5 KB) |
| 사고 시각 T_bad의 실제 행 수 (application / participant) | 951 / 3,295 |
| 복구 후 행 수 | **951 / 3,295 (일치)** |
| 덤프 복구 시간 | 1.06 s |
| **RTO** (덤프 복구 + binlog 재생) | **1.5 s** |
| **RPO** | 커밋된 쓰기 기준 0 (binlog가 T_bad까지 전부 재생됨) |

한계:
- 데이터가 작다(덤프 71.5 KB). 복구 시간은 데이터 크기에 비례해 늘어나므로 **큰 DB의 RTO를 이 값으로 외삽하면 안 된다**. 실서비스 규모의 RTO는 그 크기로 다시 재야 한다.
- 덤프와 binlog가 DB VM 디스크에 있다. VM 디스크가 사라지면 둘 다 잃는다. 개선안은 덤프를 다른 VM(또는 오브젝트 스토리지)으로 주기 복사하는 것이고, 이번에는 구현하지 않았다. 이 위험은 SPOF 표에 기록했다.
- 시험 과정에서 `--database` 필터가 이름 변경 뒤에 적용되는 동작 때문에 첫 두 번은 복구가 불완전했다. 결과를 행 수로 대조해 발견했다(AI 사용 기록 15번).

## 4.5 비용 (추정, 청구액 아님)
Solid Cloud 학생 계정은 쿼터제라 실제 청구가 없다. 상용화했을 때의 규모를 가늠하려고 **가정 단가**로 계산한다. 단가는 공개 클라우드의 범용 VM 가격대를 어림한 가정치이고 실제와 다를 수 있다. 계산식은 단가만 바꾸면 다시 쓸 수 있다.

| 자원 | 수량 | 가정 단가 (월, 730 h) | 월 합계 |
|---|---|---|---|
| Medium VM (2 vCPU / 4 GiB): K8s 컨트롤 1 + 워커 3 + DB 1 | 5 | 약 $38 | $190 |
| Small VM (1 vCPU / 2 GiB): LB 1 | 1 | 약 $19 | $19 |
| 부하 생성기 Small | 1 | 시험 때만 사용, 운영 비용에서 제외 | 0 |
| **합계 (운영 구성)** | | | **약 $209 / 월** |

- 사용자당 비용 = 월 비용 ÷ 월간 이용자 수. 월 이용자 1,000명 가정이면 약 **$0.21 / 사용자 / 월**, 5,000명이면 약 $0.04.
- **이벤트형 절감 안**: 라운드는 짧은 이벤트라 워커 3대를 하루 2시간만 켜면 워커 비용이 약 1/12로 준다(워커 3대 $114 → 약 $9). 그래서 `worker_count`를 변수로 두었다. 클러스터 증감 시간(약 5분)은 운영 부담으로 남는다. 이번에 **실측하지 않은 제안**이다.
- 규모 확장 시: 참가자 1,000명이면 오픈 요청률이 약 3,000 req/s로 늘고, LB 한 대(Small)와 DB 한 행 직렬화가 먼저 한계가 된다. 순서는 (1) LB를 Medium으로, (2) 좌석 카운터를 앱 밖으로 분리, (3) 그 뒤에 노드 증설이다.

## 4.6 모니터링
앱은 `/actuator/prometheus`로 지표를 낸다(클러스터 안에서만 접근). HPA는 metrics-server의 CPU를 읽는다(`kubectl top nodes`, `kubectl get hpa`로 확인, `evidence/k6/*.cpu.txt`). 시험 중 노드, 파드, DB(vmstat), 부하 생성기의 CPU를 5초 간격으로 저장한다. Prometheus/Grafana는 설치하지 않았고 시험별 CPU 샘플 파일을 근거로 썼다. 실서비스에서는 LB 연결 수(`/nginx_status`)와 5xx 비율 경보를 추가해야 한다(S2의 교훈).


# 5. 보안

## 5.1 위협 모델 (범위와 가정)
- 보호 대상: Solid Cloud API 키, DB 비밀번호, 앱 쿠키 서명 키, 서비스 가용성. 사용자 개인정보는 **닉네임뿐**이라 저장 데이터의 민감도는 낮다.
- 공격자: (1) 같은 Shared Network의 다른 학생 VM, (2) 저장소나 캡처에서 키를 줍는 제3자, (3) 앱 입력으로 오는 비정상 요청.
- 전제: 접근은 OpenVPN 안에서만 가능하다. 공인 IP는 없다.

## 5.2 통제 목록
| 영역 | 통제 | 근거 |
|---|---|---|
| 비밀 관리 | API 키·DB 비밀번호는 macOS Keychain에 두고 `TF_VAR_*` 환경변수로만 전달한다. `*.tfvars`, `*.tfstate`, `*.plan`, kubeconfig, `.env`는 `.gitignore`로 제외한다. | `.gitignore`, `variables.tf` (`sensitive = true`) |
| 정책 강제 | 이름에 key/password/secret/token이 있는 변수는 `sensitive = true`가 아니면 실패하는 Conftest 규칙 | `policy/terraform.rego`, `evidence/static/07-conftest.txt` |
| K8s Secret | `scripts/create-secret.sh`가 환경변수에서 읽어 ssh 표준입력으로 `kubectl create secret`에 전달한다. 파일과 셸 기록에 값이 남지 않는다. | `scripts/create-secret.sh` |
| SSH | cloud-init에서 `ssh_pwauth: false`, 공개키만 등록 | `terraform/stack/templates/*.tftpl` |
| DB 접근 | MySQL은 `10.0.%` 사용자만 허용하고 ufw로 3306을 10.0.0.0/16에만 연다 | `db.cloud-init.tftpl` |
| LB 노출면 | `/actuator/*`는 404, `/nginx_status`는 10.0.0.0/16만 허용 | `lb.cloud-init.tftpl`, 실측: LB 경유 `/actuator/prometheus` 404 |
| 컨테이너 | non-root(uid 10001), `readOnlyRootFilesystem`, capabilities 전부 drop, `allowPrivilegeEscalation: false`, seccomp RuntimeDefault, 서비스 어카운트 토큰 미마운트 | `k8s/app.yaml`, trivy 14건 → 2건 |
| 네트워크 | NetworkPolicy로 앱 포트 8080 수신을 VM 대역과 클러스터 파드 대역에만 허용 | `k8s/app.yaml` |
| 이미지 | 호스트에서 jar 빌드 후 런타임 이미지만 배포, 비밀 포함 여부를 푸시 전 검사 | `app/Dockerfile.runtime` |
| 앱 쿠키 | HMAC 서명 쿠키, 서명 키는 K8s Secret에서 주입, HttpOnly, SameSite=Lax | `ParticipantCookie` |

## 5.3 정적 분석 결과 (`evidence/static/`)
| 도구 | 대상 | 결과 | 조치 |
|---|---|---|---|
| `terraform fmt`, `validate` | `terraform/stack` | 통과 (`01-fmt-validate.txt`) | - |
| TFLint | `terraform/stack` | 지적 0건 (`02-tflint.txt`) | - |
| Trivy config | Terraform | 0건 (`03-trivy-config.txt`) | - |
| Trivy config | `k8s/app.yaml` | **14건 (HIGH 3)** → **2건** (`03a-trivy-before.txt` → `03b-trivy-after.txt`) | securityContext, drop ALL, 읽기 전용 루트, seccomp, non-root |
| Checkov | Terraform | CloudStack 공급자 전용 검사가 없어 결과 없음 (`04-checkov-terraform.txt`) | Trivy와 Conftest로 보완 |
| Checkov | `k8s/app.yaml` | 5건 → **2건** (`05-checkov-k8s.txt` → `05b-checkov-k8s-after.txt`) | 토큰 미마운트, `imagePullPolicy: Always`, NetworkPolicy 추가 |
| Gitleaks | 작업 트리 | 처음 4건: 모두 `.terraform/` 안 공급자 문서의 예시 문자열. 제외 설정 후 **0건** (`06-gitleaks.txt`, `.gitleaks.toml`) | 제외 경로 문서화 |
| Conftest | Terraform 변수, K8s 매니페스트 | 통과, 일부러 깨뜨린 사본은 실패 확인 (`07-conftest.txt`) | `scripts/policy-check.sh` |

**수용한 잔여 지적 (사유)**
| ID | 내용 | 사유 |
|---|---|---|
| KSV-01010 | ConfigMap에 `DB_USERNAME` | 사용자 이름은 비밀이 아니다. 비밀번호는 Secret에 있다. |
| KSV-0125 | 신뢰된 레지스트리가 아님 | 직접 Docker Hub에 공개 게시한 이미지다. 상용에서는 비공개 레지스트리와 서명을 쓴다. |
| CKV_K8S_43 | 이미지가 digest 고정이 아님 | 태그 `0.2.0`은 변경하지 않는다. 상용에서는 digest 고정. |
| CKV_K8S_35 | Secret을 환경변수로 주입 | Spring 설정이 환경변수 기반이다. 파일 마운트는 앱 변경이 필요하다. |

## 5.4 수용한 위험
| 위험 | 내용 | 완화 |
|---|---|---|
| Shared Network | 학생 전원이 같은 L2/L3에 있다. 격리를 직접 만들 수 없다. | ufw, SSH 키 전용, NetworkPolicy, MySQL 계정 대역 제한. 단 LB의 80번 포트는 같은 네트워크 모두에 열려 있다. |
| `--kubelet-insecure-tls` | metrics-server가 kubelet 인증서를 검증하지 않는다. 실습 클러스터의 자체 서명 인증서 때문이다(W12 실습서와 같은 옵션). | 실습 환경 한정. 상용은 인증서를 올바르게 구성. |
| 평문 HTTP | TLS 없이 80번 포트만 쓴다. 쿠키 `Secure` 플래그를 끈 상태다(`APP_COOKIE_SECURE=false`). | 폐쇄망(VPN) 한정. 상용은 TLS 종단과 `Secure` 쿠키. |
| 백업 위치 | 덤프와 binlog가 DB VM 디스크에 있다. | 4.4절의 개선안(다른 곳으로 복사). |

## 5.5 사고 기록: API 키 노출과 대응
- **사건**: 작업 중 키 설정 명령이 담긴 터미널 출력과 키 문자열 하나를 AI 대화창에 붙여넣어 **Solid Cloud API 키와 비밀 키가 대화에 노출**됐다(두 번). 저장소, 캡처, 제출물에는 들어가지 않았다(Gitleaks 0건).
- **대응**: AI가 노출을 즉시 알렸고 이후 키는 Keychain에서 환경변수로만 읽도록 했다. AI는 노출된 값을 인용하거나 사용하지 않았다. 대화 노출분은 **제출 전에 콘솔에서 재발급해 폐기**한다.
- **재발 방지**: 터미널 출력을 AI에게 보여주기 전에 `clear`하고 비밀이 섞일 수 있는 명령은 출력을 걸러 실행한다. Gitleaks와 정책 규칙을 CI에 넣었다(`.github/workflows/ci.yml`).
- **시험 데이터**: 부하 시험 사용자는 `u1`~`u500` 생성 이름이다. 실제 개인정보와 실제 비밀은 보안 증거에 쓰지 않았다.


# 6. AI 활용

## Working rules given to the AI
- Specs first: course handout (grading rubric), W9-W14 lab PDFs, existing sugang-live docs.
- Every Terraform change must pass `terraform fmt`, `validate`, then a human-read `plan` before `apply`.
- apply / destroy / -replace are run by me, in my terminal. Secrets only via env vars and macOS Keychain, never pasted to the AI.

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

## How I checked AI output
fmt/validate, plan read line by line, `kubectl get nodes`, pod logs, `ss -ltn` on the DB, curl through the LB, secret scan of the jar before pushing the image.


# 7. 창의성과 상용화

## 7.1 문제 정의와 차별점
수강신청 연습 도구는 대부분 "혼자 클릭 속도를 연습"하는 수준이다. sugang-live는 **같은 정각에 여러 사람이 정원을 두고 경쟁**하게 만든다. 이 기능이 인프라에는 곧 "정각에 접속이 몰리는 워크로드"다. 서비스의 핵심 가치가 부하 패턴 자체에 있어서, 인프라 설계와 부하 시험이 제품 품질과 직접 연결된다. 이번 과제의 시험 스크립트(`round-spike.js`)는 이 서비스의 실제 행동(닉네임 등록 → 참가 → 대기 → 정각 신청 → 새로고침)을 그대로 따라 한다.

## 7.2 상용화 시나리오
| 항목 | 내용 |
|---|---|
| 고객 | 학과, 학생회, 동아리처럼 한 번에 수십~수백 명을 모아 연습 라운드를 여는 호스트 |
| 사용 패턴 | 시즌(수강신청 직전 1~2주)에 하루 수 회, 라운드당 10분 안팎 |
| 과금 아이디어 | 개인은 무료, 호스트는 이벤트 단위 요금(참가 인원 구간별). 근거는 아래 비용 표 |
| 위험 | 실제 학교 시스템과 혼동(앱 화면에 "실제 수강신청과 무관" 고지), 정원 경쟁 결과의 공정성 시비 |

## 7.3 비용 구조
공개 클라우드 범용 VM 가격대를 어림한 **가정 단가**다. 실제 청구액이 아니다(`docs/operations.md` 4.5절).

| 구성 | 월 비용(가정) | 용도 |
|---|---|---|
| 상시 구성 (컨트롤 1 + 워커 3 + DB 1 + LB 1) | 약 $209 | 항상 켜 둠 |
| 이벤트형 구성 (워커만 하루 2시간) | 약 $104 (워커 $114 → 약 $9) | 워커를 이벤트 때만 켬 |
| 사용자당 (월 1,000명 / 5,000명) | 약 $0.21 / $0.04 | 상시 구성 기준 |

이벤트형은 Terraform의 `worker_count` 변수와 `apply`로 켜고 끄는 방식이다. 클러스터 증감에 약 5분이 걸려 운영 부담이 된다. 이번에 **실측하지 않았다**.

## 7.4 확장 로드맵과 위험
| 단계 | 규모 | 인프라 변경 | 위험 |
|---|---|---|---|
| 현재 | 500명 동시 | 이 보고서의 구성 | 신청 p95가 시험마다 2.9~10.5 s로 흔들림 |
| 1단계 | 1,000명 | LB를 Medium으로, 좌석 카운터를 앱 밖(Redis)으로 분리 | 앱 변경과 일관성 설계 필요 |
| 2단계 | 3,000명 이상 | LB 이중화, DB 읽기 복제본, 노드 증설 | 비용 증가, 고정 IP 공유 방식 필요 |
| 공통 | - | 모니터링(LB 연결 수, 5xx 경보), 백업 외부 복사, TLS | 현재는 미구현 |

## 7.5 AI를 쓴 방식과 한계 (요약)
설계 선택, 코드 작성, 시험 설계, 문서에 AI를 사용했다. 모든 수치는 실행 결과 파일로 확인했고, AI의 잘못 15건을 원인, 발견 방법과 함께 `ai-log.md`에 적었다. 대표 사례: 처음 만든 노드 장애 시험이 장애를 걸지 못하고도 "오류 0"으로 나온 것, NetworkPolicy가 요청의 24%를 조용히 버린 것, 복구 시험이 이벤트를 재생하지 못하고도 성공처럼 보인 것. 세 경우 모두 결과를 믿기 전에 독립된 수치(노드 상태, LB 오류 로그, 행 수 대조)로 검증해서 발견했다.


# 8. 시나리오 대응

## S1. 장애: 오픈 중 앱 파드 / 워커 노드 상실

## 설정과 목표
- 상황: 수강신청 라운드가 진행되는 동안 앱 파드 하나가 죽거나, 워커 노드 하나가 네트워크에서 사라진다. 사용자는 계속 접속 중이다.
- 부하: 초당 150건 고정(`tests/k6/steady.js`, `/api/time`과 `/battle` 절반씩), 180초.
- 목표: 오류율 **< 0.1%**, 복구는 사람 개입 없이 자동.
- 주입 도구: `scripts/chaos-s1.sh pod|node`. 모두 `evidence/s1/`에 원본 저장.

## 타임라인 (파드 삭제, 시각은 시험 시작 기준 상대 초)
| 시각 | 사건 | 관찰 |
|---|---|---|
| t+0 s | 부하 150 req/s 시작 | 정상, p95 약 9 ms |
| t+45 s | `kubectl delete pod` 로 파드 1개 삭제 | 개선 전(파드 1개): 즉시 오류 시작. 개선 후(파드 3개 이상): 오류 없음 |
| t+46 s ~ t+75 s | (개선 전만) LB가 502 반환, 새 파드가 뜨고 readiness를 통과할 때까지 | 약 **31초** 연속 오류 |
| t+76 s | (개선 전만) 새 파드 Ready, 트래픽 복귀 | 이후 정상 |
| t+180 s | 부하 종료 | 집계 |

## 조치 (전후 변경)
| 변경 | 위치 | 효과 |
|---|---|---|
| 앱 replicas 1 → 3, HPA 최소 3 | `k8s/app.yaml` | 파드 하나가 빠져도 나머지가 처리 |
| 노드 분산 (`topologySpreadConstraints`) | `k8s/app.yaml` | 한 노드 상실이 모든 파드를 잃지 않음 |
| PodDisruptionBudget `minAvailable: 2` | `k8s/app.yaml` | 자발적 중단(드레인)에서 최소 2개 유지 |
| LB 패시브 헬스체크 완화: `max_fails 2→5`, `connect_timeout 1s→3s` | `terraform/stack/templates/lb.cloud-init.tftpl` (`terraform apply -replace=cloudstack_instance.lb`, 22초) | 연결 폭주 때 노드 전체가 한꺼번에 "죽음" 처리되는 연쇄 502 방지 (`evidence/05`) |
| LB가 도달 불가 노드를 `proxy_next_upstream`으로 우회 | 기존 설정 | 노드 불통 시 다음 노드로 재시도 |

## 전후 수치

![S1 오류율 비교](../evidence/figures/fig-s1-error.png)

| 구성 | 시험 | 요청 | 실패 | 실패율 | 오류 지속 | 최대 지연 | 근거 |
|---|---|---|---|---|---|---|---|
| **개선 전** (파드 1개, PDB 없음) | 파드 삭제 | 26,986 | 4,412 | **16.34%** | 약 31 s | 2.4 s | `evidence/s1/before-1pod-*` |
| **개선 후** (파드 3~6개, PDB, 분산) | 파드 삭제 | 27,001 | 0 | **0.00%** | 0 s | 871 ms | `evidence/s1/after-3pods-*` |
| 개선 후 | 워커 노드 불통 (NodePort 차단 70초) | 27,001 | 1 | **0.004%** | 단발 1건 | 5 s (1건) | `evidence/s1/2026-12-10-node.*` |

노드 불통 시험에서 LB 로그에 `upstream timed out (connecting)`이 23건 찍혔다. LB가 3초 안에 다음 노드로 재시도해서 사용자 오류는 1건(5초 클라이언트 타임아웃)이었다. 요구사항 오류율 0.1% 미만을 만족한다.

## 무효 처리한 시도 (정직한 기록)
- `systemctl stop containerd kubelet`: 컨테이너가 계속 살아 있어 장애가 아니다. 오류 0건이 나왔지만 시험으로 인정하지 않는다 (`evidence/s1/invalid-containerd-stop-*`).
- iptables `INPUT` 체인 차단: kube-proxy가 PREROUTING에서 먼저 DNAT해 규칙에 걸리지 않았다 (`invalid-input-chain-*`). `raw/PREROUTING` 차단으로 바꿔서 실제 장애가 걸렸다.
- 첫 노드 시험의 오류 313건은 부하 시작 직후 구간(주입 전)에 몰려 있어 장애와 무관하다고 판단했고 워밍업 45초를 두도록 시험을 다시 설계했다.

## 포스트모템
- **영향**: 개선 전에는 파드 1개 상실이 31초 전면 장애로 이어졌다. 수강신청 연습에서는 오픈 시점의 31초가 이벤트 전체에 해당한다.
- **근본 원인**: 초기 구성이 복제본 1개였고, 복제본 사이에 장애를 격리할 설정(분산, PDB)이 없었다. 복구 시간은 JVM 기동과 readiness 통과 시간(약 30초)이 결정했다.
- **잘된 점**: 파드·노드 장애 모두 자동 복구. LB가 장애 노드를 우회해 사용자 오류가 거의 없다.
- **남은 위험 (SPOF)**: 컨트롤 플레인 노드 1개, DB VM 1개, LB VM 1개. 이 셋은 장애 시 수동 복구가 필요하다. DB는 바이너리 로그 PITR로 데이터를 복구할 수 있지만 복구하는 동안 가용성에 공백이 생긴다.
- **재발 방지**: 복제본 3개 이상, 분산, PDB는 매니페스트에 고정했다. `policy/k8s.rego`는 리소스 제한과 non-root를 검사한다. 다음 후보는 DB 복제본 1대 추가와 LB 이중화다. 비용 대비 효과는 보고서에서 비교한다.
- **교훈**: 첫 노드 장애 시험이 "성공"으로 나왔지만 실제로는 장애가 걸리지 않은 시험이었다. 결과를 믿기 전에 장애가 실제로 걸렸는지(노드 상태, LB 오류 로그)를 먼저 확인해야 한다.


## S2. 성장: 참가자 200명 → 500명 (2.5배)

## 설정과 목표
- 상황: 연습 라운드 참가자가 200명에서 500명으로 늘어나고 이들이 같은 정각에 몰린다.
- 부하: `tests/k6/round-spike.js` (`scripts/run-load.sh`). 모든 참가자가 정각에 같은 인기 과목을 신청하고 새로고침을 3회 한다.
- 목표: 오류 **< 0.1%**, 전체 p95 **< 2 s**, 정원 초과 신청 0건.
- 환경: 앱 파드 3개, 워커 3대(Medium), DB 1대(Medium), Nginx LB 1대(Small), k6 부하 생성기 1대(Small).

## 타임라인 (2026-12-10, 원본은 `evidence/k6` 파일명 참조)
| 순서 | 사건 | 결과 |
|---|---|---|
| 1 | 200 VU 기준선 2회 | 실패 0%, p95 435~684 ms, 신청 SUCCESS 63 / FULL 537 (정원 63 일치) |
| 2 | 500 VU 1차 | **실패 6.32%** (808/12,786), p95 632 ms (실패한 요청이 빨리 끝나 낮게 보임) |
| 3 | 원인 조사: 노드 CPU 최대 11%, DB 29%, 부하 생성기 14% | 자원은 여유. k6 로그에 `EOF` 수백 건, LB 로그 401 259건 |
| 4 | 원인 확정: LB Nginx `worker_connections 768`, 파일 한도 1024 | 프록시는 요청당 연결 2개라 동시 약 380명이 한계 |
| 5 | 조치 1: 연결 한도 상향 (`terraform apply -replace=cloudstack_instance.lb`, 22초) | 500 VU 재시험 **실패 0%**, p95 1.94 s |
| 6 | 후속 시험(풀 크기 변경 후) 1차에서 실패 45% | LB 로그 `no live upstreams` 261건 (502 연쇄) |
| 7 | 조치 2: `max_fails 2→5`, `connect_timeout 1s→3s` | 재시험 실패 0% |
| 8 | 추가 시도: Hikari 풀 10→30, 사전 확장(파드 6개), 동시 신청 상한 8 | 효과 입증 못 함 (신청 p95 3~10 s, 시험마다 편차) |

## 조치와 Terraform 변경
- `terraform/stack/templates/lb.cloud-init.tftpl`: `worker_connections 8192`, `worker_rlimit_nofile 65535`, systemd `LimitNOFILE=65535`, `max_fails=5`, `proxy_connect_timeout 3s`.
- 적용: `terraform apply -replace=cloudstack_instance.lb`. cloud-init은 첫 부팅에만 돌아서 user_data 변경만으로는 반영되지 않는다. 계획 출력은 `1 to add, 1 to destroy`, 소요 22초.
- 조치 2는 먼저 LB에서 설정 파일을 직접 고쳐 효과를 확인한 뒤 같은 변경을 템플릿에 반영했다. 직접 수정은 실험용이고 재현은 템플릿이 담당한다. 전체 재생성 시험에서 템플릿만으로 같은 결과가 나오는지 확인한다.

## 전후 수치
| 구성 | VU | 요청 | 실패율 | 전체 p95 | 신청 p95 | 새로고침 p95 | 근거 |
|---|---|---|---|---|---|---|---|
| 기준선 | 200 | 6,609 | 0.00% | 435 ms | 699 ms | 766 ms | `evidence/k6/2026-12-10-r3-200vu-b.json` |
| 성장 후, 개선 전 | 500 | 12,786 | **6.32%** | 632 ms | 1,081 ms | 1,093 ms | `...-r3-500vu.json` |
| 성장 후, 조치 1 | 500 | 14,009 | **0.00%** | 1,944 ms | 2,899 ms | 3,802 ms | `...-r3-500vu-lbfix.json` |
| 조치 1 + 풀 30 (LB 임계값 조정 전) | 500 | 2,253 | 45.01% | - | - | - | `...-r3-500vu-pool30.json` |
| 조치 2 적용 | 500 | 11,521 | **0.00%** | 5,587 ms | 10,462 ms | 5,243 ms | `...-pool30-lbfix2.json` |

해석: 조치 1로 오류는 사라졌고 p95 2 s 목표에 거의 닿았다(1,944 ms). 이후 시험들은 오류 0이지만 지연이 흔들렸다(3.9~5.6 s). 병목이 LB에서 **앱의 한 행 잠금**으로 옮겨갔기 때문이다(`evidence/05` 2항). 파드 수, 풀, 동시 상한을 바꿔도 이 한계를 일관되게 낮추지 못했다. 따라서 p95 < 2 s 목표는 **조치 1 시험에서만 충족**했고 반복 재현은 못 했다. 보고서에는 이 한계를 그대로 적는다.

## 비용과 한계
- 확장은 수평(파드, 노드) 대신 **LB 한도 상향**으로 했고 추가 비용은 0이다(같은 Small VM의 설정 변경).
- 노드를 3→5로 늘리면 vCPU 4개, 메모리 8 GiB가 추가로 필요하다(쿼터 안). 병목이 DB 행 잠금이라 읽기 경로 외에는 이득이 작다. 그래서 노드 증설은 **하지 않기로 결정**했다.
- 측정 상한: 부하 생성기 1 vCPU가 500 VU에서 CPU 65~79%. 500 VU 이상은 이 장비로 측정하지 않았다.

## 포스트모템
- **영향**: 성장 직후 요청의 6% 이상이 실패하고, 닉네임 등록에 실패한 사용자는 이후 신청이 전부 401이 된다.
- **근본 원인**: 프록시 연결 한도가 정각 몰림 패턴을 고려하지 않은 기본값 그대로였다. 자원 사용률(CPU, 메모리)에는 신호가 없었고 클라이언트 오류 로그와 LB 오류 로그에서만 보였다.
- **탐지 교훈**: CPU 대시보드만 보면 "문제 없음"으로 읽힌다. 이 서비스의 첫 신호는 연결 수와 `EOF`/`no live upstreams` 오류다. 모니터링 항목에 LB 연결 수와 5xx를 넣어야 한다.
- **조치의 부작용**: 연결 한도를 올리자 병목이 앱 행 잠금으로 이동해 지연이 늘었다. 병목이 없어지지 않고 이동한다는 것을 확인했다.
- **재발 방지**: LB 설정을 Terraform 템플릿에 고정, 500 VU 시험을 `scripts/run-load.sh`로 반복 가능하게 유지, `worker_connections`와 필요 연결 수를 `docs/requirements.md` 1.4절 산정식으로 문서화.
- **다음 단계 (미실시)**: 한 행 직렬화를 풀려면 과목별 좌석 카운터를 앱 밖(Redis 등)으로 빼거나 접수 큐로 모아 일괄 반영해야 한다. 앱 변경이 필요해 이번 범위에서 제외했다.


# 9. 한계와 향후 과제
| 항목 | 상태 | 다음 단계 |
|---|---|---|
| 좌석 한 행 `UPDATE` 직렬화 | 미해결, 신청 p95 불안정 | 좌석 카운터를 Redis 등으로 분리하거나 접수 큐로 일괄 반영 (앱 변경 필요) |
| 컨트롤 플레인, DB, LB 단일 구성 | 수용 위험 | DB 복제본, LB 이중화 (비용과 고정 IP 공유 방식 필요) |
| 백업이 DB VM 디스크에만 있음 | 미구현 | 덤프를 다른 VM이나 오브젝트 스토리지로 주기 복사, 큰 데이터로 RTO 재측정 |
| 모니터링 | Prometheus/Grafana 미설치, 시험별 CPU 샘플로 대체 | LB 연결 수와 5xx 경보 추가 |
| 부하 생성기 1 vCPU | 500 VU가 측정 상한 | 부하 생성기 증설로 1,000 VU 이상 측정 |
| 반복성 | 500 VU 지연이 시험마다 흔들림 | 같은 조건으로 5회 이상 반복해 분산 보고 |
| 워커 IP 수동 입력 | 공급자 제약 | CloudStack API로 조회하는 스크립트 |
