package dev.fugu.companion.client.lounge;

import java.util.Collection;

/**
 * Per-screen-instance idempotent CLOSE-notification guard shared by the three Companion lounge
 * screens ({@code FuguLoungeScreen} / {@code FuguCardTableScreen} / {@code FuguRouletteScreen}).
 *
 * <p>Contract ({@code [G2-M11-04]}):
 *
 * <ul>
 *   <li>{@link #tryClaimCloseNotification()} succeeds at most once per guard instance, so calling
 *       it from both {@code onClose()} and {@code removed()} sends {@code CLOSE} exactly once.
 *   <li>If only {@code removed()} runs (death screen, screen switch, forced close), the single
 *       claim still succeeds there and exactly one {@code CLOSE} is sent.
 *   <li>After {@link #markServerClosed()} (server-initiated close / screen switch / disconnect /
 *       level change) the claim always fails, so neither path sends {@code CLOSE}.
 * </ul>
 *
 * <p>Only the UI-unsubscribe {@code CLOSE} action is ever claimed through this guard; seat
 * leaving / forfeiting actions ({@code LEAVE_MATCH} / {@code FORFEIT} / {@code LEAVE_TABLE}) are
 * explicit user actions and never go through screen close.
 */
public final class LoungeScreenCloseGuard {
    private boolean serverClosed;
    private boolean closeNotified;
    private long generation;

    /** Marks this screen as closed by the server; subsequent close claims always fail. */
    public synchronized void markServerClosed() {
        this.serverClosed = true;
    }

    public synchronized boolean isServerClosed() {
        return serverClosed;
    }

    public synchronized boolean isCloseNotified() {
        return closeNotified;
    }

    /** Records the latest snapshot generation ({@code statusBannerSeq}) for the CLOSE payload. */
    public synchronized void setGeneration(long generation) {
        this.generation = generation;
    }

    public synchronized long generation() {
        return generation;
    }

    /**
     * Atomically claims the one allowed CLOSE notification for this screen instance.
     *
     * @return {@code true} only for the first caller while the screen was not server-closed
     */
    public synchronized boolean tryClaimCloseNotification() {
        if (serverClosed || closeNotified) {
            return false;
        }
        closeNotified = true;
        return true;
    }

    /** Marks every non-null guard as server-closed (disconnect / level-change cleanup). */
    public static void markAllServerClosed(Collection<? extends LoungeScreenCloseGuard> guards) {
        if (guards == null) {
            return;
        }
        for (LoungeScreenCloseGuard guard : guards) {
            if (guard != null) {
                guard.markServerClosed();
            }
        }
    }
}
