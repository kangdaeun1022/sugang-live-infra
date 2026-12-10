package sugang.web;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import sugang.practice.PracticeService;

import java.util.Map;

/**
 * 로그인 시간창 연습: 15초마다 5초만 열린다(실제 수강신청 접속 제한 흉내).
 * 판단은 서버(DB) 시각의 ms 단위로 하고 유예를 두지 않는다. 대신 화면이 "요청이 도착할 시각" 기준으로 보여준다(docs/decisions/004).
 */
@Controller
public class LoginWindowController {

    public static final long CYCLE_MS = 15_000;
    public static final long OPEN_MS = 5_000;

    private final PracticeService practiceService;
    private final MeterRegistry meters;

    public LoginWindowController(PracticeService practiceService, MeterRegistry meters) {
        this.practiceService = practiceService;
        this.meters = meters;
    }

    /** mode=new: 보정한 시계 + 도착 기준 표시, mode=old: 기존 서비스처럼 페이지 값 한 번 사용(비교 실험용) */
    @GetMapping("/login-window")
    public String page(@RequestParam(defaultValue = "new") String mode, Model model) {
        model.addAttribute("mode", "old".equals(mode) ? "old" : "new");
        model.addAttribute("serverNowMs", practiceService.serverNowMs());
        model.addAttribute("cycleMs", CYCLE_MS);
        model.addAttribute("openMs", OPEN_MS);
        return "login-window";
    }

    @PostMapping("/api/login-window/try")
    public ResponseEntity<Map<String, Object>> tryLogin() {
        long serverMs = practiceService.serverNowMs();
        long position = serverMs % CYCLE_MS;
        boolean accepted = position < OPEN_MS;
        meters.counter("sugang.login_window.result", "accepted", String.valueOf(accepted)).increment();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("accepted", accepted, "cyclePosMs", position, "serverMs", serverMs));
    }
}
