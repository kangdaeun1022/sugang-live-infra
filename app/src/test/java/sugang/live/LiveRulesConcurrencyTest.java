package sugang.live;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import sugang.TestcontainersConfig;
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
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Import(TestcontainersConfig.class)
class LiveRulesConcurrencyTest {

    @Autowired
    LiveService live;

    @Autowired
    PracticeService practice;

    @Autowired
    JdbcClient jdbc;

    private final Participant me = new Participant("rrrrrrrrrrrrrrrr", "나");

    @Test
    void 한_사람이_7과목을_동시에_신청해도_19학점을_넘지_않는다() throws Exception {
        List<CourseInput> inputs = new ArrayList<>();
        String[] days = {"월", "화", "수", "목", "금", "토", "월"};
        for (int i = 0; i < 7; i++) {
            // 7번째 과목만 월요일 다른 교시라 시간표는 겹치지 않는다. 3학점 x 7 = 21학점.
            inputs.add(new CourseInput("R" + i, 1, "과목" + i, 3, "", days[i] + (i == 6 ? "7,8" : "1,2")));
        }
        String setCode = practice.createSet(me, "학점 테스트", "DKU", inputs);
        List<Course> courses = practice.courses(practice.getSet(setCode).id());
        String code = live.createRound(me, setCode, "학점", practice.serverNowMs() + 120_000, 3, 100);
        long roundId = live.getRound(code).id();
        openRound(roundId, code);

        Map<ApplyResult, AtomicInteger> counts = new ConcurrentHashMap<>();
        runConcurrently(7, i -> counts.computeIfAbsent(live.apply(code, me, courses.get(i).id()).result(),
                k -> new AtomicInteger()).incrementAndGet());

        int credits = jdbc.sql("""
                        SELECT COALESCE(SUM(c.credit), 0) FROM live_application a
                          JOIN practice_set_course c ON c.id = a.course_id WHERE a.round_id = :id
                        """).param("id", roundId).query(Integer.class).single();
        assertThat(credits).isEqualTo(18);
        assertThat(counts.get(ApplyResult.SUCCESS)).hasValue(6);
        assertThat(counts.get(ApplyResult.CREDIT_EXCEEDED)).hasValue(1);
    }

    @Test
    void 시간표가_겹치는_과목은_거부한다() {
        String setCode = practice.createSet(me, "시간 테스트", "DKU", List.of(
                new CourseInput("T1", 1, "운영체제", 3, "", "월4,5/수4,5(1공201)"),
                new CourseInput("T2", 1, "네트워크", 3, "", "수5,6(2공105)")));
        List<Course> courses = practice.courses(practice.getSet(setCode).id());
        String code = live.createRound(me, setCode, "시간", practice.serverNowMs() + 120_000, 3, 100);
        openRound(live.getRound(code).id(), code);

        assertThat(live.apply(code, me, courses.get(0).id()).result()).isEqualTo(ApplyResult.SUCCESS);
        assertThat(live.apply(code, me, courses.get(1).id()).result()).isEqualTo(ApplyResult.TIME_CONFLICT);
    }

    private void openRound(long roundId, String code) {
        jdbc.sql("UPDATE live_round SET opens_at = NOW(3) + INTERVAL 2 SECOND, closes_at = NOW(3) + INTERVAL 60 SECOND WHERE id = :id")
                .param("id", roundId).update();
        live.fixSeatsIfDue(live.getRound(code));
        jdbc.sql("UPDATE live_round SET opens_at = NOW(3) - INTERVAL 1 SECOND WHERE id = :id").param("id", roundId).update();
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
