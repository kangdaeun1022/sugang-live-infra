package sugang.participant;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 참가자 정보를 서명된 쿠키에 담는다. 서버 메모리 세션을 쓰지 않아서 서버를 여러 대로 늘려도 로그인이 풀리지 않는다.
 * 값: {id}.{base64url(nickname)}.{base64url(HMAC-SHA256)}
 */
@Component
public class ParticipantCookie {

    public static final String NAME = "sl_pid";

    private static final Logger log = LoggerFactory.getLogger(ParticipantCookie.class);
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final SecureRandom random = new SecureRandom();
    private final byte[] secret;
    private final boolean secure;

    public ParticipantCookie(@Value("${app.cookie.secret:}") String secret,
                             @Value("${app.cookie.secure:false}") boolean secure) {
        if (secret.isBlank()) {
            // 로컬 개발용 임시 키. 재시작하거나 서버가 여러 대면 쿠키가 무효가 된다.
            log.warn("APP_COOKIE_SECRET is empty. Using a temporary key.");
            byte[] temporary = new byte[32];
            random.nextBytes(temporary);
            this.secret = temporary;
        } else {
            this.secret = secret.getBytes(StandardCharsets.UTF_8);
        }
        this.secure = secure;
    }

    public Optional<Participant> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())) {
                return decode(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    public Participant newParticipant(String nickname) {
        byte[] id = new byte[8];
        random.nextBytes(id);
        return new Participant(HexFormat.of().formatHex(id), Participant.normalizeNickname(nickname));
    }

    public void write(HttpServletResponse response, Participant participant) {
        ResponseCookie cookie = ResponseCookie.from(NAME, encode(participant))
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofDays(180))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    String encode(Participant participant) {
        String payload = participant.id() + "."
                + ENCODER.encodeToString(participant.nickname().getBytes(StandardCharsets.UTF_8));
        return payload + "." + sign(payload);
    }

    Optional<Participant> decode(String value) {
        int signatureStart = value.lastIndexOf('.');
        if (signatureStart < 0) {
            return Optional.empty();
        }
        String payload = value.substring(0, signatureStart);
        byte[] expected = sign(payload).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = value.substring(signatureStart + 1).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, actual)) {
            return Optional.empty();
        }
        int nicknameStart = payload.indexOf('.');
        if (nicknameStart < 0) {
            return Optional.empty();
        }
        try {
            String nickname = new String(DECODER.decode(payload.substring(nicknameStart + 1)), StandardCharsets.UTF_8);
            return Optional.of(new Participant(payload.substring(0, nicknameStart), nickname));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return ENCODER.encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
