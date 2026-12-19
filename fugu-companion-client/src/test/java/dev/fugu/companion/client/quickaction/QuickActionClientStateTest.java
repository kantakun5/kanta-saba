package dev.fugu.companion.client.quickaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.quickaction.QuickActionClientState.Session;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.OpenSession;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.Result;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QuickActionClientStateTest {
    private static final UUID TARGET = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final int CAPS =
            QuickActionProtocolCodec.CAP_CHINCHIRO
                    | QuickActionProtocolCodec.CAP_TRADE
                    | QuickActionProtocolCodec.CAP_PARTY_INVITE;

    private QuickActionClientState state;

    @BeforeEach
    void setUp() {
        state = new QuickActionClientState();
    }

    @Test
    void initialStateHasNoSession() {
        assertFalse(state.hasSession());
        assertEquals(Optional.empty(), state.session());
        assertEquals(0L, state.sessionId());
        assertEquals(0, state.capabilities());
        assertEquals(-1L, state.openedAtMs());
        assertEquals("", state.targetName());
        assertFalse(state.isPayAvailable());
        assertFalse(state.isValid(0L));
        assertEquals(-1, state.lastResultCode());
    }

    @Test
    void openStoresSessionAndCapabilities() {
        Session s = state.openSession(new OpenSession(42L, TARGET, "Steve", CAPS), 10_000L);
        assertEquals(42L, s.sessionId());
        assertEquals(TARGET, s.targetUuid());
        assertEquals("Steve", s.targetName());
        assertEquals(10_000L, s.openedAtMs());
        assertTrue(state.hasSession());
        assertEquals(42L, state.sessionId());
        assertEquals("Steve", state.targetName());
        assertTrue(state.isChinchiroAvailable());
        assertFalse(state.isCointossAvailable());
        assertTrue(state.isTradeAvailable());
        assertFalse(state.isPayAvailable(), "bit3 stays false in B-239 server sessions");
        assertTrue(state.isPartyInviteAvailable());
        assertTrue(state.hasCapability(QuickActionProtocolCodec.CAP_TRADE));
        assertFalse(state.hasCapability(0));

        // Re-opening replaces the previous session (server contract).
        state.open(new OpenSession(43L, TARGET, "Alex", QuickActionProtocolCodec.CAP_PAY), 11_000L);
        assertEquals(43L, state.sessionId());
        assertEquals("Alex", state.targetName());
        assertTrue(state.isPayAvailable());
        assertFalse(state.isChinchiroAvailable());
        assertThrows(IllegalArgumentException.class, () -> state.openSession(null, 0L));
    }

    @Test
    void ttlBoundaryIsThirtySeconds() {
        state.openSession(new OpenSession(7L, TARGET, "Steve", CAPS), 100_000L);
        assertTrue(state.isValidSession(7L, 100_000L));
        assertTrue(state.isValidSession(7L, 100_000L + 29_999L));
        assertFalse(state.isValidSession(7L, 100_000L + 30_000L), "expired at exactly TTL");
        assertFalse(state.isValidSession(8L, 100_000L), "session id mismatch");
        assertTrue(state.isExpired(100_000L + 30_000L));
        assertFalse(state.isExpired(100_000L));

        Session s = state.session().orElseThrow();
        assertEquals(30_000L, s.remainingMs(100_000L));
        assertEquals(1L, s.remainingMs(100_000L + 29_999L));
        assertEquals(0L, s.remainingMs(100_000L + 30_000L));

        // Raw capability getters still describe the stored session until pruned/closed;
        // action availability is expiry-aware.
        assertTrue(state.isChinchiroAvailable());
        assertFalse(state.isActionAvailable(QuickActionProtocolCodec.ACTION_CHINCHIRO, 130_000L));
        assertTrue(state.pruneExpired(130_000L));
        assertFalse(state.hasSession());
        assertFalse(state.pruneExpired(130_000L));
    }

    @Test
    void actionAvailabilityCombinesCapabilityAndValidity() {
        state.openSession(new OpenSession(9L, TARGET, "Steve", CAPS), 0L);
        assertTrue(state.isActionAvailable(QuickActionProtocolCodec.ACTION_CHINCHIRO, 1_000L));
        assertTrue(state.isActionAvailable(QuickActionProtocolCodec.ACTION_TRADE, 1_000L));
        assertTrue(state.isActionAvailable(QuickActionProtocolCodec.ACTION_PARTY_INVITE, 1_000L));
        assertFalse(state.isActionAvailable(QuickActionProtocolCodec.ACTION_COINTOSS, 1_000L));
        assertFalse(state.isActionAvailable(QuickActionProtocolCodec.ACTION_PAY, 1_000L));
        assertFalse(state.isActionAvailable(99, 1_000L));
        assertFalse(state.isActionAvailable(QuickActionProtocolCodec.ACTION_TRADE, 30_000L));
    }

    @Test
    void closeOnlyForMatchingSession() {
        state.openSession(new OpenSession(11L, TARGET, "Steve", CAPS), 0L);
        assertFalse(state.closeIfSession(12L));
        assertTrue(state.hasSession());
        assertTrue(state.closeIfSession(11L));
        assertFalse(state.hasSession());
        assertFalse(state.closeIfSession(11L));

        state.openSession(new OpenSession(12L, TARGET, "Steve", CAPS), 0L);
        state.close();
        assertFalse(state.hasSession());
        state.close(); // idempotent
    }

    @Test
    void matchingResultConsumesSessionStaleResultIgnored() {
        state.openSession(new OpenSession(21L, TARGET, "Steve", CAPS), 1_000L);
        assertFalse(state.applyResult(
                new Result(22L, QuickActionProtocolCodec.RESULT_EXECUTED), 2_000L));
        assertTrue(state.hasSession(), "stale result must not close the live session");
        assertEquals(-1, state.lastResultCode());

        assertTrue(state.applyResult(
                new Result(21L, QuickActionProtocolCodec.RESULT_TOO_FAR), 2_500L));
        assertFalse(state.hasSession());
        assertEquals(QuickActionProtocolCodec.RESULT_TOO_FAR, state.lastResultCode());
        assertEquals(21L, state.lastResultSessionId());
        assertEquals(2_500L, state.lastResultAtMs());
        assertThrows(IllegalArgumentException.class, () -> state.applyResult(null, 0L));
    }

    @Test
    void rawBytesAndReset() {
        byte[] open = QuickActionProtocolCodec.encodeS2c(new OpenSession(31L, TARGET, "Steve", CAPS));
        assertTrue(state.onS2cBytes(open, 5_000L));
        assertEquals(31L, state.sessionId());

        byte[] result = QuickActionProtocolCodec.encodeS2c(new Result(31L, 0));
        assertTrue(state.onS2cBytes(result, 6_000L));
        assertFalse(state.hasSession());

        assertFalse(state.onS2cBytes(new byte[] {9, 9}, 6_000L));
        assertFalse(state.onS2cBytes(null, 6_000L));
        assertEquals(QuickActionProtocolCodec.RESULT_EXECUTED, state.lastResultCode());

        state.reset();
        assertFalse(state.hasSession());
        assertEquals(-1, state.lastResultCode());
        assertEquals(0L, state.revision());
    }
}
