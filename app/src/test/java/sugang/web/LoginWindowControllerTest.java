package sugang.web;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import sugang.practice.PracticeService;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static sugang.web.LoginWindowController.CYCLE_MS;
import static sugang.web.LoginWindowController.OPEN_MS;

/** 로그인 시간창은 유예 없이 DB 시각으로만 판단한다 (ADR 004). 경계 1ms 차이를 본다. */
class LoginWindowControllerTest {

    private final PracticeService practice = mock(PracticeService.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final LoginWindowController controller = new LoginWindowController(practice, meters);

    @Test
    void 열린_구간_안에서만_받고_유예는_없다() {
        long cycleStart = CYCLE_MS * 1_000;

        assertThat(accepted(cycleStart)).isTrue();                    // 열리는 순간
        assertThat(accepted(cycleStart + OPEN_MS - 1)).isTrue();      // 닫히기 1ms 전
        assertThat(accepted(cycleStart + OPEN_MS)).isFalse();         // 닫히는 순간. 옛 서비스는 여기서 3초 더 받았다
        assertThat(accepted(cycleStart + CYCLE_MS - 1)).isFalse();    // 다음에 열리기 1ms 전
        assertThat(accepted(cycleStart + CYCLE_MS)).isTrue();         // 다음 주기
    }

    @Test
    void 결과를_받음과_거부로_나눠_센다() {
        accepted(0);
        accepted(OPEN_MS);
        accepted(OPEN_MS + 1);

        assertThat(meters.counter("sugang.login_window.result", "accepted", "true").count()).isEqualTo(1);
        assertThat(meters.counter("sugang.login_window.result", "accepted", "false").count()).isEqualTo(2);
    }

    private boolean accepted(long serverMs) {
        when(practice.serverNowMs()).thenReturn(serverMs);
        Map<String, Object> body = controller.tryLogin().getBody();
        assertThat(body).containsEntry("cyclePosMs", serverMs % CYCLE_MS);
        return (Boolean) body.get("accepted");
    }
}
