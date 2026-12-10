package sugang.live;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import sugang.TestcontainersConfig;
import sugang.live.LiveModels.Result;
import sugang.live.LiveModels.Round;
import sugang.participant.Participant;
import sugang.practice.ApplyResult;
import sugang.practice.CourseInput;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfig.class)
class LiveRoundIntegrationTest {

    @Autowired
    LiveService live;

    @Autowired
    PracticeService practice;

    @Autowired
    JdbcClient jdbc;

    private final Participant host = participant(0);
    private String code;
    private long roundId;
    private List<Course> courses;

    @BeforeEach
    void setUp() {
        String setCode = practice.createSet(host, "컴공 2학년", "DKU", List.of(
                new CourseInput("329810", 1, "데이터베이스", 3, "", "금1,2,3"),
                new CourseInput("340112", 1, "운영체제", 3, "", "월4,5/수4,5")));
        courses = practice.courses(practice.getSet(setCode).id());
        code = live.createRound(host, setCode, "테스트 라운드", practice.serverNowMs() + 120_000, 3, 10);
        roundId = live.getRound(code).id();
    }

    @Test
    void 오픈_시각이_너무_가깝거나_비율이_범위를_벗어나면_만들지_않는다() {
        String setCode = setCodeOfRound();
        long now = practice.serverNowMs();
        assertThatThrownBy(() -> live.createRound(host, setCode, "r", now + 1_000, 3, 30))
                .hasMessageContaining("1분 뒤");
        assertThatThrownBy(() -> live.createRound(host, setCode, "r", now + 120_000, 3, 5))
                .hasMessageContaining("비율");
    }

    @Test
    void 정원은_정각_5초_전_참가자_수로_한_번만_정한다() throws Exception {
        joinAll(1, 30);                       // 방장 포함 30명, 비율 10% -> 과목당 3자리
        moveOpensAt("NOW(3) + INTERVAL 2 SECOND");

        // 여러 요청이 동시에 정원을 정하려 해도 좌석 행은 과목 수만큼만 생긴다.
        runConcurrently(20, i -> live.fixSeatsIfDue(live.getRound(code)));

        assertThat(seatRows()).isEqualTo(courses.size());
        assertThat(live.seats(live.getRound(code))).allSatisfy(seat -> assertThat(seat.limitCount()).isEqualTo(3));

        // 정원이 정해진 뒤에 들어온 참가자는 정원을 바꾸지 않는다.
        joinAll(30, 40);
        live.fixSeatsIfDue(live.getRound(code));
        assertThat(live.seats(live.getRound(code)).get(0).limitCount()).isEqualTo(3);
    }

    @Test
    void 정원_3명인_과목에_30명이_동시에_신청해도_3명만_성공한다() throws Exception {
        joinAll(1, 30);
        fixSeatsThenOpen();
        long courseId = courses.get(0).id();
        Map<ApplyResult, AtomicInteger> counts = new ConcurrentHashMap<>();

        runConcurrently(30, i -> counts.computeIfAbsent(
                live.apply(code, participant(i), courseId).result(), k -> new AtomicInteger()).incrementAndGet());

        assertThat(counts.get(ApplyResult.SUCCESS)).hasValue(3);
        assertThat(counts.get(ApplyResult.FULL)).hasValue(27);
        assertThat(appliedCount(courseId)).isEqualTo(3);
        assertThat(applicationRows(courseId)).isEqualTo(3);
    }

    @Test
    void 정각_전_중복_미참가_마감_후_신청을_구분해_거부한다() {
        Participant outsider = participant(99);
        long courseId = courses.get(0).id();

        assertThat(live.apply(code, host, courseId).result()).isEqualTo(ApplyResult.TOO_EARLY);

        fixSeatsThenOpen();
        assertThat(live.apply(code, host, courseId).result()).isEqualTo(ApplyResult.SUCCESS);
        assertThat(live.apply(code, host, courseId).result()).isEqualTo(ApplyResult.ALREADY_APPLIED);
        assertThat(live.apply(code, outsider, courseId).result()).isEqualTo(ApplyResult.NOT_JOINED);

        close();
        assertThat(live.apply(code, host, courses.get(1).id()).result()).isEqualTo(ApplyResult.CLOSED);
        assertThat(appliedCount(courseId)).isEqualTo(1);
    }

    @Test
    void 신청을_삭제하면_자리가_돌아온다() {
        joinAll(1, 10);                       // 10명, 10% -> 과목당 1자리
        fixSeatsThenOpen();
        long courseId = courses.get(0).id();
        Participant other = participant(1);

        assertThat(live.apply(code, host, courseId).result()).isEqualTo(ApplyResult.SUCCESS);
        assertThat(live.apply(code, other, courseId).result()).isEqualTo(ApplyResult.FULL);

        assertThat(live.cancel(code, host, courseId)).isTrue();
        assertThat(live.cancel(code, host, courseId)).isFalse();
        assertThat(live.apply(code, other, courseId).result()).isEqualTo(ApplyResult.SUCCESS);
        assertThat(appliedCount(courseId)).isEqualTo(1);
    }

    @Test
    void 마감_후_한_번만_정산하고_많이_빨리_신청한_순으로_순위를_매긴다() throws Exception {
        joinAll(1, 10);
        jdbc.sql("UPDATE live_round SET seat_ratio_pct = 100 WHERE id = :id").param("id", roundId).update();
        fixSeatsThenOpen();
        Participant fast = participant(1);
        Participant slow = participant(2);
        live.apply(code, fast, courses.get(0).id());
        live.apply(code, fast, courses.get(1).id());
        live.apply(code, slow, courses.get(0).id());
        close();

        runConcurrently(10, i -> live.settleIfDue(live.getRound(code)));

        Round round = live.getRound(code);
        List<Result> results = live.results(round);
        assertThat(results).hasSize(10);
        assertThat(results.get(0).nickname()).isEqualTo(fast.nickname());
        assertThat(results.get(0).rank()).isEqualTo(1);
        assertThat(results.get(0).successCount()).isEqualTo(2);
        assertThat(results.get(1).nickname()).isEqualTo(slow.nickname());
        assertThat(live.resultOf(round, host).orElseThrow().rank()).isEqualTo(3);  // 0과목은 공동 꼴찌
        assertThat(results.get(0).firstOffsetMs()).isBetween(900, 10_000);
    }

    private String setCodeOfRound() {
        return jdbc.sql("SELECT s.share_code FROM live_round r JOIN practice_set s ON s.id = r.set_id WHERE r.id = :id")
                .param("id", roundId).query(String.class).single();
    }

    private static Participant participant(int i) {
        return new Participant(String.format("%016d", i), "p" + i);
    }

    private void joinAll(int from, int toExclusive) {
        Round round = live.getRound(code);
        for (int i = from; i < toExclusive; i++) {
            live.join(round, participant(i), null);
        }
    }

    private void moveOpensAt(String expression) {
        jdbc.sql("UPDATE live_round SET opens_at = " + expression + ", closes_at = NOW(3) + INTERVAL 60 SECOND WHERE id = :id")
                .param("id", roundId).update();
    }

    private void fixSeatsThenOpen() {
        moveOpensAt("NOW(3) + INTERVAL 2 SECOND");
        live.fixSeatsIfDue(live.getRound(code));
        moveOpensAt("NOW(3) - INTERVAL 1 SECOND");
    }

    private void close() {
        jdbc.sql("UPDATE live_round SET closes_at = NOW(3) - INTERVAL 1 SECOND WHERE id = :id")
                .param("id", roundId).update();
    }

    private int seatRows() {
        return jdbc.sql("SELECT COUNT(*) FROM live_seat WHERE round_id = :id").param("id", roundId)
                .query(Integer.class).single();
    }

    private int appliedCount(long courseId) {
        return jdbc.sql("SELECT applied_count FROM live_seat WHERE round_id = :id AND course_id = :c")
                .param("id", roundId).param("c", courseId).query(Integer.class).single();
    }

    private int applicationRows(long courseId) {
        return jdbc.sql("SELECT COUNT(*) FROM live_application WHERE round_id = :id AND course_id = :c")
                .param("id", roundId).param("c", courseId).query(Integer.class).single();
    }

    interface Task {
        void run(int i) throws Exception;
    }

    private static void runConcurrently(int threads, Task task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                task.run(index);
                return null;
            }));
        }
        start.countDown();
        for (var future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
    }
}
