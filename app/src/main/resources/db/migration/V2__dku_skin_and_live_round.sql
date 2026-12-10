ALTER TABLE practice_set ADD COLUMN skin VARCHAR(8) NOT NULL DEFAULT 'DKU';
ALTER TABLE practice_set_course ADD COLUMN professor VARCHAR(50) NOT NULL DEFAULT '';

-- 우리끼리 라운드. 과목은 연습 세트에서 가져온다.
CREATE TABLE live_round (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    set_id          BIGINT      NOT NULL,
    invite_code     CHAR(8)     NOT NULL UNIQUE,
    title           VARCHAR(50) NOT NULL,
    host_id         CHAR(16)    NOT NULL,
    seat_ratio_pct  INT         NOT NULL,
    opens_at        DATETIME(3) NOT NULL,
    closes_at       DATETIME(3) NOT NULL,
    seats_fixed_at  DATETIME(3) NULL,
    settled_at      DATETIME(3) NULL,
    created_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_round_set FOREIGN KEY (set_id) REFERENCES practice_set (id)
);

CREATE TABLE live_participant (
    round_id        BIGINT      NOT NULL,
    participant_id  CHAR(16)    NOT NULL,
    nickname        VARCHAR(20) NOT NULL,
    ref             VARCHAR(32) NULL,
    joined_at       DATETIME(3) NOT NULL,
    PRIMARY KEY (round_id, participant_id),
    CONSTRAINT fk_participant_round FOREIGN KEY (round_id) REFERENCES live_round (id)
);

-- 과목별 정원. 정각 5초 전 참가자 수로 한 번 정한다.
CREATE TABLE live_seat (
    round_id       BIGINT NOT NULL,
    course_id      BIGINT NOT NULL,
    limit_count    INT    NOT NULL,
    applied_count  INT    NOT NULL DEFAULT 0,
    PRIMARY KEY (round_id, course_id),
    CONSTRAINT fk_seat_round FOREIGN KEY (round_id) REFERENCES live_round (id),
    CONSTRAINT fk_seat_course FOREIGN KEY (course_id) REFERENCES practice_set_course (id)
);

CREATE TABLE live_application (
    round_id        BIGINT      NOT NULL,
    course_id       BIGINT      NOT NULL,
    participant_id  CHAR(16)    NOT NULL,
    received_at     DATETIME(3) NOT NULL,
    PRIMARY KEY (round_id, course_id, participant_id),
    KEY idx_application_participant (round_id, participant_id),
    CONSTRAINT fk_application_round FOREIGN KEY (round_id) REFERENCES live_round (id)
);

-- 마감 후 한 번만 정산한다. 결과 화면은 이 테이블만 읽는다.
CREATE TABLE live_result (
    round_id         BIGINT      NOT NULL,
    participant_id   CHAR(16)    NOT NULL,
    nickname         VARCHAR(20) NOT NULL,
    success_count    INT         NOT NULL,
    first_offset_ms  INT         NULL,
    last_offset_ms   INT         NULL,
    rank_no          INT         NOT NULL,
    PRIMARY KEY (round_id, participant_id),
    KEY idx_result_rank (round_id, rank_no)
);
