package sugang.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import sugang.participant.Participant;
import sugang.participant.ParticipantCookie;
import sugang.practice.ApplyResult;
import sugang.practice.PracticeModels.Attempt;
import sugang.practice.PracticeService;

import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api")
public class PracticeApiController {

    private final ParticipantCookie participantCookie;
    private final PracticeService practiceService;

    public PracticeApiController(ParticipantCookie participantCookie, PracticeService practiceService) {
        this.participantCookie = participantCookie;
        this.practiceService = practiceService;
    }

    /** 카운트다운 보정용 서버 시각. 오픈 시각과 같은 DB 시계를 쓴다. */
    @GetMapping("/time")
    public ResponseEntity<Map<String, Long>> time() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("now", practiceService.serverNowMs()));
    }

    @PostMapping("/attempts/{attemptId}/apply")
    public Map<String, String> apply(@PathVariable long attemptId, @RequestParam long courseId,
                                     HttpServletRequest request) {
        ApplyResult result = practiceService.apply(attemptId, participant(request), courseId);
        return Map.of("result", result.name(), "message", result.message());
    }

    @PostMapping("/attempts/{attemptId}/finish")
    public Map<String, Object> finish(@PathVariable long attemptId, HttpServletRequest request) {
        Attempt attempt = practiceService.finish(attemptId, participant(request));
        Map<String, Object> body = new HashMap<>();
        body.put("successCount", attempt.successCount());
        body.put("firstOffsetMs", attempt.firstOffsetMs());
        body.put("lastOffsetMs", attempt.lastOffsetMs());
        body.put("earlyClicks", attempt.earlyClicks());
        body.put("rank", practiceService.rankOf(attempt));
        return body;
    }

    private Participant participant(HttpServletRequest request) {
        return participantCookie.read(request).orElseThrow(UnauthorizedException::new);
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Map<String, String>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "닉네임을 먼저 정해 주세요."));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", e.getMessage()));
    }

    static class UnauthorizedException extends RuntimeException {
    }
}
