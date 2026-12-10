package sugang.practice;

import org.junit.jupiter.api.Test;
import sugang.practice.PracticeModels.Course;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CourseRulesTest {

    private static Course course(long id, int credit, String schedule) {
        return new Course(id, "C" + id, 1, "과목" + id, credit, "", schedule);
    }

    @Test
    void 시간표_문자열을_요일과_교시로_나눈다() {
        assertThat(CourseRules.slots("월4,5/수4,5(1공201)")).containsExactlyInAnyOrder("월4", "월5", "수4", "수5");
        assertThat(CourseRules.slots("금1,2,3(2공105)")).containsExactlyInAnyOrder("금1", "금2", "금3");
        assertThat(CourseRules.slots("")).isEmpty();
        assertThat(CourseRules.slots("미정")).isEmpty();
    }

    @Test
    void 최대_학점을_넘으면_거부한다() {
        List<Course> applied = List.of(course(1, 3, ""), course(2, 3, ""), course(3, 3, ""),
                course(4, 3, ""), course(5, 3, ""), course(6, 3, ""));   // 18학점

        assertThat(CourseRules.check(applied, course(7, 1, ""))).isEmpty();
        assertThat(CourseRules.check(applied, course(8, 3, ""))).contains(ApplyResult.CREDIT_EXCEEDED);
    }

    @Test
    void 같은_요일_교시가_겹치면_거부한다() {
        List<Course> applied = List.of(course(1, 3, "월4,5/수4,5(1공201)"));

        assertThat(CourseRules.check(applied, course(2, 3, "수5,6(2공105)"))).contains(ApplyResult.TIME_CONFLICT);
        assertThat(CourseRules.check(applied, course(3, 3, "화4,5(2공105)"))).isEmpty();
    }

    @Test
    void 이미_신청한_과목은_중복으로_본다() {
        assertThat(CourseRules.check(List.of(course(1, 3, "")), course(1, 3, ""))).contains(ApplyResult.ALREADY_APPLIED);
    }
}
