package dev.fugu.hub;

/**
 * Live dashboard values shared by the vanilla chest status bar and the Companion header.
 *
 * <p>{@code balanceKnown=false} means the first asynchronous balance fetch is still running; the
 * UI must show {@code balanceText} (for example {@code 確認中...}) without blocking the server
 * thread.
 */
public record HubDashboard(
        String balanceText,
        boolean balanceKnown,
        int mailboxPending,
        int serverDay,
        int difficultyPercent,
        int onlineCount,
        String worldName) {

    public static HubDashboard unknown(String worldName, int onlineCount) {
        return new HubDashboard("確認中...", false, 0, 1, 0, onlineCount, worldName);
    }
}
