package sugang.practice;

import java.security.SecureRandom;

/** 공유 코드, 초대 코드용 8자리. 헷갈리는 0/O, 1/I 는 뺐다. */
public final class ShareCode {

    private static final String CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private ShareCode() {
    }

    public static String generate() {
        StringBuilder code = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            code.append(CHARS.charAt(RANDOM.nextInt(CHARS.length())));
        }
        // ponytail: 32^8 조합이라 충돌은 무시. 실제로 나면 UNIQUE 제약이 막고 사용자가 다시 시도한다.
        return code.toString();
    }

    public static boolean isValid(String code) {
        return code != null && code.length() == 8 && code.chars().allMatch(c -> CHARS.indexOf(c) >= 0);
    }
}
