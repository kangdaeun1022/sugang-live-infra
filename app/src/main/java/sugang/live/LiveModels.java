package sugang.live;

public final class LiveModels {

    private LiveModels() {
    }

    /** 시각은 모두 DB 기준 epoch ms */
    public record Round(long id, long setId, String inviteCode, String title, String hostId, int seatRatioPct,
                        long opensAtMs, long closesAtMs, long serverNowMs, boolean seatsFixed, boolean settled) {

        public boolean isOpen() {
            return serverNowMs >= opensAtMs && serverNowMs < closesAtMs;
        }

        public boolean isClosed() {
            return serverNowMs >= closesAtMs;
        }
    }

    public record Seat(long courseId, int limitCount, int appliedCount) {
    }

    public record Result(int rank, String participantId, String nickname, int successCount,
                         Integer firstOffsetMs, Integer lastOffsetMs) {
    }
}
