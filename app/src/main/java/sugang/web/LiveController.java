package sugang.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import sugang.live.LiveModels.Round;
import sugang.live.LiveService;
import sugang.participant.Participant;
import sugang.participant.ParticipantCookie;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeModels.PracticeSet;
import sugang.practice.PracticeService;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

@Controller
public class LiveController {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final ParticipantCookie participantCookie;
    private final PracticeService practiceService;
    private final LiveService liveService;

    public LiveController(ParticipantCookie participantCookie, PracticeService practiceService, LiveService liveService) {
        this.participantCookie = participantCookie;
        this.practiceService = practiceService;
        this.liveService = liveService;
    }

    @GetMapping("/rounds/new")
    public String newRound(@RequestParam("set") String setCode, HttpServletRequest request, Model model) {
        PracticeSet set = practiceService.getSet(setCode);
        if (participantCookie.read(request).isEmpty()) {
            return "redirect:/battle?next=/rounds/new?set=" + set.shareCode();
        }
        return roundForm(set, null, model);
    }

    @PostMapping("/rounds")
    public String createRound(@RequestParam("set") String setCode, @RequestParam String title,
                              @RequestParam String opensAt, @RequestParam int minutes, @RequestParam int ratio,
                              HttpServletRequest request, Model model) {
        PracticeSet set = practiceService.getSet(setCode);
        Optional<Participant> participant = participantCookie.read(request);
        if (participant.isEmpty()) {
            return "redirect:/battle?next=/rounds/new?set=" + set.shareCode();
        }
        try {
            long opensAtMs = LocalDateTime.parse(opensAt).atZone(KST).toInstant().toEpochMilli();
            String inviteCode = liveService.createRound(participant.get(), setCode, title, opensAtMs, minutes, ratio);
            return "redirect:/rounds/" + inviteCode;
        } catch (DateTimeParseException e) {
            return roundForm(set, "오픈 시각을 다시 입력해 주세요.", model);
        } catch (IllegalArgumentException e) {
            return roundForm(set, e.getMessage(), model);
        }
    }

    @GetMapping("/rounds/{code}")
    public String lobby(@PathVariable String code, HttpServletRequest request, Model model) {
        Round round = liveService.getRound(code);
        Optional<Participant> participant = participantCookie.read(request);
        model.addAttribute("round", round);
        model.addAttribute("participant", participant.orElse(null));
        model.addAttribute("joined", participant.map(p -> liveService.isJoined(round, p)).orElse(false));
        model.addAttribute("participants", liveService.participants(round));
        model.addAttribute("courses", practiceService.courses(round.setId()));
        return "live/lobby";
    }

    @PostMapping("/rounds/{code}/join")
    public String join(@PathVariable String code, @RequestParam(required = false) String ref,
                       HttpServletRequest request) {
        Round round = liveService.getRound(code);
        Optional<Participant> participant = participantCookie.read(request);
        if (participant.isEmpty()) {
            return "redirect:/battle?next=/rounds/" + round.inviteCode();
        }
        if (round.isClosed()) {
            return "redirect:/rounds/" + code + "/result";
        }
        liveService.join(round, participant.get(), ref);
        return "redirect:/rounds/" + code;
    }

    @GetMapping("/rounds/{code}/play")
    public String play(@PathVariable String code, HttpServletRequest request, Model model) {
        Round round = liveService.getRound(code);
        if (round.isClosed()) {
            return "redirect:/rounds/" + code + "/result";
        }
        Optional<Participant> participant = participantCookie.read(request);
        if (participant.isEmpty() || !liveService.isJoined(round, participant.get())) {
            return "redirect:/rounds/" + code;
        }
        liveService.fixSeatsIfDue(round);
        List<Course> courses = practiceService.courses(round.setId());
        model.addAttribute("mode", "live");
        model.addAttribute("title", round.title());
        model.addAttribute("nickname", participant.get().nickname());
        model.addAttribute("courses", PlannerCourse.of(courses, liveService.seats(round)));
        model.addAttribute("appliedIds", new HashSet<>(liveService.appliedCourseIds(round, participant.get())));
        model.addAttribute("opensAtMs", round.opensAtMs());
        model.addAttribute("closesAtMs", round.closesAtMs());
        model.addAttribute("serverNowMs", round.serverNowMs());
        model.addAttribute("applyUrl", "/api/rounds/" + code + "/apply");
        model.addAttribute("cancelUrl", "/api/rounds/" + code + "/cancel");
        model.addAttribute("finishUrl", "");
        model.addAttribute("resultUrl", "/rounds/" + code + "/result");
        model.addAttribute("statusUrl", "/api/rounds/" + code + "/status");
        return "dku/planner";
    }

    @GetMapping("/rounds/{code}/result")
    public String result(@PathVariable String code, HttpServletRequest request, Model model) {
        Round round = liveService.getRound(code);
        if (!round.isClosed()) {
            return "redirect:/rounds/" + code;
        }
        liveService.settleIfDue(round);
        Optional<Participant> participant = participantCookie.read(request);
        model.addAttribute("round", round);
        model.addAttribute("results", liveService.results(round));
        model.addAttribute("mine", participant.flatMap(p -> liveService.resultOf(round, p)).orElse(null));
        model.addAttribute("total", practiceService.courses(round.setId()).size());
        model.addAttribute("participants", liveService.participants(round));
        return "live/result";
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String notFound(NoSuchElementException e, Model model) {
        model.addAttribute("message", e.getMessage());
        return "not-found";
    }

    private String roundForm(PracticeSet set, String error, Model model) {
        model.addAttribute("set", set);
        model.addAttribute("error", error);
        model.addAttribute("defaultOpensAt", LocalDateTime.now(KST).plusMinutes(10).withSecond(0).withNano(0).toString());
        return "live/new";
    }
}
