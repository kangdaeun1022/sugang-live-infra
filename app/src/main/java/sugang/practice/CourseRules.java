package sugang.practice;

import sugang.practice.PracticeModels.Course;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 실제 수강신청에 있는 두 규칙: 학기 최대 학점, 시간표 중복.
 * 이 검사는 "같은 사람의 신청 목록"을 읽고 판단하므로, 호출하는 쪽에서 그 사람의 신청을 한 줄로 세워야 한다.
 */
public final class CourseRules {

    public static final int MAX_CREDIT = 19;
    private static final String DAYS = "월화수목금토";

    private CourseRules() {
    }

    public static Optional<ApplyResult> check(List<Course> applied, Course target) {
        if (applied.stream().anyMatch(c -> c.id() == target.id())) {
            return Optional.of(ApplyResult.ALREADY_APPLIED);
        }
        int credit = applied.stream().mapToInt(Course::credit).sum();
        if (credit + target.credit() > MAX_CREDIT) {
            return Optional.of(ApplyResult.CREDIT_EXCEEDED);
        }
        Set<String> targetSlots = slots(target.schedule());
        for (Course course : applied) {
            for (String slot : slots(course.schedule())) {
                if (targetSlots.contains(slot)) {
                    return Optional.of(ApplyResult.TIME_CONFLICT);
                }
            }
        }
        return Optional.empty();
    }

    /** "월4,5/수4,5(1공201)" -> {월4, 월5, 수4, 수5}. 형식이 다른 조각은 건너뛴다. */
    static Set<String> slots(String schedule) {
        Set<String> slots = new HashSet<>();
        if (schedule == null) {
            return slots;
        }
        String time = schedule.split("\\(")[0];
        for (String block : time.split("/")) {
            String b = block.strip();
            if (b.isEmpty() || DAYS.indexOf(b.charAt(0)) < 0) {
                continue;
            }
            for (String period : b.substring(1).split(",")) {
                String p = period.strip();
                if (p.matches("\\d{1,2}")) {
                    slots.add(b.charAt(0) + p);
                }
            }
        }
        return slots;
    }
}
