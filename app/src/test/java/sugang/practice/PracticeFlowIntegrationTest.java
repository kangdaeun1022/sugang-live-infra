package sugang.practice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import sugang.TestcontainersConfig;
import sugang.participant.Participant;
import sugang.practice.PracticeModels.Attempt;
import sugang.practice.PracticeModels.Course;

import java.util.List;
import java.util.NoSuchElementException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfig.class)
class PracticeFlowIntegrationTest {

    @Autowired
    PracticeService service;

    @Autowired
    JdbcClient jdbc;

    private final Participant me = new Participant("aaaaaaaaaaaaaaaa", "나");
    private final Participant friend = new Participant("bbbbbbbbbbbbbbbb", "동기");
    private String shareCode;
    private List<Course> courses;

    @BeforeEach
    void setUp() {
        shareCode = service.createSet(me, "컴공 2학년", "DKU", List.of(
                new CourseInput("329810", 1, "데이터베이스", 3, "", "금1,2,3"),
                new CourseInput("340112", 1, "운영체제", 3, "", "월4,5/수4,5")));
        courses = service.courses(service.getSet(shareCode).id());
    }

    @Test
    void 정각_전_신청은_거부하고_정각_전_클릭_수를_센다() {
        long attemptId = service.startAttempt(shareCode, me);

        assertThat(service.apply(attemptId, me, courses.get(0).id())).isEqualTo(ApplyResult.TOO_EARLY);
        assertThat(service.apply(attemptId, me, courses.get(0).id())).isEqualTo(ApplyResult.TOO_EARLY);
        assertThat(service.getAttempt(attemptId, me).earlyClicks()).isEqualTo(2);
    }

    @Test
    void 열린_뒤에는_신청되고_중복과_남의_과목은_거부한다() {
        long attemptId = service.startAttempt(shareCode, me);
        openNow(attemptId);

        assertThat(service.apply(attemptId, me, courses.get(0).id())).isEqualTo(ApplyResult.SUCCESS);
        assertThat(service.apply(attemptId, me, courses.get(0).id())).isEqualTo(ApplyResult.ALREADY_APPLIED);

        String otherCode = service.createSet(friend, "다른 세트", "BASIC",
                List.of(new CourseInput("999999", 1, "다른 과목", 3, "", "")));
        long otherCourseId = service.courses(service.getSet(otherCode).id()).get(0).id();
        assertThat(service.apply(attemptId, me, otherCourseId)).isEqualTo(ApplyResult.NOT_FOUND);

        // 남의 판에는 신청할 수 없다
        assertThat(service.apply(attemptId, friend, courses.get(1).id())).isEqualTo(ApplyResult.NOT_FOUND);
    }

    @Test
    void 끝내면_서버_수신_시각으로_기록을_확정하고_다시_끝내도_그대로다() {
        long attemptId = service.startAttempt(shareCode, me);
        openNow(attemptId);
        service.apply(attemptId, me, courses.get(0).id());
        service.apply(attemptId, me, courses.get(1).id());

        Attempt result = service.finish(attemptId, me);

        assertThat(result.finished()).isTrue();
        assertThat(result.successCount()).isEqualTo(2);
        // 오픈 시각을 1초 전으로 당겼으므로 첫 신청은 약 +1초
        assertThat(result.firstOffsetMs()).isBetween(900, 10_000);
        assertThat(result.lastOffsetMs()).isGreaterThanOrEqualTo(result.firstOffsetMs());

        Attempt again = service.finish(attemptId, me);
        assertThat(again.lastOffsetMs()).isEqualTo(result.lastOffsetMs());
        assertThat(service.apply(attemptId, me, courses.get(0).id())).isEqualTo(ApplyResult.CLOSED);
    }

    @Test
    void 마감_시각이_지나면_거부한다() {
        long attemptId = service.startAttempt(shareCode, me);
        jdbc.sql("UPDATE practice_attempt SET opens_at = NOW(3) - INTERVAL 200 SECOND, "
                        + "closes_at = NOW(3) - INTERVAL 1 SECOND WHERE id = :id")
                .param("id", attemptId).update();

        assertThat(service.apply(attemptId, me, courses.get(0).id())).isEqualTo(ApplyResult.CLOSED);
    }

    @Test
    void 순위는_성공_과목이_많고_마지막_신청이_빠른_순이다() {
        long slow = service.startAttempt(shareCode, me);
        long fast = service.startAttempt(shareCode, friend);
        openNow(slow);
        openNow(fast);
        service.apply(fast, friend, courses.get(0).id());
        service.apply(fast, friend, courses.get(1).id());
        service.apply(slow, me, courses.get(0).id());
        service.finish(slow, me);
        Attempt fastResult = service.finish(fast, friend);

        assertThat(service.rankOf(fastResult)).isEqualTo(1);
        assertThat(service.rankings(service.getSet(shareCode).id()).get(0).nickname()).isEqualTo("동기");
    }

    @Test
    void 남의_기록은_볼_수_없다() {
        long attemptId = service.startAttempt(shareCode, me);

        assertThatThrownBy(() -> service.getAttempt(attemptId, friend)).isInstanceOf(NoSuchElementException.class);
    }

    private void openNow(long attemptId) {
        jdbc.sql("UPDATE practice_attempt SET opens_at = NOW(3) - INTERVAL 1 SECOND, "
                        + "closes_at = NOW(3) + INTERVAL 60 SECOND WHERE id = :id")
                .param("id", attemptId).update();
    }
}
