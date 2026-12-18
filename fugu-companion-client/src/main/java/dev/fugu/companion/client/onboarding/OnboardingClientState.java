package dev.fugu.companion.client.onboarding;

import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.Celebrate;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.OnboardingSnapshot;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.Snapshot;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.ToastOffer;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.WelcomeOffer;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe client-side holder for the latest onboarding snapshot, a pending welcome offer,
 * the active first-action toast and a pending celebration (B-239 design §3-4/§3-5/§3-7).
 *
 * <p>All entry points are synchronized; callers pass a {@code nowMs} clock reading so expiry logic
 * stays deterministic in tests. A toast stays active for {@link #TOAST_DURATION_MS}; expiry is
 * applied lazily on reads. Re-offering the toast id that is already active is ignored (the server
 * re-sends unacknowledged toasts at-least-once, the client must not re-show them), and offering a
 * different toast while one is active is refused so the caller can answer
 * {@code TOAST_SUPPRESSED} instead of replacing the visible toast.
 */
public final class OnboardingClientState {
    public static final long TOAST_DURATION_MS = 6_000L;

    private static final OnboardingClientState INSTANCE = new OnboardingClientState();

    /** An accepted toast offer plus the clock reading at which it was accepted. */
    public record ActiveToast(int toastId, String text, long startedAtMs) {}

    private final AtomicLong revision = new AtomicLong(0L);

    private OnboardingSnapshot snapshot;
    private int welcomeOfferReason = -1;
    private boolean replayRequested;
    private int activeToastId = -1;
    private String activeToastText = "";
    private long toastStartedAtMs;
    private boolean celebratePending;
    private boolean celebrateRewardGranted;

    public OnboardingClientState() {}

    public static OnboardingClientState get() {
        return INSTANCE;
    }

    public synchronized long revision() {
        return revision.get();
    }

    public synchronized Optional<OnboardingSnapshot> snapshot() {
        return Optional.ofNullable(snapshot);
    }

    public synchronized boolean hasSnapshot() {
        return snapshot != null;
    }

    /** True when the latest snapshot has both capabilities (traders and combat) available. */
    public synchronized boolean capabilitiesNormal() {
        return snapshot != null && snapshot.capabilitiesNormal();
    }

    /**
     * Mini-HUD gate from the latest snapshot (mirrors fabric
     * {@code OnboardingSnapshotView.isMiniHudVisible()}): false until a snapshot arrives, and
     * false while either capability is unavailable.
     */
    public synchronized boolean isMiniHudVisible() {
        return snapshot != null && snapshot.miniHudVisible();
    }

    public synchronized void applySnapshot(OnboardingSnapshot newSnapshot) {
        if (newSnapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        snapshot = newSnapshot;
        revision.incrementAndGet();
    }

    public synchronized void applySnapshot(Snapshot message) {
        if (message == null) {
            throw new IllegalArgumentException("snapshot message must not be null");
        }
        applySnapshot(message.snapshot());
    }

    public synchronized void applyWelcomeOffer(WelcomeOffer offer) {
        if (offer == null) {
            throw new IllegalArgumentException("welcome offer must not be null");
        }
        welcomeOfferReason = offer.reason();
        replayRequested = offer.reason() == 1;
        revision.incrementAndGet();
    }

    public synchronized void applyWelcomeOffer(int reason) {
        applyWelcomeOffer(new WelcomeOffer(reason));
    }

    public synchronized boolean hasPendingWelcomeOffer() {
        return welcomeOfferReason >= 0;
    }

    /** Pending welcome-offer reason (0=auto, 1=replay), or -1 when none is pending. */
    public synchronized int welcomeOfferReason() {
        return welcomeOfferReason;
    }

    public synchronized boolean isReplayRequested() {
        return replayRequested;
    }

    /**
     * Consumes the pending welcome offer (call after the welcome screen actually initialized, so
     * the caller can send {@code WELCOME_SHOWN} for auto offers). Returns the reason, or -1.
     */
    public synchronized int consumeWelcomeOffer() {
        int reason = welcomeOfferReason;
        welcomeOfferReason = -1;
        replayRequested = false;
        if (reason >= 0) {
            revision.incrementAndGet();
        }
        return reason;
    }

    /**
     * Accepts a toast offer unless a toast is currently active (callers then answer
     * {@code TOAST_SUPPRESSED}). A re-offer of the active id is a duplicate and is ignored.
     * Returns true when the offer became the active toast.
     */
    public synchronized boolean applyToastOffer(ToastOffer offer, long nowMs) {
        if (offer == null) {
            throw new IllegalArgumentException("toast offer must not be null");
        }
        pruneExpiredToastLocked(nowMs);
        if (activeToastId >= 0) {
            return false;
        }
        activeToastId = offer.toastId();
        activeToastText = offer.text();
        toastStartedAtMs = nowMs;
        revision.incrementAndGet();
        return true;
    }

    /** The active toast if one is showing at {@code nowMs}; expired toasts are cleared lazily. */
    public synchronized Optional<ActiveToast> takeToast(long nowMs) {
        pruneExpiredToastLocked(nowMs);
        if (activeToastId < 0) {
            return Optional.empty();
        }
        return Optional.of(new ActiveToast(activeToastId, activeToastText, toastStartedAtMs));
    }

    /** Alias of {@link #takeToast(long)} with peek wording for HUD render loops. */
    public synchronized Optional<ActiveToast> activeToast(long nowMs) {
        return takeToast(nowMs);
    }

    public synchronized boolean isToastActive(long nowMs) {
        return takeToast(nowMs).isPresent();
    }

    public synchronized int activeToastId(long nowMs) {
        return takeToast(nowMs).map(ActiveToast::toastId).orElse(-1);
    }

    public synchronized String activeToastText(long nowMs) {
        return takeToast(nowMs).map(ActiveToast::text).orElse("");
    }

    public synchronized void clearToast() {
        activeToastId = -1;
        activeToastText = "";
        toastStartedAtMs = 0L;
        revision.incrementAndGet();
    }

    public synchronized void applyCelebrate(Celebrate celebrate) {
        if (celebrate == null) {
            throw new IllegalArgumentException("celebrate must not be null");
        }
        celebratePending = true;
        celebrateRewardGranted = celebrate.rewardGranted();
        revision.incrementAndGet();
    }

    public synchronized boolean isCelebratePending() {
        return celebratePending;
    }

    public synchronized boolean isCelebrateRewardGranted() {
        return celebratePending && celebrateRewardGranted;
    }

    /** Consumes the pending celebration (e.g. after playing the once-only sound). */
    public synchronized Optional<Boolean> takeCelebrate() {
        if (!celebratePending) {
            return Optional.empty();
        }
        boolean granted = celebrateRewardGranted;
        clearCelebrate();
        return Optional.of(granted);
    }

    public synchronized void clearCelebrate() {
        celebratePending = false;
        celebrateRewardGranted = false;
        revision.incrementAndGet();
    }

    /** Dispatches a decoded S2C message; {@code nowMs} is used only for toast offers. */
    public synchronized void apply(OnboardingProtocolCodec.S2c message, long nowMs) {
        if (message instanceof Snapshot s) {
            applySnapshot(s);
        } else if (message instanceof WelcomeOffer w) {
            applyWelcomeOffer(w);
        } else if (message instanceof ToastOffer t) {
            applyToastOffer(t, nowMs);
        } else if (message instanceof Celebrate c) {
            applyCelebrate(c);
        } else {
            throw new IllegalArgumentException("unsupported s2c message: " + message);
        }
    }

    /**
     * Decodes and applies a raw S2C payload. Returns false (state unchanged) for invalid bytes.
     */
    public synchronized boolean onS2cBytes(byte[] bytes, long nowMs) {
        Optional<OnboardingProtocolCodec.S2c> decoded = OnboardingProtocolCodec.decodeS2c(bytes);
        if (decoded.isEmpty()) {
            return false;
        }
        apply(decoded.get(), nowMs);
        return true;
    }

    public synchronized void reset() {
        snapshot = null;
        welcomeOfferReason = -1;
        replayRequested = false;
        activeToastId = -1;
        activeToastText = "";
        toastStartedAtMs = 0L;
        celebratePending = false;
        celebrateRewardGranted = false;
        revision.set(0L);
    }

    /** Alias of {@link #reset()} matching the other client-state holders. */
    public synchronized void clear() {
        reset();
    }

    private void pruneExpiredToastLocked(long nowMs) {
        if (activeToastId >= 0 && nowMs - toastStartedAtMs >= TOAST_DURATION_MS) {
            activeToastId = -1;
            activeToastText = "";
            toastStartedAtMs = 0L;
        }
    }
}
