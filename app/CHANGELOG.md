# 변경 내역

형식은 [Keep a Changelog](https://keepachangelog.com/ko/1.1.0/)를 따른다. 버전은 README의 "지금 되는 것"과 맞춘다.

## [Unreleased]

### 추가
- 요구사항 추적표 `docs/requirements.md`, ERD `docs/erd.md`, API 명세 `docs/api.md`
- GitHub Actions CI (`./gradlew test`), PR 템플릿
- 이 변경 내역 파일

### 변경
- `build.gradle` 버전을 README와 같은 0.2.0으로 맞춤

## [0.2.0] - 2026-10-06

### 추가
- 학점(19), 시간표 겹침 규칙과 참가자 행 잠금 (ADR 002-1)
- 처리 중 클릭 대기열 (ADR 002-2)
- 순위 인덱스 정렬 방향 변경, Flyway V3 (ADR 001)
- 신청 단계별 Timer, 결과별 Counter, 정각 몰림 k6 시나리오 (ADR 002-5)
- 동시 신청 수 상한 `APP_LIVE_APPLY_CONCURRENCY` (ADR 003)
- 로그인 시간창: 도착 시각 기준 표시, 유예 없음 (ADR 004)
- 후보 기술 5개 필요성 검증 문서 (ADR 001)

### 변경
- 첫 화면을 연습 모드(기존 서비스 연결)와 대결 모드(`/battle`)로 나눔

## [0.1.0] - 2026-10-03

### 추가
- 내 시간표 연습 세트, 공유 코드, 기록 모드, 세트 순위
- 단국대 수강신청 화면 스킨, Flyway V2
- 우리끼리 라운드: 정각 5초 전 정원 확정, 좌석 조건부 UPDATE, 마감 후 한 번 정산
- 닉네임 서명 쿠키, Testcontainers MySQL 8.4 테스트

[Unreleased]: https://github.com/kangdaeun1022/sugang-live/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/kangdaeun1022/sugang-live/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/kangdaeun1022/sugang-live/releases/tag/v0.1.0
