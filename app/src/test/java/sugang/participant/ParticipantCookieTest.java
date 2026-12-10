package sugang.participant;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ParticipantCookieTest {

    private final ParticipantCookie cookie = new ParticipantCookie("test-secret", false);

    @Test
    void 서명한_값은_그대로_읽힌다() {
        Participant participant = cookie.newParticipant("단국 새내기.");

        assertThat(cookie.decode(cookie.encode(participant))).contains(participant);
    }

    @Test
    void 닉네임을_바꾸면_서명이_맞지_않아_거부한다() {
        String value = cookie.encode(new Participant("0123456789abcdef", "a"));
        String tampered = value.replaceFirst("\\.YQ\\.", ".Yg.");

        assertThat(tampered).isNotEqualTo(value);
        assertThat(cookie.decode(tampered)).isEmpty();
    }

    @Test
    void 다른_키로_서명한_쿠키는_거부한다() {
        ParticipantCookie other = new ParticipantCookie("other-secret", false);
        String value = other.encode(new Participant("0123456789abcdef", "a"));

        assertThat(cookie.decode(value)).isEmpty();
    }

    @Test
    void 형식이_깨진_값은_거부한다() {
        assertThat(cookie.decode("garbage")).isEmpty();
        assertThat(cookie.decode("a.b")).isEmpty();
    }

    @Test
    void 닉네임_길이와_제어문자를_검사한다() {
        assertThatThrownBy(() -> Participant.normalizeNickname("  ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Participant.normalizeNickname("a".repeat(21))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Participant.normalizeNickname("a\nb")).isInstanceOf(IllegalArgumentException.class);
        assertThat(Participant.normalizeNickname("  대운 ")).isEqualTo("대운");
    }
}
