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
정각 몰림의 읽기는 `/battle`, `/play`, `/api/time`, `/status`가 대부분이지만 `/play`는 사용자 쿠키에 의존하고 `/status`와 `/api/time`은 서버 시각을 담은 `no-store` 응답이다. 이 서비스는 응답이 사용자와 시각에 묶여 있어 프록시 캐시로 얻는 이득이 작다. 읽기 600 req/s에서도 p95 7 ms라 읽기는 병목이 아니었다(`evidence/05`). 그래서 이번에는 Nginx `proxy_cache`를 도입하지 않았고, 병목이 쓰기 경로(좌석 한 행)에 있음을 측정으로 확인했다. 캐시는 읽기가 병목이 되는 시점에 정적 자원 경로부터 도입한다.
