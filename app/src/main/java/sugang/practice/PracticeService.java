package sugang.practice;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import sugang.participant.Participant;
import sugang.practice.PracticeModels.Attempt;
import sugang.practice.PracticeModels.Course;
import sugang.practice.PracticeModels.PracticeSet;
import sugang.practice.PracticeModels.Ranking;

import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;

@Service
public class PracticeService {

    public static final int COUNTDOWN_SECONDS = 10;
    public static final int DURATION_SECONDS = 120;

    private final PracticeRepository repository;
    private final TransactionTemplate transaction;

    public PracticeService(PracticeRepository repository, TransactionTemplate transaction) {
        this.repository = repository;
        this.transaction = transaction;
    }

    public static final Set<String> SKINS = Set.of("DKU", "BASIC");

    @Transactional
    public String createSet(Participant owner, String rawTitle, String skin, List<CourseInput> courses) {
        String title = rawTitle == null ? "" : rawTitle.strip();
        if (title.isEmpty() || title.length() > 50) {
            throw new IllegalArgumentException("세트 이름을 1~50자로 입력해 주세요.");
        }
        if (!SKINS.contains(skin)) {
            throw new IllegalArgumentException("화면 종류를 다시 골라 주세요.");
        }
        String shareCode = ShareCode.generate();
        long setId = repository.insertSet(shareCode, title, owner.id(), skin);
        courses.forEach(course -> repository.insertCourse(setId, course));
        return shareCode;
    }

    public PracticeSet getSet(String shareCode) {
        return repository.findSet(shareCode).orElseThrow(() -> new NoSuchElementException("연습 세트를 찾을 수 없습니다."));
    }

    public long startAttempt(String shareCode, Participant participant) {
        PracticeSet set = getSet(shareCode);
        return repository.insertAttempt(set.id(), participant.id(), participant.nickname(),
                COUNTDOWN_SECONDS, DURATION_SECONDS);
    }

    public Attempt getAttempt(long attemptId, Participant participant) {
        Attempt attempt = repository.findAttempt(attemptId)
                .orElseThrow(() -> new NoSuchElementException("연습 기록을 찾을 수 없습니다."));
        if (!attempt.participantId().equals(participant.id())) {
            throw new NoSuchElementException("연습 기록을 찾을 수 없습니다.");
        }
        return attempt;
    }

    public ApplyResult apply(long attemptId, Participant participant, long courseId) {
        return transaction.execute(status -> {
            Optional<Boolean> closed = repository.lockAttemptAndCheckClosed(attemptId, participant.id());
            if (closed.isEmpty()) {
                return ApplyResult.NOT_FOUND;
            }
            if (closed.get()) {
                return ApplyResult.CLOSED;
            }
            Optional<Course> target = repository.findAttemptCourse(attemptId, courseId);
            if (target.isEmpty()) {
                return ApplyResult.NOT_FOUND;
            }
            Optional<ApplyResult> broken = CourseRules.check(repository.findAppliedCourses(attemptId), target.get());
            if (broken.isPresent()) {
                return broken.get();
            }
            try {
                if (repository.insertApplyIfOpen(attemptId, participant.id(), courseId) == 1) {
                    return ApplyResult.SUCCESS;
                }
            } catch (DuplicateKeyException e) {
                return ApplyResult.ALREADY_APPLIED;
            }
            ApplyResult reason = repository.explainRejected(attemptId, participant.id(), courseId)
                    .orElse(ApplyResult.NOT_FOUND);
            if (reason == ApplyResult.TOO_EARLY) {
                repository.increaseEarlyClicks(attemptId, participant.id());
            }
            return reason;
        });
    }

    /** 끝내기. 이미 끝난 판이면 저장된 결과를 그대로 돌려준다. */
    public Attempt finish(long attemptId, Participant participant) {
        repository.finish(attemptId, participant.id());
        return getAttempt(attemptId, participant);
    }

    public Integer rankOf(Attempt attempt) {
        if (!attempt.finished() || attempt.successCount() == 0 || attempt.lastOffsetMs() == null) {
            return null;
        }
        return repository.rankOf(attempt.setId(), attempt.successCount(), attempt.lastOffsetMs());
    }

    public long serverNowMs() {
        return repository.serverNowMs();
    }

    public Set<Long> appliedCourseIds(long attemptId) {
        return new HashSet<>(repository.findAppliedCourseIds(attemptId));
    }

    public List<Course> courses(long setId) {
        return repository.findCourses(setId);
    }

    public List<Ranking> rankings(long setId) {
        return repository.findRankings(setId, 20);
    }
}
