package sugang.web;

import sugang.live.LiveModels.Seat;
import sugang.practice.PracticeModels.Course;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 단국대 화면 한 행. 정원 정보가 없으면(기록 모드, 정원 확정 전) limit/applied가 null이다. */
public record PlannerCourse(long id, String code, int division, String name, int credit, String professor,
                            String schedule, Integer limit, Integer applied) {

    public boolean full() {
        return limit != null && applied >= limit;
    }

    public static List<PlannerCourse> of(List<Course> courses, List<Seat> seats) {
        Map<Long, Seat> byCourse = seats.stream().collect(Collectors.toMap(Seat::courseId, Function.identity()));
        return courses.stream().map(c -> {
            Seat seat = byCourse.get(c.id());
            return new PlannerCourse(c.id(), c.code(), c.division(), c.name(), c.credit(), c.professor(), c.schedule(),
                    seat == null ? null : seat.limitCount(), seat == null ? null : seat.appliedCount());
        }).toList();
    }
}
