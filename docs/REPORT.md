# 인프라설계및구축

![단국대학교 교표](../evidence/figures/report-cover-emblem.png)

- **과목명** 인프라설계및구축
- **담당교수** 남재현교수님
- **학과** 컴퓨터공학과
- **학번** 32220018
- **이름** 강대운
- **제출일** 26.12.13


# 인프라 설계 및 구축 최종 과제 보고서

## 0. 요약

정각에 접속이 몰리는 수강신청 연습 서비스를 Solid Cloud에 배포했다. 성능과 확장을 1순위, 가용성을 2순위로 두고 Terraform으로 Kubernetes 4노드, MySQL VM, Nginx LB 2대와 keepalived 가상 IP를 구성했다.

| 시험 | 주요 결과 |
|---|---|
| 부하와 캐시 | 500 VU에서 LB 연결 한도를 높이자 실패율이 6.32%에서 0%로 줄었다. S2에서는 전체 HTTP 요청을 1,100건에서 11,000건으로 늘려도 실패가 0건이었다. 정적 파일 캐시 적용 뒤 24,001건 중 12건만 앱에 도달했다. |
| 장애 | S1에서 파드를 3개 이상으로 늘리고 분산과 PDB를 적용한 뒤, 파드 삭제 시험 실패율이 16.34%에서 0%로 줄었다. LB의 VM 네트워크 단절 시험에서는 백업 LB가 가상 IP를 넘겨받았고 연속 실패 구간은 3.0초였다. |
| 복구 | binlog 연속 전송을 켠 MySQL 정상 중지 시험 3회에서 표식 기준 RPO는 0.000초였다. 중지 완료부터 임시 VM의 `/battle`이 HTTP 200을 반환하기까지 167.7~175.2초가 걸렸다. |

500 VU에서 신청 p95는 시험마다 1.68~10.5초로 달랐다. 좌석 쓰기가 한 행에 몰렸고, 컨트롤 플레인과 DB도 각각 한 대라 장애 시 수동 복구가 필요하다. 주요 장면은 4분 19초 분량의 `docs/demo.mp4`에 담았다.


# 1. 서비스 선택 이유

## 1.1 서비스와 고객
- 서비스: sugang-live. 수강신청 "정각 몰림"을 연습하는 웹 서비스. 호스트가 과목 세트와 오픈 시각을 정하면, 참가자가 같은 시각에 접속해 신청 속도와 정원 경쟁을 연습한다.
- 고객: 수강신청 전에 연습하려는 대학생과 과목 세트를 만들어 공유하는 호스트(학생회, 동아리).
- 실제 수요: 내가 참여한 3인 팀 프로젝트를 컴퓨터공학과 학생회를 통해 신입생에게 배포해 운영하고 있다. 배포 주소는 https://sugang-5de3.onrender.com 이다. Google Analytics 기준 2026년 1월 1일~12월 11일 활성 사용자 4.4천, 새 사용자 4.5천, 이벤트 37만이다(`evidence/customer/ga-users-2026.png`). 일별 그래프에서 신규 사용자와 재방문 사용자는 평소 거의 0이었지만 수강신청 시기인 2월 하순과 8월 중순에는 급증했다. 처음 급증한 날에는 하루 사용자가 1.5천을 넘었다(`evidence/customer/ga-daily-users-2026.png`). 짧은 기간에 사용자가 한꺼번에 몰려 성능과 확장을 1순위로 뒀다. sugang-live는 그 운영 경험으로 새로 만든 앱이고, 운영 서비스는 이 과제의 인프라와 별개로 배포돼 있다. 부하 시험은 과제용으로 배포한 사본에만 걸었다.
- 문제: 실제 수강신청은 정각 한 시점에 접속이 몰리고 평소 트래픽의 수십 배가 몇 초 안에 들어온다. 연습 서비스도 같은 패턴이라 평균 부하로 사이징하면 오픈 순간에 무너진다.
- 이 과제의 범위: 앱은 과제 전에 직접 만들었다. 사용한 Docker Hub 이미지는 `kangdaeun/sugang-live:0.2.0`이다. 이번 과제에서는 인프라를 설계하고 구축한 뒤 성능을 측정하고 시나리오별로 대응했다. 운영 중인 외부 서비스에는 부하를 주지 않았고 이 과제용 환경에 새로 배포한 사본만 시험했다.

![기존 팀 프로젝트의 수강신청 연습 사이트 로그인 화면. 상단에 공식 학사시스템과 무관한 연습용 사이트임을 안내한다.](../evidence/customer/practice-site-login.png)

*기존 팀 프로젝트의 수강신청 연습 사이트 로그인 화면*

아래는 운영 서비스의 Google Analytics 캡처다. 위는 2026년 누적 수치이고, 아래는 일별 신규 사용자와 재방문 사용자 그래프다.

![GA 2026년 누적 사용자](../evidence/customer/ga-users-2026.png)

![GA 일별 신규·재방문 사용자](../evidence/customer/ga-daily-users-2026.png)

## 1.2 우선순위
| 순위 | 축 | 이유 |
|---|---|---|
| 1 | **성능과 확장** | 이 서비스의 가치는 "정각에 몰려도 느려지지 않는 것"이다. 오픈 후 수 초가 전부다. |
| 2 | **가용성** | 라운드는 10분 안팎의 짧은 이벤트다. 그 시간에 장애가 나면 이벤트가 사라진다. 다만 평시 24시간 99.99%는 필요 없다. |
| 후순위 | 보안과 규제, 비용효율 | 개인정보는 닉네임뿐이다. 비용은 학생 계정 쿼터가 상한이라 별도 목표로 두지 않고 비용표만 낸다. |

성능을 위해 노드와 파드를 늘리면 비용과 단일 DB 부하가 커진다. 가용성을 위해 복제본을 늘리면 쓰기가 느려진다. 이 서비스는 신청 쓰기가 한 행에 몰리므로 파드를 늘려도 쓰기 지연이 줄지 않았다(`evidence/05`). 읽기 경로와 연결 수용량을 늘리는 쪽으로 설계했다. 쓰기 직렬화는 이 과제에서 해결하기 어려워 측정한 지연을 그대로 기록했다.

## 1.3 요구 수치
| 항목 | 목표 | 근거 / 측정 방법 |
|---|---|---|
| 동시 참가자 | 500명 오류 없이 처리, 확장 설계 목표 1,000명 | 연습 라운드 규모 가정. 부하 시험 `round-spike.js` 500 VU |
| 오픈 순간 요청률 | 약 1,500 req/s (500명 기준) | 실측: LB 로그에서 오픈 1초 구간 1,509 req/s (`evidence/05`) |
| 오류율 (SLI) | 5xx와 연결 실패 합 **< 0.1%** | k6 `http_req_failed` |
| 지연 (SLI) | 전체 p95 **< 2 s** (신청과 새로고침 포함) | k6 `http_req_duration` |
| 정합성 | 정원 초과 신청 0건, 정원만큼 SUCCESS | k6 `apply_result`: SUCCESS 합이 정원과 일치 |
| 단일 파드 장애 | 사용자 영향 오류 **< 0.1%**, 복구 자동 | 파드 삭제 시험 (`evidence/s1`) |
| 단일 워커 노드 장애 | 오류 **< 0.1%** | 노드 도달 불가 시험 (`evidence/s1`) |
| RPO | **< 1분** (커밋된 쓰기 기준) | binlog 연속 전송을 사용한 Solid Cloud의 MySQL 정상 중지 시험 3회 모두 표식 기준 RPO 0.000 s, 비교한 세 테이블의 행 수 차이 0건(장애 시각과 마지막 커밋 표식의 차이는 2·3회에서 0.104 s, 0.086 s). 주기 동기화(1차 15초, 2차 5초) 때는 각각 신청 18건 유실. VM 강제 종료는 미시험 |
| RTO | DB 장애 후 서비스 복구 **< 10분** | Solid Cloud에서 MySQL 중지 완료부터 임시 VM의 `/battle` HTTP 200까지 주기 동기화 시험 138.4 s와 156.8 s, 실시간 전송 시험 175.2 s, 167.7 s, 175.2 s (VM 생성 포함). MySQL 서비스를 멈춰 장애를 흉내 냈고 DB VM 삭제 시험은 안 함 |

## 1.4 규모 산정
- 500 VU 시험에서는 대기실 상태 조회를 포함해 요청이 14,009건이었다. 500명으로 나누면 한 라운드에서 참가자 1명이 보내는 요청은 약 28개다.
- 오픈 순간 요청률 = 참가자 수 × 3 req/s (실측 1,509 req/s ÷ 500명). 선형으로 보면 1,000명이면 약 3,000 req/s.
- 앱 파드: 파드 1개 CPU 요청 250m, 상한 1 CPU. 읽기 경로(`/api/time`, `/battle`) 600 req/s에서 파드 3~6개가 p95 7 ms, 오류 0 (`evidence/05`).
- DB: 오픈 순간 쓰기는 신청 `UPDATE`가 인기 과목 한 행에 직렬화된다. DB CPU는 25~45%로 여유가 있어도 행 잠금이 한계다(`evidence/05` 2항).
- 프록시는 요청 하나를 처리할 때 클라이언트 측과 업스트림 측에 연결을 각각 하나씩 쓴다. 500명이 동시에 요청하면 연결이 1,000개 이상 필요하다. 초기 Nginx 설정의 768개가 부족해 8,192개로 올렸다. 정각에 요청이 몰리면 연결 한도부터 병목이 된다.
- 부하 생성기: 1 vCPU VM 한 대로 k6를 돌렸을 때 500 VU에서 CPU 사용률이 65~79%에 닿았다. 이 환경에서 실측한 최대 부하는 500 VU다.

## 1.5 범위 밖
- 다중 리전, 서비스 메시, 외부 관리형 DB. 쿼터(vCPU 16, 메모리 32 GiB)와 기간 안에서 얻는 것이 적다.
- Redis 카운터나 큐 기반 접수로 쓰기 경로를 바꾸면 효과를 기대할 수 있다. 앱 로직 수정이 필요한 작업이라 이번 인프라 과제 범위에서는 제외했다.


# 2. 설계 이유

## 2.1 구성도

![구성도. 원본은 docs/diagrams/architecture.drawio](../evidence/figures/fig-architecture.png)

- 모든 VM은 Solid Cloud의 Shared Network `10.0.0.0/16`에 있다. OpenVPN으로 접속하며 공인 IP와 포트포워딩은 쓰지 않는다. 학생들이 같은 망을 쓰고 L2/L3를 직접 격리할 수 없어 방화벽으로 접근 경로를 나눴다. 사용자가 LB 가상 IP의 80번 포트로 접속하면 LB가 워커의 NodePort로 요청을 보낸다. 앱 파드는 워커 주소를 통해 DB의 3306번 포트에 접속한다. DB와 LB의 SSH는 VPN 게이트웨이에서만 열고, DB의 3306번 포트는 워커와 부하 생성기만 접속할 수 있게 했다. 적용 결과와 남은 위험은 7장에 정리했다.
- `terraform/stack`은 K8s 클러스터와 DB, LB, 부하 생성기 VM을 만든다. `terraform/smoke`는 VM 한 대를 재생성하는 시험에 쓴다.
- `k8s/app.yaml`에 Namespace, ConfigMap, Deployment, NodePort Service, HPA, PDB, NetworkPolicy를 정의했다. Secret은 스크립트로 만들고 저장소에는 값이 없다.

## 2.2 요청 흐름

![요청 흐름. 원본은 docs/diagrams/request-flow.drawio](../evidence/figures/fig-request-flow.png)

LB는 `/actuator/*`에 404를 반환한다. 내부 지표는 클러스터 안의 경로로만 수집한다.

## 2.3 배포와 재현 절차

![배포, S1 장애 대응, S2 성장 대응 흐름](../evidence/figures/fig-workflows.png)

1. `terraform apply`로 CKS 클러스터에 노드 4대를 구성하고 DB와 LB용 VM을 만든다. `lb_vip`를 지정하면 LB가 2대 생성된다. 키는 환경변수로 전달하며 cloud-init이 DB에 MySQL, LB에 Nginx를 설치한다.
2. `scripts/bootstrap-kubectl.sh`로 컨트롤 노드의 `cloud` 계정에 kubeconfig와 kubectl을 준비한 뒤 `scripts/create-secret.sh`로 K8s Secret을 만든다. Secret 값은 저장소에 없다.
3. `scripts/deploy.sh`로 `k8s/app.yaml`을 적용한다.
4. `scripts/install-addons.sh`로 metrics-server를 설치한다.
5. `scripts/run-load.sh`로 부하를 걸어 확인한다.

## 2.4 장애 흐름과 대응

- 파드 종료: ReplicaSet이 새 파드를 만들고 나머지 파드가 요청을 받는다. 오류 0%.
- 워커 노드 불통: LB가 연결 타임아웃 3 s 뒤 다음 노드로 재시도한다. 오류 0.004%.
- DB 장애: 부하 생성기 VM에 복사한 덤프와 binlog만으로 임시 DB와 앱을 복구했다. 최신 연속 전송 시험에서 MySQL 정상 중지 완료부터 임시 앱의 `/battle` HTTP 200까지 167.7~175.2초가 걸렸다(5.3절). 전송은 시험 중에만 실행했고, DB VM 장애 시 복구에는 사람의 개입이 필요하다.
- LB VM 1대 장애: 두 번째 LB가 keepalived 가상 IP를 이어받는다. nginx 중지 시험 두 번에서 실패 구간 3.5초와 2.3초, LB VM 네트워크 단절 시험에서 3.0초를 기록했다(5.2절). 단일 LB VM의 Terraform 교체 실측은 22초다.

## 2.5 단일 장애점과 수용 위험
| 구성요소 | 개수 | 장애 영향 | 대응 | 판단 |
|---|---|---|---|---|
| 앱 파드 | 3~6 | 없음 (자동 복구) | HPA, PDB, 분산 | 해결 |
| 워커 노드 | 3 | NodePort 차단 시험에서 27,001건 중 1건 실패 | 노드 분산, LB 우회 | 단일 노드 장애 영향 완화 |
| Nginx LB VM | 2 | nginx 중지 또는 VM 네트워크 단절 시험에서 실패 구간 2.3~3.5초 | keepalived(VRRP) 가상 IP, nginx 상태 검사. 단일 LB VM 교체 실측 22초 | 한 대 장애 시 자동 전환. 두 VM은 같은 네트워크를 쓰고, 가상 IP는 공유 /16에서 미사용 주소를 골라야 한다 |
| DB VM | 1 | 전체 중단. 복구는 수동 | 외부 복사본으로 임시 VM 복구(연속 전송 시험 167.7~175.2초). 상시 전송은 향후 과제 | 수용 (복제본은 쓰기 지연과 비용 증가) |
| 컨트롤 플레인 | 1 | 새 파드 생성과 스케줄 불가, 기존 파드는 계속 처리 | 클러스터 재생성 | 수용 (HA 컨트롤 플레인은 쿼터 초과) |
| Shared Network | 1 | 학생 전체 공유 | ufw, SSH 키, NetworkPolicy | 수용 위험 |

`lb_vip`를 지정하면 Small VM 1대가 추가돼 쿼터 사용량이 12 vCPU / 24 GiB에서 13 vCPU / 26 GiB로 늘어난다. VM 한 대의 장애 대응과 시험 로그는 S1의 LB 장애 전환 기록에 있다(`scenarios/S1-failure.md`).

## 2.6 대안 비교
| 결정 | 선택 | 대안 | 이유 |
|---|---|---|---|
| 워크로드 | Kubernetes(CKS) | VM + Nginx만 | 과목 W11~W14 범위를 쓰고 HPA, 롤링 업데이트, 자기 복구를 실제로 검증할 수 있다. 비용은 컨트롤 노드 1대 추가. |
| 로드밸런서 | Nginx VM | 클러스터 Ingress | LB가 클러스터 밖에 있어 클러스터 장애 때도 오류 응답과 로그를 직접 본다. 연결 한도를 Terraform으로 통제. |
| DB | VM 위 MySQL | 클러스터 안 StatefulSet | 상태를 클러스터 수명과 분리해 클러스터 재생성이 데이터에 닿지 않는다. 디스크 성능이 예측 가능. |
| 확장 방식 | HPA + 노드 수 변수 | 고정 대수 | 정각 몰림은 시점이 알려져 있어 사전 확장도 가능하다(사전 확장은 효과를 입증하지 못함, `evidence/05`). |
| 이미지 | 호스트에서 jar 빌드 후 런타임 이미지만 | 이미지 안에서 Gradle 빌드 | 빌드 시간 단축과 최종 이미지 최소화. |
| 시크릿 | macOS Keychain, 환경변수 `TF_VAR_*`, K8s Secret은 stdin 파이프 | tfvars 파일 | 저장소와 명령 예시에서 비밀 값을 직접 다루지 않도록 했다. |

## 2.7 캐시

정각에 몰리는 읽기 요청 가운데 `/play`는 사용자 쿠키를 읽는다. `/status`와 `/api/time`은 서버 시각을 `no-store` 응답으로 보낸다. 이 경로들은 캐시하지 않고 모든 사용자에게 같은 내용을 보내는 css, js, 이미지 파일만 LB의 Nginx `proxy_cache`로 캐시했다. 설정은 `terraform/stack/templates/lb.cloud-init.tftpl`에 있다.

- 캐시 유효기간은 10분이다. 앱이 `Cache-Control`을 보내지 않아 LB에서 지정했다. 장애나 갱신 중에는 `proxy_cache_use_stale` 설정에 따라 유효기간이 지난 복사본도 응답할 수 있다.
- `proxy_cache_lock`은 같은 파일의 동시 miss를 앱 파드로 가는 요청 1건으로 합친다. 정각에 같은 파일 요청이 한꺼번에 오는 상황을 겨냥했다.
- 응답 헤더 `X-Cache-Status`와 LB 로그의 `cache=`로 HIT와 MISS를 확인한다. `/actuator`는 캐시 규칙보다 먼저 막히도록 `^~`로 우선순위를 줬다.

LB 교체 전후에 `tests/k6/static.js`를 한 번씩 실행했다. 정적 파일 13종에 초당 400건씩 60초 동안 요청했다. 교체는 `terraform apply -replace=cloudstack_instance.lb`로 했다.

| 지표 | 캐시 없음 | 캐시 있음 |
|---|---:|---:|
| 요청 / 실패 | 24,001 / 0 | 24,001 / 0 |
| 앱 파드까지 간 요청 | 24,001 | 12 |
| 캐시 HIT / MISS | 해당 없음 | 23,989 / 12 (HIT 99.95%) |
| 전체 p95 / 평균 | 8.0 ms / 5.1 ms | 4.2 ms / 2.1 ms |
| 앱 파드 CPU 합계 (5초 간격 14회, 평균 / 최대) | 701m / 2,303m | 16m / 18m |
| 앱 파드 수 | 3~5 (HPA가 늘림) | 3 |

캐시가 없을 때는 요청 전부가 앱 파드에 닿았고 HPA가 파드를 5개까지 늘렸다. 캐시를 켠 시험에서는 MISS 12건이 파드에 도달했다. 지연은 8.0 ms에서 4.2 ms로 줄었고 효과는 파드 CPU와 파드 수에 크게 나타났다.

캐시 시험은 정적 파일을 대상으로 했다. 실제 라운드의 효과는 브라우저가 내려받는 정적 파일의 비중에 달려 있다. 500 VU 신청 시험(`round-spike.js`)은 신청 화면과 API를 호출하며 정적 파일은 요청하지 않는다. 원본은 `evidence/k6/2026-12-10-static-nocache.*`와 `2026-12-10-static-cache.*`에 있다.

첫 LB 교체 뒤 nginx가 뜨지 않았다. Ubuntu 패키지에 `/var/cache/nginx`가 없고 nginx는 경로의 마지막 단계만 만들기 때문이다. 템플릿에 `mkdir -p /var/cache/nginx`를 넣었다. 다시 교체하는 데는 33초가 걸렸다. 원인과 조치는 AI 사용 기록 16번에 있다.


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

LB 1대 구성을 대상으로 전체 재생성을 시험했다. 2026-12-10에 destroy를 시작한 뒤 apply를 거쳐 서비스가 응답할 때까지 시간을 쟀다. 측정 기록은 `evidence/rebuild/`와 `evidence/k6/2026-12-10-rebuild-*`에 있다.

| 단계 | 소요 | 결과 |
|---|---|---|
| `terraform destroy` | 1 m 24 s | 5개 리소스(클러스터, DB, LB, loadgen, 키 쌍) 삭제 |
| `terraform apply` (빈 상태에서) | 4 m 53 s | 5개 생성: loadgen 37 s, DB 46 s, CKS 4 m 31 s, LB 21 s(클러스터 뒤) |
| `scripts/bootstrap-kubectl.sh` | 수 초 | 컨트롤 노드 cloud 계정에 kubeconfig와 kubectl 준비 |
| `scripts/install-addons.sh` | 35 s | metrics-server 기동 |
| `scripts/create-secret.sh` + `scripts/deploy.sh` | 수 분(롤아웃 3/3 완료) | 앱 파드 3개 Ready |
| k6 50 VU 스모크 | 오류 0%, p95 311 ms | 1,209 요청 |
| k6 200 VU | 오류 0%, p95 389 ms | 6,655 요청 (재생성 전 200 VU: 오류 0%, p95 435~684 ms) |

- destroy 시작부터 서비스 200 응답까지 약 11~12분이 걸렸다. 사람이 명령을 입력한 시간도 포함했다.
- VM 4대의 IP가 재생성 후에도 같았다(DB 10.0.10.27, LB 10.0.11.209, loadgen 10.0.10.74, 컨트롤 10.0.11.30, 워커 .124/.135/.169). 그래서 `worker_ips` 변수를 다시 채울 필요가 없었다. 이 일치는 이번 실측에서만 확인했으며 보장되지 않는다.
- LB 템플릿만으로 `max_fails=5`, `proxy_connect_timeout 3s`, `worker_connections 8192`가 적용됐다(`/etc/nginx/conf.d/sgl.conf`, `nginx.conf`에서 확인). 이전에 서버에서 직접 고친 설정이 코드와 일치함을 확인했다.
- 발견한 재현 공백: 새 CKS 컨트롤 노드에는 cloud 계정의 kubeconfig와 kubectl 경로가 없다. 이전엔 수동으로 했던 단계를 `scripts/bootstrap-kubectl.sh`로 코드화했다.
- 이전 LB 교체 때처럼 cloud-init 상태는 `error`였다. nginx는 패키지 설치 직후 설정이 들어가기 전에 한 번 기동에 실패했다. 설정을 적용한 뒤에는 active 상태로 요청을 처리했다.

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


# 4. 부하 시험

시험 수치의 원본은 모두 `evidence/`에 있다.

## 4.1 기준선과 500명 시험

![부하 시험별 p95 응답시간. 오류가 난 두 번(빨간색 6.3%, 45%)은 LB 연결 한도와 `max_fails` 설정 때문이었다.](../evidence/figures/fig-load-p95.png)

| 시험 | VU | 요청 | 실패율 | 전체 p95 | 신청 p95 | SUCCESS | SLO |
|---|---|---|---|---|---|---|---|
| 기준선 | 200 | 6,609 | 0.00% | 435 ms | 699 ms | 63 | 충족 |
| 성장 전(LB 기본값) | 500 | 12,786 | 6.32% | 632 ms | 1,081 ms | 87 | **오류 위반** |
| LB 한도 조치 후 | 500 | 14,009 | 0.00% | 1,944 ms | 2,899 ms | 153 | 충족 |
| 이후 반복 시험 3회 | 500 | 11,521~16,009 | 0.00% | 3.85~5.59 s | 4.6~10.5 s | 153 | **지연 위반** |
| S2 재측정 기준선 | 50 | 1,709 | 0.00% | 103 ms | 529 ms | 18 | 충족 |
| S2 재측정 성장 | 500 | 16,509 | 0.00% | 830 ms | 2.39 s | 153 | 충족 |
| S2 고정 요청 수 | 50 | 1,100 | 0.00% | 120 ms | 134 ms | 18 | 충족 |
| S2 고정 요청 수 | 500 | 11,000 | 0.00% | 907 ms | 1.68 s | 153 | 충족 |

- 오류 없이 끝난 반복 시험에서 정원을 넘는 신청은 없었다. 신청 성공은 200명 시험에서 63건, 500명 시험에서 153건이었다. 오류율이 약 6%였던 첫 500명 시험에서는 닉네임 등록이 끊긴 사용자가 신청하지 못해 성공이 87건에 그쳤다.
- 500명 시험에서 오픈 직후 1초 동안 처리량은 1,509 req/s로 가장 높았다. 오류 없이 처리한 최대 규모는 500 VU다.
- LB 연결 한도 문제는 해결했다. 좌석 한 행의 `UPDATE` 직렬화는 여전히 병목이며, 이를 해소하려면 앱을 바꿔야 한다. 근거와 시험 목록은 `evidence/04`와 `evidence/05`에 있다.
- 500 VU에서 신청 p95는 시험에 따라 1.68~10.5초로 달라졌다. 전체 p95도 500 VU 시험 조건에 따라 2초 미만인 경우와 넘긴 경우가 있었다.

읽기 처리량은 `tests/k6/steady.js`로 측정했다.

| 요청률 | 실패 | p95 |
|---|---|---|
| 300 req/s | 0 / 18,001 | 9.5 ms |
| 600 req/s | 0 / 36,001 | 7.1 ms |

## 4.2 시나리오 S2: 성장 대응

### 설정과 목표

참가자가 정각에 50명에서 500명으로 늘어난 상황이다. 닉네임 등록과 라운드 참가에는 리다이렉트를 포함해 각각 요청 2회가 들어간다. 참가자 한 명은 이어서 서버 시각을 1회, 대기실을 10회 조회하고 신청 화면에 1회 들어간다. 신청을 3회 하고 3회 새로고침한다. 각 참가자의 요청 수는 **22건**이다. 대기실 조회는 5초 간격으로 배치하고 슬롯 안에서 요청 시점을 분산했다.

준비 실행에서 라운드를 만들고 측정 실행에는 그 라운드 정보만 넘겼다. k6 기준값으로 부하 실행의 원본 `http_reqs`가 VU당 22건인지 확인했다. 반복 횟수와 신청 건수도 각각 VU 수와 VU 수의 세 배인지 검증했다. 목표는 HTTP 실패율 0.1% 미만, 전체 p95 2초 미만, 정원 초과 0건이다.

같은 Solid Cloud 스택에서 라운드를 나눠 순서대로 측정했다. 두 시험 모두 시작 전에 앱 파드 3개가 준비됐다. 관측한 최대 파드 수는 50 VU에서 3개, 500 VU에서도 3개였다. HPA 설정 범위는 3~6개였다. 워커 3대, DB 1대, Nginx LB 1대, 1 vCPU 부하 생성기 1대의 설정은 두 시험 사이에 바꾸지 않았다.

### 타임라인

초기 병목 분석의 `T+00:00`은 첫 500 VU 시험의 첫 CPU 표본 시각이다. 비교 시험은 실행마다 부하 시작을 `T+00:00`으로 잡고 종료까지의 시간을 적었다.

| 시험 | 상대시각 | 사건과 관찰 |
|---|---|---|
| 초기 병목 분석 | `T+00:00` | 초기 LB 설정으로 500 VU. 808/12,786건 실패(6.32%). 클라이언트 `EOF`와 LB 로그, 연결 한도를 대조 |
| 초기 병목 분석 | `T+26:12` | LB 연결·파일 한도를 높인 뒤 500 VU 재시험. 실패 0%, 전체 p95 1.94초 |
| 초기 병목 분석 | `T+33:57` → `T+34:38` | 풀 변경 시험에서 연쇄 502 발생. `max_fails`와 연결 타임아웃 조정 후 재시험, 실패 0%, 전체 p95 5.59초 |
| 최종 LB 설정, 50 VU | `T+00:00`~`T+02:02` | 1,709건, 실패 0건 |
| 최종 LB 설정, 500 VU | `T+00:00`~`T+02:03` | 같은 설정으로 16,509건, 실패 0건, 전체 p95 830 ms |
| 요청 수 고정, 50 VU | `T+00:00`~`T+02:27` | 1,100건, 실패 0건 |
| 요청 수 고정, 500 VU | `T+00:00`~`T+03:03` | 같은 설정으로 11,000건, 실패 0건, 전체 p95 907 ms |

초기 병목 분석의 시각은 `evidence/k6/*r3-500vu*.cpu.txt`의 각 실행 첫 표본에서 구했다. 비교 시험의 시작과 종료는 `evidence/k6/2026-12-10-s2-paired.timeline.txt`와 `evidence/k6/2026-12-10-s2-exact.timeline.txt`에 있다.

### 조치와 Terraform 변경

- `terraform/stack/templates/lb.cloud-init.tftpl`에 `worker_connections 8192`, `worker_rlimit_nofile 65535`, systemd `LimitNOFILE=65535`, `max_fails=5`, `proxy_connect_timeout 3s`를 반영했다.
- LB에 cloud-init 설정을 다시 적용할 때는 `terraform apply -replace=cloudstack_instance.lb`를 사용했다. 초기 연결 한도 조치 때 LB 재생성은 22초가 걸렸다. `evidence/rebuild/`의 전체 스택 재생성 기록에서도 최종 설정을 확인했다.
- Hikari 풀 확대, 파드 사전 확장, 동시 신청 상한도 앞선 시험에서 시도했다. 반복 시험마다 편차가 커 지연 감소 효과를 확인하기 어려웠다. 시험 기록은 `evidence/05-load-tuning.md`에 있다.

### 500 VU에서 LB 연결 한도 조정 전후

| 지표 | 조치 전 (`r3-500vu`) | 조치 후 (`r3-500vu-lbfix`) |
|---|---:|---:|
| 전체 HTTP 요청 | 12,786 | 14,009 |
| HTTP 실패 | 808건 (6.32%) | 0건 (0.00%) |
| 전체 p95 | 632 ms | 1.94 s |

조치 전에는 거부된 연결이 바로 끝났고, 조치 뒤에는 처리 대기 시간도 집계됐다. 라운드 시작 시각에 따라 대기실 조회 수도 달라 같은 조건의 지연 비교가 어렵다. 조치 효과는 실패율로 판단했다. 원본은 `evidence/k6/2026-12-10-r3-500vu.json`과 `2026-12-10-r3-500vu-lbfix.json`에 있다.

HPA는 파드 3~6개로 설정했다. 두 시험에서 관측한 최대치는 3개였다. 500 VU에서 DB CPU 피크는 33%였다. 신청 지연의 주요 병목은 좌석 행 잠금으로 파악했다. 이 시험에서는 워커를 늘리지 않아 증설 효과를 확인하지 못했다.

### 전체 HTTP 요청을 10배로 고정한 실측

| 지표 | 50 VU | 500 VU |
|---|---:|---:|
| 완료한 참가자 반복 | 50 | 500 |
| 전체 HTTP 요청 | **1,100** | **11,000** |
| HTTP 실패 | 0 (0.00%) | 0 (0.00%) |
| 정각 신청 요청 | 150 | 1,500 |
| 전체 p95 | 120 ms | 907 ms |
| 신청 p95 | 134 ms | 1.68 s |
| 새로고침 p95 | 88 ms | 1.22 s |
| 신청 결과 SUCCESS / FULL | 18 / 132 | 153 / 1,347 |
| DB / 부하 생성기 CPU 피크 | 2% / 4% | 33% / 20% |

참가자, 정각 신청, **전체 HTTP 요청이 각각 10배**였다. DB에서 세 과목의 정원 합계와 실제 신청 수를 대조했다. 두 시험에서 각각 18건과 153건으로 정원과 일치했다. 이전 시험에서는 대기실 조회 횟수가 라운드 시작 시각에 따라 달라 전체 요청이 9.66배였다. 이번에는 참가자당 요청 수를 고정했다. 요청 조건이 달라 이전 시험과의 지연 차이를 설정 개선 효과로 해석하기 어렵다.

원본은 `evidence/k6/2026-12-10-s2-exact-50vu.json`, `evidence/k6/2026-12-10-s2-exact-500vu.json`, `evidence/k6/2026-12-10-s2-exact.seats.txt`에 있다.

### 비용과 포스트모템

- 기존 LB에서 연결 한도를 조정해 500 VU 오류를 줄였다. 같은 Small VM을 사용해 추가 VM 비용은 0이다. 상용 환경의 월 비용 추정은 보고서 8.3절에 정리했다.
- 초기 장애는 Nginx 연결과 파일 한도가 정각에 몰린 요청을 감당하지 못해 발생했다. 후속 장애에서는 `no live upstreams`가 연쇄 502로 이어졌다. CPU만으로는 연결 오류를 찾기 어려워 부하 시험에서 클라이언트 실패와 LB 로그를 함께 확인했다.
- 재발 방지를 위해 연결 한도와 업스트림 설정을 Terraform 템플릿에 고정했다. 운영 시에는 LB 연결 수와 5xx 경보를 추가할 계획이다.
- 연결 한도를 조정한 뒤에도 인기 과목의 한 행에 쓰기가 몰려 신청 지연이 커졌다. 사전 확장만으로 줄이기 어려웠다. 신청 지연을 안정화하려면 접수 큐나 좌석 카운터 구조를 바꿔 재시험해야 한다.


# 5. 장애 시험

## 5.1 결과 요약

파드를 3개 이상 둔 뒤 파드 삭제 시험에서 실패는 0건이었다. 워커 한 대를 차단했을 때는 27,001건 중 1건이 실패했다. 전후 수치와 LB 전환 타임라인은 `scenarios/S1-failure.md`에 있다.

## 5.2 시나리오 S1: 장애 (파드와 워커 노드 상실)

### 설정과 목표
- 사용자가 접속 중인 수강신청 라운드에서 앱 파드 하나를 잃거나 워커 노드 하나가 네트워크에서 사라지는 상황을 재현한다.
- `tests/k6/steady.js`로 180초 동안 초당 150건을 보낸다. `/api/time`과 `/battle`에 절반씩 나눈다.
- 목표는 오류율 0.1% 미만과 사람 개입 없는 자동 복구다.
- `scripts/chaos-s1.sh pod|node`로 장애를 주입한다. 시험 원본은 모두 `evidence/s1/`에 있다.

### 파드 삭제와 워커 노드 불통 타임라인

각 시험에서 부하를 시작한 순간을 `T+00:00`으로 잡았다.

| 시험 | 상대시각 | 사건과 관찰 |
|---|---|---|
| 공통 | `T+00:00` | 시험별로 150 req/s 부하 시작. 파드 시험의 초반 p95 약 9 ms |
| 파드 삭제, 개선 전·후 | `T+00:45` | 파드 1개 삭제. 개선 전에는 오류가 시작됐고 개선 후에는 오류 0건 |
| 파드 삭제, 개선 전 | 약 `T+01:16` | 새 파드 Ready, 트래픽 복귀. LB 502 오류는 약 **31초** 지속 |
| 워커 노드 불통 | `T+00:45` → `T+01:55` | 워커 한 대의 NodePort를 70초 동안 차단. LB가 다른 노드로 재시도 |
| 공통 | `T+03:00` | 부하 종료 후 집계 |

### 적용한 변경
| 변경 | 위치 | 효과 |
|---|---|---|
| 앱 replicas 1 → 3, HPA 최소 3 | `k8s/app.yaml` | 파드 하나가 빠져도 나머지가 처리 |
| 노드 분산 (`topologySpreadConstraints`) | `k8s/app.yaml` | 한 노드 상실이 모든 파드를 잃지 않음 |
| PodDisruptionBudget `minAvailable: 2` | `k8s/app.yaml` | 자발적 중단(드레인)에서 최소 2개 유지 |
| LB 패시브 헬스체크 완화: `max_fails 2→5`, `connect_timeout 1s→3s` | `terraform/stack/templates/lb.cloud-init.tftpl` (`terraform apply -replace=cloudstack_instance.lb`, 22초) | 연결 폭주 때 노드 전체가 한꺼번에 "죽음" 처리되는 연쇄 502 방지 (`evidence/05`) |
| LB가 도달 불가 노드를 `proxy_next_upstream`으로 우회 | 기존 설정 | 노드 불통 시 다음 노드로 재시도 |

### 전후 수치

![S1 오류율 비교](../evidence/figures/fig-s1-error.png)

| 구성 | 시험 | 요청 | 실패 | 실패율 | 오류 지속 | 최대 지연 | 근거 |
|---|---|---|---|---|---|---|---|
| **개선 전** (파드 1개, PDB 없음) | 파드 삭제 | 26,986 | 4,412 | **16.34%** | 약 31 s | 2.4 s | `evidence/s1/before-1pod-*` |
| **개선 후** (파드 3~6개, PDB, 분산) | 파드 삭제 | 27,001 | 0 | **0.00%** | 0 s | 871 ms | `evidence/s1/after-3pods-*` |
| 개선 후 | 워커 노드 불통 (NodePort 차단 70초) | 27,001 | 1 | **0.004%** | 단발 1건 | 5 s (1건) | `evidence/s1/2026-12-10-node.*` |

노드 불통 시험에서 LB 로그에 `upstream timed out (connecting)`이 23건 남았다. LB가 3초 안에 다음 노드로 재시도해 사용자가 겪은 오류는 5초 클라이언트 타임아웃 1건이었다. 오류율은 목표인 0.1% 미만이었다.

### 무효 처리한 시도
- `systemctl stop containerd kubelet`: 컨테이너가 계속 살아 있어 장애가 아니다. 오류 0건이 나왔지만 시험으로 인정하지 않는다 (`evidence/s1/invalid-containerd-stop-*`).
- iptables `INPUT` 체인 차단: kube-proxy가 PREROUTING에서 먼저 DNAT해 규칙에 걸리지 않았다 (`invalid-input-chain-*`). `raw/PREROUTING` 차단으로 바꿔서 실제 장애가 걸렸다.
- 첫 노드 시험의 오류 313건은 부하를 시작한 직후부터 장애 주입 전까지 몰려 있었다. 주입한 장애와 무관하다고 판단해 워밍업 45초를 두고 시험을 다시 설계했다.

### S1 이후 추가 대응: LB 장애

S1 시험 당시에는 LB가 1대여서 멈추면 서비스 전체가 중단됐다. 파드와 노드 시험을 마친 뒤 오픈 중 LB 장애를 따로 시험했다. 가상 IP를 가진 LB의 nginx 프로세스를 2회 중지하고 그 LB VM의 네트워크 인터페이스를 1회 차단했다.

| 항목 | 전 (LB 1대) | 후 (LB 2대, keepalived 가상 IP) |
|---|---|---|
| 장애 시 동작 | 서비스 전체 중단. 사람이 `terraform apply -replace=cloudstack_instance.lb` 실행 | 백업 LB가 가상 IP를 자동으로 이어받음 |
| 복구 시간 | LB VM 생성 22 s(Terraform 기준, `docs/build.md`). 감지, 명령, nginx 기동 시간은 미측정 | 연속 실패 구간 3.5 s(1차), 2.3 s(2차), VM 네트워크 단절 3.0 s |
| 시험 중 요청 실패 | 시험하지 않음 | 595건 중 38건, 628건 중 25건, 619건 중 4건 (원인 미확인 단발 실패 6건 포함) |
| 추가 비용 | 없음 | Small VM 1대, AWS 비교 월 $12 |

두 번째 LB는 `terraform/stack/lb.tf`에 추가했다. `variables.tf`에 정의한 `lb_vip`에 값이 있을 때만 만든다. `templates/lb.cloud-init.tftpl`에는 keepalived의 VRRP ID 187과 우선순위 150, 100을 설정했다. nginx 상태는 `systemctl is-active nginx`로 검사한다. 적용 전 `plan`에서는 LB 자원만 추가 2건, 삭제 1건으로 잡힌 것을 확인했다.

첫 배포에서는 두 LB가 nginx를 띄웠지만 VIP를 갖지 못했다. keepalived 로그에서 `pidof` 검사 실패를 확인하고 검사 명령을 고쳐 재생성했다. 네트워크 단절 예비 시험에서는 연속 타임아웃을 단발 실패로 분류한 집계 오류를 발견해 수정하고 재시험했다(`ai-log.md` 17·24번).

각 시험에서 HTTP 탐침을 시작한 시각을 `T+00:00`으로 잡았다.

| 시험 | 상대시각 | 사건과 관찰 |
|---|---|---|
| nginx 중지 1차 | `T+00:10.6` → `T+00:40.8` | nginx 중지 후 실패 구간 3.5초, 이후 원래 LB의 nginx 재시작 |
| nginx 중지 2차 | `T+00:10.6` → `T+00:25` → `T+00:40.5` | nginx 중지 후 실패 구간 2.3초, 백업 LB의 VIP 소유 확인, 원래 LB의 nginx 재시작 |
| VM 네트워크 단절 | 약 `T+00:11.9` | VIP를 가진 LB의 `ens3`를 30초 동안 내림 |
| VM 네트워크 단절 | `T+00:13.1`~`T+00:16.1` | 요청 3건이 실패 구간 3.0초에 포함됨 |
| VM 네트워크 단절 | `T+00:25` | 백업 LB의 VIP 소유 확인 |
| VM 네트워크 단절 | 약 `T+00:42` | 타이머가 인터페이스를 다시 올림. 시험이 끝날 때 원래 LB가 VIP를 가진 상태를 확인 |

시험한 장애는 nginx 프로세스 중지와 VM 네트워크 단절이다. 복구 여부는 가상 IP의 정적 파일 `/app.css` 응답으로 판정했다. VM 전원 차단과 전환 중 페이지 및 API 요청의 오류율은 측정하지 않았다. 두 LB는 같은 네트워크에 있다. 공유 /16에서 사용 중이 아닌 주소를 직접 골라 가상 IP로 쓰므로 다른 학생 VM과 충돌할 수 있다. 원본은 `evidence/failover/2026-12-11-1401-lb-failover.txt`, `2026-12-11-1412-lb-failover.txt`, `2026-12-11-1720-lb-failover-link.txt`에서 볼 수 있다. 측정에는 `scripts/lb-failover-test.sh`를 썼다.

### 포스트모템
- 복제본이 하나라 파드가 사라지면 요청을 받을 인스턴스가 없었다. JVM이 뜨고 readiness를 통과할 때까지 약 30초가 걸렸다. 복제본 3개 이상과 노드 분산, PDB를 매니페스트에 고정했다.
- 단일 DB와 컨트롤 플레인 장애는 별도 복구가 필요하다. DB 외부 복사본으로 복구한 결과는 5.3절에 있다.
- 첫 노드 장애 시험은 장애가 발생하지 않은 상태에서 "성공"으로 나왔다. 시험 결과를 판단하기 전에 노드 상태와 LB 오류 로그를 보고 장애가 실제로 발생했는지 확인해야 한다.

## 5.3 백업과 시점 복구
`mysqldump --single-transaction --source-data`로 받은 전체 덤프를 복원한 뒤 바이너리 로그를 재생해 지정 시점으로 돌아간다. 바이너리 로그는 ROW 형식으로 7일간 보관한다. 운영 DB는 그대로 두고 `sugang_pitr` 복사본에 복구해 비교한다.

| 항목 | 값 |
|---|---|
| 전체 백업 시간 | 0.10 s (덤프 71.5 KB) |
| 사고 시각 T_bad의 실제 행 수 (application / participant) | 951 / 3,295 |
| 복구 후 행 수 | **951 / 3,295 (일치)** |
| 덤프 복구 시간 | 1.06 s |
| **PITR 실행 시간** (덤프 복구 + binlog 재생) | **1.5 s** |
| **데이터 복구 확인** | 사고 시점과 비교한 두 테이블의 행 수 차이 0 |

- 1.5초는 71.5KB 덤프를 같은 VM에서 복구한 시간이다. 이 시험의 타이머에는 장애 탐지, VM 재생성, 애플리케이션 연결 전환, 서비스 응답 확인이 포함되지 않는다.
- 두 테이블의 행 수를 비교했다. 각 행의 내용이나 커밋 전체는 대조하지 않았다.
- 위 시험은 같은 VM 안에서 했다. 디스크를 잃으면 원본과 백업을 함께 잃으므로 외부 복사본을 쓰는 복구 시험도 따로 진행했다.
- `--database` 필터가 이름 변경 뒤에 적용돼 첫 두 번은 복구가 불완전했다. 행 수를 대조해 이 문제를 발견했으며, 과정은 AI 사용 기록 15번에 남겼다.

### Solid Cloud 외부 백업과 복구 VM

Solid Cloud에서 `scripts/offsite-restore-drill.sh`로 시험했다. 약 33KB의 DB 덤프와 binlog를 부하 생성기 VM에 복사한 뒤 50 VU 쓰기 부하를 걸면서 binlog를 주기적으로 동기화했다. MySQL을 멈춘 뒤 부하 생성기의 복사본만으로 DB와 앱을 복구했다. 복구에는 `terraform/restore`가 만든 임시 Medium VM 한 대를 썼다. RTO는 MySQL 중지 명령이 끝난 뒤 임시 VM의 `/battle`이 HTTP 200을 반환할 때까지 쟀다. 이 페이지는 DB 조회 없이 열린다. 기존 VIP에서 신청이 다시 가능해질 때까지 걸린 시간은 별도로 재지 않았다.

| 지표 | 1차 (동기화 15초) | 2차 (동기화 5초) |
|---|---:|---:|
| MySQL 중지 완료부터 임시 VM의 `/battle` HTTP 200까지 (RTO, VM 생성 포함) | 156.8 s | 138.4 s |
| 임시 VM 생성 (`terraform apply`) | 21.9 s | 22.1 s |
| VM 준비와 cloud-init 완료 (장애 시점부터) | 142.5 s | 126.4 s |
| 덤프와 binlog 복구 | 5.2 s | 5.2 s |
| 마지막 성공 동기화 시작부터 장애까지 (RPO 추정) | 미측정 | 6 s (1회 관측) |
| `live_application` 행 수 (장애 시점 / 복구 후) | 459 / 441 | 477 / 459 |
| `live_participant` 행 수 (장애 시점 / 복구 후) | 1,458 / 1,458 | 1,509 / 1,509 |
| 유실 | 신청 18건 | 신청 18건 |

두 시험 모두 신청 18건이 유실됐다. 2차 시험 뒤 원본 DB 조회에서 유실된 신청 행 18건이 장애 약 5초 전에 기록됐음을 확인했다(`evidence/backup/2026-12-10-offsite-restore-analysis.txt`). 당시 스크립트가 출력한 1차 시험의 80초와 2차 시험의 82초는 복사본의 마지막 binlog 이벤트에서 장애까지 걸린 시간이다. 이 값에는 라운드 시작 전 대기 시간도 포함된다.

2차 시험에서 마지막 성공 동기화 시작부터 장애까지 **6초를 한 번 관측**했다. 5초 주기로 동기화한 이 시험의 RPO 추정치다. 1분 미만 목표를 반복해서 달성할 수 있는지는 확인하지 않았다. 1차 시험에는 성공 동기화 시각 기록이 없다.

RTO에서 MySQL을 중지하는 데 걸린 시간과 장애 감지 시간은 제외했다.

DB VM은 그대로 두고 MySQL 서비스만 멈췄다. 외부 복사는 시험 스크립트가 맡았으며 상시 예약 작업은 없다. 시험에 쓴 덤프는 33KB로 작았고 데이터 확인은 행 수 대조까지 진행했다. 원본 기록은 `evidence/backup/2026-12-10-offsite-restore-run1.txt`, `-run2.txt`, `-analysis.txt`에 있다.

#### 조치: binlog 실시간 전송으로 바꾼 뒤 3회 재시험

유실 18건의 원인은 복사 방식이었다. 5초마다 binlog를 묶어 보내면 마지막 동기화가 시작된 뒤 커밋된 쓰기는 그 복사본에 들어가지 않는다. 그래서 부하 생성기가 `mysqlbinlog --read-from-remote-server --raw --stop-never`로 DB의 binlog를 실시간으로 받게 바꿨다. 커밋이 생길 때마다 바로 복사된다. 시험마다 무작위 비밀번호로 복제 전용 계정을 만들고 `REPLICATION SLAVE` 권한을 부여한다. 이 계정은 부하 생성기 주소에서만 접속할 수 있고 시험이 끝나면 지운다. DB 방화벽은 3306을 워커와 부하 생성기에만 열어 둔다.

검증 방법도 바꿨다. 이전에는 k6가 끝난 뒤 장애를 걸었기 때문에 장애 시점에는 쓰기가 없었다. 이번에는 DB VM에서 0.1초마다 표식 행(`drill_marker`)을 넣는 쓰기를 장애 직전까지 돌렸다. 장애 시점의 정답은 복구가 끝난 뒤 원본 MySQL을 다시 켜서 셌다. 원본 디스크에는 중지 전에 커밋된 행만 남기 때문이다. RPO는 원본에 마지막으로 커밋된 표식 행 시각에서 복구본의 마지막 표식 행 시각을 뺀 값이다.

| 지표 | 1회 (16:28) | 2회 (16:35) | 3회 (16:40) |
|---|---:|---:|---:|
| MySQL 중지 완료부터 임시 VM의 `/battle` HTTP 200까지 (RTO, VM 생성 포함) | 175.2 s | 167.7 s | 175.2 s |
| 임시 VM 생성 (`terraform apply`) | 37.1 s | 29.1 s | 21.9 s |
| 덤프와 binlog 복구 | 9.7 s | 11.4 s | 11.9 s |
| 표식 기준 RPO (MySQL 정상 중지 시험) | 0.000 s | 0.000 s | 0.000 s |
| 장애 시각 − 원본 마지막 커밋 표식 | 기록 형식 다름 | 0.104 s | 0.086 s |
| `live_application` (원본 / 복구) | 531 / 531 | 549 / 549 | 567 / 567 |
| `live_participant` (원본 / 복구) | 1,662 / 1,662 | 1,713 / 1,713 | 1,764 / 1,764 |
| `drill_marker` (원본 / 복구) | 911 / 911 | 1,638 / 1,638 | 2,330 / 2,330 |
| 유실 (세 테이블 행 수 기준) | 0건 | 0건 | 0건 |
| 같은 시험의 k6 쓰기 부하 실패 | 0 / 1,659 | 0 / 1,459 | 0 / 1,309 |

MySQL 정상 중지 시험 3회에서 세 테이블의 행 수가 모두 일치했다. 복구본에 원본의 마지막 커밋 표식까지 있는 것도 확인했다. 표식 기준 RPO는 세 번 모두 0.000초로 1분 미만 목표를 만족했다. 장애 시각과 마지막 커밋 표식의 차이는 2회 0.104초, 3회 0.086초였다. 1회는 장애 시각을 정수 초로 기록해 이 간격을 계산하지 않았다. MySQL 중지 완료부터 임시 VM의 `/battle` HTTP 200까지는 167.7~175.2초였다.

MySQL을 정상 중지했으므로 중지 직전 커밋도 전송될 시간이 있었다. VM이 갑자기 꺼지면 비동기 전송의 마지막 몇 건은 유실될 수 있다. k6 부하는 장애 5초 전에 끝났다. 장애 시점에 남은 쓰기는 표식 쓰기였다. 실시간 전송은 시험 스크립트가 켜고 끈다. 상시 서비스는 구성하지 않았다. 원본: `evidence/backup/2026-12-11-1628-offsite-restore.txt`, `-1635-`, `-1640-`.

### 별도 환경에서 새 DB와 앱 복구

로컬 Docker에서 실습과 같은 앱 이미지(`kangdaeun/sugang-live:0.2.0`)와 MySQL 8.0.45로 복구를 리허설했다. 더미 과목을 한 건 저장하고 DB 컨테이너 밖의 호스트 파일에 11,744바이트를 백업했다. 백업 직후 더미 과목을 한 건 추가하고 원본 앱과 DB를 중지했다. 빈 DB를 만든 뒤 백업을 가져왔다. 새 앱이 복구된 과목 화면을 HTTP 200과 예상 제목으로 반환할 때까지 시간을 쟀다.

| 지표 | 리허설 결과 |
|---|---:|
| 장애 주입부터 새 앱의 정상 응답까지 (RTO) | **21.23초** |
| 장애 시점과 백업 복구 지점 차이 (RPO 관측) | **2.58초** |
| 장애 직전 / 복구 후 더미 과목 수 | 2건 / 1건 |
| 백업 이후 쓰기 유실 | 1건 |

두 컨테이너가 접근하는 원본 DB 데이터 영역은 분리했다. 새 DB가 비어 있는지 확인한 뒤 백업을 가져왔다. 이 리허설은 로컬 호스트에서 컨테이너와 DB 데이터 영역을 잃은 상황을 대상으로 한다. 호스트 자체를 잃는 경우와 Solid Cloud VM 재생성, 운영 트래픽 전환은 따로 시험해야 한다. 실서비스 규모의 데이터로 RTO와 RPO도 재야 한다. 재현 스크립트와 출력은 `scripts/restore-drill.sh`, `evidence/backup/2026-12-10-external-restore.txt`에 있다.



# 6. 목표 달성 여부

## 6.1 SLI/SLO 정의
| SLI | 정의 | SLO | 측정 위치 |
|---|---|---|---|
| 가용성 | 라운드 시간 동안 성공 응답(2xx/3xx) 비율 | **> 99.9%** | k6 `http_req_failed`, LB 로그 |
| 지연 | 전체 요청 p95 | **< 2 s** | k6 `http_req_duration` |
| 신청 정합성 | SUCCESS 건수가 정원을 넘지 않음 | **초과 0건** | k6 `apply_result` |
| 복구 | 파드와 노드 장애 중 오류율 | **< 0.1%** | `scripts/chaos-s1.sh` |

실패율이 0.1%에 도달하면 해당 라운드는 SLO 위반이다. 14,009건을 보낸 500 VU 시험에서는 실패 14건까지가 기준 이내다.

## 6.2 달성 결과
| SLI | SLO | 결과 | 판정 |
|---|---|---|---|
| 가용성 | > 99.9% | 200명 0.00% 실패. 500명은 처음 6.32%(LB 한도), 조치 뒤 0.00% | 조치 후 충족 |
| 지연 (전체 p95) | < 2 s | 200명 389~684 ms. 500명은 0.83~5.59 s | 200명 충족, 500명 일관성 없음 |
| 신청 정합성 | 초과 0건 | 정원 초과 신청 0건 (200명 63건, 500명 153건) | 충족 |
| 복구 (파드와 노드 장애) | < 0.1% | 파드 삭제 0.00%, 워커 노드 차단 0.004% | 충족 |

500명 시험에서 지연 SLO 충족 여부는 실행마다 달랐다. 좌석 한 행에 걸리는 `UPDATE`가 직렬화됐고 앱을 바꾸지 않고는 이 병목을 풀지 못했다.

## 6.3 모니터링
시험 중 CPU는 5초마다 기록했다. HPA의 CPU 지표는 `kubectl top nodes`와 `kubectl get hpa`로 확인했고, DB CPU는 vmstat로 수집했다(`evidence/k6/*.cpu.txt`). 요청 수와 오류율, 지연은 k6 결과를 사용했다. 앱 지표는 클러스터 안에서 `/actuator/prometheus`로 읽을 수 있다.

기존 시험이 끝난 뒤 `scripts/monitoring.sh`로 kube-prometheus-stack 96.2.0을 설치하고 50 VU 부하를 별도로 걸었다. 요청 1,259건 중 실패가 0건이었고, Prometheus에서 파드 CPU 합계가 0.008코어에서 최대 0.056코어로 올랐다. 컨트롤 플레인 구성요소와 kube-proxy는 노드 IP에서 연결이 거부돼 지표를 수집하지 못했다. Grafana는 클러스터 내부 서비스로 SSH 터널과 `kubectl port-forward`를 거친다. 익명 접속에는 Viewer 권한을 준다. 측정 로그는 `evidence/monitoring/2026-12-11-grafana.txt`에 있다.

![Grafana 파드 CPU·메모리 대시보드 (50 VU 부하, 22:04~22:11)](../evidence/monitoring/2026-12-11-grafana-sugang-pods.jpg)

경보 규칙은 만들지 않았다. S2 시험 결과를 보면 실서비스에서는 LB 연결 수(`/nginx_status`)와 5xx 비율 경보를 추가해야 한다.

kube-prometheus-stack과 Prometheus는 Apache-2.0, Grafana OSS는 AGPL-3.0-only로 배포된다. 상세 버전과 출처는 `THIRD_PARTY.md`에 정리했다. [kube-prometheus-stack](https://raw.githubusercontent.com/prometheus-community/helm-charts/kube-prometheus-stack-96.2.0/charts/kube-prometheus-stack/Chart.yaml) · [Prometheus](https://github.com/prometheus/prometheus/blob/main/LICENSE) · [Grafana OSS](https://github.com/grafana/grafana/blob/main/LICENSING.md)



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


# 8. 비용과 확장

## 8.1 문제 정의와 차별점
수강신청 연습 도구는 대부분 "혼자 클릭 속도를 연습"하는 수준이다. sugang-live에서는 여러 사람이 정각에 정원을 두고 경쟁한다. "정각에 접속이 몰리는 워크로드"를 어떻게 처리하느냐가 서비스 품질에 직접 영향을 준다. 그래서 인프라를 설계하고 부하를 시험할 때 이 패턴을 기준으로 삼았다. 이번 과제의 시험 스크립트 `round-spike.js`는 실제 이용 순서를 따른다. 닉네임을 등록해 참가한 뒤 대기하다가 정각에 신청하고 새로고침한다.

## 8.2 상용화 시나리오
| 항목 | 내용 |
|---|---|
| 고객 | 학과, 학생회, 동아리처럼 한 번에 수십~수백 명을 모아 연습 라운드를 여는 호스트. 이전 팀 프로젝트를 컴퓨터공학과 학생회를 통해 배포해 2026년 활성 사용자 4.4천(GA)을 확인했다(`evidence/customer/`) |
| 사용 패턴 | 시즌(수강신청 직전 1~2주)에 하루 수 회, 라운드당 10분 안팎 |
| 과금 아이디어 | 개인은 무료, 호스트는 이벤트 단위 요금(참가 인원 구간별). 근거는 아래 비용 표 |
| 위험 | 실제 학교 시스템과 혼동(앱 화면에 "실제 수강신청과 무관" 고지), 정원 경쟁 결과의 공정성 시비 |

## 8.3 공식 가격표 기준 비용

실측에 쓴 Solid Cloud 학생 계정은 쿼터제다. 상용 비용을 비교하려고 2026-12-10에 확인한 AWS Lightsail의 Linux/Unix 일반 용도 퍼블릭 IPv4 번들 월 정가를 적용했다. 서울 리전에서 쓸 수 있는 VM 규격을 비교 대상으로 삼아 컴퓨팅 비용을 추정했다. 디스크 용량과 전송 제공량은 번들 가격에 포함된다. [AWS Lightsail 공식 가격표](https://aws.amazon.com/lightsail/pricing/#Virtual_servers) · [AWS Lightsail 리전 및 과금 안내](https://aws.amazon.com/lightsail/faq/#Billing_and_account_management)

| 자원 | AWS 비교 규격 | 수량 | 대당 월 정가 | 월 합계 |
|---|---|---:|---:|---:|
| K8s 컨트롤 1 + 워커 3 + DB 1 | 2 vCPU / 4 GB / SSD 80 GB | 5 | $24 | $120 |
| Nginx LB 2 (가상 IP 이중화) | 2 vCPU / 2 GB / SSD 60 GB | 2 | $12 | $24 |
| **상시 운영 VM 합계** | | **7** | | **$144** |

실습 LB는 1 vCPU / 2 GiB이며, Lightsail에서는 메모리가 같은 상위 CPU 규격을 비교 대상으로 택했다. 세금, 백업 스토리지, 전송량 초과, 도메인, 실험용 부하 생성기는 운영 VM 합계에서 제외했다. 무료 체험도 적용하지 않았다.

LB가 1대일 때는 월 $132였다. 참가자 1,000명 라운드는 실측 피크를 선형으로 적용하면 약 3,000 req/s다. 읽기와 쓰기를 분리해 확대 시험한 뒤 LB, 좌석 쓰기 경로, 워커 순으로 투자 여부를 판단한다.

## 8.4 운영 구성별 월 비용

| 구성 | 월 VM 비용 | 산정 |
|---|---:|---|
| 상시 운영 | **$144** | 4 GB 번들 5대 × $24 + 2 GB 번들 2대 × $12 (LB 이중화) |
| 이벤트 운영 (일 2시간, 월 30일 가정) | **약 $77.92** | 상시 컨트롤·DB·LB 2대 $72 + 워커 3대 × $24 × (60 ÷ 730) |
| 사용자당 비용 (1,000명 / 5,000명) | **$0.144 / $0.0288** | 상시 운영 월 비용 기준 |

이벤트형은 워커를 매일 생성하고 사용 직후 삭제한다고 가정했다. AWS는 중지된 인스턴스도 과금하므로 중지만 하면 상시 운영 비용이 유지된다. 워커 비용은 730시간을 기준으로 비례 계산했다. 실제 청구액은 시간당 요율과 워커를 만들고 삭제한 시각에 따라 달라진다. 노드를 추가하고 앱을 준비하는 데 걸리는 시간은 이 구성에서 직접 재야 한다. [AWS Lightsail 과금 FAQ](https://aws.amazon.com/lightsail/faq/#Billing_and_account_management)

## 8.5 확장 로드맵과 위험
| 단계 | 규모 | 인프라 변경 | 위험 |
|---|---|---|---|
| 현재 | 500명 동시 | 이 보고서의 구성 | 신청 p95가 시험마다 1.68~10.5 s로 흔들림 |
| 1단계 | 1,000명 | LB를 Medium으로, 좌석 카운터를 앱 밖(Redis)으로 분리 | 앱 변경과 일관성 설계 필요 |
| 2단계 | 3,000명 이상 | LB 장애 영역 분리, DB 읽기 복제본, 노드 증설 | 비용 증가, 영역 간 트래픽 전환 방식 필요 |
| 공통 | - | LB 연결 수·5xx 경보, binlog 연속 전송 상시 운영, TLS | 파드 모니터링과 시험 중 외부 복사·복구는 검증했다. 경보, 상시 전송, TLS는 미구축 |



# 9. AI 활용

## 9.1 사용 범위와 실행 규칙
과제 안내서, W9~W14 실습 자료와 기존 앱 문서를 참고하고 `CLAUDE.md`에 작업 규칙을 적었다. AI는 Terraform, cloud-init, Kubernetes 매니페스트와 시험 스크립트 초안에 사용했다. `terraform fmt`와 `validate`를 통과한 뒤 적용 전 `plan`에서 변경 대상을 확인했다. `apply`, `destroy`, `-replace`는 기본적으로 내가 실행했고, 캐시 시험과 LB 교체를 예외로 맡겼을 때는 AI가 `plan`에서 LB 자원만 바뀌는지 확인했고, 나는 커밋과 증거 파일로 적용 결과를 검토했다. 비밀 값은 Keychain에서 환경변수로 전달했다.

## 9.2 발견한 오류와 수정
| 사례 | 어떻게 확인하고 고쳤나 |
|---|---|
| NetworkPolicy 적용 후 간헐적 연결 실패 | 단일 HTTP 200 뒤 300 rps를 걸자 24%가 실패했다. LB 로그에서 타임아웃을 확인하고 노드 간 전달에 쓰는 파드 대역을 허용했다. 재시험에서 300 rps와 600 rps 모두 실패가 0건이었다. |
| 장애가 걸리지 않은 노드 시험 | 첫 실행에서는 런타임을 중지해도 컨테이너가 계속 요청을 처리했다. 노드와 LB 로그로 실제 차단 여부를 확인하고 차단 위치를 수정한 뒤 다시 시험했다. |
| binlog가 반영되지 않은 복구 | 덤프 복원만으로 성공처럼 보였으나, 사고 시점과 복구 후의 행 수가 달랐다. DB 이름 변경 뒤 필터가 적용되는 순서를 확인해 복구 스크립트를 고쳤다. |
| LB 장애 시간 집계 오류 | 1초 타임아웃을 시작 시각으로만 묶어 연속 장애를 단발 실패로 집계했다. keepalived 상태 전환 기록과 대조해 종료 시각까지 반영하도록 수정하고 다시 시험했다. |

## 9.3 결과 확인
S2의 반복 횟수, HTTP 요청 수, p95는 k6 JSON에서 확인하고 신청 결과는 MySQL 좌석 합계와 대조했다. 복구는 행 수와 표식을 비교해 확인했다. 가격은 AWS 공식 가격표로 대조했다. 실행 지침과 전체 오류 사례 24건은 제출물의 `ai-log.md`에 있다.


# 10. 한계와 향후 과제
| 항목 | 상태 | 다음 단계 |
|---|---|---|
| 좌석 한 행 `UPDATE` 직렬화 | 미해결, 신청 p95 불안정 | 앱을 바꿔 좌석 카운터를 Redis 등으로 분리하거나 접수 큐로 일괄 반영 |
| 컨트롤 플레인, DB 단일 구성 | 수용 위험 | DB 복제본, HA 컨트롤 플레인 (쿼터와 비용) |
| LB 두 대가 같은 네트워크, 가상 IP를 수동 지정 | 가상 IP 충돌 가능, 영역 장애는 못 막음 | 영역을 나눈 배치와 가상 IP 예약 |
| 외부 복사와 복구 | 시험에서 검증, 상시 전송 미구축 | binlog 연속 전송을 상시 서비스로 운영하고 큰 데이터로 RTO 재측정 |
| 모니터링 | 시험 후 Prometheus/Grafana 설치, 경보 규칙과 LB·DB 지표 수집은 없음 | LB 연결 수와 5xx 경보 추가 |
| 부하 생성기 1 vCPU | 현재 환경에서 실측한 최대 부하는 500 VU | 부하 생성기 증설로 1,000 VU 이상 측정 |
| 반복성 | 500 VU 지연이 시험마다 흔들림 | 같은 조건으로 5회 이상 반복해 분산 보고 |
| 워커 IP 수동 입력 | 공급자 제약 | CloudStack API로 조회하는 스크립트 |
