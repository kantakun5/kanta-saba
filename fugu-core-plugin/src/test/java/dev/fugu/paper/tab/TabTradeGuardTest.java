package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TabTradeGuardTest {
    private static final UUID VIEWER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID TARGET = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final long T0 = 1_760_000_000_000L;

    private static TabTradeGuard.Decision allow(TabTradeGuard guard, String nonce, long now) {
        return guard.check(VIEWER, TARGET, true, true, true, nonce, now);
    }

    @Test
    void allowsAnOnlinePermissionedTargetOnce() {
        TabTradeGuard guard = new TabTradeGuard();
        TabTradeGuard.Decision first = allow(guard, "abc_1", T0);
        assertTrue(first.allowed());
        assertEquals("OK", first.code());
        assertTrue(first.message().contains("相手の画面も開きます"));
        assertFalse(first.message().contains("承認"));
    }

    @Test
    void replayingTheSameNonceIsRejected() {
        TabTradeGuard guard = new TabTradeGuard();
        assertTrue(allow(guard, "nonce1", T0).allowed());
        TabTradeGuard.Decision replay = allow(guard, "nonce1", T0 + 1_000L);
        assertFalse(replay.allowed());
        assertEquals("REPLAY", replay.code());
    }

    @Test
    void rateLimitsDifferentNonces() {
        TabTradeGuard guard = new TabTradeGuard();
        UUID other = UUID.fromString("33333333-3333-4333-8333-333333333333");
        assertTrue(allow(guard, "n1", T0).allowed());
        // The same target is held by the dispatch window instead of the plain rate limit.
        assertEquals("IN_FLIGHT", allow(guard, "n2", T0 + TabTradeGuard.RATE_MS).code());
        // A different target is still rate limited per viewer.
        TabTradeGuard.Decision fast =
                guard.check(VIEWER, other, true, true, true, "n3", T0 + 100L);
        assertFalse(fast.allowed());
        assertEquals("RATE_LIMITED", fast.code());
        assertTrue(
                guard.check(
                                VIEWER,
                                other,
                                true,
                                true,
                                true,
                                "n4",
                                T0 + TabTradeGuard.RATE_MS + 50L)
                        .allowed());
    }

    @Test
    void aSecondClickInsideTheDispatchWindowIsNotDispatchedAgain() {
        TabTradeGuard guard = new TabTradeGuard();
        assertTrue(allow(guard, "click1", T0).allowed());
        // Past the 250 ms rate limit but inside the dispatch window: this is the R3 double click.
        TabTradeGuard.Decision second =
                allow(guard, "click2", T0 + TabTradeGuard.RATE_MS + 50L);
        assertFalse(second.allowed());
        assertEquals("IN_FLIGHT", second.code());
        // After the window a deliberate retry is allowed again (RESUME is handled by TabCommand).
        assertTrue(
                allow(guard, "click3", T0 + TabTradeGuard.DISPATCH_WINDOW_MS + 1L).allowed());
    }

    @Test
    void dispatchWindowIsPerViewerAndTarget() {
        TabTradeGuard guard = new TabTradeGuard();
        assertTrue(allow(guard, "a1", T0).allowed());
        UUID other = UUID.fromString("33333333-3333-4333-8333-333333333333");
        assertTrue(
                guard.check(VIEWER, other, true, true, true, "a2", T0 + 400L).allowed(),
                "another target is not blocked by the first dispatch");
    }

    @Test
    void rejectsSelfOfflinePluginAndPermission() {
        TabTradeGuard guard = new TabTradeGuard();
        assertEquals(
                "SELF",
                guard.check(VIEWER, VIEWER, true, true, true, "a", T0).code());
        assertEquals(
                "OFFLINE",
                guard.check(VIEWER, TARGET, false, true, true, "b", T0 + 300L).code());
        assertEquals(
                "PLUGIN_UNAVAILABLE",
                guard.check(VIEWER, TARGET, true, false, true, "c", T0 + 600L).code());
        assertEquals(
                "NO_PERMISSION",
                guard.check(VIEWER, TARGET, true, true, false, "d", T0 + 900L).code());
    }

    @Test
    void concealedTargetIsRejectedExactlyLikeOffline() {
        TabTradeGuard guard = new TabTradeGuard();
        TabTradeGuard.Decision concealed =
                guard.check(VIEWER, TARGET, true, true, true, "c1", T0, true);
        assertFalse(concealed.allowed());
        assertEquals("OFFLINE", concealed.code());

        // The blocked attempt must not consume the nonce: the same nonce works once the target
        // is no longer concealed from this viewer.
        assertTrue(guard.check(VIEWER, TARGET, true, true, true, "c1", T0 + 300L, false).allowed());

        // Self-view is exempted from concealment and still reported as SELF.
        assertEquals(
                "SELF",
                guard.check(VIEWER, VIEWER, true, true, true, "c2", T0 + 600L, true).code());
    }

    @Test
    void rejectsMalformedNonceAndTarget() {
        TabTradeGuard guard = new TabTradeGuard();
        assertEquals(
                "BAD_NONCE",
                guard.check(VIEWER, TARGET, true, true, true, "bad nonce", T0).code());
        assertEquals(
                "BAD_TARGET",
                guard.check(null, TARGET, true, true, true, "abc", T0).code());
    }

    @Test
    void expiredNonceCanBeUsedAgainLikeANewRequest() {
        TabTradeGuard guard = new TabTradeGuard();
        assertTrue(allow(guard, "same", T0).allowed());
        long later = T0 + TabTradeGuard.NONCE_TTL_MS + TabTradeGuard.RATE_MS + 1;
        // After the nonce TTL the replay record is purged. A client still uses a fresh nonce, but the
        // server must not keep stale nonces forever.
        assertTrue(allow(guard, "same", later).allowed());
    }
}
