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
import sugang.live.LiveModels.Round;
import sugang.live.LiveService;
import sugang.live.LiveService.ApplyOutcome;
import sugang.participant.Participant;
import sugang.participant.ParticipantCookie;

import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/rounds/{code}")
public class LiveApiController {

    private final ParticipantCookie participantCookie;
    private final LiveService liveService;

    public LiveApiController(ParticipantCookie participantCookie, LiveService liveService) {
        this.participantCookie = participantCookie;
        this.liveService = liveService;
    }

    /** 대기 화면이 몇 초마다 부른다. 정각 5초 전이 지나면 여기서 정원이 정해진다. */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status(@PathVariable String code) {
        Round round = liveService.getRound(code);
        liveService.fixSeatsIfDue(round);
        Map<String, Object> body = new HashMap<>();
        body.put("serverNow", round.serverNowMs());
        body.put("opensAt", round.opensAtMs());
        body.put("closesAt", round.closesAtMs());
        body.put("participants", liveService.participants(round));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/apply")
    public Map<String, Object> apply(@PathVariable String code, @RequestParam long courseId,
                                     HttpServletRequest request) {
        ApplyOutcome outcome = liveService.apply(code, participant(request), courseId);
        Map<String, Object> body = new HashMap<>();
        body.put("result", outcome.result().name());
        body.put("message", outcome.result().message());
        if (outcome.seat() != null) {
            body.put("applied", outcome.seat().appliedCount());
            body.put("limit", outcome.seat().limitCount());
        }
        return body;
    }

    @PostMapping("/cancel")
    public Map<String, Object> cancel(@PathVariable String code, @RequestParam long courseId,
                                      HttpServletRequest request) {
        return Map.of("deleted", liveService.cancel(code, participant(request), courseId));
    }

    private Participant participant(HttpServletRequest request) {
        return participantCookie.read(request).orElseThrow(PracticeApiController.UnauthorizedException::new);
    }

    @ExceptionHandler(PracticeApiController.UnauthorizedException.class)
    public ResponseEntity<Map<String, String>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "닉네임을 먼저 정해 주세요."));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", e.getMessage()));
    }
}
