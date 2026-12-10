package sugang.practice;

public final class PracticeModels {

    private PracticeModels() {
    }

    public record PracticeSet(long id, String shareCode, String title, String skin) {
    }

    public record Course(long id, String code, int division, String name, int credit, String professor,
                         String schedule) {
    }

    /** 시각은 모두 DB 기준 epoch ms */
    public record Attempt(long id, long setId, String shareCode, String participantId, String nickname,
                          long opensAtMs, long closesAtMs, long serverNowMs, int earlyClicks, boolean finished,
                          int successCount, Integer firstOffsetMs, Integer lastOffsetMs) {
    }

    public record Ranking(String nickname, int successCount, Integer firstOffsetMs, Integer lastOffsetMs) {
    }
}
