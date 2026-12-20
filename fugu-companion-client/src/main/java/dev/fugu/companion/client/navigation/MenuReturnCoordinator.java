package dev.fugu.companion.client.navigation;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Pure-Java thread-safe state machine for display-success-confirmed menu return.
 *
 * <p>Input acceptance or {@code beforeSend} never counts as server approval: the confirmed exit
 * hook runs only when a matching {@code OPEN_MENU} success arrives on the same connection
 * generation, world generation and origin screen, and the screen can still leave at that moment.
 */
public final class MenuReturnCoordinator {
    public static final long OPEN_DEBOUNCE_MS = 250L;
    public static final long PENDING_TTL_MS = 5_000L;

    public enum BeginOutcome {
        SENT,
        REJECTED_DISCONNECTED,
        REJECTED_UNSUPPORTED,
        REJECTED_LOCKED,
        REJECTED_DUPLICATE,
        REJECTED_DEBOUNCED,
        REJECTED_SEND_FAILED
    }

    public enum OpenMenuDecisionKind {
        COMMIT_PENDING_RETURN,
        OPEN_DIRECT,
        IGNORE_STALE_OR_MISMATCH,
        REJECT_ACTIVE_SCREEN_LOCKED
    }

    public record OpenMenuDecision(
            OpenMenuDecisionKind kind, String focusEntryId, Runnable confirmedExitHook) {}

    private record Pending(
            long expiresAtMs,
            long connectionGen,
            long worldGen,
            Object screenToken,
            String targetEntryId,
            BooleanSupplier canLeave,
            Runnable onConfirmedExit) {}

    private Pending pending;
    private long lastRequestAtMs;
    private boolean hasLastRequest;
    private String directFocusEntryId;
    private long directFocusExpiresAtMs;

    public MenuReturnCoordinator() {}

    /**
     * Starts a pending return from {@code screenToken} and sends the open request. The
     * {@code onConfirmedExit} hook is never run here; it is handed back only on a confirmed
     * {@code OPEN_MENU} arrival (see {@link #onOpenMenuArrived}).
     */
    public synchronized BeginOutcome tryBeginReturn(
            long nowMs,
            boolean connected,
            boolean serverSupported,
            boolean raidActive,
            long connectionGen,
            long worldGen,
            Object screenToken,
            String targetEntryId,
            BooleanSupplier canLeave,
            Runnable onConfirmedExit,
            BooleanSupplier requestSender) {
        if (screenToken == null || !connected) {
            return BeginOutcome.REJECTED_DISCONNECTED;
        }
        if (!serverSupported) {
            // Single-shot command fallback cannot verify display success, so never close/send.
            return BeginOutcome.REJECTED_UNSUPPORTED;
        }
        if (raidActive || !canLeaveQuietly(canLeave)) {
            return BeginOutcome.REJECTED_LOCKED;
        }
        if (pending != null) {
            boolean duplicate =
                    isAtOrBefore(nowMs, pending.expiresAtMs())
                            && pending.connectionGen() == connectionGen
                            && pending.worldGen() == worldGen
                            && pending.screenToken() == screenToken;
            if (duplicate) {
                return BeginOutcome.REJECTED_DUPLICATE;
            }
            // Expired, different screen, or different generation: discard and continue.
            pending = null;
        }
        if (hasLastRequest && !elapsedAtLeast(nowMs, lastRequestAtMs, OPEN_DEBOUNCE_MS)) {
            return BeginOutcome.REJECTED_DEBOUNCED;
        }
        pending =
                new Pending(
                        saturatedAdd(nowMs, PENDING_TTL_MS),
                        connectionGen,
                        worldGen,
                        screenToken,
                        targetEntryId,
                        canLeave,
                        onConfirmedExit);
        lastRequestAtMs = nowMs;
        hasLastRequest = true;
        if (!sendQuietly(requestSender)) {
            pending = null;
            return BeginOutcome.REJECTED_SEND_FAILED;
        }
        return BeginOutcome.SENT;
    }

    /**
     * Direct menu open (e.g. {@code H} key or workbench overlay). Runs {@code beforeSend} only on
     * the server-supported path (the command fallback has no {@code OPEN_MENU} confirmation to
     * protect, and {@code beforeSend} hooks may close screens), then either records a direct
     * focus for the confirmed arrival (supported) or delegates to the fallback sender
     * (unsupported / send failure).
     *
     * <p>An unexpired pending return that carries a confirmed-exit hook is never discarded here:
     * its hook, source screen token and generations carry over, so a direct open chasing a
     * {@code ← メニュー} request cannot silently lose the origin screen's confirmed-exit cleanup.
     * On arrival the preserved pending commits first and its target entry wins over direct focus.
     */
    public synchronized boolean tryDirectMenuOpen(
            long nowMs,
            boolean connected,
            boolean serverSupported,
            boolean raidActive,
            boolean activeScreenCanLeave,
            String targetEntryId,
            Runnable beforeSend,
            BooleanSupplier requestSender,
            Consumer<String> fallbackSender) {
        if (!connected || raidActive || !activeScreenCanLeave) {
            return false;
        }
        if (hasLastRequest && !elapsedAtLeast(nowMs, lastRequestAtMs, OPEN_DEBOUNCE_MS)) {
            return false;
        }
        lastRequestAtMs = nowMs;
        hasLastRequest = true;
        // Preserve an unexpired pending return carrying a confirmed-exit hook (including its
        // source screen token and generations); discard only hookless or expired pendings.
        if (pending != null
                && (pending.onConfirmedExit() == null
                        || !isAtOrBefore(nowMs, pending.expiresAtMs()))) {
            pending = null;
        }
        if (serverSupported && beforeSend != null) {
            beforeSend.run();
        }
        String normalized = normalizeEntryId(targetEntryId);
        if (serverSupported) {
            directFocusEntryId = normalized;
            directFocusExpiresAtMs = normalized != null ? saturatedAdd(nowMs, PENDING_TTL_MS) : 0L;
            if (sendQuietly(requestSender)) {
                return true;
            }
            clearDirectFocus();
            if (fallbackSender != null) {
                fallbackSender.accept(normalized);
            }
            return true;
        }
        clearDirectFocus();
        if (fallbackSender != null) {
            fallbackSender.accept(normalized);
        }
        return true;
    }

    /** Decides what an arrived {@code OPEN_MENU} success may do, consuming pending state once. */
    public synchronized OpenMenuDecision onOpenMenuArrived(
            long nowMs,
            boolean raidActive,
            long connectionGen,
            long worldGen,
            Object currentScreenToken,
            boolean currentScreenCanLeave) {
        if (raidActive || !currentScreenCanLeave) {
            pending = null;
            clearDirectFocus();
            return new OpenMenuDecision(OpenMenuDecisionKind.REJECT_ACTIVE_SCREEN_LOCKED, null, null);
        }
        if (pending != null) {
            Pending p = pending;
            pending = null;
            clearDirectFocus();
            boolean valid =
                    isAtOrBefore(nowMs, p.expiresAtMs())
                            && p.connectionGen() == connectionGen
                            && p.worldGen() == worldGen
                            && currentScreenToken != null
                            && currentScreenToken == p.screenToken()
                            && (p.canLeave() == null || canLeaveQuietly(p.canLeave()));
            if (!valid) {
                return new OpenMenuDecision(OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH, null, null);
            }
            return new OpenMenuDecision(
                    OpenMenuDecisionKind.COMMIT_PENDING_RETURN,
                    normalizeEntryId(p.targetEntryId()),
                    p.onConfirmedExit());
        }
        String focus =
                directFocusEntryId != null && isAtOrBefore(nowMs, directFocusExpiresAtMs)
                        ? directFocusEntryId
                        : null;
        clearDirectFocus();
        return new OpenMenuDecision(OpenMenuDecisionKind.OPEN_DIRECT, focus, null);
    }

    public synchronized boolean hasPendingFor(Object screenToken, long nowMs) {
        return pending != null
                && pending.screenToken() == screenToken
                && isAtOrBefore(nowMs, pending.expiresAtMs());
    }

    /** Clears pending return and direct focus (disconnect / level change). Debounce is kept. */
    public synchronized void clearPending() {
        pending = null;
        clearDirectFocus();
    }

    /** Full reset including debounce timestamp, for unit tests. */
    public synchronized void resetForTest() {
        pending = null;
        clearDirectFocus();
        lastRequestAtMs = 0L;
        hasLastRequest = false;
    }

    private void clearDirectFocus() {
        directFocusEntryId = null;
        directFocusExpiresAtMs = 0L;
    }

    /** Saturated addition: overflow clamps to {@code Long.MAX_VALUE} / {@code Long.MIN_VALUE}. */
    private static long saturatedAdd(long value, long delta) {
        long result = value + delta;
        if (((value ^ result) & (delta ^ result)) < 0) {
            return delta > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
        return result;
    }

    /**
     * Whether at least {@code elapsedMs} has passed since {@code startMs}, without overflow-prone
     * subtraction. A backwards clock jump ({@code nowMs < startMs}) counts as zero elapsed, so
     * debounce windows are never bypassed by clock regression; a difference too large to
     * represent counts as fully elapsed.
     */
    private static boolean elapsedAtLeast(long nowMs, long startMs, long elapsedMs) {
        if (nowMs < startMs) {
            return false;
        }
        try {
            return Math.subtractExact(nowMs, startMs) >= elapsedMs;
        } catch (ArithmeticException overflow) {
            return true;
        }
    }

    private static boolean isAtOrBefore(long nowMs, long deadlineMs) {
        return nowMs <= deadlineMs;
    }

    private static String normalizeEntryId(String entryId) {
        if (entryId == null) {
            return null;
        }
        String trimmed = entryId.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean canLeaveQuietly(BooleanSupplier canLeave) {
        if (canLeave == null) {
            return true;
        }
        try {
            return canLeave.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean sendQuietly(BooleanSupplier requestSender) {
        if (requestSender == null) {
            return false;
        }
        try {
            return requestSender.getAsBoolean();
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
