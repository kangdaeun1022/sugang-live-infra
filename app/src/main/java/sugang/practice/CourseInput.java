package sugang.practice;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public record CourseInput(String code, int division, String name, int credit, String professor, String schedule) {

    public static final int MAX_COURSES = 12;
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9-]{1,20}");

    /**
     * 화면의 과목 입력 행을 검증한다. 과목 코드가 빈 행은 건너뛴다.
     * 틀린 행이 있으면 몇 번째 행인지 알려준다.
     */
    public static List<CourseInput> fromRows(List<String> codes, List<String> divisions, List<String> names,
                                             List<String> credits, List<String> professors,
                                             List<String> schedules) {
        List<CourseInput> courses = new ArrayList<>();
        for (int i = 0; i < codes.size(); i++) {
            String code = cell(codes, i);
            if (code.isEmpty()) {
                continue;
            }
            int row = i + 1;
            if (!CODE.matcher(code).matches()) {
                throw new IllegalArgumentException(row + "행: 과목 코드는 영문, 숫자, - 로 20자까지 입력해 주세요.");
            }
            String name = cell(names, i);
            if (name.isEmpty() || name.length() > 100) {
                throw new IllegalArgumentException(row + "행: 과목명을 100자 이내로 입력해 주세요.");
            }
            String professor = cell(professors, i);
            if (professor.length() > 50) {
                throw new IllegalArgumentException(row + "행: 교강사명은 50자 이내로 입력해 주세요.");
            }
            String schedule = cell(schedules, i);
            if (schedule.length() > 120) {
                throw new IllegalArgumentException(row + "행: 시간은 120자 이내로 입력해 주세요.");
            }
            int division = number(cell(divisions, i), 1, 1, 99, row + "행: 분반은 1~99로 입력해 주세요.");
            int credit = number(cell(credits, i), 3, 0, 9, row + "행: 학점은 0~9로 입력해 주세요.");
            courses.add(new CourseInput(code, division, name, credit, professor, schedule));
        }
        if (courses.isEmpty()) {
            throw new IllegalArgumentException("과목을 1개 이상 입력해 주세요.");
        }
        if (courses.size() > MAX_COURSES) {
            throw new IllegalArgumentException("과목은 " + MAX_COURSES + "개까지 넣을 수 있습니다.");
        }
        long distinct = courses.stream().map(c -> c.code() + "#" + c.division()).distinct().count();
        if (distinct != courses.size()) {
            throw new IllegalArgumentException("같은 과목 코드와 분반이 두 번 들어 있습니다.");
        }
        return courses;
    }

    private static String cell(List<String> values, int index) {
        if (values == null || index >= values.size() || values.get(index) == null) {
            return "";
        }
        return values.get(index).strip();
    }

    private static int number(String value, int defaultValue, int min, int max, String message) {
        if (value.isEmpty()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < min || parsed > max) {
                throw new IllegalArgumentException(message);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(message);
        }
    }
}
