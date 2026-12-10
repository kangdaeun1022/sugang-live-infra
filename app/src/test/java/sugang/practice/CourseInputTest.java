package sugang.practice;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CourseInputTest {

    @Test
    void 빈_행은_건너뛰고_기본값을_채운다() {
        List<CourseInput> courses = CourseInput.fromRows(
                List.of("329810", "", "340112"), List.of("", "", "2"), List.of("데이터베이스", "", "운영체제"),
                List.of("", "", "3"), List.of("강지훈", "", ""), List.of("금1,2,3", "", "월4,5/수4,5"));

        assertThat(courses).containsExactly(
                new CourseInput("329810", 1, "데이터베이스", 3, "강지훈", "금1,2,3"),
                new CourseInput("340112", 2, "운영체제", 3, "", "월4,5/수4,5"));
    }

    @Test
    void 틀린_행은_행_번호와_함께_거부한다() {
        assertThatThrownBy(() -> CourseInput.fromRows(List.of("ok1", "bad code"), List.of("", ""),
                List.of("a", "b"), List.of("", ""), List.of("", ""), List.of("", "")))
                .hasMessageStartingWith("2행");
        assertThatThrownBy(() -> CourseInput.fromRows(List.of("ok1"), List.of("100"),
                List.of("a"), List.of(""), List.of(""), List.of("")))
                .hasMessageContaining("분반");
    }

    @Test
    void 과목이_없거나_너무_많거나_중복이면_거부한다() {
        assertThatThrownBy(() -> CourseInput.fromRows(List.of(""), null, null, null, null, null))
                .hasMessageContaining("1개 이상");
        List<String> many = Collections.nCopies(CourseInput.MAX_COURSES + 1, "x");
        List<String> codes = java.util.stream.IntStream.range(0, many.size()).mapToObj(i -> "C" + i).toList();
        assertThatThrownBy(() -> CourseInput.fromRows(codes, null, many, null, null, null))
                .hasMessageContaining("까지");
        assertThatThrownBy(() -> CourseInput.fromRows(List.of("A", "A"), null, List.of("a", "b"), null, null, null))
                .hasMessageContaining("두 번");
    }
}
