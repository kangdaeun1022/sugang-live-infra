# 2. 설계 이유

## 2.1 구성도

![구성도. 원본은 docs/diagrams/architecture.drawio](../evidence/figures/fig-architecture.png)

- 네트워크: 모든 VM이 Solid Cloud의 Shared Network(10.0.0.0/16)에 있고 OpenVPN으로 접근한다. 공인 IP와 포트포워딩은 쓰지 않는다. Shared Network는 학생 전원이 공유하므로 L2/L3 격리를 직접 만들 수 없다. 그래서 접근 경로를 방화벽으로 나눴다. 사용자 요청은 LB 가상 IP의 80번으로만 들어오고, LB는 워커 NodePort로, 앱 파드는 워커 주소로 DB 3306에 간다. 관리 접속(SSH)은 VPN 게이트웨이에서 DB와 LB로만 열고, DB 3306은 워커와 부하 생성기 외에는 막았다(7.2절). 남는 위험은 보안 장에서 수용 위험으로 기록한다.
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
- LB VM 1대 장애: 두 번째 LB가 keepalived 가상 IP를 이어받는다. 가상 IP를 가진 LB의 nginx를 멈춘 시험 2회에서 백업 LB가 2.3초와 3.5초 뒤에 응답했고, LB VM의 네트워크를 끊은 시험에서는 3.0초 뒤에 응답했다(2.5절). 두 대가 모두 없어지면 `apply -replace`로 22 s에 다시 만든다(수동).

## 2.5 단일 장애점과 수용 위험
| 구성요소 | 개수 | 장애 영향 | 대응 | 판단 |
|---|---|---|---|---|
| 앱 파드 | 3~6 | 없음 (자동 복구) | HPA, PDB, 분산 | 해결 |
| 워커 노드 | 3 | 없음 (LB 우회) | 노드 분산 | 해결 |
| Nginx LB VM | 2 | 한 대의 nginx 장애 또는 VM 네트워크 단절 시 2.3~3.5초 실패 뒤 자동 전환 | keepalived(VRRP) 가상 IP, nginx 상태 검사. 두 대 모두 잃으면 `-replace` 22초 | 해결 (한 대 장애). 두 VM이 같은 네트워크에 있고, 가상 IP는 공유 /16에서 미사용 주소를 골라야 한다 |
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

VM 단위 장애도 시험했다(`FAULT=link`). 가상 IP를 가진 LB VM 안에서 네트워크 인터페이스(`ens3`)를 30초 동안 내렸다. 네트워크에서 보면 VM이 통째로 사라진 상태다. 인터페이스는 VM 안의 systemd 타이머가 다시 올려서 SSH 없이 복구된다.

| 지표 | VM 네트워크 단절 (17:20) |
|---|---:|
| 시험 요청 / 실패 | 619 / 4 |
| 연속 실패 구간 | 13.1 s에서 16.1 s (3.0 s, 3건. 실패 요청마다 1초 타임아웃을 채움) |
| 그 밖의 단발 실패 | 1건 (29.8 s) |
| keepalived 기록 | LB1 `ens3 down`, FAULT 17:20:21 → LB2 MASTER 17:20:24 (3초) |
| 장애 중 가상 IP 소유자 | 백업 LB (t=25 s에 확인) |
| 복구 뒤 | LB1 `ens3 up` 17:20:51, 3초 뒤 LB1이 가상 IP를 되찾음. 이때 실패 요청 없음 |

연속 실패 구간은 nginx를 멈춘 직후부터 백업 LB가 가상 IP를 이어받아 응답할 때까지다. 두 번의 길이가 달라서(3.5 s, 2.3 s) 분포는 말할 수 없다. 멈췄던 nginx를 다시 켠 뒤(각각 40.8 s, 40.5 s) 가상 IP는 원래 LB로 돌아와 있었다. 단발 실패 5건의 원인은 확인하지 못했다. 이 시험들이 확인한 것은 nginx 프로세스 장애와 VM 네트워크 단절 뒤 같은 가상 IP에서 정적 파일(`/app.css`) 응답이 회복되는 것까지다. VM 전원을 끄는 시험(하이퍼바이저 단위)과 페이지·API 요청의 전환 중 오류율은 시험하지 않았다. 스크립트는 중단돼도 nginx를 되살리는 정리 처리를 둔다. 원본: `evidence/failover/2026-12-11-1401-lb-failover.txt`, `2026-12-11-1412-lb-failover.txt`, `2026-12-11-1720-lb-failover-link.txt`. 가상 IP 주소는 다른 학생 VM이 같은 주소를 받으면 충돌한다. 새 LB 한 대로 쿼터는 12 vCPU / 24 GiB에서 13 vCPU / 26 GiB가 됐다.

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
