package sugang.live;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import sugang.TestcontainersConfig;
import sugang.live.LiveModels.Round;
import sugang.participant.Participant;
import sugang.practice.ApplyResult;
import sugang.practice.CourseInput;
import sugang.practice.PracticeService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 정원 경합 말고 "어떻게 하면 뚫리나"를 먼저 적고 하나씩 확인한 테스트.
 * 매번 좌석 수(applied_count)와 실제 신청 행 수가 같은지, 정원을 넘지 않는지를 같이 본다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class LiveEdgeConcurrencyTest {

    @Autowired
    LiveService live;

    @Autowired
    PracticeService practice;

    @Autowired
    JdbcClient jdbc;

    private final Participant host = participant(0);
    private String code;
    private long roundId;
    private long courseId;

    @BeforeEach
    void setUp() {
        String setCode = practice.createSet(host, "경계 테스트", "DKU", List.of(
                new CourseInput("E1", 1, "자료구조", 3, "", "화1,2")));
        courseId = practice.courses(practice.getSet(setCode).id()).get(0).id();
        code = live.createRound(host, setCode, "경계", practice.serverNowMs() + 120_000, 3, 10);
        roundId = live.getRound(code).id();
    }

    @Test
    void 같은_사람이_같은_과목을_동시에_10번_눌러도_1건만_남는다() throws Exception {
        joinAll(1, 50);                       // 50명, 10% -> 5자리
        fixSeatsThenOpen();
        Map<ApplyResult, AtomicInteger> counts = new ConcurrentHashMap<>();

        runConcurrently(10, i -> count(counts, live.apply(code, host, courseId).result()));

        assertThat(counts.get(ApplyResult.SUCCESS)).hasValue(1);
        assertThat(counts.get(ApplyResult.ALREADY_APPLIED)).hasValue(9);
        assertThat(applicationRows()).isEqualTo(1);
        assertThat(appliedCount()).isEqualTo(1);
    }

    @RepeatedTest(3)
    void 신청과_취소가_동시에_섞여도_좌석_수와_신청_건수가_같다() throws Exception {
        joinAll(1, 50);                       // 5자리
        fixSeatsThenOpen();
        for (int i = 0; i < 5; i++) {
            assertThat(live.apply(code, participant(i), courseId).result()).isEqualTo(ApplyResult.SUCCESS);
        }

        // 앉아 있던 5명은 취소하고, 그 자리를 25명이 동시에 노린다.
        // 0~4번은 취소와 재신청을 같은 순간에 보낸다.
        runConcurrently(30, i -> {
            if (i < 5) {
                live.cancel(code, participant(i), courseId);
            } else {
                live.apply(code, participant(i - 5), courseId);
            }
        });

        assertThat(applicationRows()).isEqualTo(appliedCount());
        assertThat(appliedCount()).isLessThanOrEqualTo(5);
    }

    @Test
    void 마감_시각에_몰린_요청은_마감_전에_도착한_것만_남는다() throws Exception {
        joinAll(1, 50);
        jdbc.sql("UPDATE live_round SET seat_ratio_pct = 100 WHERE id = :id").param("id", roundId).update();
        fixSeatsThenOpen();
        jdbc.sql("UPDATE live_round SET closes_at = NOW(3) + INTERVAL 300000 MICROSECOND WHERE id = :id")
                .param("id", roundId).update();
        Map<ApplyResult, AtomicInteger> counts = new ConcurrentHashMap<>();

        // 0~600ms 사이에 흩어서 보내 절반쯤은 마감 뒤에 도착하게 한다.
        runConcurrently(40, i -> {
            Thread.sleep(i * 15L);
            count(counts, live.apply(code, participant(i), courseId).result());
        });

        int late = jdbc.sql("""
                        SELECT COUNT(*) FROM live_application a JOIN live_round r ON r.id = a.round_id
                         WHERE a.round_id = :id AND a.received_at >= r.closes_at
                        """).param("id", roundId).query(Integer.class).single();
        assertThat(late).isZero();
        assertThat(counts.keySet()).containsOnly(ApplyResult.SUCCESS, ApplyResult.CLOSED);
        assertThat(counts.get(ApplyResult.CLOSED)).isNotNull();
        assertThat(applicationRows()).isEqualTo(appliedCount()).isEqualTo(counts.get(ApplyResult.SUCCESS).get());
    }

    @Test
    void 정원이_정해진_뒤_들어온_참가자까지_몰려도_정원을_넘지_않는다() throws Exception {
        joinAll(1, 30);                       // 30명, 10% -> 3자리
        fixSeatsThenOpen();
        joinAll(30, 60);                      // 정원 확정 뒤 30명 더
        Map<ApplyResult, AtomicInteger> counts = new ConcurrentHashMap<>();

        runConcurrently(60, i -> count(counts, live.apply(code, participant(i), courseId).result()));

        assertThat(counts.get(ApplyResult.SUCCESS)).hasValue(3);
        assertThat(counts.get(ApplyResult.FULL)).hasValue(57);
        assertThat(appliedCount()).isEqualTo(3);
        assertThat(applicationRows()).isEqualTo(3);
    }

    /** 무신사 2차 과제 채점 방식: 1자리 남은 과목에 50명이 동시에, 3번 반복해서 정확히 1명. */
    @RepeatedTest(3)
    void 한_자리_남은_과목에_50명이_동시에_신청하면_정확히_1명만_성공한다() throws Exception {
        joinAll(1, 50);
        fixSeatsThenOpen();
        jdbc.sql("UPDATE live_seat SET limit_count = 10, applied_count = 9 WHERE round_id = :id")
                .param("id", roundId).update();
        Map<ApplyResult, AtomicInteger> counts = new ConcurrentHashMap<>();

        runConcurrently(50, i -> count(counts, live.apply(code, participant(i), courseId).result()));

        assertThat(counts.get(ApplyResult.SUCCESS)).hasValue(1);
        assertThat(counts.get(ApplyResult.FULL)).hasValue(49);
        assertThat(appliedCount()).isEqualTo(10);
        assertThat(applicationRows()).isEqualTo(1);
    }

    private static void count(Map<ApplyResult, AtomicInteger> counts, ApplyResult result) {
        counts.computeIfAbsent(result, k -> new AtomicInteger()).incrementAndGet();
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

    private void fixSeatsThenOpen() {
        jdbc.sql("UPDATE live_round SET opens_at = NOW(3) + INTERVAL 2 SECOND, closes_at = NOW(3) + INTERVAL 60 SECOND WHERE id = :id")
                .param("id", roundId).update();
        live.fixSeatsIfDue(live.getRound(code));
        jdbc.sql("UPDATE live_round SET opens_at = NOW(3) - INTERVAL 1 SECOND WHERE id = :id").param("id", roundId).update();
    }

    private int appliedCount() {
        return jdbc.sql("SELECT applied_count FROM live_seat WHERE round_id = :id AND course_id = :c")
                .param("id", roundId).param("c", courseId).query(Integer.class).single();
    }

    private int applicationRows() {
        return jdbc.sql("SELECT COUNT(*) FROM live_application WHERE round_id = :id AND course_id = :c")
                .param("id", roundId).param("c", courseId).query(Integer.class).single();
    }

    interface Task {
        void run(int i) throws Exception;
    }

    private static void runConcurrently(int threads, Task task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                task.run(index);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
    }
}
