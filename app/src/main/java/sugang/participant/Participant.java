package sugang.participant;

public record Participant(String id, String nickname) {

    public static final int MAX_NICKNAME = 20;

    // 앞뒤 공백 제거 후 1~20자, 제어문자 금지
    public static String normalizeNickname(String raw) {
        String nickname = raw == null ? "" : raw.strip();
        if (nickname.isEmpty() || nickname.length() > MAX_NICKNAME) {
            throw new IllegalArgumentException("닉네임은 1~" + MAX_NICKNAME + "자로 입력해 주세요.");
        }
        if (nickname.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("닉네임에 쓸 수 없는 문자가 있습니다.");
        }
        return nickname;
    }
}
