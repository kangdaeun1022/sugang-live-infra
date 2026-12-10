-- 순위는 success_count DESC, last_offset_ms ASC 로 정렬한다.
-- 둘 다 오름차순인 인덱스로는 방향이 섞인 정렬을 그대로 읽지 못해 filesort가 난다(docs/decisions/001).
ALTER TABLE practice_attempt
    DROP INDEX idx_attempt_rank,
    ADD INDEX idx_attempt_rank (set_id, success_count DESC, last_offset_ms ASC);
