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

1. `terraform apply`로 CKS 클러스터(4노드), DB VM, LB VM을 만든다. 키는 환경변수로 넘긴다. DB와 LB는 cloud-init이 MySQL과 Nginx를 설치한다.
2. `scripts/bootstrap-kubectl.sh`로 컨트롤 노드의 `cloud` 계정에 kubeconfig와 kubectl을 준비하고, `scripts/create-secret.sh`로 K8s Secret을 만든다. Secret 값은 저장소에 없다.
3. `scripts/deploy.sh`로 `k8s/app.yaml`을 적용한다.
4. `scripts/install-addons.sh`로 metrics-server를 설치한다.
5. `scripts/run-load.sh`로 부하를 걸어 확인한다.

## 2.4 장애 흐름과 대응

- 파드 종료: ReplicaSet이 새 파드를 만들고 나머지 파드가 요청을 받는다. 오류 0%.
- 워커 노드 불통: LB가 연결 타임아웃 3 s 뒤 다음 노드로 재시도한다. 오류 0.004%.
- DB 장애: 덤프와 binlog를 부하 생성기 VM에 복사해 두고, MySQL을 멈춘 상황에서 그 복사본만으로 임시 VM에 DB와 앱을 복구했다(138~157초, 5.3절). 복사는 시험 스크립트가 하고 상시 예약은 없다. DB VM이 멈추면 사람이 복구해야 한다.
- LB VM 상실: `apply -replace`로 22 s에 다시 만든다(수동). 재생성 뒤 IP가 같았다.

## 2.5 단일 장애점과 수용 위험
| 구성요소 | 개수 | 장애 영향 | 대응 | 판단 |
|---|---|---|---|---|
| 앱 파드 | 3~6 | 없음 (자동 복구) | HPA, PDB, 분산 | 해결 |
| 워커 노드 | 3 | 없음 (LB 우회) | 노드 분산 | 해결 |
| Nginx LB VM | 1 | 전체 중단 | `-replace` 22초로 재생성 | 수용 (이중화는 고정 IP 공유가 필요해 Shared Network에서 어려움) |
| DB VM | 1 | 전체 중단. 복구는 수동 | 부하 생성기 VM의 외부 복사본으로 임시 VM에 복구(실측 138~157 s). 상시 복사 예약은 향후 과제 | 수용 (복제본은 쓰기 지연과 비용 증가) |
| 컨트롤 플레인 | 1 | 새 파드 생성과 스케줄 불가, 기존 파드는 계속 처리 | 클러스터 재생성 | 수용 (HA 컨트롤 플레인은 쿼터 초과) |
| Shared Network | 1 | 학생 전체 공유 | ufw, SSH 키, NetworkPolicy | 수용 위험 |

후속 검증은 서비스 전체가 멈추는 경로부터 진행한다. DB 백업은 별도 스토리지에 보관하고, 새 DB 복구 및 앱 연결 전환 후 로그인·조회·신청을 점검한다. LB에는 서로 다른 장애 영역에 두 번째 인스턴스와 함께 정상 LB로만 요청을 전달하는 상위 진입점을 둔다. 컨트롤 플레인은 운영 환경에서 과반수 쿼럼이 유지되는 구성을 쓴다. 관리 접근은 VPN·관리 대역으로, DB 접근은 앱 워크로드 대역으로 분리한다. 관리망·앱·DB 각각에 대해 허용과 차단을 둘 다 시험해야 한다.

## 2.6 대안 비교
| 결정 | 선택 | 대안 | 이유 |
|---|---|---|---|
| 워크로드 | Kubernetes(CKS) | VM + Nginx만 | 과목 W11~W14 범위를 쓰고 HPA, 롤링 업데이트, 자기 복구를 실제로 검증할 수 있다. 비용은 컨트롤 노드 1대 추가. |
| 로드밸런서 | Nginx VM | 클러스터 Ingress | LB가 클러스터 밖에 있어 클러스터 장애 때도 오류 응답과 로그를 직접 본다. 연결 한도를 Terraform으로 통제. |
| DB | VM 위 MySQL | 클러스터 안 StatefulSet | 상태를 클러스터 수명과 분리해 클러스터 재생성이 데이터에 닿지 않는다. 디스크 성능이 예측 가능. |
| 확장 방식 | HPA + 노드 수 변수 | 고정 대수 | 정각 몰림은 시점이 알려져 있어 사전 확장도 가능하다(사전 확장은 효과를 입증하지 못함, `evidence/05`). |
| 이미지 | 호스트에서 jar 빌드 후 런타임 이미지만 | 이미지 안에서 Gradle 빌드 | 빌드 시간 단축과 최종 이미지 최소화. |
| 시크릿 | macOS Keychain, 환경변수 `TF_VAR_*`, K8s Secret은 stdin 파이프 | tfvars 파일 | 저장소와 명령 예시에서 비밀 값을 직접 다루지 않도록 했다. |

## 2.7 캐시 판단
정각 몰림의 읽기는 `/battle`, `/play`, `/api/time`, `/status`가 대부분이지만 `/play`는 사용자 쿠키에 의존하고 `/status`와 `/api/time`은 서버 시각을 담은 `no-store` 응답이다. 이 서비스는 응답이 사용자와 시각에 묶여 있어 프록시 캐시로 얻는 이득이 작다. 읽기 600 req/s에서도 p95 7 ms라 읽기는 병목이 아니었다(`evidence/05`). 그래서 이번에는 Nginx `proxy_cache`를 도입하지 않았다. 병목이 쓰기 경로(좌석 한 행)에 있음을 측정으로 확인했다. 캐시는 읽기가 병목이 되면 정적 자원 경로부터 도입한다.
