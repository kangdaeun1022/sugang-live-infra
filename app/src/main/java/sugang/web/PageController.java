package sugang.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import sugang.participant.Participant;
import sugang.participant.ParticipantCookie;
import sugang.practice.CourseInput;
import sugang.practice.PracticeModels.Attempt;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeModels.PracticeSet;
import sugang.practice.PracticeService;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

@Controller
public class PageController {

    private final ParticipantCookie participantCookie;
    private final PracticeService practiceService;
    private final String practiceUrl;

    public PageController(ParticipantCookie participantCookie, PracticeService practiceService,
                          @Value("${app.practice-url}") String practiceUrl) {
        this.participantCookie = participantCookie;
        this.practiceService = practiceService;
        this.practiceUrl = practiceUrl;
    }

    /** 첫 화면: 연습 모드(기존 서비스)와 대결 모드(이 서비스)를 나눈다. */
    @GetMapping("/")
    public String home(Model model) {
        model.addAttribute("practiceUrl", practiceUrl);
        return "home";
    }

    @GetMapping("/battle")
    public String battle(@RequestParam(defaultValue = "/battle") String next, HttpServletRequest request, Model model) {
        model.addAttribute("participant", participantCookie.read(request).orElse(null));
        model.addAttribute("next", safeNext(next));
        return "battle";
    }

    @PostMapping("/nickname")
    public String nickname(@RequestParam String nickname, @RequestParam(defaultValue = "/battle") String next,
                           HttpServletRequest request, HttpServletResponse response, Model model) {
        try {
            Optional<Participant> current = participantCookie.read(request);
            Participant participant = current
                    .map(p -> new Participant(p.id(), Participant.normalizeNickname(nickname)))
                    .orElseGet(() -> participantCookie.newParticipant(nickname));
            participantCookie.write(response, participant);
            return "redirect:" + safeNext(next);
        } catch (IllegalArgumentException e) {
            model.addAttribute("participant", null);
            model.addAttribute("next", safeNext(next));
            model.addAttribute("error", e.getMessage());
            return "battle";
        }
    }

    @GetMapping("/sets/new")
    public String newSet(HttpServletRequest request, Model model) {
        if (participantCookie.read(request).isEmpty()) {
            return "redirect:/battle?next=/sets/new";
        }
        model.addAttribute("rows", CourseInput.MAX_COURSES);
        return "set-new";
    }

    @PostMapping("/sets")
    public String createSet(@RequestParam String title, @RequestParam(defaultValue = "DKU") String skin,
                            @RequestParam(name = "code", required = false) List<String> codes,
                            @RequestParam(name = "division", required = false) List<String> divisions,
                            @RequestParam(name = "name", required = false) List<String> names,
                            @RequestParam(name = "credit", required = false) List<String> credits,
                            @RequestParam(name = "professor", required = false) List<String> professors,
                            @RequestParam(name = "schedule", required = false) List<String> schedules,
                            HttpServletRequest request, Model model) {
        Optional<Participant> participant = participantCookie.read(request);
        if (participant.isEmpty()) {
            return "redirect:/battle?next=/sets/new";
        }
        try {
            List<CourseInput> courses = CourseInput.fromRows(codes == null ? List.of() : codes,
                    divisions, names, credits, professors, schedules);
            String shareCode = practiceService.createSet(participant.get(), title, skin, courses);
            return "redirect:/sets/" + shareCode;
        } catch (IllegalArgumentException e) {
            model.addAttribute("rows", CourseInput.MAX_COURSES);
            model.addAttribute("error", e.getMessage());
            return "set-new";
        }
    }

    @GetMapping("/sets/{shareCode}")
    public String set(@PathVariable String shareCode, HttpServletRequest request, Model model) {
        PracticeSet set = practiceService.getSet(shareCode);
        model.addAttribute("set", set);
        model.addAttribute("courses", practiceService.courses(set.id()));
        model.addAttribute("rankings", practiceService.rankings(set.id()));
        model.addAttribute("participant", participantCookie.read(request).orElse(null));
        return "set";
    }

    @PostMapping("/sets/{shareCode}/attempts")
    public String startAttempt(@PathVariable String shareCode, HttpServletRequest request) {
        PracticeSet set = practiceService.getSet(shareCode);
        Optional<Participant> participant = participantCookie.read(request);
        if (participant.isEmpty()) {
            return "redirect:/battle?next=/sets/" + set.shareCode();
        }
        long attemptId = practiceService.startAttempt(set.shareCode(), participant.get());
        return "redirect:/attempts/" + attemptId;
    }

    @GetMapping("/attempts/{attemptId}")
    public String attempt(@PathVariable long attemptId, HttpServletRequest request, Model model) {
        Participant participant = participantCookie.read(request)
                .orElseThrow(() -> new NoSuchElementException("연습 기록을 찾을 수 없습니다."));
        Attempt attempt = practiceService.getAttempt(attemptId, participant);
        if (attempt.finished()) {
            return "redirect:/attempts/" + attemptId + "/result";
        }
        List<Course> courses = practiceService.courses(attempt.setId());
        PracticeSet set = practiceService.getSet(attempt.shareCode());
        if ("BASIC".equals(set.skin())) {
            model.addAttribute("attempt", attempt);
            model.addAttribute("courses", courses);
            model.addAttribute("appliedIds", practiceService.appliedCourseIds(attemptId));
            return "attempt";
        }
        model.addAttribute("mode", "record");
        model.addAttribute("title", set.title());
        model.addAttribute("nickname", attempt.nickname());
        model.addAttribute("courses", PlannerCourse.of(courses, List.of()));
        model.addAttribute("appliedIds", practiceService.appliedCourseIds(attemptId));
        model.addAttribute("opensAtMs", attempt.opensAtMs());
        model.addAttribute("closesAtMs", attempt.closesAtMs());
        model.addAttribute("serverNowMs", attempt.serverNowMs());
        model.addAttribute("applyUrl", "/api/attempts/" + attemptId + "/apply");
        model.addAttribute("cancelUrl", "");
        model.addAttribute("finishUrl", "/api/attempts/" + attemptId + "/finish");
        model.addAttribute("resultUrl", "/attempts/" + attemptId + "/result");
        model.addAttribute("statusUrl", "");
        return "dku/planner";
    }

    @GetMapping("/attempts/{attemptId}/result")
    public String attemptResult(@PathVariable long attemptId, HttpServletRequest request, Model model) {
        Participant participant = participantCookie.read(request)
                .orElseThrow(() -> new NoSuchElementException("연습 기록을 찾을 수 없습니다."));
        Attempt attempt = practiceService.finish(attemptId, participant);
        model.addAttribute("attempt", attempt);
        model.addAttribute("total", practiceService.courses(attempt.setId()).size());
        model.addAttribute("rank", practiceService.rankOf(attempt));
        return "attempt-result";
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e, Model model) {
        model.addAttribute("message", e.getMessage());
        return "not-found";
    }

    // 오픈 리다이렉트 방지: 우리 사이트 경로만 허용
    private static String safeNext(String next) {
        if (next == null || !next.startsWith("/") || next.startsWith("//") || next.contains("\\")) {
            return "/";
        }
        return next;
    }
}
