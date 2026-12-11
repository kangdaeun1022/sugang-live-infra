# S1. 장애: 오픈 중 앱 파드 / 워커 노드 상실

## 설정과 목표
- 상황: 수강신청 라운드가 진행되는 동안 앱 파드 하나가 죽거나, 워커 노드 하나가 네트워크에서 사라진다. 사용자는 계속 접속 중이다.
- 부하: 초당 150건 고정(`tests/k6/steady.js`, `/api/time`과 `/battle` 절반씩), 180초.
- 목표: 오류율 < 0.1%, 복구는 사람 개입 없이 자동.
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

## 무효 처리한 시도
- `systemctl stop containerd kubelet`: 컨테이너가 계속 살아 있어 장애가 아니다. 오류 0건이 나왔지만 시험으로 인정하지 않는다 (`evidence/s1/invalid-containerd-stop-*`).
- iptables `INPUT` 체인 차단: kube-proxy가 PREROUTING에서 먼저 DNAT해 규칙에 걸리지 않았다 (`invalid-input-chain-*`). `raw/PREROUTING` 차단으로 바꿔서 실제 장애가 걸렸다.
- 첫 노드 시험의 오류 313건은 부하 시작 직후 구간(주입 전)에 몰려 있어 장애와 무관하다고 판단했고 워밍업 45초를 두도록 시험을 다시 설계했다.

## S1 이후 추가 대응: LB 장애

S1 시험 때 LB는 1대여서 LB가 멈추면 서비스 전체가 멈췄다. 파드·노드 시험과 별도로, 오픈 중 LB가 죽는 경우를 이후에 다시 다뤘다. 시험 대상은 가상 IP를 가진 LB의 nginx 프로세스(2회)와 그 LB VM의 네트워크 인터페이스(1회)다.

| 항목 | 전 (LB 1대) | 후 (LB 2대, keepalived 가상 IP) |
|---|---|---|
| 장애 시 동작 | 서비스 전체 중단. 사람이 `terraform apply -replace=cloudstack_instance.lb` 실행 | 백업 LB가 가상 IP를 자동으로 이어받음 |
| 복구 시간 | LB VM 생성 22 s(Terraform 기준, `docs/build.md`). 감지, 명령, nginx 기동 시간은 미측정 | 연속 실패 구간 3.5 s(1차), 2.3 s(2차), VM 네트워크 단절 3.0 s |
| 시험 중 요청 실패 | 시험하지 않음 | 595건 중 38건, 628건 중 25건, 619건 중 4건 (장애와 무관한 단발 실패 6건 포함) |
| 추가 비용 | 없음 | Small VM 1대, AWS 비교 월 $12 |

Terraform 변경은 세 곳이다. `terraform/stack/lb.tf`에 `cloudstack_instance.lb2`를 추가했고 `lb_vip`가 있을 때만 만들어진다. `templates/lb.cloud-init.tftpl`에 keepalived 설정(VRRP id 187, 우선순위 150과 100, `systemctl is-active nginx` 검사)을 넣었다. `variables.tf`에 `lb_vip`를 추가했다. 적용 전에 `plan`에서 LB 자원만 바뀌는지(추가 2, 삭제 1) 확인했다.

| 시각 (12월 11일 KST) | 사건 | 관찰·대응 |
|---|---|---|
| 시각 기록 없음 | 두 번째 LB와 keepalived 첫 적용 | 두 LB 모두 nginx는 떴지만 가상 IP를 갖지 못함. `journalctl -u keepalived`에서 `pidof` 검사 실패를 확인(`ai-log.md` 17번) |
| 시각 기록 없음 | 검사 명령을 바꿔 두 LB 재생성 | 우선순위 150인 LB가 마스터가 되고 가상 IP에서 HTTP 200 |
| 14:01 | 1차 전환 시험 | nginx 중지 뒤 연속 실패 3.5 s, 이후 백업 LB가 응답 |
| 14:12 | 2차 전환 시험, 장애 중 가상 IP 소유자 기록 | 연속 실패 2.3 s, t=25 s에 가상 IP가 백업 LB에 있음 |
| 17:17 | VM 네트워크 단절 첫 시험 | 장애는 걸렸지만(keepalived FAULT) 출력이 1초 타임아웃 실패들을 따로 쪼갬. 결과를 버리고 스크립트 수정(`ai-log.md` 24번) |
| 17:20:21 | 가상 IP를 가진 LB의 `ens3`를 30초 동안 내림 | LB1 FAULT, 17:20:24 LB2 MASTER. 연속 실패 3.0 s(3건) |
| 17:20:51 | 인터페이스 복구 | 3초 뒤 LB1이 가상 IP를 되찾음, 실패 없음 |

범위는 이렇다. nginx 프로세스 장애와 VM 네트워크 단절을 시험했고, VM 전원을 끄는 시험과 페이지·API 요청의 전환 중 오류율은 시험하지 않았다. 두 LB는 같은 네트워크에 있고, 가상 IP는 공유 /16의 미사용 주소를 직접 골라서 다른 학생 VM과 충돌할 수 있다. 원본: `evidence/failover/2026-12-11-1401-lb-failover.txt`, `2026-12-11-1412-lb-failover.txt`, `2026-12-11-1720-lb-failover-link.txt`, 측정 스크립트 `scripts/lb-failover-test.sh`.

## 포스트모템
- 영향: 개선 전에는 파드 1개 상실이 31초 전면 장애로 이어졌다. 수강신청 연습에서는 오픈 시점의 31초가 이벤트 전체에 해당한다.
- 근본 원인: 초기 구성이 복제본 1개였고, 복제본 사이에 장애를 격리할 설정(분산, PDB)이 없었다. 복구 시간은 JVM 기동과 readiness 통과 시간(약 30초)이 결정했다.
- 결과: 파드와 노드 장애 모두 자동 복구. LB가 장애 노드를 우회해 사용자 오류가 거의 없다.
- 남은 위험 (SPOF): 컨트롤 플레인 노드 1개, DB VM 1개. 이 둘은 장애 시 수동 복구가 필요하다. LB는 이 시험 때 1대였고 이후 2대와 가상 IP로 이중화했다(`docs/design.md` 2.5절). DB는 같은 VM에서 PITR을 시험했다. DB 디스크를 잃으면 백업도 함께 유실된다.
- 재발 방지: 복제본 3개 이상, 분산, PDB는 매니페스트에 고정했다. `policy/k8s.rego`는 리소스 제한과 non-root를 검사한다. LB 이중화는 이후 추가했다(위 절). 다음 후보는 DB 복제본 1대 추가다. 비용 대비 효과는 보고서에서 비교한다.
- 교훈: 첫 노드 장애 시험이 "성공"으로 나왔지만 실제로는 장애가 걸리지 않은 시험이었다. 결과를 믿기 전에 장애가 실제로 걸렸는지(노드 상태, LB 오류 로그)를 먼저 확인해야 한다.
