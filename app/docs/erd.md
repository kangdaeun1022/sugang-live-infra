# ERD

- 기준: Flyway `V1__practice.sql`, `V2__dku_skin_and_live_round.sql`, `V3__ranking_index_order.sql`
- 스키마를 바꿀 때는 새 마이그레이션 파일을 추가하고 이 문서도 같이 고친다.

```mermaid
erDiagram
    practice_set ||--o{ practice_set_course : "과목"
    practice_set ||--o{ practice_attempt : "기록 모드 한 판"
    practice_attempt ||--o{ practice_apply : "신청"
    practice_set_course ||--o{ practice_apply : "신청된 과목"
    practice_set ||--o{ live_round : "라운드 과목 출처"
    live_round ||--o{ live_participant : "참가"
    live_round ||--o{ live_seat : "과목별 정원"
    practice_set_course ||--o{ live_seat : "정원 대상 과목"
    live_round ||--o{ live_application : "신청"
    live_round ||--o{ live_result : "정산 결과"

    practice_set {
        BIGINT id PK
        CHAR8 share_code UK
        VARCHAR50 title
        CHAR16 owner_id
        VARCHAR8 skin "기본값 DKU"
        DATETIME3 created_at
    }
    practice_set_course {
        BIGINT id PK
        BIGINT set_id FK
        VARCHAR20 code
        INT division
        VARCHAR100 name
        INT credit
        VARCHAR50 professor
        VARCHAR120 schedule
    }
    practice_attempt {
        BIGINT id PK
        BIGINT set_id FK
        CHAR16 participant_id
        VARCHAR20 nickname
        DATETIME3 opens_at
        DATETIME3 closes_at
        INT early_clicks
        DATETIME3 finished_at
        INT success_count
        INT first_offset_ms
        INT last_offset_ms
    }
    practice_apply {
        BIGINT attempt_id PK,FK
        BIGINT course_id PK,FK
        DATETIME3 received_at
    }
    live_round {
        BIGINT id PK
        BIGINT set_id FK
        CHAR8 invite_code UK
        VARCHAR50 title
        CHAR16 host_id
        INT seat_ratio_pct
        DATETIME3 opens_at
        DATETIME3 closes_at
        DATETIME3 seats_fixed_at
        DATETIME3 settled_at
    }
    live_participant {
        BIGINT round_id PK,FK
        CHAR16 participant_id PK
        VARCHAR20 nickname
        VARCHAR32 ref
        DATETIME3 joined_at
    }
    live_seat {
        BIGINT round_id PK,FK
        BIGINT course_id PK,FK
        INT limit_count
        INT applied_count
    }
    live_application {
        BIGINT round_id PK,FK
        BIGINT course_id PK
        CHAR16 participant_id PK
        DATETIME3 received_at
    }
    live_result {
        BIGINT round_id PK
        CHAR16 participant_id PK
        VARCHAR20 nickname
        INT success_count
        INT first_offset_ms
        INT last_offset_ms
        INT rank_no
    }
```

## 설계 메모

| 테이블 | 키, 인덱스 | 이유 |
|---|---|---|
| `practice_apply` | PK `(attempt_id, course_id)` | 같은 판에서 같은 과목은 한 번만 (FR-04) |
| `practice_attempt` | `idx_attempt_rank (set_id, success_count DESC, last_offset_ms ASC)` | 순위 정렬 방향과 맞춰 filesort 제거 (ADR 001, V3) |
| `live_seat` | `applied_count`를 정원보다 작을 때만 UPDATE | 정원 초과 방지 (FR-08). 신청 경로에서 이 행만 잠근다 |
| `live_application` | PK `(round_id, course_id, participant_id)`, `idx_application_participant (round_id, participant_id)` | 중복 신청은 INSERT 단계의 PK에서 막혀 좌석 행까지 가지 않음. 내 신청 목록 조회용 인덱스 |
| `live_round` | `seats_fixed_at`, `settled_at` | NULL일 때만 UPDATE해서 정원 확정과 정산을 한 번만 (FR-07, FR-11) |
| `live_result` | `idx_result_rank (round_id, rank_no)` | 결과 화면은 이 표만 순위 순으로 읽음 |

- 회원 테이블이 없다. `participant_id`, `owner_id`, `host_id`는 서명 쿠키에 든 16자 ID다 (NFR-01).
- `live_application.course_id`와 `live_result`에는 외래키가 없다. 과목 존재는 신청 전에 `findRoundCourse`로 확인한다.
- 시각 컬럼은 모두 `DATETIME(3)`이다. 정각 판단을 ms 단위로 하기 때문이다 (NFR-02).
