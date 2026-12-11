# 인프라 설계 및 구축 최종 과제 보고서

sugang-live(수강신청 정각 몰림 연습 서비스)를 Solid Cloud에 올린 기록이다. 학번 32220018, 컴퓨터공학과. 소스와 증거는 README.md에 적은 저장소에 있다.

---

## 0. 요약

수강신청 연습 사이트는 정각 한 시점에 접속이 몰리는 서비스라 성능과 확장을 1순위, 가용성을 2순위로 놓았다. Terraform으로 Kubernetes 클러스터(4노드), Nginx 로드밸런서 VM 2대(keepalived 가상 IP로 이중화), MySQL VM, 부하 생성기 VM을 만들고 앱을 배포했다. 앱은 과제 전에 만든 기존 프로젝트이고 이번 과제에서 새로 한 일은 인프라 설계, 구축, 측정, 시나리오 대응이다.

500명이 정각에 몰리는 시험에서 처음 6.32%가 실패했다. 원인은 LB 연결 한도(768)였고, 한도를 올리자 실패가 0%가 됐다. 이때 전체 p95는 1.94초, 오픈 1초 구간 요청률은 1,509 req/s였다. S2 최종 계측에서는 50 VU에서 500 VU로 늘리자 전체 HTTP 요청이 1,100건에서 11,000건으로 정확히 10배가 됐다. 실패는 0건과 0건, 500 VU 전체 p95는 907 ms였다. 정적 파일은 LB에서 캐시해서 같은 요청 24,001건 중 12건만 앱 파드에 닿았고, 파드 CPU 합계는 평균 701m에서 16m로 줄었다. 장애 시험(S1)에서는 파드가 1개일 때 파드 삭제로 31초 동안 요청 16.34%가 실패했고, 파드를 3개 이상 두고 PDB를 걸자 0%가 됐다. 워커 노드를 막아도 27,001건 중 1건만 실패했다. 같은 DB VM에서 71.5KB 덤프와 binlog를 재생하는 데 1.5초가 걸렸다. 비교한 두 테이블의 행 수(951/3,295)는 사고 시점과 같았다. Solid Cloud에서는 덤프와 binlog를 부하 생성기 VM에 복사해 두고 DB의 MySQL을 멈춘 뒤, 그 복사본만으로 임시 VM에 DB와 앱을 복구했다. MySQL 중지 완료부터 앱 응답까지 138.4초와 156.8초가 걸렸고, 두 시험 모두 신청 18건이 유실됐다. 2차 시험에서 마지막 성공 동기화 시작부터 장애까지 6초를 한 번 관측했다. 정적 분석은 Trivy K8s 14건을 2건으로 줄였고 Gitleaks와 TFLint는 0건이다.

남은 문제는 신청 쓰기다. 신청 쓰기가 좌석 한 행에 직렬화돼서 500명일 때 신청 p95가 시험마다 1.68~10.5초로 흔들렸고, 앱을 바꾸지 않고는 줄이지 못했다. LB는 두 대와 가상 IP로 이중화했다. 컨트롤 플레인과 DB는 각각 한 대라 장애 시 수동 복구가 필요하다.


# 1. 서비스 선택 이유

## 1.1 서비스와 고객
- 서비스: sugang-live. 수강신청 "정각 몰림"을 연습하는 웹 서비스. 호스트가 과목 세트와 오픈 시각을 정하면, 참가자가 같은 시각에 접속해 신청 속도와 정원 경쟁을 연습한다.
- 고객: 수강신청 전에 연습하려는 대학생과 과목 세트를 만들어 공유하는 호스트(학생회, 동아리).
- 문제: 실제 수강신청은 정각 한 시점에 접속이 몰리고 평소 트래픽의 수십 배가 몇 초 안에 들어온다. 연습 서비스도 같은 패턴이라 평균 부하로 사이징하면 오픈 순간에 무너진다.
- 이 과제의 범위: 앱은 과제 이전에 직접 만든 기존 프로젝트이고(Docker Hub `kangdaeun/sugang-live:0.2.0`), 이번에 새로 만든 것은 인프라 설계, 구축, 측정, 시나리오 대응이다. 운영 중인 외부 서비스에는 부하를 주지 않았고 이 과제용 환경에 새로 배포한 사본만 시험했다.

## 1.2 우선순위
| 순위 | 축 | 이유 |
|---|---|---|
| 1 | **성능과 확장** | 이 서비스의 가치는 "정각에 몰려도 느려지지 않는 것"이다. 오픈 후 수 초가 전부다. |
| 2 | **가용성** | 라운드는 10분 안팎의 짧은 이벤트다. 그 시간에 장애가 나면 이벤트가 사라진다. 다만 평시 24시간 99.99%는 필요 없다. |
| 후순위 | 보안과 규제, 비용효율 | 개인정보는 닉네임뿐이다. 비용은 학생 계정 쿼터가 상한이라 별도 목표로 두지 않고 비용표만 낸다. |

트레이드오프: 성능을 올리려고 노드와 파드를 늘리면 비용과 단일 DB 부하가 늘고 가용성을 올리려고 복제본을 늘리면 쓰기 지연이 는다. 이 서비스는 신청 쓰기가 한 행에 몰리므로 파드를 늘려도 쓰기 지연이 줄지 않았다(`evidence/05`). 그래서 확장은 읽기 경로와 연결 수용량에 쓰고, 쓰기는 직렬화 한계를 인정하고 측정값으로 보고하는 쪽으로 정했다.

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
| RPO | **< 1분** (커밋된 쓰기 기준) | Solid Cloud 2차 시험에서 마지막 성공 동기화 시작부터 장애까지 6초를 한 번 관측(동기화 주기 5초, 신청 18건 유실). 1분 미만 목표의 반복 달성 여부는 미검증 |
| RTO | DB 장애 후 서비스 복구 **< 10분** | Solid Cloud에서 MySQL 중지 완료부터 복구 앱 응답까지 138.4 s와 156.8 s (VM 생성 포함). MySQL 서비스를 멈춰 장애를 흉내 냈고 DB VM 삭제 시험은 안 함 |

## 1.4 규모 산정
- 측정 기준: 참가자 1명이 한 라운드에서 보내는 요청 수 약 28개 (500 VU 시험에서 14,009 요청 ÷ 500명, 대기실 상태 조회 포함).
- 오픈 순간 요청률 = 참가자 수 × 3 req/s (실측 1,509 req/s ÷ 500명). 선형으로 보면 1,000명이면 약 3,000 req/s.
- 앱 파드: 파드 1개 CPU 요청 250m, 상한 1 CPU. 읽기 경로(`/api/time`, `/battle`) 600 req/s에서 파드 3~6개가 p95 7 ms, 오류 0 (`evidence/05`).
- DB: 오픈 순간 쓰기는 신청 `UPDATE`가 인기 과목 한 행에 직렬화된다. DB CPU는 25~45%로 여유가 있어도 행 잠금이 한계다(`evidence/05` 2항).
- 연결 수: 프록시는 요청 하나에 연결 2개(클라이언트 측, 업스트림 측)를 쓴다. 동시 500명이면 연결 1,000개 이상이 필요해서 Nginx 기본값(768)으로는 부족했고 8,192로 올렸다. 오픈 시각 한 점에 몰리는 서비스라 연결 수용량이 첫 병목이 된다.
- 부하 생성기: k6 한 대(1 vCPU)가 500 VU에서 CPU 65~79%에 닿았다. 이 환경에서 측정 가능한 상한은 약 500 VU다.

## 1.5 범위 밖
- 다중 리전, 서비스 메시, 외부 관리형 DB. 쿼터(vCPU 16, 메모리 32 GiB)와 기간 안에서 얻는 것이 적다.
- 쓰기 경로 구조 변경(Redis 카운터, 큐 기반 접수). 효과는 예상되지만 앱 로직 변경이라 인프라 과제 범위를 넘는다. 향후 과제로 보고서에 적는다.


# 2. 설계 이유

## 2.1 구성도

![구성도. 원본은 docs/diagrams/architecture.drawio](../evidence/figures/fig-architecture.png)

- 네트워크: 모든 VM이 Solid Cloud의 Shared Network(10.0.0.0/16)에 있고 OpenVPN으로 접근한다. 공인 IP와 포트포워딩은 쓰지 않는다. Shared Network는 학생 전원이 공유하므로 L2/L3 격리를 직접 만들 수 없다. 이 위험은 방화벽(ufw), SSH 키 전용, NetworkPolicy로 줄이고 보안 장에서 수용 위험으로 기록한다.
- Terraform 루트: `terraform/stack` (K8s 클러스터, DB, LB, loadgen), `terraform/smoke` (VM 한 대로 하는 재생성 시험).
- K8s 리소스: Namespace, ConfigMap, Secret(스크립트로 생성, 저장소에 없음), Deployment, Service(NodePort), HPA, PDB, NetworkPolicy (`k8s/app.yaml`).

## 2.2 요청 흐름

![요청 흐름. 원본은 docs/diagrams/request-flow.drawio](../evidence/figures/fig-request-flow.png)

`/actuator/*`는 LB에서 404로 막는다(내부 지표는 클러스터 안 수집 경로만 사용).

## 2.3 배포 흐름 (재현 절차)

![배포, S1 장애 대응, S2 성장 대응 흐름](../evidence/figures/fig-workflows.png)

1. `terraform apply`로 CKS 클러스터(4노드), DB VM, LB VM(`lb_vip`가 있으면 2대)을 만든다. 키는 환경변수로 넘긴다. DB와 LB는 cloud-init이 MySQL과 Nginx를 설치한다.
2. `scripts/bootstrap-kubectl.sh`로 컨트롤 노드의 `cloud` 계정에 kubeconfig와 kubectl을 준비하고, `scripts/create-secret.sh`로 K8s Secret을 만든다. Secret 값은 저장소에 없다.
3. `scripts/deploy.sh`로 `k8s/app.yaml`을 적용한다.
4. `scripts/install-addons.sh`로 metrics-server를 설치한다.
5. `scripts/run-load.sh`로 부하를 걸어 확인한다.

## 2.4 장애 흐름과 대응

- 파드 종료: ReplicaSet이 새 파드를 만들고 나머지 파드가 요청을 받는다. 오류 0%.
- 워커 노드 불통: LB가 연결 타임아웃 3 s 뒤 다음 노드로 재시도한다. 오류 0.004%.
- DB 장애: 덤프와 binlog를 부하 생성기 VM에 복사해 두고, MySQL을 멈춘 상황에서 그 복사본만으로 임시 VM에 DB와 앱을 복구했다(138~157초, 5.3절). 복사는 시험 스크립트가 하고 상시 예약은 없다. DB VM이 멈추면 사람이 복구해야 한다.
- LB VM 1대 장애: 두 번째 LB가 keepalived 가상 IP를 이어받는다. 가상 IP를 가진 LB의 nginx를 멈춘 시험 2회에서 백업 LB가 2.3초와 3.5초 뒤에 응답했다(2.5절). 두 대가 모두 없어지면 `apply -replace`로 22 s에 다시 만든다(수동).

## 2.5 단일 장애점과 수용 위험
| 구성요소 | 개수 | 장애 영향 | 대응 | 판단 |
|---|---|---|---|---|
| 앱 파드 | 3~6 | 없음 (자동 복구) | HPA, PDB, 분산 | 해결 |
| 워커 노드 | 3 | 없음 (LB 우회) | 노드 분산 | 해결 |
| Nginx LB VM | 2 | 한 대의 nginx 장애 시 2.3~3.5초 실패 뒤 자동 전환 | keepalived(VRRP) 가상 IP, nginx 상태 검사. 두 대 모두 잃으면 `-replace` 22초 | 해결 (한 대 장애). 두 VM이 같은 네트워크에 있고, 가상 IP는 공유 /16에서 미사용 주소를 골라야 한다 |
| DB VM | 1 | 전체 중단. 복구는 수동 | 부하 생성기 VM의 외부 복사본으로 임시 VM에 복구(실측 138~157 s). 상시 복사 예약은 향후 과제 | 수용 (복제본은 쓰기 지연과 비용 증가) |
| 컨트롤 플레인 | 1 | 새 파드 생성과 스케줄 불가, 기존 파드는 계속 처리 | 클러스터 재생성 | 수용 (HA 컨트롤 플레인은 쿼터 초과) |
| Shared Network | 1 | 학생 전체 공유 | ufw, SSH 키, NetworkPolicy | 수용 위험 |

LB 이중화는 `lb_vip`를 지정하면 두 번째 LB(Small 1대)와 keepalived가 함께 만들어지고, 지정하지 않으면 LB 1대 구성이 그대로다(`terraform/stack/lb.tf`, `templates/lb.cloud-init.tftpl`). `scripts/lb-failover-test.sh`로 가상 IP에 100 ms 간격으로 요청을 보내면서 가상 IP를 가진 LB의 nginx를 멈췄다.

| 지표 | 1차 (14:01) | 2차 (14:12) |
|---|---:|---:|
| 시험 요청 / 실패 | 595 / 38 | 628 / 25 |
| nginx 중지 직후 연속 실패 구간 | 10.6 s에서 14.2 s (3.5 s, 35건) | 10.6 s에서 12.9 s (2.3 s, 23건) |
| 그 밖의 단발 실패 (요청 1건씩) | 3건 (4.9 s, 47.5 s, 55.8 s) | 2건 (23.5 s, 46.2 s) |
| 장애 중 가상 IP 소유자 | 기록하지 않음 | 백업 LB (t=25 s에 확인) |

연속 실패 구간은 nginx를 멈춘 직후부터 백업 LB가 가상 IP를 이어받아 응답할 때까지다. 두 번의 길이가 달라서(3.5 s, 2.3 s) 분포는 말할 수 없다. 멈췄던 nginx를 다시 켠 뒤(각각 40.8 s, 40.5 s) 가상 IP는 원래 LB로 돌아와 있었다. 단발 실패 5건의 원인은 확인하지 못했다. 이 시험이 확인한 것은 nginx 프로세스 장애 뒤 같은 가상 IP에서 정적 파일(`/app.css`) 응답이 회복되는 것까지다. LB VM 자체를 멈추는 시험과 페이지·API 요청의 전환 중 오류율은 시험하지 않았다. 스크립트는 중단돼도 nginx를 되살리는 정리 처리를 둔다. 원본: `evidence/failover/2026-12-11-1401-lb-failover.txt`, `2026-12-11-1412-lb-failover.txt`. 가상 IP 주소는 다른 학생 VM이 같은 주소를 받으면 충돌한다. 새 LB 한 대로 쿼터는 12 vCPU / 24 GiB에서 13 vCPU / 26 GiB가 됐다.

후속 검증은 서비스 전체가 멈추는 경로부터 진행한다. DB 백업은 별도 스토리지에 보관하고, 새 DB 복구 및 앱 연결 전환 후 로그인·조회·신청을 점검한다. LB 두 대를 서로 다른 장애 영역에 두는 것은 이 환경에서 확인하지 못했다. 컨트롤 플레인은 운영 환경에서 과반수 쿼럼이 유지되는 구성을 쓴다. 관리 접근은 VPN·관리 대역으로, DB 접근은 앱 워크로드 대역으로 분리한다. 관리망·앱·DB 각각에 대해 허용과 차단을 둘 다 시험해야 한다.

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

정각 몰림의 읽기 중 `/play`는 사용자 쿠키에 의존하고 `/status`와 `/api/time`은 서버 시각을 담은 `no-store` 응답이라 캐시하지 않는다. 모든 사용자에게 같은 응답을 주는 것은 정적 파일(css, js, 이미지)뿐이라 이것만 LB의 Nginx `proxy_cache`로 캐시했다. 설정은 `terraform/stack/templates/lb.cloud-init.tftpl`에 있다.

- 유효 시간은 10분이다. 앱이 `Cache-Control`을 보내지 않아 LB에서 지정했다. 앱을 다시 배포해 정적 파일이 바뀌면 최대 10분 동안 이전 파일이 나갈 수 있다.
- `proxy_cache_lock`은 같은 파일의 동시 miss를 앱 파드로 가는 요청 1건으로 합친다. 정각에 같은 파일 요청이 한꺼번에 오는 상황을 겨냥했다.
- `proxy_cache_use_stale`은 앱 파드가 오류를 내거나 갱신 중일 때도 캐시된 복사본으로 응답한다.
- 응답 헤더 `X-Cache-Status`와 LB 로그의 `cache=`로 HIT와 MISS를 확인한다. `/actuator`는 캐시 규칙보다 먼저 막히도록 `^~`로 우선순위를 줬다.

같은 스크립트(`tests/k6/static.js`, 초당 400건, 60초, 정적 파일 13종)를 LB 교체 전후에 한 번씩 돌렸다. 교체는 `terraform apply -replace=cloudstack_instance.lb`로 했다.

| 지표 | 캐시 없음 | 캐시 있음 |
|---|---:|---:|
| 요청 / 실패 | 24,001 / 0 | 24,001 / 0 |
| 앱 파드까지 간 요청 | 24,001 | 12 |
| 캐시 HIT / MISS | 해당 없음 | 23,989 / 12 (HIT 99.95%) |
| 전체 p95 / 평균 | 8.0 ms / 5.1 ms | 4.2 ms / 2.1 ms |
| 앱 파드 CPU 합계 (5초 간격 14회, 평균 / 최대) | 701m / 2,303m | 16m / 18m |
| 앱 파드 수 | 3~5 (HPA가 늘림) | 3 |

캐시가 없을 때는 요청 전부가 앱 파드에 닿았고 HPA가 파드를 5개까지 늘렸다. 캐시가 있을 때는 파일마다 처음 한 번만 파드에 닿았다. 지연 개선은 크지 않고(8.0 ms에서 4.2 ms) 효과는 파드 CPU와 파드 수에 크게 나타났다.

범위는 이렇다. 이 시험은 정적 파일만 요청하므로 실제 라운드에서의 효과는 브라우저가 내려받는 정적 파일 비중에 달려 있다. 500 VU 신청 시험(`round-spike.js`)은 API만 호출해서 이 캐시의 영향을 받지 않고, 병목인 좌석 한 행의 쓰기 직렬화도 풀지 못한다. 원본: `evidence/k6/2026-12-10-static-nocache.*`, `2026-12-10-static-cache.*`.

LB 교체 과정에서 문제가 한 번 있었다. 첫 교체 뒤 nginx가 뜨지 않았다. Ubuntu 패키지에 `/var/cache/nginx`가 없고 nginx는 경로의 마지막 단계만 만들기 때문이다. 템플릿에 `mkdir -p /var/cache/nginx`를 넣고 다시 교체했다(33초, AI 사용 기록 16번).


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

- 서비스 이름에 학번을 접두사로 붙여(`name_prefix`) 같은 계정의 다른 자원과 섞이지 않게 한다.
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

콘솔 조작 없이 코드만으로 재생성된다. 재생성하면 IP가 바뀐다(10.0.11.30 → 10.0.10.27). 그래서 어떤 설정에도 VM IP를 박지 않고 스크립트는 환경변수나 Terraform 출력에서 받는다.

### 전체 스택 (`terraform/stack`, `evidence/02-stack-apply.md`)

| 단계 | 시간 |
|---|---|
| apply (CKS 클러스터 4 m 31 s, DB 38 s, LB 22 s) | 4 m 53 s |
| LB 교체 (`-replace`) | 37.9 s, 이후 22 s |

전체 재생성 시험 (destroy 후 apply부터 서비스 응답까지): 2026-12-10에 destroy부터 서비스 응답까지 전 구간을 실제로 재생성했다(증거: `evidence/rebuild/`, `evidence/k6/2026-12-10-rebuild-*`).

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
키와 비밀번호는 Keychain에서 환경변수로만 전달한다. Terraform 상태 파일에는 값이 남을 수 있어 `*.tfstate`를 `.gitignore`에 두고 제출물에서 제외한다. 앱 비밀(DB 비밀번호, 쿠키 서명 키)은 K8s Secret으로 만들고 저장소에 두지 않는다(`scripts/create-secret.sh`).


# 4. 부하 시험

모든 수치의 원본은 `evidence/` 아래 파일이다.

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

- 정원 안에서 성공한 신청 수는 반복 시험마다 같았다(200명 63건, 500명 153건). 오류 없이 끝난 시험에서 정원을 넘는 신청은 없었다. 첫 500명 시험(오류 6%)은 닉네임 등록이 끊긴 사용자가 신청하지 못해 87건에 그쳤다.
- 피크 처리량: 오픈 1초 구간 1,509 req/s(500명). 오류 없이 처리한 최대 규모는 500 VU다.
- 병목: (1) LB 연결 한도(해결), (2) 좌석 한 행의 `UPDATE` 직렬화(미해결, 앱 변경 필요). 근거와 시험 목록은 `evidence/04`, `evidence/05`.
- 반복성: 500 VU 신청 p95는 시험마다 1.68~10.5초였다. 전체 p95는 500 VU 시험 조건에 따라 2초 미만인 경우와 넘긴 경우가 있었다.

읽기 처리량(`tests/k6/steady.js`):

| 요청률 | 실패 | p95 |
|---|---|---|
| 300 req/s | 0 / 18,001 | 9.5 ms |
| 600 req/s | 0 / 36,001 | 7.1 ms |

## 4.2 시나리오 S2: 성장 대응

### 설정과 목표

참가자가 정각에 50명에서 500명으로 늘어난 상황이다. 참가자 한 명은 닉네임 등록과 라운드 참가(각 리다이렉트 포함 2회), 서버 시각 조회 1회, 대기실 조회 10회, 신청 화면 진입 1회, 신청 3회, 새로고침 3회를 한다. 각 참가자의 요청 수는 **22건**이다. 대기실 조회는 5초 간격으로 배치하고 슬롯 안에서 요청 시점을 분산했다.

준비 실행에서 라운드를 만든 뒤, 측정 실행은 그 라운드 정보만 전달받았다. 부하 실행의 원본 `http_reqs`가 VU당 22건이고, 반복과 신청 건수도 각각 VU 수와 VU의 세 배인지 k6 기준값으로 검증했다. 목표는 HTTP 실패율 0.1% 미만, 전체 p95 2초 미만, 정원 초과 0건이다.

같은 Solid Cloud 스택에서 별도의 라운드를 순서대로 계측했다. 앱 파드는 두 시험 시작 전 3개가 준비됐고, 50 VU와 500 VU의 파드 수 관측 최대는 각각 3개와 3개였다. HPA 설정 범위는 3~6개였다. 워커 3대, DB 1대, Nginx LB 1대, 1 vCPU 부하 생성기 1대의 설정은 두 시험 사이에 바꾸지 않았다.

### 타임라인

| 시각 (12월 10일 KST) | 사건 | 관찰·대응 |
|---|---|---|
| 14:58 | 초기 LB 설정에서 500 VU | 808/12,786건 실패(6.32%). 클라이언트 `EOF`와 LB 로그, 연결 한도를 대조 |
| 15:24 | LB 연결·파일 한도를 높인 뒤 500 VU | 실패 0%, 전체 p95 1.94초 |
| 15:32 | 후속 풀 변경 시험과 LB 설정 재조정 | 연쇄 502가 발생해 `max_fails`·연결 타임아웃 조정. 재시험 실패 0%, p95 5.59초 |
| 19:48~19:50 | 최종 LB 설정에서 50 VU 기준선 | 1,709건, 실패 0건 |
| 19:50~19:52 | 같은 설정에서 500 VU | 16,509건, 실패 0건, 전체 p95 830ms |
| 20:19~20:22 | 고정 요청 수로 50 VU 기준선 | 1,100건, 실패 0건 |
| 20:22~20:25 | 같은 설정에서 500 VU | 11,000건, 실패 0건, 전체 p95 907 ms |

초기 시간은 `evidence/k6/`의 CPU 로그(UTC)를 KST로 환산했다. 최종 측정의 시작·종료와 준비 상태는 `evidence/k6/2026-12-10-s2-exact.timeline.txt`에 기록했다.

### 조치와 Terraform 변경

- `terraform/stack/templates/lb.cloud-init.tftpl`에 `worker_connections 8192`, `worker_rlimit_nofile 65535`, systemd `LimitNOFILE=65535`, `max_fails=5`, `proxy_connect_timeout 3s`를 반영했다.
- LB에 cloud-init 설정을 다시 적용할 때는 `terraform apply -replace=cloudstack_instance.lb`를 사용했다. 초기 연결 한도 조치 때 LB 재생성은 22초가 걸렸다. 최종 설정은 전체 스택 재생성 기록에서도 확인했다(`evidence/rebuild/`).
- Hikari 풀 확대, 파드 사전 확장, 동시 신청 상한도 앞선 시험에서 시도했다. 반복 시험 간 편차가 커 지연 감소 효과를 확인하기 어려웠다(`evidence/05-load-tuning.md`).

### 조치 전후 (LB 연결 한도, 500 VU)

| 지표 | 조치 전 (`r3-500vu`) | 조치 후 (`r3-500vu-lbfix`) |
|---|---:|---:|
| 전체 HTTP 요청 | 12,786 | 14,009 |
| HTTP 실패 | 808건 (6.32%) | 0건 (0.00%) |
| 전체 p95 | 632 ms | 1.94 s |

p95는 조치 후에 늘었다. 조치 전에는 연결이 거부된 요청이 바로 끝나서 p95가 낮게 나왔고, 조치 후에는 모든 요청이 처리되면서 대기 시간이 p95에 들어갔다. 그래서 이 표에서 개선은 실패율로 읽고 p95는 비교하지 않는다. 대기실 조회 횟수가 라운드 시작 시각에 따라 달라 두 시험의 요청 수가 같지 않으므로 같은 조건의 비교도 아니다. 원본: `evidence/k6/2026-12-10-r3-500vu.json`, `2026-12-10-r3-500vu-lbfix.json`.

이 시나리오에서는 스케일아웃을 시험하지 않았다. 두 시험 모두 앱 파드의 관측 최대가 3개였고(HPA 범위 3~6), 워커를 3대에서 5대로 늘리는 Terraform 변경은 실행하지 않았다. 500 VU에서 DB CPU 피크가 33%였고 오류의 원인은 LB 연결 한도, 남은 지연의 원인은 좌석 한 행의 쓰기 직렬화였기 때문에 파드나 워커를 늘려도 해결되지 않는 구간이었다.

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

참가자, 정각 신청, **전체 HTTP 요청이 각각 10배**였다. DB에서도 신청한 세 과목의 정원 합계(18석, 153석)와 실제 신청 수가 일치했다. 이전 시험에서는 대기실 조회 횟수가 라운드 시작 시각에 따라 달라 전체 요청이 9.66배였다. 이번에는 참가자당 요청 수를 고정했으므로, 이전 시험과 지연 차이를 설정 개선 효과로 해석하기 어렵다.

원본은 `evidence/k6/2026-12-10-s2-exact-50vu.json`, `evidence/k6/2026-12-10-s2-exact-500vu.json`, `evidence/k6/2026-12-10-s2-exact.seats.txt`에 있다.

### 비용과 포스트모템

- 기존 LB에서 연결 한도를 조정해 500 VU 오류를 줄였다. 같은 Small VM을 사용해 추가 VM 비용은 0이다. 상용 환경의 월 비용 추정은 보고서 8.3절에 정리했다.
- 초기 장애는 Nginx 연결·파일 한도가 정각 몰림을 감당하지 못해 발생했다. 후속 장애에서는 `no live upstreams`가 연쇄 502로 이어졌다. CPU만으로는 연결 오류를 찾기 어려워, 부하 시험에서 클라이언트 실패와 LB 로그를 함께 확인했다.
- 재발 방지를 위해 연결 한도와 업스트림 설정을 Terraform 템플릿에 고정했다. 운영 시에는 LB 연결 수와 5xx 경보를 추가할 계획이다.
- 연결 한도를 조정한 뒤에도 인기 과목의 한 행에 쓰기가 몰려 신청 지연이 커졌다. 사전 확장만으로 줄이기 어려웠다. 신청 지연을 안정화하려면 접수 큐나 좌석 카운터 구조를 바꿔 재시험해야 한다.


# 5. 장애 시험

## 5.1 결과 요약


| 구성 | 시험 | 실패율 | 오류 지속 |
|---|---|---|---|
| 파드 1개 | 파드 삭제 | 16.34% | 약 31 s |
| 파드 3~6개 + PDB | 파드 삭제 | 0.00% | 0 s |
| 파드 3~6개 + PDB | 워커 노드 불통 70초 | 0.004% | 단발 1건 |

## 5.2 시나리오 S1: 장애 (파드와 워커 노드 상실)

### 설정과 목표
- 상황: 수강신청 라운드가 진행되는 동안 앱 파드 하나가 죽거나, 워커 노드 하나가 네트워크에서 사라진다. 사용자는 계속 접속 중이다.
- 부하: 초당 150건 고정(`tests/k6/steady.js`, `/api/time`과 `/battle` 절반씩), 180초.
- 목표: 오류율 < 0.1%, 복구는 사람 개입 없이 자동.
- 주입 도구: `scripts/chaos-s1.sh pod|node`. 모두 `evidence/s1/`에 원본 저장.

### 타임라인 (파드 삭제, 시각은 시험 시작 기준 상대 초)
| 시각 | 사건 | 관찰 |
|---|---|---|
| t+0 s | 부하 150 req/s 시작 | 정상, p95 약 9 ms |
| t+45 s | `kubectl delete pod` 로 파드 1개 삭제 | 개선 전(파드 1개): 즉시 오류 시작. 개선 후(파드 3개 이상): 오류 없음 |
| t+46 s ~ t+75 s | (개선 전만) LB가 502 반환, 새 파드가 뜨고 readiness를 통과할 때까지 | 약 **31초** 연속 오류 |
| t+76 s | (개선 전만) 새 파드 Ready, 트래픽 복귀 | 이후 정상 |
| t+180 s | 부하 종료 | 집계 |

### 조치 (전후 변경)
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

노드 불통 시험에서 LB 로그에 `upstream timed out (connecting)`이 23건 찍혔다. LB가 3초 안에 다음 노드로 재시도해서 사용자 오류는 1건(5초 클라이언트 타임아웃)이었다. 요구사항 오류율 0.1% 미만을 만족한다.

### 무효 처리한 시도
- `systemctl stop containerd kubelet`: 컨테이너가 계속 살아 있어 장애가 아니다. 오류 0건이 나왔지만 시험으로 인정하지 않는다 (`evidence/s1/invalid-containerd-stop-*`).
- iptables `INPUT` 체인 차단: kube-proxy가 PREROUTING에서 먼저 DNAT해 규칙에 걸리지 않았다 (`invalid-input-chain-*`). `raw/PREROUTING` 차단으로 바꿔서 실제 장애가 걸렸다.
- 첫 노드 시험의 오류 313건은 부하 시작 직후 구간(주입 전)에 몰려 있어 장애와 무관하다고 판단했고 워밍업 45초를 두도록 시험을 다시 설계했다.

### S1 이후 추가 대응: LB 장애

S1 시험 때 LB는 1대여서 LB가 멈추면 서비스 전체가 멈췄다. 파드·노드 시험과 별도로, 오픈 중 LB가 죽는 경우를 이후에 다시 다뤘다. 시험 대상은 LB VM이 아니라 가상 IP를 가진 LB의 nginx 프로세스다.

| 항목 | 전 (LB 1대) | 후 (LB 2대, keepalived 가상 IP) |
|---|---|---|
| 장애 시 동작 | 서비스 전체 중단. 사람이 `terraform apply -replace=cloudstack_instance.lb` 실행 | 백업 LB가 가상 IP를 자동으로 이어받음 |
| 복구 시간 | LB VM 생성 22 s(Terraform 기준, `docs/build.md`). 감지, 명령, nginx 기동 시간은 미측정 | 연속 실패 구간 3.5 s(1차), 2.3 s(2차) |
| 시험 중 요청 실패 | 시험하지 않음 | 595건 중 38건, 628건 중 25건 (장애와 무관한 단발 실패 5건 포함) |
| 추가 비용 | 없음 | Small VM 1대, AWS 비교 월 $12 |

Terraform 변경은 세 곳이다. `terraform/stack/lb.tf`에 `cloudstack_instance.lb2`를 추가했고 `lb_vip`가 있을 때만 만들어진다. `templates/lb.cloud-init.tftpl`에 keepalived 설정(VRRP id 187, 우선순위 150과 100, `systemctl is-active nginx` 검사)을 넣었다. `variables.tf`에 `lb_vip`를 추가했다. 적용 전에 `plan`에서 LB 자원만 바뀌는지(추가 2, 삭제 1) 확인했다.

| 시각 (12월 11일 KST) | 사건 | 관찰·대응 |
|---|---|---|
| 시각 기록 없음 | 두 번째 LB와 keepalived 첫 적용 | 두 LB 모두 nginx는 떴지만 가상 IP를 갖지 못함. `journalctl -u keepalived`에서 `pidof` 검사 실패를 확인(`ai-log.md` 17번) |
| 시각 기록 없음 | 검사 명령을 바꿔 두 LB 재생성 | 우선순위 150인 LB가 마스터가 되고 가상 IP에서 HTTP 200 |
| 14:01 | 1차 전환 시험 | nginx 중지 뒤 연속 실패 3.5 s, 이후 백업 LB가 응답 |
| 14:12 | 2차 전환 시험, 장애 중 가상 IP 소유자 기록 | 연속 실패 2.3 s, t=25 s에 가상 IP가 백업 LB에 있음 |

범위는 이렇다. nginx 프로세스 장애만 시험했고, LB VM 자체를 멈추는 시험과 페이지·API 요청의 전환 중 오류율은 시험하지 않았다. 두 LB는 같은 네트워크에 있고, 가상 IP는 공유 /16의 미사용 주소를 직접 골라서 다른 학생 VM과 충돌할 수 있다. 원본: `evidence/failover/2026-12-11-1401-lb-failover.txt`, `2026-12-11-1412-lb-failover.txt`, 측정 스크립트 `scripts/lb-failover-test.sh`.

### 포스트모템
- 영향: 개선 전에는 파드 1개 상실이 31초 전면 장애로 이어졌다. 수강신청 연습에서는 오픈 시점의 31초가 이벤트 전체에 해당한다.
- 근본 원인: 초기 구성이 복제본 1개였고, 복제본 사이에 장애를 격리할 설정(분산, PDB)이 없었다. 복구 시간은 JVM 기동과 readiness 통과 시간(약 30초)이 결정했다.
- 결과: 파드와 노드 장애 모두 자동 복구. LB가 장애 노드를 우회해 사용자 오류가 거의 없다.
- 남은 위험 (SPOF): 컨트롤 플레인 노드 1개, DB VM 1개. 이 둘은 장애 시 수동 복구가 필요하다. LB는 이 시험 때 1대였고 이후 2대와 가상 IP로 이중화했다(`docs/design.md` 2.5절). DB는 같은 VM에서 PITR을 시험했다. DB 디스크를 잃으면 백업도 함께 유실된다.
- 재발 방지: 복제본 3개 이상, 분산, PDB는 매니페스트에 고정했다. `policy/k8s.rego`는 리소스 제한과 non-root를 검사한다. LB 이중화는 이후 추가했다(위 절). 다음 후보는 DB 복제본 1대 추가다. 비용 대비 효과는 보고서에서 비교한다.
- 교훈: 첫 노드 장애 시험이 "성공"으로 나왔지만 실제로는 장애가 걸리지 않은 시험이었다. 결과를 믿기 전에 장애가 실제로 걸렸는지(노드 상태, LB 오류 로그)를 먼저 확인해야 한다.

## 5.3 백업과 시점 복구
방식: `mysqldump --single-transaction --source-data` 전체 덤프 + 바이너리 로그(ROW, 7일 보관) 재생으로 시점 복구. 운영 DB는 건드리지 않고 `sugang_pitr` 복사본에 복구해 비교한다.

| 항목 | 값 |
|---|---|
| 전체 백업 시간 | 0.10 s (덤프 71.5 KB) |
| 사고 시각 T_bad의 실제 행 수 (application / participant) | 951 / 3,295 |
| 복구 후 행 수 | **951 / 3,295 (일치)** |
| 덤프 복구 시간 | 1.06 s |
| **PITR 실행 시간** (덤프 복구 + binlog 재생) | **1.5 s** |
| **데이터 복구 확인** | 사고 시점과 비교한 두 테이블의 행 수 차이 0 |

- 1.5초는 71.5KB 덤프를 같은 VM에서 복구한 시간이다. 이 시험의 타이머에는 장애 탐지, VM 재생성, 애플리케이션 연결 전환, 서비스 응답 확인이 포함되지 않는다.
- 데이터 확인은 두 테이블의 행 수 대조까지 했다. 행 내용이나 커밋 전체를 대조하는 검증은 미측정이다.
- 위 시험은 같은 VM 안에서 했다. 디스크를 잃으면 원본과 백업을 함께 잃으므로, 외부 복사본으로 복구하는 시험을 아래에서 따로 했다.
- 시험 과정에서 `--database` 필터가 이름 변경 뒤에 적용되는 동작 때문에 첫 두 번은 복구가 불완전했다. 결과를 행 수로 대조해 발견했다(AI 사용 기록 15번).

### Solid Cloud 외부 백업과 복구 VM

`scripts/offsite-restore-drill.sh`로 실제 환경에서 시험했다. DB VM의 덤프(약 33KB)와 binlog를 부하 생성기 VM에 복사하고, 50 VU 쓰기 부하 중에 binlog를 주기적으로 동기화했다. 그 뒤 DB VM의 MySQL을 멈춰 DB 장애를 흉내 냈다. 원본 DB를 쓰지 않고 부하 생성기의 복사본만으로 임시 VM(`terraform/restore`, Medium 1대)에서 DB와 앱을 복구했다. MySQL 중지 명령이 끝난 시점부터 복구한 앱의 `/battle`이 HTTP 200을 줄 때까지를 RTO로 쟀다.

| 지표 | 1차 (동기화 15초) | 2차 (동기화 5초) |
|---|---:|---:|
| MySQL 중지 완료부터 복구 앱 응답까지 (RTO, VM 생성 포함) | 156.8 s | 138.4 s |
| 임시 VM 생성 (`terraform apply`) | 21.9 s | 22.1 s |
| VM 준비와 cloud-init 완료 (장애 시점부터) | 142.5 s | 126.4 s |
| 덤프와 binlog 복구 | 5.2 s | 5.2 s |
| 마지막 성공 동기화 시작부터 장애까지 (RPO 추정) | 미측정 | 6 s (1회 관측) |
| `live_application` 행 수 (장애 시점 / 복구 후) | 459 / 441 | 477 / 459 |
| `live_participant` 행 수 (장애 시점 / 복구 후) | 1,458 / 1,458 | 1,509 / 1,509 |
| 유실 | 신청 18건 | 신청 18건 |

두 시험 모두 신청 18건이 유실됐다. 2차 시험 뒤 원본 DB 조회에서 유실된 신청 행 18건이 장애 약 5초 전에 기록됐음을 확인했다(`evidence/backup/2026-12-10-offsite-restore-analysis.txt`). 당시 스크립트가 출력한 80초(1차)와 82초(2차)는 복사본의 마지막 binlog 이벤트에서 장애까지의 경과 시간으로, 라운드 시작 전 대기 시간도 포함한다.

2차 시험에서 마지막 성공 동기화 시작부터 장애까지 **6초를 한 번 관측**했다. 이 구간은 5초 동기화 주기로 실행한 해당 시험의 RPO 추정치이며, 1분 미만 목표의 반복 달성 여부는 미검증이다. 1차 시험에는 성공 동기화 시각 기록이 없다.

RTO에서 MySQL을 중지하는 데 걸린 시간과 장애 감지 시간은 제외했다.

범위는 이렇다. DB VM을 삭제한 것이 아니라 MySQL 서비스를 멈춘 시험이다. 외부 복사는 시험 스크립트가 했고 상시 예약 작업은 없다. 데이터 확인은 행 수 대조까지만 했고 데이터 양이 작다(덤프 33KB). 원본: `evidence/backup/2026-12-10-offsite-restore-run1.txt`, `-run2.txt`, `-analysis.txt`.

### 별도 환경에서 새 DB와 앱 복구

로컬 Docker에서 실습과 같은 앱 이미지(`kangdaeun/sugang-live:0.2.0`)와 MySQL 8.0.45로 복구를 리허설했다. 더미 과목을 한 건 저장한 후 DB 컨테이너 밖 호스트 파일로 백업(11,744바이트)했다. 백업 직후 더미 과목을 한 건 추가하고 원본 앱과 DB를 중지했다. 이어서 빈 DB를 생성해 백업을 가져오고, 새 앱이 복구된 과목 화면을 HTTP 200과 예상 제목으로 반환할 때까지 측정했다.

| 지표 | 리허설 결과 |
|---|---:|
| 장애 주입부터 새 앱의 정상 응답까지 (RTO) | **21.23초** |
| 장애 시점과 백업 복구 지점 차이 (RPO 관측) | **2.58초** |
| 장애 직전 / 복구 후 더미 과목 수 | 2건 / 1건 |
| 백업 이후 쓰기 유실 | 1건 |

두 컨테이너가 접근하는 원본 DB 데이터 영역을 분리했고, 새 DB가 빈 상태임을 확인한 뒤 백업을 가져왔다. 이 리허설은 로컬 호스트에서 컨테이너와 DB 데이터 영역을 잃은 상황을 대상으로 한다. 호스트 자체 상실, Solid Cloud VM 재생성, 운영 트래픽 전환, 실서비스 데이터 크기에서의 RTO·RPO는 별도 시험이 필요하다. 재현 스크립트와 출력은 `scripts/restore-drill.sh`, `evidence/backup/2026-12-10-external-restore.txt`에 있다.



# 6. 목표 달성 여부

## 6.1 SLI/SLO 정의
| SLI | 정의 | SLO | 측정 위치 |
|---|---|---|---|
| 가용성 | 라운드 시간 동안 성공 응답(2xx/3xx) 비율 | **≥ 99.9%** | k6 `http_req_failed`, LB 로그 |
| 지연 | 전체 요청 p95 | **< 2 s** | k6 `http_req_duration` |
| 신청 정합성 | SUCCESS 건수가 정원을 넘지 않음 | **초과 0건** | k6 `apply_result` |
| 복구 | 파드와 노드 장애 중 오류율 | **< 0.1%** | `scripts/chaos-s1.sh` |

오류 예산: 500명 한 라운드는 약 14,000 요청(실측)이므로 0.1%는 약 14건이다. 이 한도를 넘으면 해당 라운드는 SLO 위반이다.

## 6.2 달성 결과
| SLI | SLO | 결과 | 판정 |
|---|---|---|---|
| 가용성 | ≥ 99.9% | 200명 0.00% 실패. 500명은 처음 6.32%(LB 한도), 조치 뒤 0.00% | 조치 후 충족 |
| 지연 (전체 p95) | < 2 s | 200명 389~684 ms. 500명은 0.83~5.59 s | 200명 충족, 500명 일관성 없음 |
| 신청 정합성 | 초과 0건 | 정원 초과 신청 0건 (200명 63건, 500명 153건) | 충족 |
| 복구 (파드와 노드 장애) | < 0.1% | 파드 삭제 0.00%, 워커 노드 차단 0.004% | 충족 |

500명의 지연 SLO는 일관되게 지키지 못했다. 원인은 좌석 한 행에 걸리는 `UPDATE` 직렬화이고 앱을 바꾸지 않고는 풀지 못했다.

## 6.3 모니터링
앱은 `/actuator/prometheus`로 지표를 낸다(클러스터 안에서만 접근). HPA는 metrics-server의 CPU를 읽는다(`kubectl top nodes`, `kubectl get hpa`로 확인, `evidence/k6/*.cpu.txt`). 시험 중 노드, 파드, DB(vmstat), 부하 생성기의 CPU를 5초 간격으로 저장한다. Prometheus/Grafana는 설치하지 않았고 시험별 CPU 샘플 파일을 근거로 썼다. 실서비스에서는 LB 연결 수(`/nginx_status`)와 5xx 비율 경보를 추가해야 한다(S2의 교훈).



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
| TFLint, Trivy config (LB 이중화 뒤 재검사) | `terraform/stack` (`lb2`, keepalived 템플릿, `lb_vip` 포함) | 둘 다 지적 0건 (`11-tflint-lb2.txt`, `12-trivy-lb2.txt`). tfvars와 state를 뺀 복사본을 검사 | - |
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
| Shared Network | 학생 전원이 같은 L2/L3에 있다. 격리를 직접 만들 수 없다. | ufw, SSH 키 전용, NetworkPolicy, MySQL 계정 대역 제한. 단 LB의 80번 포트는 같은 네트워크 모두에 열려 있다. |
| `--kubelet-insecure-tls` | metrics-server가 kubelet 인증서를 검증하지 않는다. 실습 클러스터의 자체 서명 인증서 때문이다(W12 실습서와 같은 옵션). | 실습 환경 한정. 상용은 인증서를 올바르게 구성. |
| 평문 HTTP | TLS 없이 80번 포트만 쓴다. 쿠키 `Secure` 플래그를 끈 상태다(`APP_COOKIE_SECURE=false`). | 폐쇄망(VPN) 한정. 상용은 TLS 종단과 `Secure` 쿠키. |
| 백업 위치 | 덤프와 binlog가 DB VM 디스크에 있고, 시험 때만 부하 생성기 VM에 복사한다. | 5.3절. 상시 복사 예약은 향후 과제. |


# 8. 비용과 확장

## 8.1 문제 정의와 차별점
수강신청 연습 도구는 대부분 "혼자 클릭 속도를 연습"하는 수준이다. sugang-live는 같은 정각에 여러 사람이 정원을 두고 경쟁하게 만든다. 이 기능이 인프라에는 곧 "정각에 접속이 몰리는 워크로드"다. 서비스의 핵심 가치가 부하 패턴 자체에 있어서, 인프라 설계와 부하 시험이 제품 품질과 직접 연결된다. 이번 과제의 시험 스크립트(`round-spike.js`)는 이 서비스의 실제 행동(닉네임 등록 → 참가 → 대기 → 정각 신청 → 새로고침)을 그대로 따라 한다.

## 8.2 상용화 시나리오
| 항목 | 내용 |
|---|---|
| 고객 | 학과, 학생회, 동아리처럼 한 번에 수십~수백 명을 모아 연습 라운드를 여는 호스트 |
| 사용 패턴 | 시즌(수강신청 직전 1~2주)에 하루 수 회, 라운드당 10분 안팎 |
| 과금 아이디어 | 개인은 무료, 호스트는 이벤트 단위 요금(참가 인원 구간별). 근거는 아래 비용 표 |
| 위험 | 실제 학교 시스템과 혼동(앱 화면에 "실제 수강신청과 무관" 고지), 정원 경쟁 결과의 공정성 시비 |

## 8.3 공식 가격표 기준 비용

실측에 쓴 Solid Cloud 학생 계정은 쿼터제다. 상용 비용을 비교하려고 2026-12-10에 확인한 AWS Lightsail의 Linux/Unix 일반 용도 퍼블릭 IPv4 번들 월 정가를 적용했다. 서울 리전에서 사용할 수 있는 VM 규격으로 대응시킨 컴퓨팅 비용 추정이다. 이 번들의 디스크·전송 제공량은 가격에 포함된다. [AWS Lightsail 공식 가격표](https://aws.amazon.com/lightsail/pricing/#Virtual_servers) · [AWS Lightsail 리전 및 과금 안내](https://aws.amazon.com/lightsail/faq/#Billing_and_account_management)

| 자원 | AWS 비교 규격 | 수량 | 대당 월 정가 | 월 합계 |
|---|---|---:|---:|---:|
| K8s 컨트롤 1 + 워커 3 + DB 1 | 2 vCPU / 4 GB / SSD 80 GB | 5 | $24 | $120 |
| Nginx LB 2 (가상 IP 이중화) | 2 vCPU / 2 GB / SSD 60 GB | 2 | $12 | $24 |
| **상시 운영 VM 합계** | | **7** | | **$144** |

실습 LB는 1 vCPU / 2 GiB이며, Lightsail에서는 메모리가 같은 상위 CPU 규격을 비교 대상으로 택했다. 세금, 백업 스토리지, 전송량 초과, 도메인, 실험용 부하 생성기는 운영 VM 합계에서 제외했다. 무료 체험도 적용하지 않았다.

월간 이용자가 1,000명이면 $144 ÷ 1,000 = **$0.144/명**, 5,000명이면 **$0.0288/명**이다. LB 이중화 전 1대 구성은 $132($0.132/명)였다. 참가자 1,000명 라운드는 실측 피크를 선형으로 적용하면 약 3,000 req/s다. 읽기와 쓰기를 분리해 확대 시험한 뒤 LB, 좌석 쓰기 경로, 워커 순으로 투자 여부를 판단한다.

## 8.4 운영 구성별 월 비용

| 구성 | 월 VM 비용 | 산정 |
|---|---:|---|
| 상시 운영 | **$144** | 4 GB 번들 5대 × $24 + 2 GB 번들 2대 × $12 (LB 이중화) |
| 이벤트 운영 (일 2시간, 월 30일 가정) | **약 $77.92** | 상시 컨트롤·DB·LB 2대 $72 + 워커 3대 × $24 × (60 ÷ 730) |
| 사용자당 비용 (1,000명 / 5,000명) | **$0.144 / $0.0288** | 상시 운영 월 비용 기준 |

이벤트형은 워커를 매일 생성하고 사용 직후 삭제한다고 가정했다. AWS는 중지된 인스턴스도 과금하므로 중지만 하면 상시 운영 비용이 유지된다. 워커 비용은 730시간 기준 선형 근사이며, 실제 청구는 시간당 요율과 생성·삭제 시각에 따른다. 노드 추가 및 앱 준비에 드는 시간은 이 구성에서 실측이 필요하다. [AWS Lightsail 과금 FAQ](https://aws.amazon.com/lightsail/faq/#Billing_and_account_management)

## 8.5 확장 로드맵과 위험
| 단계 | 규모 | 인프라 변경 | 위험 |
|---|---|---|---|
| 현재 | 500명 동시 | 이 보고서의 구성 | 신청 p95가 시험마다 1.68~10.5 s로 흔들림 |
| 1단계 | 1,000명 | LB를 Medium으로, 좌석 카운터를 앱 밖(Redis)으로 분리 | 앱 변경과 일관성 설계 필요 |
| 2단계 | 3,000명 이상 | LB 이중화, DB 읽기 복제본, 노드 증설 | 비용 증가, 고정 IP 공유 방식 필요 |
| 공통 | - | 모니터링(LB 연결 수, 5xx 경보), 백업 외부 복사, TLS | 현재는 미구현 |



# 9. AI 활용

## 9.1 AI에게 준 지침
- Written down in `CLAUDE.md` at the repository root, which the tool reads at the start of every session.
- Specs first: course handout (grading rubric), W9-W14 lab PDFs, existing sugang-live docs.
- Every Terraform change must pass `terraform fmt`, `validate`, then a human-read `plan` before `apply`.
- apply / destroy / -replace are run by me, in my terminal. Secrets only via env vars and macOS Keychain, never pasted to the AI. Exception: for the cache test I told the AI to run the load tests and the LB `-replace` itself; it read the `plan` summary (1 to add, 1 to destroy) first and loaded the keys from the Keychain without printing them.

## 9.2 AI가 한 일
Drafted Terraform (cluster, DB VM, LB VM), cloud-init templates, Kubernetes manifests, helper scripts, and read the course PDFs to match their patterns.

## 9.3 AI의 실수와 발견 방법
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

## 9.4 결과 검증 방법
fmt/validate, plan read line by line, `kubectl get nodes`, pod logs, `ss -ltn` on the DB, curl through the LB, secret scan of the jar before pushing the image.

Codex reran S2 at 50 and 500 VU on the same stack and checked the completed iterations, HTTP counts, application outcomes and p95 against the saved k6 JSON. It also checked the PITR timer boundaries in the script, rendered the PDF, and ran actionlint and the security checks locally.

For the final S2 run, Codex separated round preparation from the measured run, then checked the raw k6 counts and the MySQL seat totals. It compared the VM cost model with the official AWS price and billing pages, and timed an isolated restore from a synthetic backup until the recovered web page was served.


# 10. 한계와 향후 과제
| 항목 | 상태 | 다음 단계 |
|---|---|---|
| 좌석 한 행 `UPDATE` 직렬화 | 미해결, 신청 p95 불안정 | 좌석 카운터를 Redis 등으로 분리하거나 접수 큐로 일괄 반영 (앱 변경 필요) |
| 컨트롤 플레인, DB 단일 구성 | 수용 위험 | DB 복제본, HA 컨트롤 플레인 (쿼터와 비용) |
| LB 두 대가 같은 네트워크, 가상 IP를 수동 지정 | 가상 IP 충돌 가능, 영역 장애는 못 막음 | 영역을 나눈 배치와 가상 IP 예약 |
| 외부 복사가 시험 스크립트로만 이뤄짐 | 상시 예약 없음 | cron 등으로 주기 복사, 큰 데이터로 RTO 재측정 |
| 모니터링 | Prometheus/Grafana 미설치, 시험별 CPU 샘플로 대체 | LB 연결 수와 5xx 경보 추가 |
| 부하 생성기 1 vCPU | 500 VU가 측정 상한 | 부하 생성기 증설로 1,000 VU 이상 측정 |
| 반복성 | 500 VU 지연이 시험마다 흔들림 | 같은 조건으로 5회 이상 반복해 분산 보고 |
| 워커 IP 수동 입력 | 공급자 제약 | CloudStack API로 조회하는 스크립트 |
