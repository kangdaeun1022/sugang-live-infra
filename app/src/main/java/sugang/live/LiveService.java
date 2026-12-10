package sugang.live;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import sugang.live.LiveModels.Result;
import sugang.live.LiveModels.Round;
import sugang.live.LiveModels.Seat;
import sugang.participant.Participant;
import sugang.practice.ApplyResult;
import sugang.practice.CourseRules;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeModels.PracticeSet;
import sugang.practice.PracticeService;
import sugang.practice.ShareCode;

import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Service
public class LiveService {

    public static final int MIN_MINUTES = 1;
    public static final int MAX_MINUTES = 10;
    public static final int MIN_RATIO = 10;
    public static final int MAX_RATIO = 100;
    private static final long MIN_LEAD_MS = Duration.ofMinutes(1).toMillis();
    private static final long MAX_LEAD_MS = Duration.ofDays(14).toMillis();

    private final LiveRepository repository;
    private final PracticeService practiceService;
    private final TransactionTemplate transaction;
    private final MeterRegistry meters;
    // 서버 한 대 안에서 동시에 DB로 들여보내는 신청 수 상한. 0이면 끈다(docs/decisions/003).
    // ponytail: 서버별 세마포어라 서버 N대면 전체 상한은 N배. 전역 상한이 필요해지면 그때 공유 저장소로 옮긴다.
    private final Semaphore admission;
    private final long admissionWaitMs;

    public LiveService(LiveRepository repository, PracticeService practiceService, TransactionTemplate transaction,
                       MeterRegistry meters,
                       @Value("${app.live.apply-concurrency:0}") int applyConcurrency,
                       @Value("${app.live.apply-wait-ms:3000}") long admissionWaitMs) {
        this.repository = repository;
        this.practiceService = practiceService;
        this.transaction = transaction;
        this.meters = meters;
        this.admission = applyConcurrency > 0 ? new Semaphore(applyConcurrency, true) : null;
        this.admissionWaitMs = admissionWaitMs;
    }

    public record ApplyOutcome(ApplyResult result, Seat seat) {
    }

    /** 라운드를 만들고 만든 사람은 바로 참가시킨다. */
    public String createRound(Participant host, String setCode, String rawTitle, long opensAtMs, int minutes, int ratio) {
        PracticeSet set = practiceService.getSet(setCode);
        String title = rawTitle == null ? "" : rawTitle.strip();
        if (title.isEmpty() || title.length() > 50) {
            throw new IllegalArgumentException("라운드 이름을 1~50자로 입력해 주세요.");
        }
        long now = practiceService.serverNowMs();
        if (opensAtMs < now + MIN_LEAD_MS || opensAtMs > now + MAX_LEAD_MS) {
            throw new IllegalArgumentException("오픈 시각은 지금부터 1분 뒤 ~ 14일 안으로 정해 주세요.");
        }
        if (minutes < MIN_MINUTES || minutes > MAX_MINUTES) {
            throw new IllegalArgumentException("진행 시간은 " + MIN_MINUTES + "~" + MAX_MINUTES + "분입니다.");
        }
        if (ratio < MIN_RATIO || ratio > MAX_RATIO) {
            throw new IllegalArgumentException("정원 비율은 " + MIN_RATIO + "~" + MAX_RATIO + "%입니다.");
        }
        String inviteCode = ShareCode.generate();
        transaction.executeWithoutResult(status -> {
            long roundId = repository.insertRound(set.id(), inviteCode, title, host.id(), ratio, opensAtMs, minutes);
            repository.join(roundId, host.id(), host.nickname(), null);
        });
        return inviteCode;
    }

    public Round getRound(String inviteCode) {
        if (!ShareCode.isValid(inviteCode)) {
            throw new NoSuchElementException("라운드를 찾을 수 없습니다.");
        }
        return repository.findRound(inviteCode).orElseThrow(() -> new NoSuchElementException("라운드를 찾을 수 없습니다."));
    }

    public void join(Round round, Participant participant, String ref) {
        if (round.isClosed()) {
            throw new IllegalStateException("이미 끝난 라운드입니다.");
        }
        String safeRef = ref == null || ref.isBlank() ? null : ref.strip().substring(0, Math.min(32, ref.strip().length()));
        repository.join(round.id(), participant.id(), participant.nickname(), safeRef);
    }

    public boolean isJoined(Round round, Participant participant) {
        return repository.isJoined(round.id(), participant.id());
    }

    public int participants(Round round) {
        return repository.countParticipants(round.id());
    }

    /** 정각 5초 전부터 처음 들어온 요청 하나가 정원을 정한다. 대기 화면 상태 조회와 신청이 이 메서드를 부른다. */
    public void fixSeatsIfDue(Round round) {
        if (round.seatsFixed() || !repository.needsSeatFix(round.id())) {
            return;
        }
        transaction.executeWithoutResult(status -> {
            if (repository.markSeatsFixed(round.id())) {
                repository.insertSeats(round.id());
            }
        });
    }

    public ApplyOutcome apply(String inviteCode, Participant participant, long courseId) {
        Round round = getRound(inviteCode);
        if (round.isClosed()) {
            meters.counter("sugang.live.apply.result", "result", ApplyResult.CLOSED.name()).increment();
            return new ApplyOutcome(ApplyResult.CLOSED, repository.findSeat(round.id(), courseId).orElse(null));
        }
        fixSeatsIfDue(round);
        if (admission == null) {
            return applyAdmitted(round, participant, courseId);
        }
        Timer.Sample waited = Timer.start(meters);
        boolean admitted;
        try {
            admitted = admission.tryAcquire(admissionWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            admitted = false;
        }
        waited.stop(meters.timer("sugang.live.apply.admission_wait"));
        if (!admitted) {
            meters.counter("sugang.live.apply.result", "result", ApplyResult.TRY_AGAIN.name()).increment();
            return new ApplyOutcome(ApplyResult.TRY_AGAIN, null);
        }
        try {
            return applyAdmitted(round, participant, courseId);
        } finally {
            admission.release();
        }
    }

    private ApplyOutcome applyAdmitted(Round round, Participant participant, long courseId) {
        ApplyResult result = transaction.execute(status -> {
            // ① 내 신청만 한 줄로 세우고 학점·시간표 규칙 확인 (다른 사람과는 경합 없음)
            ApplyResult broken = phase("validate", () -> {
                if (!repository.lockParticipant(round.id(), participant.id())) {
                    return ApplyResult.NOT_JOINED;
                }
                Optional<Course> target = repository.findRoundCourse(round.id(), courseId);
                if (target.isEmpty()) {
                    return ApplyResult.NOT_FOUND;
                }
                return CourseRules.check(repository.findAppliedCourses(round.id(), participant.id()), target.get())
                        .orElse(null);
            });
            if (broken != null) {
                return broken;
            }
            // ② 정각 판단과 수신 시각 기록을 한 문장에서
            int inserted;
            try {
                inserted = phase("insert", () -> repository.insertApplicationIfOpen(round.id(), participant.id(), courseId));
            } catch (DuplicateKeyException e) {
                return ApplyResult.ALREADY_APPLIED;
            }
            if (inserted == 0) {
                return repository.explainRejected(round.id(), participant.id(), courseId);
            }
            // ③ 인기 과목 좌석 행(hot row)은 여기서만 잠근다
            if (phase("seat_update", () -> repository.increaseAppliedIfAvailable(round.id(), courseId)) == 0) {
                // 정원이 찼다. 방금 넣은 신청 기록도 되돌린다.
                status.setRollbackOnly();
                return ApplyResult.FULL;
            }
            return ApplyResult.SUCCESS;
        });
        meters.counter("sugang.live.apply.result", "result", result.name()).increment();
        return new ApplyOutcome(result, repository.findSeat(round.id(), courseId).orElse(null));
    }

    // 정각 몰림 실험에서 어느 단계가 느려지는지 나눠 보려고 단계마다 시간을 잰다.
    private <T> T phase(String name, Supplier<T> work) {
        return Timer.builder("sugang.live.apply.phase")
                .tag("phase", name)
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meters)
                .record(work);
    }

    public boolean cancel(String inviteCode, Participant participant, long courseId) {
        Round round = getRound(inviteCode);
        Boolean deleted = transaction.execute(status -> {
            if (repository.deleteApplicationIfOpen(round.id(), participant.id(), courseId) == 0) {
                return false;
            }
            repository.decreaseApplied(round.id(), courseId);
            return true;
        });
        return Boolean.TRUE.equals(deleted);
    }

    public List<Seat> seats(Round round) {
        return repository.findSeats(round.id());
    }

    public List<Long> appliedCourseIds(Round round, Participant participant) {
        return repository.findAppliedCourseIds(round.id(), participant.id());
    }

    /** 마감 뒤 처음 들어온 요청 하나가 정산한다. 결과 화면은 정산된 표만 읽는다. */
    public void settleIfDue(Round round) {
        if (round.settled() || !round.isClosed()) {
            return;
        }
        transaction.executeWithoutResult(status -> {
            if (repository.markSettled(round.id())) {
                repository.insertResults(round.id());
            }
        });
    }

    public List<Result> results(Round round) {
        return repository.findResults(round.id(), 100);
    }

    public Optional<Result> resultOf(Round round, Participant participant) {
        return repository.findResult(round.id(), participant.id());
    }
}
