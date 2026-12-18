package dev.fugu.companion.fabric.client.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Pure-logic coverage for the B-239 onboarding fabric helpers: snapshot view gates,
 * welcome stability, toast suppression, the session controller state machine, and the
 * C1 bridge/layout adapters. No Minecraft classes are touched.
 */
class OnboardingPureLogicTest {

    private OnboardingClientController controller;

    @BeforeEach
    void resetController() {
        controller = OnboardingClientController.get();
        controller.reset();
    }

    // ---------------------------------------------------------------- snapshot view

    @Test
    void miniHudVisibleRequiresAllFlagsAndNormalCapabilities() {
        assertTrue(view(true, false, false, true, true).isMiniHudVisible());
        assertFalse(view(false, false, false, true, true).isMiniHudVisible(), "hudVisible off");
        assertFalse(view(true, true, false, true, true).isMiniHudVisible(), "completed");
        assertFalse(view(true, false, true, true, true).isMiniHudVisible(), "hidden");
        assertFalse(view(true, false, false, false, true).isMiniHudVisible(), "traders unavailable");
        assertFalse(view(true, false, false, true, false).isMiniHudVisible(), "combat unavailable");
    }

    @Test
    void stepBitsAndPendingToastNormalization() {
        OnboardingSnapshotView v =
                new OnboardingSnapshotView(false, true, false, false, true, true, false, 0b101, 0, 3);
        assertTrue(v.stepDone(OnboardingSnapshotView.STEP_MENU));
        assertFalse(v.stepDone(OnboardingSnapshotView.STEP_TRADER));
        assertTrue(v.stepDone(OnboardingSnapshotView.STEP_COMBAT));
        assertFalse(v.allStepsDone());
        assertTrue(v.hasPendingToast());
        assertEquals(-1, new OnboardingSnapshotView(false, false, false, false, false, false, false, 0, 0, 255).pendingToastId());
        assertEquals(-1, new OnboardingSnapshotView(false, false, false, false, false, false, false, 0, 0, 9).pendingToastId());
        assertTrue(new OnboardingSnapshotView(false, false, false, false, false, false, false, 7, 0, -1).allStepsDone());
    }

    private static OnboardingSnapshotView view(
            boolean hudVisible, boolean completed, boolean hidden,
            boolean traders, boolean combat) {
        return new OnboardingSnapshotView(
                false, hudVisible, completed, hidden, traders, combat, false, 0, 0, -1);
    }

    // ---------------------------------------------------------------- welcome gate + controller

    private static OnboardingWelcomeGate.Inputs stableInputs() {
        return new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, false, false, false, false, true, false);
    }

    @Test
    void welcomeGateRejectsEveryInstability() {
        assertTrue(OnboardingWelcomeGate.isStable(stableInputs()));
        assertFalse(OnboardingWelcomeGate.isStable(null));
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(false, true, false, false, false, false, false, false, false, false, true, false)), "no player");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, false, false, false, false, false, false, false, false, false, true, false)), "no level");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, true, false, false, false, false, false, false, false, true, false)), "screen open");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, true, false, false, false, false, false, false, true, false)), "loading overlay");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, true, false, false, false, false, false, true, false)), "raid");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, true, false, false, false, false, true, false)), "boss");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, true, false, false, false, true, false)), "cutin");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, false, true, false, false, true, false)), "dead");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, false, false, true, false, true, false)), "passenger");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, false, false, false, true, true, false)), "spectator");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, false, false, false, false, false, false)), "combat unsynced blocks");
        assertFalse(OnboardingWelcomeGate.isStable(new OnboardingWelcomeGate.Inputs(true, true, false, false, false, false, false, false, false, false, true, true)), "combat mode blocks");
    }

    @Test
    void snapshotAutoOfferQueuesWelcomeOnceAndLatchBlocksReopen() {
        controller.onSnapshot(new OnboardingSnapshotView(true, true, false, false, true, true, false, 0, 0, -1));
        assertEquals(OnboardingClientController.WelcomeKind.AUTO, controller.pendingWelcome().orElseThrow());
        assertTrue(controller.pollWelcomeToOpen(false).isEmpty(), "unstable moment must keep the offer pending");
        assertEquals(
                OnboardingClientController.WelcomeKind.AUTO,
                controller.pollWelcomeToOpen(true).orElseThrow());
        assertTrue(controller.pollWelcomeToOpen(true).isEmpty(), "consumed offers never reopen");
        assertTrue(controller.hasConsumedAutoWelcome());
        // A resent snapshot still reporting the auto flag must not reopen in this session.
        controller.onSnapshot(new OnboardingSnapshotView(true, true, false, false, true, true, false, 0, 0, -1));
        assertTrue(controller.pendingWelcome().isEmpty());
    }

    @Test
    void replayQueueAndAutoUpgrade() {
        controller.queueWelcome(OnboardingClientController.WelcomeKind.REPLAY);
        assertEquals(
                OnboardingClientController.WelcomeKind.REPLAY,
                controller.pollWelcomeToOpen(true).orElseThrow());

        controller.queueWelcome(OnboardingClientController.WelcomeKind.REPLAY);
        controller.queueWelcome(OnboardingClientController.WelcomeKind.AUTO);
        assertEquals(
                OnboardingClientController.WelcomeKind.AUTO,
                controller.pollWelcomeToOpen(true).orElseThrow());
    }

    // ---------------------------------------------------------------- toast gate + controller

    private static OnboardingToastGate.Inputs clearInputs() {
        return new OnboardingToastGate.Inputs(false, false, false, false, false, false, false, false);
    }

    @Test
    void toastGateSuppressesEveryBusyCondition() {
        assertEquals(OnboardingToastGate.Decision.SHOW, OnboardingToastGate.decide(clearInputs()));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_RAID,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(true, false, false, false, false, false, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_BOSS,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, true, false, false, false, false, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_CUTIN,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, false, true, false, false, false, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_SCREEN,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, false, false, true, false, false, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_HUD_HIDDEN,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, false, false, false, true, false, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_OTHER_TOAST,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, false, false, false, false, true, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.RESEND_SHOWN,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, false, false, false, false, true, true, false)),
                "same toast already showing must re-ack TOAST_SHOWN, not suppress");
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_MARKET,
                OnboardingToastGate.decide(new OnboardingToastGate.Inputs(false, false, false, false, false, false, false, true)));
        assertEquals(OnboardingToastGate.Decision.SUPPRESS_SCREEN, OnboardingToastGate.decide(null));
    }

    @Test
    void controllerShowsToastForSixSecondsAndResendsShownForDuplicates() {
        long now = 100_000L;
        assertEquals(
                OnboardingToastGate.Decision.SHOW,
                controller.offerToast(2, "hello", now, clearInputs()));
        assertTrue(controller.activeToast(now).isPresent());
        assertEquals(2, controller.activeToast(now).orElseThrow().toastId());
        // Same id while showing: re-ack TOAST_SHOWN, original slot/timer retained.
        assertEquals(
                OnboardingToastGate.Decision.RESEND_SHOWN,
                controller.offerToast(2, "hello again", now + 100, clearInputs()));
        assertEquals("hello", controller.activeToast(now + 100).orElseThrow().text());
        assertEquals(now, controller.activeToast(now + 100).orElseThrow().startedAtMs());
        // Different id while showing: suppressed as other-toast.
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_OTHER_TOAST,
                controller.offerToast(5, "other", now + 200, clearInputs()));
        assertTrue(controller.activeToast(now + 5_999L).isPresent());
        assertTrue(controller.activeToast(now + 6_000L).isEmpty(), "toast expires after 6s");
        // Already-shown id after expiry: still RESEND_SHOWN (never re-displays), so the
        // server pending bit confirms without a second showing.
        assertEquals(
                OnboardingToastGate.Decision.RESEND_SHOWN,
                controller.offerToast(2, "hello", now + 6_000L, clearInputs()));
        assertTrue(controller.activeToast(now + 6_000L).isEmpty());
        assertTrue(controller.hasShownToast(2));
        // A fresh id may show once the slot is free.
        assertEquals(
                OnboardingToastGate.Decision.SHOW,
                controller.offerToast(5, "other", now + 6_000L, clearInputs()));
    }

    @Test
    void controllerRollbackMakesToastUnconfirmedAgain() {
        long now = 50_000L;
        assertEquals(
                OnboardingToastGate.Decision.SHOW,
                controller.offerToast(1, "draft", now, clearInputs()));
        controller.rollbackToast(1);
        assertTrue(controller.activeToast(now).isEmpty());
        assertFalse(controller.hasShownToast(1));
        assertEquals(
                OnboardingToastGate.Decision.SHOW,
                controller.offerToast(1, "draft", now + 10, clearInputs()),
                "rolled-back toast shows again on redelivery");
    }

    @Test
    void controllerSuppressesToastWhenBusyOrMarketInputs() {
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_RAID,
                controller.offerToast(0, "x", 1_000L,
                        new OnboardingToastGate.Inputs(true, false, false, false, false, false, false, false)));
        assertEquals(
                OnboardingToastGate.Decision.SUPPRESS_MARKET,
                controller.offerToast(0, "x", 1_000L,
                        new OnboardingToastGate.Inputs(false, false, false, false, false, false, false, true)));
        assertTrue(controller.activeToast(1_000L).isEmpty());
        assertFalse(controller.hasShownToast(0), "suppressed offers never enter shown history");
    }

    @Test
    void celebrateIsOncePerSession() {
        assertTrue(controller.markCelebrateOnce());
        assertFalse(controller.markCelebrateOnce());
        controller.reset();
        assertTrue(controller.markCelebrateOnce(), "reset (reconnect) re-arms the once-only latch");
    }

    // ---------------------------------------------------------------- C1 bridges

    @Test
    void snapshotBridgeMapsEveryField() {
        var snapshot = new OnboardingProtocolCodec.OnboardingSnapshot(
                true, true, false, true, true, false, true, 0b011, 2, 4);
        OnboardingSnapshotView view = OnboardingSnapshotBridge.from(snapshot);
        assertTrue(view.welcomeOfferAuto());
        assertTrue(view.hudVisible());
        assertFalse(view.completed());
        assertTrue(view.hidden());
        assertTrue(view.tradersAvailable());
        assertFalse(view.combatAvailable());
        assertTrue(view.leftAltAvailable());
        assertEquals(0b011, view.stepsMask());
        assertEquals(2, view.rewardState());
        assertEquals(4, view.pendingToastId());
        assertEquals(OnboardingSnapshotView.empty(), OnboardingSnapshotBridge.from(null));
    }

    @Test
    void layoutBridgeRectsStayOnScreenAndStackIsDisjoint() {
        for (int[] size : new int[][] {{854, 480}, {1280, 720}, {640, 360}, {1920, 1080}}) {
            OnboardingLayoutBridge.Rect mini = OnboardingLayoutBridge.computeMiniHud(size[0], size[1]);
            OnboardingLayoutBridge.Rect toast = OnboardingLayoutBridge.computeToast(size[0], size[1]);
            assertFalse(mini.isEmpty(), "mini hud empty at " + size[0] + "x" + size[1]);
            assertFalse(toast.isEmpty(), "toast empty at " + size[0] + "x" + size[1]);
            assertTrue(mini.x() >= 0 && mini.y() >= 0 && mini.right() <= size[0] && mini.bottom() <= size[1]);
            assertTrue(toast.x() >= 0 && toast.y() >= 0 && toast.right() <= size[0] && toast.bottom() <= size[1]);
            assertFalse(mini.intersects(toast), "mini hud and toast must not overlap");
        }
        OnboardingLayoutBridge.Rect panel = OnboardingLayoutBridge.computeWelcomePanel(854, 480);
        assertEquals(360, panel.width());
        assertTrue(panel.x() > 0 && panel.y() > 0 && panel.right() < 854 && panel.bottom() < 480);
        OnboardingLayoutBridge.Rect small = OnboardingLayoutBridge.computeWelcomePanel(320, 200);
        assertTrue(small.width() <= 320 && small.height() <= 200 && small.x() >= 0 && small.y() >= 0);
    }

    @Test
    void stackResolverKeepsMiniHudAndToastDisjointInEveryCompositeState() {
        // Normal state: C1 rects pass through unchanged.
        for (int[] size : new int[][] {{854, 480}, {1280, 720}, {640, 360}}) {
            var resolved =
                    OnboardingStackLayoutResolver.resolve(
                            OnboardingLayoutBridge.computeMiniHud(size[0], size[1]),
                            OnboardingLayoutBridge.computeToast(size[0], size[1]),
                            size[0], size[1], -1);
            assertFalse(resolved.miniHud().intersects(resolved.toast()));
            assertEquals(
                    OnboardingLayoutBridge.computeMiniHud(size[0], size[1]), resolved.miniHud());
        }
        // Both visible but artificially overlapping: toast shifts below the mini-HUD.
        var overlapping =
                OnboardingStackLayoutResolver.resolve(
                        new OnboardingLayoutBridge.Rect(600, 100, 200, 54),
                        new OnboardingLayoutBridge.Rect(610, 120, 200, 38),
                        854, 480, -1);
        assertFalse(overlapping.miniHud().intersects(overlapping.toast()));
        assertEquals(158, overlapping.toast().y());
        // Market stack present: mini-HUD (only) shifts below the market stack,
        // and the toast follows below the shifted mini-HUD without overlap.
        var withMarket =
                OnboardingStackLayoutResolver.resolve(
                        new OnboardingLayoutBridge.Rect(600, 100, 200, 54),
                        new OnboardingLayoutBridge.Rect(610, 158, 200, 38),
                        854, 480, 180);
        assertEquals(184, withMarket.miniHud().y());
        assertFalse(withMarket.miniHud().intersects(withMarket.toast()));
        assertTrue(withMarket.toast().y() >= withMarket.miniHud().bottom());
        // Market + tiny screen: toast that cannot fit below is reported empty,
        // mini-HUD keeps its unshifted position instead of leaving the screen.
        var cramped =
                OnboardingStackLayoutResolver.resolve(
                        new OnboardingLayoutBridge.Rect(260, 40, 56, 54),
                        new OnboardingLayoutBridge.Rect(260, 98, 56, 38),
                        320, 180, 120);
        assertFalse(cramped.miniHud().intersects(cramped.toast()));
        assertTrue(cramped.toast().isEmpty() || cramped.toast().bottom() <= 180);
    }
}
