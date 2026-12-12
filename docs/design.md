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
