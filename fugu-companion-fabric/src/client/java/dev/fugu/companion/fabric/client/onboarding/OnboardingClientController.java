package dev.fugu.companion.fabric.client.onboarding;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Fabric-side onboarding session controller (B-239 §3-4–§3-7).
 *
 * <p>Pure Java state machine with no Minecraft types: the networking layer computes the
 * live stability/suppression inputs from the client and passes plain booleans in, which
 * keeps every transition unit-testable. The {@code OnboardingClientState} in
 * companion-client is fed in parallel by {@link OnboardingSnapshotBridge}.</p>
 */
public final class OnboardingClientController {

    public static final long TOAST_DURATION_MS = 6_000L;

    public enum WelcomeKind {
        AUTO,
        REPLAY
    }

    public record ActiveToast(int toastId, String text, long startedAtMs, long expiresAtMs) {
        public boolean isExpiredAt(long nowMs) {
            return nowMs >= expiresAtMs;
        }

        public long remainingMsAt(long nowMs) {
            return Math.max(0L, expiresAtMs - nowMs);
        }
    }

    private static final OnboardingClientController INSTANCE = new OnboardingClientController();

    private final AtomicReference<OnboardingSnapshotView> snapshot = new AtomicReference<>();
    private WelcomeKind pendingWelcome;
    private boolean welcomeAutoConsumed;
    private ActiveToast activeToast;
    /** Toast ids whose display actually started this session (at-least-once dedup memory). */
    private final Set<Integer> shownToastIds = new LinkedHashSet<>();
    private boolean celebrated;

    private OnboardingClientController() {}

    public static OnboardingClientController get() {
        return INSTANCE;
    }

    public synchronized void onSnapshot(OnboardingSnapshotView view) {
        snapshot.set(view);
        if (view != null && view.welcomeOfferAuto()) {
            queueWelcomeLocked(WelcomeKind.AUTO);
        }
    }

    public Optional<OnboardingSnapshotView> snapshot() {
        return Optional.ofNullable(snapshot.get());
    }

    /** Queues a welcome offer. An AUTO offer outranks a queued REPLAY so its ack is not lost. */
    public synchronized void queueWelcome(WelcomeKind kind) {
        if (kind != null) {
            queueWelcomeLocked(kind);
        }
    }

    private void queueWelcomeLocked(WelcomeKind kind) {
        // Once the auto welcome has actually opened in this session, a resent snapshot
        // that still reports the pending flag must not reopen it right after the player
        // closed it. The latch clears on reset (join/disconnect), where the server
        // re-offers legitimately when the ack never arrived.
        if (kind == WelcomeKind.AUTO && welcomeAutoConsumed) {
            return;
        }
        if (pendingWelcome == null) {
            pendingWelcome = kind;
        } else if (pendingWelcome == WelcomeKind.REPLAY && kind == WelcomeKind.AUTO) {
            pendingWelcome = WelcomeKind.AUTO;
        }
    }

    public synchronized Optional<WelcomeKind> pendingWelcome() {
        return Optional.ofNullable(pendingWelcome);
    }

    /**
     * Consumes the pending welcome offer only when the caller reports a stable moment.
     * Returns the kind to open exactly once; later polls stay empty until a new offer arrives.
     */
    public synchronized Optional<WelcomeKind> pollWelcomeToOpen(boolean stable) {
        if (pendingWelcome == null || !stable) {
            return Optional.empty();
        }
        WelcomeKind kind = pendingWelcome;
        pendingWelcome = null;
        if (kind == WelcomeKind.AUTO) {
            welcomeAutoConsumed = true;
        }
        return Optional.of(kind);
    }

    public synchronized void clearWelcomePending() {
        pendingWelcome = null;
    }

    /**
     * Decides a toast offer and, on SHOW, starts the 6-second display. The toastShowing /
     * sameToastShowing flags are recomputed from the live slot here so a stale caller
     * snapshot can never double-display.
     */
    public synchronized OnboardingToastGate.Decision offerToast(
            int toastId, String text, long nowMs, OnboardingToastGate.Inputs inputs) {
        ActiveToast current = activeToastLocked(nowMs);
        if (shownToastIds.contains(toastId)) {
            // Already displayed (still showing or finished): the caller re-answers
            // TOAST_SHOWN so the server confirms its pending bit without any re-display.
            return OnboardingToastGate.Decision.RESEND_SHOWN;
        }
        OnboardingToastGate.Inputs effective =
                new OnboardingToastGate.Inputs(
                        inputs != null && inputs.raidActive(),
                        inputs != null && inputs.bossPresent(),
                        inputs != null && inputs.cutinHiding(),
                        inputs == null || inputs.screenOpen(),
                        inputs != null && inputs.hudHidden(),
                        current != null,
                        current != null && current.toastId() == toastId,
                        inputs != null && inputs.marketToastActive());
        OnboardingToastGate.Decision decision = OnboardingToastGate.decide(effective);
        if (decision == OnboardingToastGate.Decision.SHOW) {
            activeToast =
                    new ActiveToast(
                            toastId,
                            text == null ? "" : text,
                            nowMs,
                            nowMs + TOAST_DURATION_MS);
            shownToastIds.add(toastId);
        }
        return decision;
    }

    /**
     * Undoes a just-started display whose {@code TOAST_SHOWN} ack could not be sent:
     * the toast becomes unconfirmed again (slot and shown-history cleared) so the
     * server's at-least-once redelivery can display it properly next time.
     */
    public synchronized void rollbackToast(int toastId) {
        if (activeToast != null && activeToast.toastId() == toastId) {
            activeToast = null;
        }
        shownToastIds.remove(toastId);
    }

    public synchronized boolean hasShownToast(int toastId) {
        return shownToastIds.contains(toastId);
    }

    public synchronized Optional<ActiveToast> activeToast(long nowMs) {
        return Optional.ofNullable(activeToastLocked(nowMs));
    }

    private ActiveToast activeToastLocked(long nowMs) {
        if (activeToast != null && activeToast.isExpiredAt(nowMs)) {
            activeToast = null;
        }
        return activeToast;
    }

    /** Returns {@code true} exactly once per session so the celebrate sound plays a single time. */
    public synchronized boolean markCelebrateOnce() {
        if (celebrated) {
            return false;
        }
        celebrated = true;
        return true;
    }

    public synchronized boolean hasCelebrated() {
        return celebrated;
    }

    public synchronized boolean hasConsumedAutoWelcome() {
        return welcomeAutoConsumed;
    }

    public synchronized void reset() {
        snapshot.set(null);
        pendingWelcome = null;
        welcomeAutoConsumed = false;
        activeToast = null;
        shownToastIds.clear();
        celebrated = false;
    }
}
