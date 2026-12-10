-- 내 시간표 연습 세트
CREATE TABLE practice_set (
    id          BIGINT PRIMARY KEY AUTO_INCREMENT,
    share_code  CHAR(8)     NOT NULL UNIQUE,
    title       VARCHAR(50) NOT NULL,
    owner_id    CHAR(16)    NOT NULL,
    created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE TABLE practice_set_course (
    id        BIGINT PRIMARY KEY AUTO_INCREMENT,
    set_id    BIGINT       NOT NULL,
    code      VARCHAR(20)  NOT NULL,
    division  INT          NOT NULL,
    name      VARCHAR(100) NOT NULL,
    credit    INT          NOT NULL,
    schedule  VARCHAR(120) NOT NULL,
    UNIQUE KEY uk_set_course (set_id, code, division),
    CONSTRAINT fk_course_set FOREIGN KEY (set_id) REFERENCES practice_set (id)
);

-- 기록 모드 한 판. 오픈 시각은 서버(DB)가 정한다.
CREATE TABLE practice_attempt (
    id               BIGINT PRIMARY KEY AUTO_INCREMENT,
    set_id           BIGINT      NOT NULL,
    participant_id   CHAR(16)    NOT NULL,
    nickname         VARCHAR(20) NOT NULL,
    opens_at         DATETIME(3) NOT NULL,
    closes_at        DATETIME(3) NOT NULL,
    early_clicks     INT         NOT NULL DEFAULT 0,
    finished_at      DATETIME(3) NULL,
    success_count    INT         NOT NULL DEFAULT 0,
    first_offset_ms  INT         NULL,
    last_offset_ms   INT         NULL,
    created_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_attempt_rank (set_id, success_count, last_offset_ms),
    CONSTRAINT fk_attempt_set FOREIGN KEY (set_id) REFERENCES practice_set (id)
);

CREATE TABLE practice_apply (
    attempt_id   BIGINT      NOT NULL,
    course_id    BIGINT      NOT NULL,
    received_at  DATETIME(3) NOT NULL,
    PRIMARY KEY (attempt_id, course_id),
    CONSTRAINT fk_apply_attempt FOREIGN KEY (attempt_id) REFERENCES practice_attempt (id),
    CONSTRAINT fk_apply_course FOREIGN KEY (course_id) REFERENCES practice_set_course (id)
);
