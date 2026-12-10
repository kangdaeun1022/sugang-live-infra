package sugang.practice;

public enum ApplyResult {
    SUCCESS("수강신청 되었습니다."),
    TOO_EARLY("수강신청 기간이 아닙니다."),
    CLOSED("신청 시간이 끝났습니다."),
    ALREADY_APPLIED("이미 신청된 과목입니다."),
    FULL("마감된 강좌입니다."),
    CREDIT_EXCEEDED("신청 가능 학점을 초과했습니다."),
    TIME_CONFLICT("시간표가 중복되는 과목이 있습니다."),
    TRY_AGAIN("신청이 몰리고 있습니다. 잠시 후 다시 시도해 주세요."),
    NOT_JOINED("라운드에 참가한 뒤 신청할 수 있습니다."),
    NOT_FOUND("존재하지 않는 과목입니다.");

    private final String message;

    ApplyResult(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
