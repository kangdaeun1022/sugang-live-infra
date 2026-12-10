package sugang.live;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import sugang.live.LiveModels.Result;
import sugang.live.LiveModels.Round;
import sugang.live.LiveModels.Seat;
import sugang.practice.ApplyResult;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeRepository;

import java.util.List;
import java.util.Optional;

@Repository
public class LiveRepository {

    private static final RowMapper<Round> ROUND = (rs, n) -> new Round(
            rs.getLong("id"), rs.getLong("set_id"), rs.getString("invite_code"), rs.getString("title"),
            rs.getString("host_id"), rs.getInt("seat_ratio_pct"),
            rs.getLong("opens_at_ms"), rs.getLong("closes_at_ms"), rs.getLong("server_now_ms"),
            rs.getBoolean("seats_fixed"), rs.getBoolean("settled"));

    private static final RowMapper<Result> RESULT = (rs, n) -> new Result(
            rs.getInt("rank_no"), rs.getString("participant_id"), rs.getString("nickname"), rs.getInt("success_count"),
            rs.getObject("first_offset_ms", Integer.class), rs.getObject("last_offset_ms", Integer.class));

    private final JdbcClient jdbc;

    public LiveRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long insertRound(long setId, String inviteCode, String title, String hostId, int seatRatioPct,
                            long opensAtMs, int minutes) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO live_round (set_id, invite_code, title, host_id, seat_ratio_pct, opens_at, closes_at)
                        VALUES (:setId, :code, :title, :host, :ratio,
                                FROM_UNIXTIME(:opensMs / 1000),
                                FROM_UNIXTIME(:opensMs / 1000) + INTERVAL :minutes MINUTE)
                        """)
                .param("setId", setId)
                .param("code", inviteCode)
                .param("title", title)
                .param("host", hostId)
                .param("ratio", seatRatioPct)
                .param("opensMs", opensAtMs)
                .param("minutes", minutes)
                .update(keyHolder);
        return keyHolder.getKey().longValue();
    }

    public Optional<Round> findRound(String inviteCode) {
        return jdbc.sql("""
                        SELECT id, set_id, invite_code, title, host_id, seat_ratio_pct,
                               ROUND(UNIX_TIMESTAMP(opens_at) * 1000) AS opens_at_ms,
                               ROUND(UNIX_TIMESTAMP(closes_at) * 1000) AS closes_at_ms,
                               ROUND(UNIX_TIMESTAMP(NOW(3)) * 1000) AS server_now_ms,
                               seats_fixed_at IS NOT NULL AS seats_fixed,
                               settled_at IS NOT NULL AS settled
                          FROM live_round WHERE invite_code = :code
                        """)
                .param("code", inviteCode)
                .query(ROUND)
                .optional();
    }

    public void join(long roundId, String participantId, String nickname, String ref) {
        jdbc.sql("""
                        INSERT INTO live_participant (round_id, participant_id, nickname, ref, joined_at)
                        VALUES (:roundId, :pid, :nickname, :ref, NOW(3))
                        ON DUPLICATE KEY UPDATE nickname = :nickname
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .param("nickname", nickname)
                .param("ref", ref)
                .update();
    }

    /** 같은 참가자의 신청을 한 줄로 세운다. 이유는 PracticeRepository.lockAttempt와 같다. */
    public boolean lockParticipant(long roundId, String participantId) {
        return jdbc.sql("SELECT participant_id FROM live_participant WHERE round_id = :roundId AND participant_id = :pid FOR UPDATE")
                .param("roundId", roundId)
                .param("pid", participantId)
                .query(String.class)
                .optional()
                .isPresent();
    }

    public Optional<Course> findRoundCourse(long roundId, long courseId) {
        return jdbc.sql("""
                        SELECT c.id, c.code, c.division, c.name, c.credit, c.professor, c.schedule
                          FROM live_round r JOIN practice_set_course c ON c.set_id = r.set_id AND c.id = :courseId
                         WHERE r.id = :roundId
                        """)
                .param("roundId", roundId)
                .param("courseId", courseId)
                .query(PracticeRepository.COURSE)
                .optional();
    }

    public List<Course> findAppliedCourses(long roundId, String participantId) {
        return jdbc.sql("""
                        SELECT c.id, c.code, c.division, c.name, c.credit, c.professor, c.schedule
                          FROM live_application a JOIN practice_set_course c ON c.id = a.course_id
                         WHERE a.round_id = :roundId AND a.participant_id = :pid
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .query(PracticeRepository.COURSE)
                .list();
    }

    public boolean isJoined(long roundId, String participantId) {
        return jdbc.sql("SELECT COUNT(*) FROM live_participant WHERE round_id = :roundId AND participant_id = :pid")
                .param("roundId", roundId)
                .param("pid", participantId)
                .query(Integer.class)
                .single() > 0;
    }

    public int countParticipants(long roundId) {
        return jdbc.sql("SELECT COUNT(*) FROM live_participant WHERE round_id = :roundId")
                .param("roundId", roundId)
                .query(Integer.class)
                .single();
    }

    /**
     * 정각 5초 전이 지났으면 정원을 한 번만 정한다.
     * 라운드 행을 조건부 UPDATE 해서 이긴 요청 하나만 좌석 행을 만든다. 나머지는 행 잠금에서 기다렸다가 0을 받는다.
     */
    public boolean markSeatsFixed(long roundId) {
        return jdbc.sql("""
                        UPDATE live_round SET seats_fixed_at = NOW(3)
                         WHERE id = :id AND seats_fixed_at IS NULL AND NOW(3) >= opens_at - INTERVAL 5 SECOND
                        """)
                .param("id", roundId)
                .update() == 1;
    }

    public void insertSeats(long roundId) {
        jdbc.sql("""
                        INSERT INTO live_seat (round_id, course_id, limit_count)
                        SELECT r.id, c.id,
                               GREATEST(1, CEIL((SELECT COUNT(*) FROM live_participant p WHERE p.round_id = r.id)
                                                * r.seat_ratio_pct / 100))
                          FROM live_round r
                          JOIN practice_set_course c ON c.set_id = r.set_id
                         WHERE r.id = :id
                        """)
                .param("id", roundId)
                .update();
    }

    public boolean needsSeatFix(long roundId) {
        return jdbc.sql("""
                        SELECT seats_fixed_at IS NULL AND NOW(3) >= opens_at - INTERVAL 5 SECOND
                          FROM live_round WHERE id = :id
                        """)
                .param("id", roundId)
                .query(Boolean.class)
                .single();
    }

    /**
     * 정각 판단과 수신 시각 기록을 한 문장에서 한다. 참가자, 과목이 이 라운드 것인지도 같이 확인한다.
     * 중복 신청은 PK(round_id, course_id, participant_id)가 막고, 이 경우 좌석 행은 건드리지 않는다.
     */
    public int insertApplicationIfOpen(long roundId, String participantId, long courseId) {
        return jdbc.sql("""
                        INSERT INTO live_application (round_id, course_id, participant_id, received_at)
                        SELECT r.id, c.id, p.participant_id, NOW(3)
                          FROM live_round r
                          JOIN live_participant p ON p.round_id = r.id AND p.participant_id = :pid
                          JOIN practice_set_course c ON c.set_id = r.set_id AND c.id = :courseId
                         WHERE r.id = :roundId AND NOW(3) >= r.opens_at AND NOW(3) < r.closes_at
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .param("courseId", courseId)
                .update();
    }

    /** 기존 서비스에서 검증한 조건부 UPDATE. 정원이 남아 있을 때만 1행이 바뀐다. */
    public int increaseAppliedIfAvailable(long roundId, long courseId) {
        return jdbc.sql("""
                        UPDATE live_seat SET applied_count = applied_count + 1
                         WHERE round_id = :roundId AND course_id = :courseId AND applied_count < limit_count
                        """)
                .param("roundId", roundId)
                .param("courseId", courseId)
                .update();
    }

    public int deleteApplicationIfOpen(long roundId, String participantId, long courseId) {
        return jdbc.sql("""
                        DELETE a FROM live_application a JOIN live_round r ON r.id = a.round_id
                         WHERE a.round_id = :roundId AND a.course_id = :courseId AND a.participant_id = :pid
                           AND NOW(3) < r.closes_at
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .param("courseId", courseId)
                .update();
    }

    public void decreaseApplied(long roundId, long courseId) {
        jdbc.sql("""
                        UPDATE live_seat SET applied_count = applied_count - 1
                         WHERE round_id = :roundId AND course_id = :courseId AND applied_count > 0
                        """)
                .param("roundId", roundId)
                .param("courseId", courseId)
                .update();
    }

    public ApplyResult explainRejected(long roundId, String participantId, long courseId) {
        return jdbc.sql("""
                        SELECT NOW(3) < r.opens_at AS early,
                               NOW(3) >= r.closes_at AS closed,
                               EXISTS (SELECT 1 FROM live_participant p
                                        WHERE p.round_id = r.id AND p.participant_id = :pid) AS joined,
                               EXISTS (SELECT 1 FROM practice_set_course c
                                        WHERE c.set_id = r.set_id AND c.id = :courseId) AS course_exists
                          FROM live_round r WHERE r.id = :roundId
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .param("courseId", courseId)
                .query((rs, n) -> {
                    if (!rs.getBoolean("joined")) {
                        return ApplyResult.NOT_JOINED;
                    }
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
                .optional()
                .orElse(ApplyResult.NOT_FOUND);
    }

    public List<Seat> findSeats(long roundId) {
        return jdbc.sql("SELECT course_id, limit_count, applied_count FROM live_seat WHERE round_id = :roundId")
                .param("roundId", roundId)
                .query((rs, n) -> new Seat(rs.getLong("course_id"), rs.getInt("limit_count"), rs.getInt("applied_count")))
                .list();
    }

    public Optional<Seat> findSeat(long roundId, long courseId) {
        return jdbc.sql("""
                        SELECT course_id, limit_count, applied_count FROM live_seat
                         WHERE round_id = :roundId AND course_id = :courseId
                        """)
                .param("roundId", roundId)
                .param("courseId", courseId)
                .query((rs, n) -> new Seat(rs.getLong("course_id"), rs.getInt("limit_count"), rs.getInt("applied_count")))
                .optional();
    }

    public List<Long> findAppliedCourseIds(long roundId, String participantId) {
        return jdbc.sql("""
                        SELECT course_id FROM live_application
                         WHERE round_id = :roundId AND participant_id = :pid ORDER BY received_at
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .query(Long.class)
                .list();
    }

    /** 마감이 지났으면 정산을 한 번만 한다. 조건부 UPDATE에서 이긴 요청만 결과를 만든다. */
    public boolean markSettled(long roundId) {
        return jdbc.sql("""
                        UPDATE live_round SET settled_at = NOW(3)
                         WHERE id = :id AND settled_at IS NULL AND NOW(3) >= closes_at
                        """)
                .param("id", roundId)
                .update() == 1;
    }

    public void insertResults(long roundId) {
        jdbc.sql("""
                        INSERT INTO live_result (round_id, participant_id, nickname, success_count,
                                                 first_offset_ms, last_offset_ms, rank_no)
                        SELECT round_id, participant_id, nickname, cnt, first_ms, last_ms,
                               RANK() OVER (ORDER BY cnt DESC, last_ms IS NULL, last_ms ASC)
                          FROM (SELECT p.round_id, p.participant_id, p.nickname, COUNT(a.course_id) AS cnt,
                                       TIMESTAMPDIFF(MICROSECOND, r.opens_at, MIN(a.received_at)) DIV 1000 AS first_ms,
                                       TIMESTAMPDIFF(MICROSECOND, r.opens_at, MAX(a.received_at)) DIV 1000 AS last_ms
                                  FROM live_participant p
                                  JOIN live_round r ON r.id = p.round_id
                                  LEFT JOIN live_application a
                                         ON a.round_id = p.round_id AND a.participant_id = p.participant_id
                                 WHERE p.round_id = :id
                                 GROUP BY p.round_id, p.participant_id, p.nickname, r.opens_at) t
                        """)
                .param("id", roundId)
                .update();
    }

    public List<Result> findResults(long roundId, int limit) {
        return jdbc.sql("""
                        SELECT rank_no, participant_id, nickname, success_count, first_offset_ms, last_offset_ms
                          FROM live_result WHERE round_id = :roundId ORDER BY rank_no, nickname LIMIT :limit
                        """)
                .param("roundId", roundId)
                .param("limit", limit)
                .query(RESULT)
                .list();
    }

    public Optional<Result> findResult(long roundId, String participantId) {
        return jdbc.sql("""
                        SELECT rank_no, participant_id, nickname, success_count, first_offset_ms, last_offset_ms
                          FROM live_result WHERE round_id = :roundId AND participant_id = :pid
                        """)
                .param("roundId", roundId)
                .param("pid", participantId)
                .query(RESULT)
                .optional();
    }
}
