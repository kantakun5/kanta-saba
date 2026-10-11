package dev.fugu.discord.hub.summary;

/** Whether a joining player should receive an automatic summary. */
public final class ChatSummaryGate {
    public enum Auto {
        NO_QUIT,
        TOO_RECENT,
        TOO_FEW,
        SEND
    }

    private ChatSummaryGate() {}

    public static Auto decide(
            Long lastQuit, long now, long offlineNeedMs, int messagesSince, int minMessages) {
        if (lastQuit == null) {
            return Auto.NO_QUIT;
        }
        if (now - lastQuit < offlineNeedMs) {
            return Auto.TOO_RECENT;
        }
        if (messagesSince < minMessages) {
            return Auto.TOO_FEW;
        }
        return Auto.SEND;
    }
}
