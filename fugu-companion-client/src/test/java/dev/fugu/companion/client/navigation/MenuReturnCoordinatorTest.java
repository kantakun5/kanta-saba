package dev.fugu.companion.client.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.navigation.MenuReturnCoordinator.BeginOutcome;
import dev.fugu.companion.client.navigation.MenuReturnCoordinator.OpenMenuDecision;
import dev.fugu.companion.client.navigation.MenuReturnCoordinator.OpenMenuDecisionKind;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class MenuReturnCoordinatorTest {
    private static final long T0 = 1000L;

    @Test
    void beginRejectsDisconnectedAndNullTokenWithoutSendingOrExiting() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.REJECTED_DISCONNECTED,
                begin(c, T0, false, true, false, 1, 1, token, () -> true, exits::incrementAndGet, sends));
        assertEquals(
                BeginOutcome.REJECTED_DISCONNECTED,
                begin(c, T0, true, true, false, 1, 1, null, () -> true, exits::incrementAndGet, sends));
        assertEquals(0, sends.get());
        assertEquals(0, exits.get());
        assertFalse(c.hasPendingFor(token, T0));
    }

    @Test
    void beginRejectsUnsupportedServerWithoutSendingOrClosing() {
        // Command-only fallback can never verify display success, so nothing is sent or closed.
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.REJECTED_UNSUPPORTED,
                begin(
                        c,
                        T0,
                        true,
                        false,
                        false,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertEquals(0, sends.get());
        assertEquals(0, exits.get());
        assertFalse(c.hasPendingFor(token, T0));
    }

    @Test
    void beginRejectsRaidAndScreenLockedStates() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.REJECTED_LOCKED,
                begin(
                        c,
                        T0,
                        true,
                        true,
                        true,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertEquals(
                BeginOutcome.REJECTED_LOCKED,
                begin(
                        c,
                        T0,
                        true,
                        true,
                        false,
                        1,
                        1,
                        token,
                        () -> false,
                        exits::incrementAndGet,
                        sends));
        assertEquals(0, sends.get());
        assertEquals(0, exits.get());
    }

    @Test
    void beginSendsWithoutRunningConfirmedExitHook() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(
                        c,
                        T0,
                        true,
                        true,
                        false,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertEquals(1, sends.get());
        assertEquals(0, exits.get(), "beforeSend/input acceptance must not run the exit hook");
        assertTrue(c.hasPendingFor(token, T0));
        assertTrue(c.hasPendingFor(token, T0 + MenuReturnCoordinator.PENDING_TTL_MS));
        assertFalse(c.hasPendingFor(token, T0 + MenuReturnCoordinator.PENDING_TTL_MS + 1));
        assertFalse(c.hasPendingFor(new Object(), T0));
    }

    @Test
    void beginRejectsDuplicateInFlightForSameScreenAndGenerations() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, sends));
        assertEquals(
                BeginOutcome.REJECTED_DUPLICATE,
                begin(
                        c,
                        T0 + 100,
                        true,
                        true,
                        false,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertEquals(1, sends.get(), "duplicate must not resend");

        // After the pending expires, the same screen may request again.
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        c,
                        T0 + MenuReturnCoordinator.PENDING_TTL_MS + 1,
                        true,
                        true,
                        false,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertEquals(2, sends.get());
    }

    @Test
    void beginDebouncesFor250MsBoundary() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, sends));
        // Consume the pending via a confirmed arrival, leaving only the debounce timestamp.
        OpenMenuDecision arrived = c.onOpenMenuArrived(T0 + 10, false, 1, 1, token, true);
        assertEquals(OpenMenuDecisionKind.COMMIT_PENDING_RETURN, arrived.kind());

        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(
                        c,
                        T0 + 249,
                        true,
                        true,
                        false,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        c,
                        T0 + MenuReturnCoordinator.OPEN_DEBOUNCE_MS,
                        true,
                        true,
                        false,
                        1,
                        1,
                        token,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
    }

    @Test
    void beginDiscardsStaleDifferentScreenPendingButKeepsDebounce() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        Object first = new Object();
        Object second = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, first, () -> true, exits::incrementAndGet, sends));
        // Different screen within the debounce window is still blocked by the debounce.
        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(
                        c,
                        T0 + 100,
                        true,
                        true,
                        false,
                        1,
                        1,
                        second,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        // After the debounce, the stale pending is discarded and replaced.
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        c,
                        T0 + 300,
                        true,
                        true,
                        false,
                        1,
                        1,
                        second,
                        () -> true,
                        exits::incrementAndGet,
                        sends));
        assertFalse(c.hasPendingFor(first, T0 + 300));
        assertTrue(c.hasPendingFor(second, T0 + 300));
    }

    @Test
    void beginSendFailureClearsPendingButRetainsDebounce() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.REJECTED_SEND_FAILED,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, () -> false));
        assertFalse(c.hasPendingFor(token, T0));
        assertEquals(0, exits.get());

        // Debounce timestamp was recorded before sending, so an instant retry is debounced...
        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(c, T0 + 100, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, () -> true));
        // ...but a retry after 250ms succeeds because the pending was cleared.
        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0 + 300, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, () -> true));
        assertTrue(c.hasPendingFor(token, T0 + 300));
    }

    @Test
    void confirmedArrivalRunsExitHookExactlyOnceWithFocus() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Runnable hook = exits::incrementAndGet;
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 7, 3, token, () -> true, hook, () -> true));
        assertEquals(0, exits.get());

        OpenMenuDecision decision = c.onOpenMenuArrived(T0 + 120, false, 7, 3, token, true);
        assertEquals(OpenMenuDecisionKind.COMMIT_PENDING_RETURN, decision.kind());
        assertEquals("shop", decision.focusEntryId());
        assertSame(hook, decision.confirmedExitHook());
        assertEquals(0, exits.get(), "coordinator returns the hook; the caller runs it once");

        decision.confirmedExitHook().run();
        assertEquals(1, exits.get());

        // Pending was consumed: a repeated arrival is a plain direct open with no hook.
        OpenMenuDecision again = c.onOpenMenuArrived(T0 + 130, false, 7, 3, token, true);
        assertEquals(OpenMenuDecisionKind.OPEN_DIRECT, again.kind());
        assertNull(again.focusEntryId());
        assertNull(again.confirmedExitHook());
        assertEquals(1, exits.get());
    }

    @Test
    void arrivalWhileRaidOrScreenLockedRejectsAndClearsPending() {
        // Raid becomes active during the round trip.
        MenuReturnCoordinator raidCase = new MenuReturnCoordinator();
        AtomicInteger raidExits = new AtomicInteger();
        Object raidToken = new Object();
        begin(raidCase, T0, true, true, false, 1, 1, raidToken, () -> true, raidExits::incrementAndGet, () -> true);
        OpenMenuDecision raidDecision = raidCase.onOpenMenuArrived(T0 + 50, true, 1, 1, raidToken, true);
        assertEquals(OpenMenuDecisionKind.REJECT_ACTIVE_SCREEN_LOCKED, raidDecision.kind());
        assertNull(raidDecision.confirmedExitHook());
        assertEquals(0, raidExits.get());
        assertFalse(raidCase.hasPendingFor(raidToken, T0 + 50));

        // Screen-local lock (e.g. forge/casino animation) becomes active during the round trip.
        MenuReturnCoordinator lockCase = new MenuReturnCoordinator();
        AtomicInteger lockExits = new AtomicInteger();
        Object lockToken = new Object();
        begin(lockCase, T0, true, true, false, 1, 1, lockToken, () -> true, lockExits::incrementAndGet, () -> true);
        OpenMenuDecision lockDecision = lockCase.onOpenMenuArrived(T0 + 50, false, 1, 1, lockToken, false);
        assertEquals(OpenMenuDecisionKind.REJECT_ACTIVE_SCREEN_LOCKED, lockDecision.kind());
        assertNull(lockDecision.confirmedExitHook());
        assertEquals(0, lockExits.get());
        assertFalse(lockCase.hasPendingFor(lockToken, T0 + 50));
    }

    @Test
    void arrivalRechecksCanLeaveSupplierAndIgnoresWhenLockedMidFlight() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicBoolean canLeave = new AtomicBoolean(true);
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, canLeave::get, exits::incrementAndGet, () -> true));
        canLeave.set(false);
        // currentScreenCanLeave=true at the hub level, but the origin screen's own lock flipped.
        OpenMenuDecision decision = c.onOpenMenuArrived(T0 + 80, false, 1, 1, token, true);
        assertEquals(OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH, decision.kind());
        assertNull(decision.confirmedExitHook());
        assertEquals(0, exits.get());
        assertFalse(c.hasPendingFor(token, T0 + 80));
    }

    @Test
    void staleArrivalsAreIgnoredForExpiryGenerationAndScreenMismatch() {
        // Expired pending.
        MenuReturnCoordinator expired = new MenuReturnCoordinator();
        Object expiredToken = new Object();
        begin(expired, T0, true, true, false, 1, 1, expiredToken, () -> true, () -> {}, () -> true);
        assertEquals(
                OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH,
                expired
                        .onOpenMenuArrived(
                                T0 + MenuReturnCoordinator.PENDING_TTL_MS + 1, false, 1, 1, expiredToken, true)
                        .kind());

        // Connection generation changed (reconnect during the round trip).
        MenuReturnCoordinator reconnected = new MenuReturnCoordinator();
        Object reconnectToken = new Object();
        begin(reconnected, T0, true, true, false, 1, 1, reconnectToken, () -> true, () -> {}, () -> true);
        OpenMenuDecision reconnectDecision =
                reconnected.onOpenMenuArrived(T0 + 50, false, 2, 1, reconnectToken, true);
        assertEquals(OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH, reconnectDecision.kind());
        assertNull(reconnectDecision.confirmedExitHook());

        // World generation changed (dimension change during the round trip).
        MenuReturnCoordinator worldChanged = new MenuReturnCoordinator();
        Object worldToken = new Object();
        begin(worldChanged, T0, true, true, false, 1, 1, worldToken, () -> true, () -> {}, () -> true);
        assertEquals(
                OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH,
                worldChanged.onOpenMenuArrived(T0 + 50, false, 1, 2, worldToken, true).kind());

        // Origin screen already closed / replaced by another screen.
        MenuReturnCoordinator replaced = new MenuReturnCoordinator();
        Object replacedToken = new Object();
        begin(replaced, T0, true, true, false, 1, 1, replacedToken, () -> true, () -> {}, () -> true);
        assertEquals(
                OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH,
                replaced.onOpenMenuArrived(T0 + 50, false, 1, 1, new Object(), true).kind());

        // No current screen at all when the delayed success arrives.
        MenuReturnCoordinator noScreen = new MenuReturnCoordinator();
        Object noScreenToken = new Object();
        begin(noScreen, T0, true, true, false, 1, 1, noScreenToken, () -> true, () -> {}, () -> true);
        assertEquals(
                OpenMenuDecisionKind.IGNORE_STALE_OR_MISMATCH,
                noScreen.onOpenMenuArrived(T0 + 50, false, 1, 1, null, true).kind());
    }

    @Test
    void directOpenStoresFocusForSupportedServerAndConsumesOnce() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger beforeSends = new AtomicInteger();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger fallbacks = new AtomicInteger();

        assertTrue(
                c.tryDirectMenuOpen(
                        T0,
                        true,
                        true,
                        false,
                        true,
                        " cooking ",
                        beforeSends::incrementAndGet,
                        () -> {
                            sends.incrementAndGet();
                            return true;
                        },
                        id -> fallbacks.incrementAndGet()));
        assertEquals(1, beforeSends.get());
        assertEquals(1, sends.get());
        assertEquals(0, fallbacks.get());

        OpenMenuDecision arrived = c.onOpenMenuArrived(T0 + 40, false, 1, 1, new Object(), true);
        assertEquals(OpenMenuDecisionKind.OPEN_DIRECT, arrived.kind());
        assertEquals("cooking", arrived.focusEntryId());
        assertNull(arrived.confirmedExitHook());

        OpenMenuDecision again = c.onOpenMenuArrived(T0 + 50, false, 1, 1, new Object(), true);
        assertEquals(OpenMenuDecisionKind.OPEN_DIRECT, again.kind());
        assertNull(again.focusEntryId(), "direct focus is consumed exactly once");
    }

    @Test
    void directOpenFallsBackWithoutFocusWhenUnsupportedOrSendFails() {
        MenuReturnCoordinator unsupported = new MenuReturnCoordinator();
        AtomicInteger unsupportedSends = new AtomicInteger();
        AtomicReference<String> unsupportedFallback = new AtomicReference<>("unset");
        assertTrue(
                unsupported.tryDirectMenuOpen(
                        T0,
                        true,
                        false,
                        false,
                        true,
                        "shop",
                        () -> {},
                        () -> {
                            unsupportedSends.incrementAndGet();
                            return true;
                        },
                        unsupportedFallback::set));
        assertEquals(0, unsupportedSends.get(), "unsupported direct open must not send the binary request");
        assertEquals("shop", unsupportedFallback.get());
        assertNull(
                unsupported.onOpenMenuArrived(T0 + 10, false, 1, 1, new Object(), true).focusEntryId());

        MenuReturnCoordinator sendFailed = new MenuReturnCoordinator();
        AtomicReference<String> failedFallback = new AtomicReference<>("unset");
        assertTrue(
                sendFailed.tryDirectMenuOpen(
                        T0,
                        true,
                        true,
                        false,
                        true,
                        "pet",
                        () -> {},
                        () -> false,
                        failedFallback::set));
        assertEquals("pet", failedFallback.get());
        assertNull(sendFailed.onOpenMenuArrived(T0 + 10, false, 1, 1, new Object(), true).focusEntryId());
    }

    @Test
    void directOpenRejectsDisconnectedRaidLockedAndDebouncedWithoutSideEffects() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger beforeSends = new AtomicInteger();
        AtomicInteger sends = new AtomicInteger();

        assertFalse(direct(c, T0, false, true, false, true, beforeSends, sends));
        assertFalse(direct(c, T0, true, true, true, true, beforeSends, sends));
        assertFalse(direct(c, T0, true, true, false, false, beforeSends, sends));
        assertEquals(0, beforeSends.get());
        assertEquals(0, sends.get());

        // Rejections above must not have armed the debounce: a valid call at the same time works.
        assertTrue(direct(c, T0, true, true, false, true, beforeSends, sends));
        assertEquals(1, beforeSends.get());

        assertFalse(direct(c, T0 + 100, true, true, false, true, beforeSends, sends));
        assertEquals(1, beforeSends.get());
        assertTrue(direct(c, T0 + MenuReturnCoordinator.OPEN_DEBOUNCE_MS, true, true, false, true, beforeSends, sends));
        assertEquals(2, beforeSends.get());
    }

    @Test
    void directOpenPreservesPendingHookAndLockedArrivalClearsDirectFocus() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Runnable hook = exits::incrementAndGet;
        Object token = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, hook, () -> true));

        // H-key direct open after the debounce: the unexpired hooked pending must survive,
        // so the origin screen's confirmed-exit cleanup is not silently lost.
        assertTrue(
                c.tryDirectMenuOpen(
                        T0 + 300, true, true, false, true, "gacha", () -> {}, () -> true, id -> {}));
        assertTrue(c.hasPendingFor(token, T0 + 300));
        OpenMenuDecision arrived = c.onOpenMenuArrived(T0 + 330, false, 1, 1, token, true);
        assertEquals(OpenMenuDecisionKind.COMMIT_PENDING_RETURN, arrived.kind());
        assertEquals("shop", arrived.focusEntryId(), "preserved pending target wins over direct focus");
        assertSame(hook, arrived.confirmedExitHook());
        assertEquals(0, exits.get());
        arrived.confirmedExitHook().run();
        assertEquals(1, exits.get());

        // A locked arrival clears a stored direct focus instead of opening the menu over it.
        MenuReturnCoordinator locked = new MenuReturnCoordinator();
        assertTrue(
                locked.tryDirectMenuOpen(
                        T0, true, true, false, true, "casino", () -> {}, () -> true, id -> {}));
        OpenMenuDecision rejected = locked.onOpenMenuArrived(T0 + 20, true, 1, 1, new Object(), true);
        assertEquals(OpenMenuDecisionKind.REJECT_ACTIVE_SCREEN_LOCKED, rejected.kind());
        assertNull(locked.onOpenMenuArrived(T0 + 30, false, 1, 1, new Object(), true).focusEntryId());
    }

    @Test
    void directOpenChaseWithinDebounceKeepsPendingHookAndRunsNothing() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Runnable hook = exits::incrementAndGet;
        AtomicInteger beforeSends = new AtomicInteger();
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger fallbacks = new AtomicInteger();
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, hook, () -> true));

        // H key chased within the debounce window: rejected, and the pending hook stays intact.
        assertFalse(
                c.tryDirectMenuOpen(
                        T0 + 100,
                        true,
                        true,
                        false,
                        true,
                        "gacha",
                        beforeSends::incrementAndGet,
                        () -> {
                            sends.incrementAndGet();
                            return true;
                        },
                        id -> fallbacks.incrementAndGet()));
        assertEquals(0, beforeSends.get());
        assertEquals(0, sends.get());
        assertEquals(0, fallbacks.get());
        assertTrue(c.hasPendingFor(token, T0 + 100));

        OpenMenuDecision arrived = c.onOpenMenuArrived(T0 + 200, false, 1, 1, token, true);
        assertEquals(OpenMenuDecisionKind.COMMIT_PENDING_RETURN, arrived.kind());
        assertSame(hook, arrived.confirmedExitHook());
        arrived.confirmedExitHook().run();
        assertEquals(1, exits.get());
    }

    @Test
    void directOpenUnsupportedFallbackSkipsBeforeSendButPreservesPendingHook() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Runnable hook = exits::incrementAndGet;
        AtomicInteger beforeSends = new AtomicInteger();
        AtomicInteger sends = new AtomicInteger();
        AtomicReference<String> fallback = new AtomicReference<>("unset");
        Object token = new Object();

        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, hook, () -> true));

        assertTrue(
                c.tryDirectMenuOpen(
                        T0 + 300,
                        true,
                        false,
                        false,
                        true,
                        "gacha",
                        beforeSends::incrementAndGet,
                        () -> {
                            sends.incrementAndGet();
                            return true;
                        },
                        fallback::set));
        assertEquals(0, beforeSends.get(), "command fallback path must not run beforeSend");
        assertEquals(0, sends.get(), "unsupported direct open must not send the binary request");
        assertEquals("gacha", fallback.get());
        assertTrue(c.hasPendingFor(token, T0 + 300), "fallback direct open must not discard the hook");

        OpenMenuDecision arrived = c.onOpenMenuArrived(T0 + 400, false, 1, 1, token, true);
        assertEquals(OpenMenuDecisionKind.COMMIT_PENDING_RETURN, arrived.kind());
        assertSame(hook, arrived.confirmedExitHook());
    }

    @Test
    void directOpenDiscardsExpiredOrHooklessPending() {
        // Expired pending: preserved hook would be stale, so direct focus wins instead.
        MenuReturnCoordinator expired = new MenuReturnCoordinator();
        AtomicInteger expiredExits = new AtomicInteger();
        Object expiredToken = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        expired,
                        T0,
                        true,
                        true,
                        false,
                        1,
                        1,
                        expiredToken,
                        () -> true,
                        expiredExits::incrementAndGet,
                        () -> true));
        long afterExpiry = T0 + MenuReturnCoordinator.PENDING_TTL_MS + 1;
        assertTrue(
                expired.tryDirectMenuOpen(
                        afterExpiry, true, true, false, true, "gacha", () -> {}, () -> true, id -> {}));
        assertFalse(expired.hasPendingFor(expiredToken, afterExpiry));
        OpenMenuDecision expiredArrived =
                expired.onOpenMenuArrived(afterExpiry + 10, false, 1, 1, expiredToken, true);
        assertEquals(OpenMenuDecisionKind.OPEN_DIRECT, expiredArrived.kind());
        assertEquals("gacha", expiredArrived.focusEntryId());
        assertNull(expiredArrived.confirmedExitHook());
        assertEquals(0, expiredExits.get());

        // Hookless pending: nothing to lose, so the direct open discards it as before.
        MenuReturnCoordinator hookless = new MenuReturnCoordinator();
        Object hooklessToken = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(hookless, T0, true, true, false, 1, 1, hooklessToken, () -> true, null, () -> true));
        assertTrue(
                hookless.tryDirectMenuOpen(
                        T0 + 300, true, true, false, true, "pet", () -> {}, () -> true, id -> {}));
        assertFalse(hookless.hasPendingFor(hooklessToken, T0 + 300));
        OpenMenuDecision hooklessArrived =
                hookless.onOpenMenuArrived(T0 + 330, false, 1, 1, hooklessToken, true);
        assertEquals(OpenMenuDecisionKind.OPEN_DIRECT, hooklessArrived.kind());
        assertEquals("pet", hooklessArrived.focusEntryId());
    }

    @Test
    void debounceHandlesExtremeTimestampsAndClockRegression() {
        // Start of the long range: the 250ms boundary must hold at Long.MIN_VALUE.
        MenuReturnCoordinator extreme = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Object extremeToken = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        extreme,
                        Long.MIN_VALUE,
                        true,
                        true,
                        false,
                        1,
                        1,
                        extremeToken,
                        () -> true,
                        exits::incrementAndGet,
                        () -> true));
        extreme.clearPending();
        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(
                        extreme,
                        Long.MIN_VALUE + 249,
                        true,
                        true,
                        false,
                        1,
                        1,
                        extremeToken,
                        () -> true,
                        exits::incrementAndGet,
                        () -> true));
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        extreme,
                        Long.MIN_VALUE + MenuReturnCoordinator.OPEN_DEBOUNCE_MS,
                        true,
                        true,
                        false,
                        1,
                        1,
                        extremeToken,
                        () -> true,
                        exits::incrementAndGet,
                        () -> true));

        // A huge jump away from Long.MIN_VALUE must not wrap into a perpetual debounce.
        MenuReturnCoordinator jump = new MenuReturnCoordinator();
        Object jumpToken = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(jump, Long.MIN_VALUE, true, true, false, 1, 1, jumpToken, () -> true, () -> {}, () -> true));
        jump.clearPending();
        assertEquals(
                BeginOutcome.SENT,
                begin(jump, T0, true, true, false, 1, 1, jumpToken, () -> true, () -> {}, () -> true));

        // Clock regression: a backwards jump never bypasses the debounce window.
        MenuReturnCoordinator regressed = new MenuReturnCoordinator();
        Object regressedToken = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(regressed, T0, true, true, false, 1, 1, regressedToken, () -> true, () -> {}, () -> true));
        regressed.clearPending();
        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(regressed, 0L, true, true, false, 1, 1, regressedToken, () -> true, () -> {}, () -> true));
        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(regressed, T0 - 1, true, true, false, 1, 1, regressedToken, () -> true, () -> {}, () -> true));
        assertEquals(
                BeginOutcome.SENT,
                begin(
                        regressed,
                        T0 + MenuReturnCoordinator.OPEN_DEBOUNCE_MS,
                        true,
                        true,
                        false,
                        1,
                        1,
                        regressedToken,
                        () -> true,
                        () -> {},
                        () -> true));

        // Direct opens share the same regression-safe debounce.
        MenuReturnCoordinator directRegressed = new MenuReturnCoordinator();
        AtomicInteger beforeSends = new AtomicInteger();
        AtomicInteger sends = new AtomicInteger();
        assertTrue(direct(directRegressed, T0, true, true, false, true, beforeSends, sends));
        assertFalse(direct(directRegressed, 0L, true, true, false, true, beforeSends, sends));
        assertTrue(
                direct(
                        directRegressed,
                        T0 + MenuReturnCoordinator.OPEN_DEBOUNCE_MS,
                        true,
                        true,
                        false,
                        true,
                        beforeSends,
                        sends));
    }

    @Test
    void pendingAndDirectExpirySaturateNearLongMaxValue() {
        long nearMax = Long.MAX_VALUE - 1000L;

        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Runnable hook = exits::incrementAndGet;
        Object token = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(c, nearMax, true, true, false, 1, 1, token, () -> true, hook, () -> true));
        // start + 5000ms would overflow; the saturated deadline keeps the pending valid.
        assertTrue(c.hasPendingFor(token, Long.MAX_VALUE));
        OpenMenuDecision arrived = c.onOpenMenuArrived(Long.MAX_VALUE, false, 1, 1, token, true);
        assertEquals(OpenMenuDecisionKind.COMMIT_PENDING_RETURN, arrived.kind());
        assertSame(hook, arrived.confirmedExitHook());
        arrived.confirmedExitHook().run();
        assertEquals(1, exits.get());

        MenuReturnCoordinator directCase = new MenuReturnCoordinator();
        assertTrue(
                directCase.tryDirectMenuOpen(
                        nearMax, true, true, false, true, "shop", () -> {}, () -> true, id -> {}));
        assertEquals(
                "shop",
                directCase.onOpenMenuArrived(Long.MAX_VALUE, false, 1, 1, new Object(), true).focusEntryId());
    }

    @Test
    void clearPendingDropsPendingAndFocusButKeepsDebounceAndResetClearsAll() {
        MenuReturnCoordinator c = new MenuReturnCoordinator();
        AtomicInteger exits = new AtomicInteger();
        Object token = new Object();
        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, () -> true));

        c.clearPending();
        assertFalse(c.hasPendingFor(token, T0 + 10));
        assertEquals(
                OpenMenuDecisionKind.OPEN_DIRECT,
                c.onOpenMenuArrived(T0 + 10, false, 1, 1, token, true).kind());
        assertEquals(
                BeginOutcome.REJECTED_DEBOUNCED,
                begin(c, T0 + 100, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, () -> true));

        c.resetForTest();
        assertEquals(
                BeginOutcome.SENT,
                begin(c, T0 + 100, true, true, false, 1, 1, token, () -> true, exits::incrementAndGet, () -> true));
    }

    private static boolean direct(
            MenuReturnCoordinator c,
            long nowMs,
            boolean connected,
            boolean serverSupported,
            boolean raidActive,
            boolean canLeave,
            AtomicInteger beforeSends,
            AtomicInteger sends) {
        return c.tryDirectMenuOpen(
                nowMs,
                connected,
                serverSupported,
                raidActive,
                canLeave,
                "shop",
                beforeSends::incrementAndGet,
                () -> {
                    sends.incrementAndGet();
                    return true;
                },
                id -> {});
    }

    private static BeginOutcome begin(
            MenuReturnCoordinator c,
            long nowMs,
            boolean connected,
            boolean serverSupported,
            boolean raidActive,
            long connectionGen,
            long worldGen,
            Object token,
            java.util.function.BooleanSupplier canLeave,
            Runnable onConfirmedExit,
            AtomicInteger sends) {
        return begin(
                c,
                nowMs,
                connected,
                serverSupported,
                raidActive,
                connectionGen,
                worldGen,
                token,
                canLeave,
                onConfirmedExit,
                () -> {
                    sends.incrementAndGet();
                    return true;
                });
    }

    private static BeginOutcome begin(
            MenuReturnCoordinator c,
            long nowMs,
            boolean connected,
            boolean serverSupported,
            boolean raidActive,
            long connectionGen,
            long worldGen,
            Object token,
            java.util.function.BooleanSupplier canLeave,
            Runnable onConfirmedExit,
            java.util.function.BooleanSupplier sender) {
        return c.tryBeginReturn(
                nowMs,
                connected,
                serverSupported,
                raidActive,
                connectionGen,
                worldGen,
                token,
                "shop",
                canLeave,
                onConfirmedExit,
                sender);
    }
}
