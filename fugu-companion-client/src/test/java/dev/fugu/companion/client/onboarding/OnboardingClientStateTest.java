package dev.fugu.companion.client.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.onboarding.OnboardingClientState.ActiveToast;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.Celebrate;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.OnboardingSnapshot;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.ToastOffer;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec.WelcomeOffer;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OnboardingClientStateTest {
    private OnboardingClientState state;

    private static OnboardingSnapshot snapshot(boolean hudVisible, boolean hidden, boolean completed) {
        return new OnboardingSnapshot(true, hudVisible, completed, hidden, true, true, false, 0, 0, -1);
    }

    @BeforeEach
    void setUp() {
        state = new OnboardingClientState();
    }

    @Test
    void initialStateIsEmpty() {
        assertFalse(state.hasSnapshot());
        assertEquals(Optional.empty(), state.snapshot());
        assertFalse(state.isMiniHudVisible());
        assertFalse(state.hasPendingWelcomeOffer());
        assertEquals(-1, state.welcomeOfferReason());
        assertFalse(state.isReplayRequested());
        assertEquals(-1, state.consumeWelcomeOffer());
        assertTrue(state.takeToast(0L).isEmpty());
        assertFalse(state.isCelebratePending());
        assertTrue(state.takeCelebrate().isEmpty());
        assertEquals(0L, state.revision());
    }

    @Test
    void snapshotGateFollowsHudFlags() {
        state.applySnapshot(snapshot(true, false, false));
        assertTrue(state.hasSnapshot());
        assertTrue(state.isMiniHudVisible());
        state.applySnapshot(snapshot(true, true, false));
        assertFalse(state.isMiniHudVisible(), "hidden suppresses");
        state.applySnapshot(snapshot(true, false, true));
        assertFalse(state.isMiniHudVisible(), "completed suppresses");
        state.applySnapshot(snapshot(false, false, false));
        assertFalse(state.isMiniHudVisible(), "hudVisible=false suppresses");
        assertThrows(IllegalArgumentException.class, () -> state.applySnapshot((OnboardingSnapshot) null));
    }

    @Test
    void snapshotGateRequiresNormalCapabilities() {
        // Mirrors fabric OnboardingSnapshotView.isMiniHudVisible(): hudVisible && !hidden
        // && !completed alone is not enough — both capabilities must be present.
        assertFalse(state.capabilitiesNormal(), "no snapshot yet");
        state.applySnapshot(new OnboardingSnapshot(
                false, true, false, false, false, true, false, 0, 0, -1));
        assertFalse(state.capabilitiesNormal());
        assertFalse(state.isMiniHudVisible(), "traders unavailable suppresses mini-HUD");
        assertTrue(state.hasSnapshot(), "raw snapshot is still stored");

        state.applySnapshot(new OnboardingSnapshot(
                false, true, false, false, true, false, false, 0, 0, -1));
        assertFalse(state.capabilitiesNormal());
        assertFalse(state.isMiniHudVisible(), "combat unavailable suppresses mini-HUD");

        state.applySnapshot(new OnboardingSnapshot(
                false, true, false, false, false, false, false, 0, 0, -1));
        assertFalse(state.capabilitiesNormal());
        assertFalse(state.isMiniHudVisible(), "both capabilities unavailable suppresses mini-HUD");

        state.applySnapshot(new OnboardingSnapshot(
                false, true, false, false, true, true, false, 0, 0, -1));
        assertTrue(state.capabilitiesNormal());
        assertTrue(state.isMiniHudVisible());
    }

    @Test
    void welcomeOfferAutoReplayAndConsume() {
        state.applyWelcomeOffer(new WelcomeOffer(0));
        assertTrue(state.hasPendingWelcomeOffer());
        assertEquals(0, state.welcomeOfferReason());
        assertFalse(state.isReplayRequested());
        assertEquals(0, state.consumeWelcomeOffer());
        assertFalse(state.hasPendingWelcomeOffer());
        assertEquals(-1, state.welcomeOfferReason());

        state.applyWelcomeOffer(1);
        assertEquals(1, state.welcomeOfferReason());
        assertTrue(state.isReplayRequested());
        assertEquals(1, state.consumeWelcomeOffer());
        assertFalse(state.isReplayRequested());
        assertThrows(IllegalArgumentException.class, () -> state.applyWelcomeOffer(2));
    }

    @Test
    void toastLifecycleDedupReplaceAfterExpiry() {
        assertTrue(state.applyToastOffer(new ToastOffer(2, "hello"), 1_000L));
        assertTrue(state.isToastActive(1_000L));
        assertEquals(2, state.activeToastId(1_500L));
        assertEquals("hello", state.activeToastText(1_500L));
        ActiveToast active = state.takeToast(2_000L).orElseThrow();
        assertEquals(1_000L, active.startedAtMs());

        // Duplicate re-offer of the same id must not restart the clock.
        assertFalse(state.applyToastOffer(new ToastOffer(2, "hello"), 3_000L));
        assertEquals(1_000L, state.takeToast(3_000L).orElseThrow().startedAtMs());
        // A different toast while one is active is refused (caller answers TOAST_SUPPRESSED).
        assertFalse(state.applyToastOffer(new ToastOffer(4, "other"), 3_000L));
        assertEquals(2, state.activeToastId(3_000L));

        // Still active just before the 6s boundary, gone at it.
        assertTrue(state.takeToast(1_000L + stateDuration() - 1).isPresent());
        assertTrue(state.takeToast(1_000L + stateDuration()).isEmpty());
        assertEquals(-1, state.activeToastId(1_000L + stateDuration()));

        // After expiry a new offer is accepted again.
        long t = 1_000L + stateDuration();
        assertTrue(state.applyToastOffer(new ToastOffer(4, "other"), t));
        assertEquals(4, state.activeToastId(t));
        state.clearToast();
        assertTrue(state.takeToast(t).isEmpty());
    }

    private static long stateDuration() {
        return OnboardingClientState.TOAST_DURATION_MS;
    }

    @Test
    void celebratePendingTakeAndClear() {
        state.applyCelebrate(new Celebrate(true));
        assertTrue(state.isCelebratePending());
        assertTrue(state.isCelebrateRewardGranted());
        assertEquals(Optional.of(true), state.takeCelebrate());
        assertFalse(state.isCelebratePending());
        assertTrue(state.takeCelebrate().isEmpty());

        state.applyCelebrate(new Celebrate(false));
        assertTrue(state.isCelebratePending());
        assertFalse(state.isCelebrateRewardGranted());
        state.clearCelebrate();
        assertFalse(state.isCelebratePending());
    }

    @Test
    void applyDispatcherAndRawBytes() {
        long now = 5_000L;
        state.apply(new OnboardingProtocolCodec.Snapshot(snapshot(true, false, false)), now);
        assertTrue(state.hasSnapshot());
        state.apply(new WelcomeOffer(1), now);
        assertTrue(state.isReplayRequested());
        state.apply(new ToastOffer(1, "craft"), now);
        assertEquals(1, state.activeToastId(now));
        state.apply(new Celebrate(true), now);
        assertTrue(state.isCelebratePending());

        // Raw bytes path: invalid input leaves state untouched and returns false.
        long revision = state.revision();
        assertFalse(state.onS2cBytes(new byte[] {1, 2, 3}, now));
        assertEquals(revision, state.revision());
        assertFalse(state.onS2cBytes(null, now));

        state.reset();
        assertFalse(state.hasSnapshot());
        assertFalse(state.hasPendingWelcomeOffer());
        assertTrue(state.takeToast(now).isEmpty());
        assertFalse(state.isCelebratePending());
        assertEquals(0L, state.revision());

        byte[] encoded = OnboardingProtocolCodec.encodeS2c(
                new OnboardingProtocolCodec.Snapshot(snapshot(true, false, false)));
        assertTrue(state.onS2cBytes(encoded, now));
        assertTrue(state.hasSnapshot());
    }

    @Test
    void concurrentAppliesDoNotCorruptState() throws Exception {
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int i = 0; i < threads; i++) {
            int seed = i;
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    for (int j = 0; j < 500; j++) {
                        state.applySnapshot(new OnboardingSnapshot(
                                false, true, false, false, true, true, false, seed % 8, 0, -1));
                        state.snapshot();
                        state.isMiniHudVisible();
                    }
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                } finally {
                    done.countDown();
                }
            });
            t.setDaemon(true);
            t.start();
        }
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS), "workers finished");
        assertEquals(null, failure.get());
        assertTrue(state.hasSnapshot());
        assertTrue(state.isMiniHudVisible());
        assertTrue(state.snapshot().orElseThrow().stepsMask() >= 0);
    }
}
