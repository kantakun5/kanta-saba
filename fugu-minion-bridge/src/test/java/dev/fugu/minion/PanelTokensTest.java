package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PanelTokensTest {

    private static PanelTokens tokensWithSeed(long seed, AtomicLong now) {
        Random random = new Random(seed);
        java.util.random.RandomGenerator generator =
                new java.util.random.RandomGenerator() {
                    @Override
                    public long nextLong() {
                        return random.nextLong();
                    }

                    @Override
                    public void nextBytes(byte[] bytes) {
                        random.nextBytes(bytes);
                    }
                };
        return new PanelTokens(generator, now::get);
    }

    @Test
    void encodeZeroBytesIsAllA() {
        assertEquals("a".repeat(26), PanelTokens.encode26(new byte[16]));
        assertArrayEquals(new byte[16], PanelTokens.decode26("a".repeat(26)));
    }

    @Test
    void encodeAllOnesFinalCharHasZeroLowBits() {
        byte[] ones = new byte[16];
        java.util.Arrays.fill(ones, (byte) 0xFF);
        String encoded = PanelTokens.encode26(ones);
        assertEquals(26, encoded.length());
        assertTrue(PanelTokens.lastCharUnusedBitsZero("up_" + encoded));
        assertEquals('4', encoded.charAt(25));
        assertArrayEquals(ones, PanelTokens.decode26(encoded));
    }

    @Test
    void decodeRejectsNonCanonicalAndBadChars() {
        assertThrows(IllegalArgumentException.class, () -> PanelTokens.decode26("a".repeat(25) + "b"));
        assertThrows(IllegalArgumentException.class, () -> PanelTokens.decode26("a".repeat(25) + "8"));
        assertThrows(IllegalArgumentException.class, () -> PanelTokens.decode26("A".repeat(26)));
        assertThrows(IllegalArgumentException.class, () -> PanelTokens.decode26("abc"));
    }

    @Test
    void formatValidation() {
        assertTrue(PanelTokens.isTokenActionId("up_" + "a".repeat(26)));
        assertFalse(PanelTokens.isTokenActionId("up_" + "a".repeat(25) + "b"));
        assertFalse(PanelTokens.isTokenActionId("UP_" + "a".repeat(26)));
        assertFalse(PanelTokens.isTokenActionId("up_" + "a".repeat(25)));
        assertFalse(PanelTokens.isTokenActionId("xx_" + "a".repeat(26)));
        assertFalse(PanelTokens.isTokenActionId(null));
    }

    @Test
    void issueConsumeHappyPathAndSingleUse() {
        AtomicLong now = new AtomicLong(1_000L);
        PanelTokens tokens = tokensWithSeed(7L, now);
        UUID player = UUID.randomUUID();
        String actionId = tokens.issue(player, "up", "CONFIRM", "loc=w,1,2,3", 1000L, "fugu_coin", 5L, 9L, 120_000L);
        assertTrue(PanelTokens.isTokenActionId(actionId));
        assertEquals(29, actionId.length());
        var consumed = tokens.consume(player, actionId, "CONFIRM", 5L, 9L);
        assertTrue(consumed.isPresent());
        assertEquals("loc=w,1,2,3", consumed.get().targetKey());
        assertEquals(1000L, consumed.get().priceMinorOrNull());
        // Reuse: already removed.
        assertTrue(tokens.consume(player, actionId, "CONFIRM", 5L, 9L).isEmpty());
    }

    @Test
    void mismatchesAreRejectedWithoutEffect() {
        AtomicLong now = new AtomicLong(0L);
        PanelTokens tokens = tokensWithSeed(11L, now);
        UUID player = UUID.randomUUID();
        // Session mismatch (token burned by the failed consume attempt).
        String a = tokens.issue(player, "sl", "SELECT", "loc=x", null, null, 5L, 1L, 60_000L);
        assertTrue(tokens.consume(player, a, "SELECT", 6L, 1L).isEmpty());
        assertTrue(tokens.consume(player, a, "SELECT", 5L, 1L).isEmpty());
        // Panel generation mismatch.
        String b = tokens.issue(player, "sl", "SELECT", "loc=x", null, null, 5L, 1L, 60_000L);
        assertTrue(tokens.consume(player, b, "SELECT", 5L, 2L).isEmpty());
        // Stage mismatch.
        String c = tokens.issue(player, "up", "CONFIRM", "loc=x", 1L, "fugu_coin", 5L, 1L, 60_000L);
        assertTrue(tokens.consume(player, c, "EXECUTE", 5L, 1L).isEmpty());
        // Op-type mismatch: mt token presented via up_ prefix after tampering prefix.
        String d = tokens.issue(player, "mt", "EXECUTE", "stage:1;type:miner", null, null, 5L, 1L, 60_000L);
        String tampered = "up_" + d.substring(3);
        assertTrue(tokens.consume(player, tampered, null, 5L, 1L).isEmpty());
        // Wrong player.
        String e = tokens.issue(player, "cl", "EXECUTE", "clear", null, null, 5L, 1L, 60_000L);
        assertTrue(tokens.consume(UUID.randomUUID(), e, "EXECUTE", 5L, 1L).isEmpty());
        // Original owner can still consume it (other-player attempt did not burn it).
        assertTrue(tokens.consume(player, e, "EXECUTE", 5L, 1L).isPresent());
    }

    @Test
    void expiryIsEnforced() {
        AtomicLong now = new AtomicLong(0L);
        PanelTokens tokens = tokensWithSeed(3L, now);
        UUID player = UUID.randomUUID();
        String actionId = tokens.issue(player, "sl", "SELECT", "loc=x", null, null, 5L, 1L, 1_000L);
        now.set(1_001L);
        assertTrue(tokens.consume(player, actionId, "SELECT", 5L, 1L).isEmpty());
    }

    @Test
    void perPlayerCapEvictsOldest() {
        AtomicLong now = new AtomicLong(0L);
        PanelTokens tokens = tokensWithSeed(99L, now);
        UUID player = UUID.randomUUID();
        String first = null;
        for (int i = 0; i < 40; i++) {
            now.set(i);
            String id = tokens.issue(player, "sl", "SELECT", "loc=" + i, null, null, 5L, 1L, 600_000L);
            if (i == 0) {
                first = id;
            }
        }
        assertEquals(PanelTokens.MAX_PER_PLAYER, tokens.entriesOf(player).size());
        assertTrue(tokens.consume(player, first, "SELECT", 5L, 1L).isEmpty());
    }
}
