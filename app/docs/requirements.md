# 요구사항과 추적표

- 기준 버전: 0.2.0 (2026-10-06)
- 정리한 날: 2026-11-08
- 요구사항마다 어디서 나왔는지, 어떤 설계로 풀었는지, 무엇으로 확인했는지를 한 줄로 잇는다.
- "기존 서비스"는 2026년 2월부터 운영 중인 [lab412sugang2/sugang](https://github.com/lab412sugang2/sugang)이다.

## 1. 기능 요구사항

| ID | 요구사항 | 출처 | 설계 | 구현 | 검증 |
|---|---|---|---|---|---|
| FR-01 | 실제로 넣을 과목(코드, 분반, 과목명, 학점, 교수, 시간)으로 연습 세트를 만들고 8자리 코드로 공유한다 | 서비스 목적: 내 시간표로 연습 | 세트와 과목 분리, `uk_set_course(set_id, code, division)` | `PracticeService.createSet`, `CourseInput`, `ShareCode` | `CourseInputTest` 3건, `PageFlowTest.닉네임부터_세트_생성_연습_신청까지_화면이_이어진다`, `PageFlowTest.세트_입력이_틀리면_입력값을_유지한_채_다시_보여준다` |
| FR-02 | 기록 모드는 서버가 오픈 시각을 정하고, 정각 전 신청은 거부하면서 횟수를 센다 | 실제 수강신청에서 정각 전 클릭이 흔함 | 오픈 시각과 판단을 DB `NOW(3)` 하나로 (NFR-02) | `PracticeService.startAttempt`, `PracticeService.apply` | `PracticeFlowIntegrationTest.정각_전_신청은_거부하고_정각_전_클릭_수를_센다` |
| FR-03 | 첫 신청과 마지막 신청이 오픈보다 몇 ms 늦었는지 서버 수신 시각으로 기록하고, 다시 끝내도 기록이 바뀌지 않는다 | 기록이 화면 시계에 따라 달라지면 안 됨 | 수신 시각은 서버에서 기록, 확정은 `finished_at IS NULL` 조건부 UPDATE 한 문장으로 한 번만 | `PracticeService.finish`, `PracticeRepository.finish` | `PracticeFlowIntegrationTest.끝내면_서버_수신_시각으로_기록을_확정하고_다시_끝내도_그대로다`, `PracticeFlowIntegrationTest.마감_시각이_지나면_거부한다` |
| FR-04 | 같은 과목을 여러 번 눌러도 한 번만 신청된다. 남의 세트 과목은 신청할 수 없다 | 더블클릭, 재시도 | PK `(attempt_id, course_id)`, `(round_id, course_id, participant_id)` | `PracticeRepository`, `LiveRepository` | `PracticeFlowIntegrationTest.열린_뒤에는_신청되고_중복과_남의_과목은_거부한다`, `LiveEdgeConcurrencyTest.같은_사람이_같은_과목을_동시에_10번_눌러도_1건만_남는다` |
| FR-05 | 세트 순위는 성공 과목이 많고 마지막 신청이 빠른 순이다 | 연습 결과 비교 | 내림차순 복합 인덱스 (ADR 001, Flyway V3) | `PracticeService.rankings`, `V3__ranking_index_order.sql` | `PracticeFlowIntegrationTest.순위는_성공_과목이_많고_마지막_신청이_빠른_순이다`, ADR 001 `EXPLAIN ANALYZE` |
| FR-06 | 신청 학점은 19학점을 넘지 않고, 시간표가 겹치는 과목은 거부한다. 한 사람이 동시에 여러 과목을 보내도 지킨다 | 실제 수강신청 규칙 | 참가자 행(기록 모드는 시도 행) `FOR UPDATE` 뒤 규칙 검사 (ADR 002-1) | `CourseRules.check`, `LiveRepository`, `PracticeRepository.lockAttemptAndCheckClosed` | `CourseRulesTest` 4건, `LiveRulesConcurrencyTest` 2건, `InnoDbReadBehaviorTest` 4건 (잠금 없이는 둘 다 통과, 잠그기 전에 일반 SELECT를 하면 잠가도 옛 스냅샷으로 판단) |
| FR-07 | 우리끼리 라운드의 정원은 정각 5초 전 참가자 수 × 비율로 한 번만 정한다 | 적게 모여도 경쟁이 생겨야 함 | 라운드 행 조건부 UPDATE로 "한 번만" | `LiveService.fixSeatsIfDue` | `LiveRoundIntegrationTest.정원은_정각_5초_전_참가자_수로_한_번만_정한다` |
| FR-08 | 정원을 넘겨 등록되지 않는다 | 기존 서비스에서 정원 10명 강의에 동시 100건을 보내자 13명이 등록됨 | 좌석 조건부 UPDATE, 실패하면 신청 기록도 되돌림 | `LiveService.apply` | `LiveRoundIntegrationTest.정원_3명인_과목에_30명이_동시에_신청해도_3명만_성공한다`, `LiveEdgeConcurrencyTest.한_자리_남은_과목에_50명이_동시에_신청하면_정확히_1명만_성공한다` (3회), `LiveEdgeConcurrencyTest.정원이_정해진_뒤_들어온_참가자까지_몰려도_정원을_넘지_않는다` |
| FR-09 | 정각 전, 중복, 미참가, 마감 후 신청을 구분해 다른 메시지로 거부한다 | 사용자가 왜 실패했는지 알아야 함 | `ApplyResult` 결과 코드 | `ApplyResult`, `LiveService.apply` | `LiveRoundIntegrationTest.정각_전_중복_미참가_마감_후_신청을_구분해_거부한다`, `LiveEdgeConcurrencyTest.마감_시각에_몰린_요청은_마감_전에_도착한_것만_남는다` |
| FR-10 | 신청을 삭제하면 자리가 돌아온다 | 실제 수강신청 동작 | 신청 삭제와 좌석 감소를 한 트랜잭션에서 | `LiveService.cancel` | `LiveRoundIntegrationTest.신청을_삭제하면_자리가_돌아온다`, `LiveEdgeConcurrencyTest.신청과_취소가_동시에_섞여도_좌석_수와_신청_건수가_같다` (3회) |
| FR-11 | 마감 뒤 순위는 한 번만 정산하고 결과 화면은 정산 표만 읽는다 | 결과 화면이 몰려도 매번 다시 계산하지 않음 | 라운드 행 조건부 UPDATE + `INSERT … SELECT` `RANK()` (ADR 001-3) | `LiveService.settleIfDue` | `LiveRoundIntegrationTest.마감_후_한_번만_정산하고_많이_빨리_신청한_순으로_순위를_매긴다` |
| FR-12 | 응답을 기다리는 중에 누른 과목도 사라지지 않고 차례로 신청된다 | 기존 서비스 피드백 "5과목 중 하나가 안 눌린다" | 처리 중 클릭을 버리지 않고 대기열에 넣음 (ADR 002-2) | `static/dku-planner.js` | `experiments/browser/click_live.mjs` (지연 300ms, 간격 200/100ms 4회 모두 5/5). 자동 테스트 없음 |
| FR-13 | 로그인 시간창은 유예 없이 판단하고, 화면은 "지금 누르면 서버에 도착할 시각" 기준으로 보여준다 | 기존 서비스 피드백 "시간 초가 안 맞는다", 당시 3초 유예로 대응 | 최소 왕복 보정 + 도착 시각 표시 + 경계 30ms 여유 (ADR 004) | `LoginWindowController`, `static/clock.js` | `experiments/browser/login_window.mjs`, `login_window-result-2026-10-06.txt` (마감 직전 거부 8/8 → 0/8). 서버 판단은 `LoginWindowControllerTest` (경계 1ms, 유예 없음). 화면 표시는 자동 테스트 없음 |

## 2. 비기능 요구사항

| ID | 요구사항 | 출처 | 설계 | 구현 | 검증 |
|---|---|---|---|---|---|
| NFR-01 | 학번, 비밀번호를 받지 않는다. 신원은 닉네임과 서명된 쿠키뿐이다 | 기존 서비스에 학번이 로그에 평문으로 남는 문제 | HMAC 서명 쿠키, 서버 세션 없음 | `ParticipantCookie` | `ParticipantCookieTest` 5건, `PageFlowTest.쿠키_없이_신청하면_401` |
| NFR-02 | 정각 판단의 기준 시계는 하나다 | 로컬 측정에서 DB 컨테이너 시계가 Mac 시계보다 약 2.08초 빨랐음 (ADR 002-3) | 판단과 수신 시각 기록을 DB `NOW(3)` 한 문장에서 | `PracticeRepository`, `LiveRepository` | `PageFlowTest.시각_API는_캐시를_막는다`, `experiments/browser/clock_error.mjs` |
| NFR-03 | 로그인 뒤 이동 주소로 외부 사이트를 받지 않는다 | 오픈 리다이렉트 방지 | `next`는 내부 경로만 허용 | `PageController.nickname` | `PageFlowTest.외부_주소로는_리다이렉트하지_않는다` |
| NFR-04 | 정각에 몰려도 가장 늦은 응답(p99)을 줄이고 정합성은 유지한다 | 커넥션 풀 10 → 30에서 좌석 UPDATE p95 8ms → 48ms (ADR 002-5) | 서버 안 동시 신청 수 상한, 공정 세마포어 (ADR 003) | `LiveService` (`APP_LIVE_APPLY_CONCURRENCY`) | `experiments/k6/round-spike.js`, `experiments/k6/results/2026-10-06-*` (p99 500~522ms → 279~314ms, 성공 63·마감 537 동일). 로컬 측정만 |
| NFR-05 | 신청이 느려지면 어느 단계에서 느린지 나눠 볼 수 있다 | 기존 서비스에서 단계별 Timer로 잠금 경합을 찾음 (ADR 001-4) | 단계별 Timer, 결과별 Counter | `sugang.live.apply.phase`, `sugang.live.apply.result`, `sugang.live.apply.admission_wait`, `sugang.login_window.result` | ADR 002-5 측정에 사용 |
| NFR-06 | 테스트는 운영과 같은 DB에서 돈다 | `NOW(3)`, `TIMESTAMPDIFF`, 다중 테이블 UPDATE, 행 잠금은 H2와 동작이 다름 | Testcontainers MySQL 8.4 | `TestcontainersConfig` | 모든 통합 테스트 |

## 3. 검증 공백

자동 테스트로 지키지 못하는 요구사항이다. 다음에 바꿀 때 회귀를 놓칠 수 있다.

| ID | 지금 | 할 일 |
|---|---|---|
| FR-12 | 브라우저 실험 스크립트로 한 번 측정 | 지연을 건 브라우저 테스트로 CI에서 돌리기 |
| FR-13 | 서버 판단은 단위 테스트로 지킴 (2026-11-09). 화면 표시(도착 시각 기준)는 브라우저 실험 스크립트로 한 번 측정 | 화면 표시를 지연을 건 브라우저 테스트로 |
| FR-02 | 정각 전 연타가 정각 직후 신청을 늦추는지 로컬 k6로 측정, 차이 없음 (ADR 005) | 실제 라운드에서 `TOO_EARLY` 비율과 입장 대기 확인 |
| NFR-04 | 로컬 한 대에서 k6 측정 | 배포 환경, 서버 여러 대에서 다시 측정 (ADR 003 한계) |
