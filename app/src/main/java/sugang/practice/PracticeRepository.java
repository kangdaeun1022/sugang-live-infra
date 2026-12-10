package sugang.practice;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import sugang.practice.PracticeModels.Attempt;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeModels.PracticeSet;
import sugang.practice.PracticeModels.Ranking;

import java.util.List;
import java.util.Optional;

/**
 * 시각 판단은 전부 DB NOW(3) 하나로 한다. 앱 서버가 여러 대여도 기준 시계가 하나가 된다.
 */
@Repository
public class PracticeRepository {

    private static final String ATTEMPT_COLUMNS = """
            a.id, a.set_id, s.share_code, a.participant_id, a.nickname,
            ROUND(UNIX_TIMESTAMP(a.opens_at) * 1000) AS opens_at_ms,
            ROUND(UNIX_TIMESTAMP(a.closes_at) * 1000) AS closes_at_ms,
            ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000) AS server_now_ms,
            a.early_clicks, a.finished_at IS NOT NULL AS finished,
            a.success_count, a.first_offset_ms, a.last_offset_ms
            """;

    private static final RowMapper<Attempt> ATTEMPT = (rs, n) -> new Attempt(
            rs.getLong("id"), rs.getLong("set_id"), rs.getString("share_code"),
            rs.getString("participant_id"), rs.getString("nickname"),
            rs.getLong("opens_at_ms"), rs.getLong("closes_at_ms"), rs.getLong("server_now_ms"),
            rs.getInt("early_clicks"), rs.getBoolean("finished"), rs.getInt("success_count"),
            rs.getObject("first_offset_ms", Integer.class), rs.getObject("last_offset_ms", Integer.class));

    public static final RowMapper<Course> COURSE = (rs, n) -> new Course(rs.getLong("id"), rs.getString("code"),
            rs.getInt("division"), rs.getString("name"), rs.getInt("credit"), rs.getString("professor"),
            rs.getString("schedule"));

    private final JdbcClient jdbc;

    public PracticeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long insertSet(String shareCode, String title, String ownerId, String skin) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO practice_set (share_code, title, owner_id, skin) VALUES (:code, :title, :owner, :skin)")
                .param("code", shareCode)
                .param("skin", skin)
                .param("title", title)
                .param("owner", ownerId)
                .update(keyHolder);
        return keyHolder.getKey().longValue();
    }

    public void insertCourse(long setId, CourseInput course) {
        jdbc.sql("""
                        INSERT INTO practice_set_course (set_id, code, division, name, credit, professor, schedule)
                        VALUES (:setId, :code, :division, :name, :credit, :professor, :schedule)
                        """)
                .param("setId", setId)
                .param("code", course.code())
                .param("division", course.division())
                .param("name", course.name())
                .param("credit", course.credit())
                .param("professor", course.professor())
                .param("schedule", course.schedule())
                .update();
    }

    public Optional<PracticeSet> findSet(String shareCode) {
        return jdbc.sql("SELECT id, share_code, title, skin FROM practice_set WHERE share_code = :code")
                .param("code", shareCode)
                .query((rs, n) -> new PracticeSet(rs.getLong("id"), rs.getString("share_code"), rs.getString("title"),
                        rs.getString("skin")))
                .optional();
    }

    public List<Course> findCourses(long setId) {
        return jdbc.sql("""
                        SELECT id, code, division, name, credit, professor, schedule
                          FROM practice_set_course WHERE set_id = :setId ORDER BY id
                        """)
                .param("setId", setId)
                .query(COURSE)
                .list();
    }

    /**
     * 같은 사람의 신청을 한 줄로 세운다. 학점·시간표 규칙은 "내 신청 목록"을 읽고 판단하는데,
     * 일반 SELECT는 스냅샷이라 동시에 들어온 내 다른 신청을 보지 못한다. 다른 사람과는 경합하지 않는다.
     */
    public Optional<Boolean> lockAttemptAndCheckClosed(long attemptId, String participantId) {
        return jdbc.sql("""
                        SELECT (finished_at IS NOT NULL OR NOW(3) >= closes_at) AS closed
                          FROM practice_attempt WHERE id = :id AND participant_id = :pid FOR UPDATE
                        """)
                .param("id", attemptId)
                .param("pid", participantId)
                .query(Boolean.class)
                .optional();
    }

    public Optional<Course> findAttemptCourse(long attemptId, long courseId) {
        return jdbc.sql("""
                        SELECT c.id, c.code, c.division, c.name, c.credit, c.professor, c.schedule
                          FROM practice_attempt a JOIN practice_set_course c ON c.set_id = a.set_id AND c.id = :courseId
                         WHERE a.id = :attemptId
                        """)
                .param("attemptId", attemptId)
                .param("courseId", courseId)
                .query(COURSE)
                .optional();
    }

    public List<Course> findAppliedCourses(long attemptId) {
        return jdbc.sql("""
                        SELECT c.id, c.code, c.division, c.name, c.credit, c.professor, c.schedule
                          FROM practice_apply p JOIN practice_set_course c ON c.id = p.course_id
                         WHERE p.attempt_id = :attemptId
                        """)
                .param("attemptId", attemptId)
                .query(COURSE)
                .list();
    }

    public long insertAttempt(long setId, String participantId, String nickname, int countdownSeconds, int durationSeconds) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO practice_attempt (set_id, participant_id, nickname, opens_at, closes_at)
                        VALUES (:setId, :pid, :nickname,
                                NOW(3) + INTERVAL :countdown SECOND,
                                NOW(3) + INTERVAL :closeAfter SECOND)
                        """)
                .param("setId", setId)
                .param("pid", participantId)
                .param("nickname", nickname)
                .param("countdown", countdownSeconds)
                .param("closeAfter", countdownSeconds + durationSeconds)
                .update(keyHolder);
        return keyHolder.getKey().longValue();
    }

    public Optional<Attempt> findAttempt(long attemptId) {
        return jdbc.sql("SELECT " + ATTEMPT_COLUMNS + """
                         FROM practice_attempt a JOIN practice_set s ON s.id = a.set_id
                        WHERE a.id = :id
                        """)
                .param("id", attemptId)
                .query(ATTEMPT)
                .optional();
    }

    /**
     * 열림 확인과 수신 시각 기록을 한 문장에서 한다. 한 문장 안의 NOW(3)은 같은 값이다.
     * 중복 신청은 PK(attempt_id, course_id)가 막는다.
     */
    public int insertApplyIfOpen(long attemptId, String participantId, long courseId) {
        return jdbc.sql("""
                        INSERT INTO practice_apply (attempt_id, course_id, received_at)
                        SELECT a.id, c.id, NOW(3)
                          FROM practice_attempt a
                          JOIN practice_set_course c ON c.set_id = a.set_id AND c.id = :courseId
                         WHERE a.id = :attemptId AND a.participant_id = :pid
                           AND a.finished_at IS NULL
                           AND NOW(3) >= a.opens_at AND NOW(3) < a.closes_at
                        """)
                .param("attemptId", attemptId)
                .param("pid", participantId)
                .param("courseId", courseId)
                .update();
    }

    public Optional<ApplyResult> explainRejected(long attemptId, String participantId, long courseId) {
        return jdbc.sql("""
                        SELECT NOW(3) < a.opens_at AS early,
                               (NOW(3) >= a.closes_at OR a.finished_at IS NOT NULL) AS closed,
                               EXISTS (SELECT 1 FROM practice_set_course c
                                        WHERE c.id = :courseId AND c.set_id = a.set_id) AS course_exists
                          FROM practice_attempt a
                         WHERE a.id = :attemptId AND a.participant_id = :pid
                        """)
                .param("attemptId", attemptId)
                .param("pid", participantId)
                .param("courseId", courseId)
                .query((rs, n) -> {
                    if (rs.getBoolean("early")) {
                        return ApplyResult.TOO_EARLY;
                    }
                    if (rs.getBoolean("closed")) {
                        return ApplyResult.CLOSED;
                    }
                    if (!rs.getBoolean("course_exists")) {
                        return ApplyResult.NOT_FOUND;
                    }
                    // INSERT 때는 아직 안 열렸고, 지금 확인할 때는 열린 경우
                    return ApplyResult.TOO_EARLY;
                })
                .optional();
    }

    public void increaseEarlyClicks(long attemptId, String participantId) {
        jdbc.sql("UPDATE practice_attempt SET early_clicks = early_clicks + 1 WHERE id = :id AND participant_id = :pid")
                .param("id", attemptId)
                .param("pid", participantId)
                .update();
    }

    /** 신청 기록으로 결과를 확정한다. 이미 끝난 판이면 0을 돌려준다. */
    public int finish(long attemptId, String participantId) {
        return jdbc.sql("""
                        UPDATE practice_attempt a
                          LEFT JOIN (SELECT attempt_id, MIN(received_at) AS first_at,
                                            MAX(received_at) AS last_at, COUNT(*) AS cnt
                                       FROM practice_apply WHERE attempt_id = :id GROUP BY attempt_id) p
                            ON p.attempt_id = a.id
                           SET a.finished_at = NOW(3),
                               a.success_count = COALESCE(p.cnt, 0),
                               a.first_offset_ms = TIMESTAMPDIFF(MICROSECOND, a.opens_at, p.first_at) DIV 1000,
                               a.last_offset_ms = TIMESTAMPDIFF(MICROSECOND, a.opens_at, p.last_at) DIV 1000
                         WHERE a.id = :id AND a.participant_id = :pid AND a.finished_at IS NULL
                        """)
                .param("id", attemptId)
                .param("pid", participantId)
                .update();
    }

    public List<Long> findAppliedCourseIds(long attemptId) {
        return jdbc.sql("SELECT course_id FROM practice_apply WHERE attempt_id = :id")
                .param("id", attemptId)
                .query(Long.class)
                .list();
    }

    public List<Ranking> findRankings(long setId, int limit) {
        return jdbc.sql("""
                        SELECT nickname, success_count, first_offset_ms, last_offset_ms
                          FROM practice_attempt
                         WHERE set_id = :setId AND finished_at IS NOT NULL AND success_count > 0
                         ORDER BY success_count DESC, last_offset_ms ASC
                         LIMIT :limit
                        """)
                .param("setId", setId)
                .param("limit", limit)
                .query((rs, n) -> new Ranking(rs.getString("nickname"), rs.getInt("success_count"),
                        rs.getObject("first_offset_ms", Integer.class), rs.getObject("last_offset_ms", Integer.class)))
                .list();
    }

    public int rankOf(long setId, int successCount, int lastOffsetMs) {
        return jdbc.sql("""
                        SELECT COUNT(*) + 1 FROM practice_attempt
                         WHERE set_id = :setId AND finished_at IS NOT NULL
                           AND (success_count > :count OR (success_count = :count AND last_offset_ms < :last))
                        """)
                .param("setId", setId)
                .param("count", successCount)
                .param("last", lastOffsetMs)
                .query(Integer.class)
                .single();
    }

    public long serverNowMs() {
        return jdbc.sql("SELECT ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000)").query(Long.class).single();
    }
}
