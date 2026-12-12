package dev.fugu.lounge.cointoss;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.db.LoungeDatabase;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoinTossMatchEngineTest {
    @Test
    void parsesSidesAndFormatsInJapaneseAndEnglish() {
        assertEquals(CoinSide.HEADS, CoinSide.parse("表").orElseThrow());
        assertEquals(CoinSide.HEADS, CoinSide.parse("HEADS").orElseThrow());
        assertEquals(CoinSide.TAILS, CoinSide.parse("裏").orElseThrow());
        assertEquals(CoinSide.TAILS, CoinSide.parse("tails").orElseThrow());
        assertTrue(CoinSide.parse("invalid").isEmpty());
        assertEquals(CoinSide.TAILS, CoinSide.HEADS.opposite());

        assertEquals(CoinTossFormat.BO1, CoinTossFormat.parse("1").orElseThrow());
        assertEquals(CoinTossFormat.BO1, CoinTossFormat.parse("bo1").orElseThrow());
        assertEquals(CoinTossFormat.BO3, CoinTossFormat.parse("3").orElseThrow());
        assertEquals(CoinTossFormat.BO3, CoinTossFormat.parse("bo3").orElseThrow());
        assertEquals(CoinTossFormat.BO3, CoinTossFormat.BO1.next());
        assertEquals(CoinTossFormat.BO1, CoinTossFormat.BO3.next());
    }

    @Test
    void bo1DecidesImmediatelyOnSingleFlip() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        CoinTossMatchEngine engine = new CoinTossMatchEngine(
                UUID.randomUUID(), a, b, CoinSide.HEADS, CoinTossFormat.BO1, 100_000L, () -> true);

        CoinTossMatchEngine.RoundOutcome out = engine.flipNextRound();
        assertEquals(1, out.roundNumber());
        assertEquals(CoinSide.HEADS, out.landedSide());
        assertEquals(a, out.roundWinner());
        assertTrue(out.matchFinished());
        assertEquals(a, out.matchWinner());
        assertEquals(a, engine.winner());
        assertEquals(b, engine.loser());
        assertThrows(IllegalStateException.class, engine::flipNextRound);
    }

    @Test
    void bo3Resolves2To1ComebackCorrectly() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        // A picks TAILS -> round 1 HEADS (B wins 0-1), round 2 TAILS (A wins 1-1), round 3 TAILS (A wins 2-1)
        Deque<Boolean> seq = new ArrayDeque<>(List.of(true, false, false));
        CoinTossMatchEngine engine = new CoinTossMatchEngine(
                UUID.randomUUID(), a, b, CoinSide.TAILS, CoinTossFormat.BO3, 500_000L, seq::removeFirst);

        CoinTossMatchEngine.RoundOutcome r1 = engine.flipNextRound();
        assertFalse(r1.matchFinished());
        assertEquals(b, r1.roundWinner());
        assertEquals(0, r1.challengerWins());
        assertEquals(1, r1.opponentWins());

        CoinTossMatchEngine.RoundOutcome r2 = engine.flipNextRound();
        assertFalse(r2.matchFinished());
        assertEquals(a, r2.roundWinner());
        assertEquals(1, r2.challengerWins());
        assertEquals(1, r2.opponentWins());

        CoinTossMatchEngine.RoundOutcome r3 = engine.flipNextRound();
        assertTrue(r3.matchFinished());
        assertEquals(a, r3.matchWinner());
        assertEquals(2, r3.challengerWins());
        assertEquals(1, r3.opponentWins());
        assertEquals(List.of(CoinSide.HEADS, CoinSide.TAILS, CoinSide.TAILS), engine.history());
    }

    @Test
    void rejectsSelfDuelAndNegativeStake() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () ->
                new CoinTossMatchEngine(UUID.randomUUID(), a, a, CoinSide.HEADS, CoinTossFormat.BO1, 0L));
        assertThrows(IllegalArgumentException.class, () ->
                new CoinTossMatchEngine(UUID.randomUUID(), a, b, CoinSide.HEADS, CoinTossFormat.BO1, -1L));
    }

    @Test
    void recordsCoinTossStatsInDatabase(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("lounge.db"))) {
            UUID winner = UUID.randomUUID();
            UUID loser = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.recordCoinTossResult(winner, "Alice", true, 100_000L, now);
            db.recordCoinTossResult(loser, "Bob", false, -100_000L, now);
            db.recordCoinTossResult(winner, "Alice", true, 50_000L, now + 1000L);

            var aliceStats = db.getStats(winner).orElseThrow();
            assertEquals(150_000L, aliceStats.wagerNetMinor());
            var bobStats = db.getStats(loser).orElseThrow();
            assertEquals(-100_000L, bobStats.wagerNetMinor());
        }
    }
}
