# sugang-live

내 시간표로 연습하는 수강신청 연습 서비스. 기존 서비스([lab412sugang2/sugang](https://github.com/lab412sugang2/sugang), 누적 사용자 4,000명+)를 운영하며 얻은 동시성·성능 측정 경험을 바탕으로 새로 설계한 버전이다.

## 지금 되는 것 (0.2.0)

- **내 시간표 연습 세트**: 실제로 넣을 과목 코드, 분반, 과목명, 학점, 시간을 입력해 세트를 만든다. 8자리 공유 코드로 동기에게 보낼 수 있다.
- **기록 모드**: 연습을 시작하면 서버가 10초 뒤를 오픈 시각으로 정한다. 정각 전 신청은 "수강신청 기간이 아닙니다"로 거부되고 횟수가 기록된다. 첫 신청과 마지막 신청이 오픈 시각보다 몇 ms 늦었는지 서버 수신 시각으로 계산한다.
- **세트 순위와 공유 카드**: 성공 과목 수, 마지막 신청 시각 순으로 순위를 매긴다. 결과 카드는 브라우저 Canvas로 그린다.
- **단국대 수강신청 화면**: 연습 세트마다 단국대 화면/기본 화면을 고른다. 더블클릭 신청, 알림창, 신청 내역, 시간표 표시를 재현했다.
- **우리끼리 라운드**: 초대 링크로 모인 사람들이 정해진 시각에 같은 과목을 두고 실제로 경쟁한다.
  - 정원은 정각 5초 전 참가자 수 × 비율로 한 번 정한다. 적게 모여도 경쟁이 생긴다.
  - 신청은 수신 시각 기록(정각 판단 포함) 뒤 좌석 조건부 UPDATE. 자리가 없으면 신청 기록까지 되돌린다.
  - 신청 삭제 시 자리가 돌아온다. 마감 뒤 첫 요청 하나가 순위를 한 번만 정산하고, 결과 화면은 정산 표만 읽는다.
- 학번, 비밀번호를 받지 않는다. 닉네임만 서명된 쿠키에 저장한다.

## 설계에서 정한 것

| 결정 | 이유 |
|---|---|
| 정각 판단과 수신 시각 기록을 DB `NOW(3)` 한 문장에서 처리 | 앱 서버가 여러 대여도 기준 시계가 하나다. 한 문장 안의 `NOW(3)`은 같은 값이다 |
| 서버 메모리 세션 대신 HMAC 서명 쿠키 | 서버를 늘려도 로그인이 풀리지 않는다. 저장할 값이 참가자 ID와 닉네임뿐이다 |
| 중복 신청은 PK `(attempt_id, course_id)`로 차단 | 더블클릭, 재시도가 와도 한 번만 기록된다 |
| 카운트다운 보정은 `/api/time`을 5번 재서 왕복이 가장 짧은 값 사용 | 페이지에 박힌 서버 시각은 전송 시간만큼 늦다 |
| 접근 로그 시각을 ms 단위로 기록, 쿼리스트링 제외 | 정각 기준 도착 분포를 다시 만들어 부하 테스트에 쓰기 위해 |
| JPA 대신 `JdbcClient`로 SQL 직접 작성 | 정각 판단 SQL이 핵심이라 쿼리가 그대로 보여야 한다 |
| 테스트는 H2가 아닌 Testcontainers MySQL 8.4 | `NOW(3)`, `TIMESTAMPDIFF`, 다중 테이블 UPDATE, 행 잠금 동작을 실제 DB로 확인 |
| 정원 확정, 결과 정산은 라운드 행 조건부 UPDATE로 "한 번만" | 서버가 여러 대여도 스케줄러 없이 이긴 요청 하나만 실행한다 |
| 신청은 INSERT(시각·참가 확인) → 좌석 UPDATE 순서 | 중복 신청은 PK에서 막혀 인기 과목 좌석 행(hot row)을 잠그지 않는다 |
| 마감 직후 결과 이동을 1~3초 흩음, 정원 확정 호출도 정각 4~5초 전 사이로 흩음 | 같은 순간 몰리는 두 번째 피크를 줄인다 |

## 화면 구성

- `/` 모드 선택: **연습 모드**는 운영 중인 기존 서비스(`APP_PRACTICE_URL`)로 연결, **대결 모드**(`/battle`)는 이 서비스.

## 다음 단계 (시험 뒤, 10/27~)

1. 배포: Render + Railway로 먼저 열기. MySQL 8.0 이상(`NOW(3)`, 내림차순 인덱스, `RANK()`), `APP_COOKIE_SECRET`, `APP_COOKIE_SECURE=true`, `APP_PRACTICE_URL`, `APP_LIVE_APPLY_CONCURRENCY` 설정
2. 기존 서비스의 학번 평문 로그 수정 여부 결정 (운영 중 서비스라 별도 결정)
3. 연습 모드를 이 서비스 안으로 옮기기: 로그인 시간창, 교과목번호 입력 신청 추가 후 기존 주소 연결
4. 11월 첫 라운드: 사전 수요 검증 공지(진행 기준 인원 먼저 결정), 실제 지표 수집
5. NCP에서 서버 1·2·4대, 사전 확장 vs 반응형 확장 실험

## 문서

| 문서 | 내용 |
|---|---|
| [docs/requirements.md](docs/requirements.md) | 요구사항과 추적표 (출처, 설계, 구현, 검증), 검증 공백 |
| [docs/decisions](docs/decisions) | 설계 결정 기록(ADR) 001~004, 결정마다 측정 근거 |
| [docs/erd.md](docs/erd.md) | ERD와 키, 인덱스 설계 이유 |
| [docs/api.md](docs/api.md) | JSON API, 화면 경로, 결과 코드, 운영 설정 |
| [CHANGELOG.md](CHANGELOG.md) | 버전별 변경 내역 |

## 개발 절차

1. 할 일은 GitHub 이슈로 만든다.
2. `main`에서 브랜치를 따서 작업하고 PR로 합친다. PR에는 관련 요구사항 ID와 확인 방법을 적는다 (`.github/pull_request_template.md`).
3. PR마다 CI가 `./gradlew test`를 돌린다. 통과해야 합친다.
4. 스키마는 Flyway 마이그레이션으로만 바꾸고 ERD를 같이 고친다. 설계 판단은 ADR로 남긴다.
5. 배포 단위마다 `vX.Y.Z` 태그를 달고 CHANGELOG를 갱신한다.

## 실행

```bash
cp .env.example .env            # 값 수정
docker compose up -d            # MySQL 8.4, 포트 3307
./gradlew bootRun               # http://localhost:8080
```

테스트는 Docker가 필요하다(Testcontainers).

```bash
./gradlew test
```

## 구조

```text
src/main/java/sugang
├─ participant   서명 쿠키, 닉네임 검증
├─ practice      연습 세트, 기록 모드 (PracticeRepository에 SQL)
├─ live          우리끼리 라운드 (LiveRepository에 정원·신청·정산 SQL)
└─ web           화면 컨트롤러, JSON API
src/main/resources
├─ db/migration  Flyway 스키마
├─ templates     Thymeleaf
└─ static        clock.js(시각 보정), dku-planner.js(단국대 화면), card.js(결과 카드), dku/(단국대 화면 자산)
```

단국대 화면 템플릿과 `static/dku/` 자산은 기존 3인 프로젝트(lab412sugang2/sugang, 강대운·김준수·서준영)에서 가져와 다듬었다.

> 연습용 서비스입니다. 실제 학교 수강신청 시스템과 관련이 없습니다.
