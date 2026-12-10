# API 명세

- 기준 버전: 0.2.0
- 인증: 닉네임을 정하면 HMAC 서명 쿠키가 발급된다. "쿠키" 표시가 있는 요청은 이 쿠키가 없거나 서명이 맞지 않으면 JSON API는 401, 화면은 닉네임 화면으로 보낸다.
- 오류 응답 본문: `{"message": "..."}`. 401은 "닉네임을 먼저 정해 주세요.", 404는 없는 대상의 이유.
- 시각 값은 모두 epoch ms이고 DB 시계(`NOW(3)`) 기준이다.

## JSON API

| 메서드 | 경로 | 쿠키 | 요청 | 응답 | 요구사항 |
|---|---|---|---|---|---|
| GET | `/api/time` | | | `{"now"}`. `Cache-Control: no-store` | NFR-02 |
| POST | `/api/attempts/{attemptId}/apply` | 필요 | `courseId` | `{"result", "message"}` | FR-02, FR-04, FR-06 |
| POST | `/api/attempts/{attemptId}/finish` | 필요 | | `{"successCount", "firstOffsetMs", "lastOffsetMs", "earlyClicks", "rank"}` | FR-03, FR-05 |
| GET | `/api/rounds/{code}/status` | | | `{"serverNow", "opensAt", "closesAt", "participants"}`. 정각 5초 전이 지났으면 이 호출에서 정원을 정한다. `no-store` | FR-07 |
| POST | `/api/rounds/{code}/apply` | 필요 | `courseId` | `{"result", "message", "applied", "limit"}`. 좌석 정보는 정원이 정해진 뒤에만 | FR-06, FR-08, FR-09, NFR-04 |
| POST | `/api/rounds/{code}/cancel` | 필요 | `courseId` | `{"deleted": true/false}` | FR-10 |
| POST | `/api/login-window/try` | | | `{"accepted", "cyclePosMs", "serverMs"}`. `no-store` | FR-13 |

### `result` 값 (`ApplyResult`)

| 값 | 메시지 | 언제 |
|---|---|---|
| `SUCCESS` | 수강신청 되었습니다. | |
| `TOO_EARLY` | 수강신청 기간이 아닙니다. | 오픈 전 (기록 모드는 횟수도 셈) |
| `CLOSED` | 신청 시간이 끝났습니다. | 마감 후 |
| `ALREADY_APPLIED` | 이미 신청된 과목입니다. | 같은 과목 재신청 |
| `FULL` | 마감된 강좌입니다. | 정원 참 |
| `CREDIT_EXCEEDED` | 신청 가능 학점을 초과했습니다. | 19학점 초과 |
| `TIME_CONFLICT` | 시간표가 중복되는 과목이 있습니다. | 요일, 교시 겹침 |
| `TRY_AGAIN` | 신청이 몰리고 있습니다. 잠시 후 다시 시도해 주세요. | 입장 제어 대기 한도(`APP_LIVE_APPLY_WAIT_MS`) 초과 |
| `NOT_JOINED` | 라운드에 참가한 뒤 신청할 수 있습니다. | 라운드 미참가 |
| `NOT_FOUND` | 존재하지 않는 과목입니다. | 세트나 라운드에 없는 과목 |

## 화면 (Thymeleaf)

| 메서드 | 경로 | 쿠키 | 요청 | 결과 |
|---|---|---|---|---|
| GET | `/` | | | 모드 선택. 연습 모드는 `APP_PRACTICE_URL`(기존 서비스)로 연결 |
| GET | `/battle` | | `next` (기본 `/battle`) | 대결 모드 홈, 닉네임 입력 |
| POST | `/nickname` | | `nickname`, `next` | 쿠키 발급 후 `next`로 이동. 외부 주소는 무시 (NFR-03) |
| GET | `/sets/new` | 필요 | | 세트 입력 화면 |
| POST | `/sets` | 필요 | `title`, `skin`(기본 `DKU`), 행마다 `code`, `division`, `name`, `credit`, `professor`, `schedule` | 세트 화면으로 이동. 틀리면 입력값을 유지하고 행 번호와 함께 다시 보여줌 |
| GET | `/sets/{shareCode}` | | | 세트와 순위 |
| POST | `/sets/{shareCode}/attempts` | 필요 | | 기록 모드 시작. 오픈 시각은 서버가 10초 뒤로 정함 |
| GET | `/attempts/{attemptId}` | 필요 | | 연습 화면 (단국대 화면 또는 기본 화면). 쿠키가 없거나 남의 기록이면 404 |
| GET | `/attempts/{attemptId}/result` | 필요 | | 결과와 공유 카드 |
| GET | `/rounds/new` | 필요 | `set` | 라운드 만들기 화면 |
| POST | `/rounds` | 필요 | `set`, `title`, `opensAt`, `minutes`, `ratio` | 라운드 생성. 오픈이 너무 가깝거나 비율이 범위를 벗어나면 거부 |
| GET | `/rounds/{code}` | | | 대기실. 없는 라운드는 404 |
| POST | `/rounds/{code}/join` | 필요 | `ref`(선택) | 참가 |
| GET | `/rounds/{code}/play` | 필요 | | 신청 화면 |
| GET | `/rounds/{code}/result` | | | 정산 결과. 마감 뒤 첫 요청이 정산 |
| GET | `/login-window` | | `mode` (`new` 기본, `old`는 비교 실험용) | 로그인 시간창 연습 |

## 운영 설정

| 환경 변수 | 뜻 |
|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | MySQL 8.0 이상 |
| `APP_COOKIE_SECRET` | 쿠키 서명 키 |
| `APP_COOKIE_SECURE` | 배포 시 `true` |
| `APP_PRACTICE_URL` | 연습 모드로 보낼 기존 서비스 주소 |
| `APP_LIVE_APPLY_CONCURRENCY` | 서버 한 대의 동시 신청 상한. 기본 0 = 끔 (ADR 003) |
| `APP_LIVE_APPLY_WAIT_MS` | 상한에 걸렸을 때 기다리는 최대 시간. 기본 3000 |

관측: `/actuator/prometheus`에서 `sugang.live.apply.phase`(단계별 Timer), `sugang.live.apply.result`(결과별 Counter), `sugang.live.apply.admission_wait`, `sugang.login_window.result`.
