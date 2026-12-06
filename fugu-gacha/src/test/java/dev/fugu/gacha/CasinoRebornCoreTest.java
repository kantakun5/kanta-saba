package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.gacha.CasinoWireCodec.BlackjackView;
import dev.fugu.gacha.CasinoWireCodec.CasinoAction;
import dev.fugu.gacha.CasinoWireCodec.CasinoSnapshot;
import dev.fugu.gacha.CasinoWireCodec.CoinflipView;
import dev.fugu.gacha.CasinoWireCodec.CrashView;
import dev.fugu.gacha.CasinoWireCodec.JuiceEvent;
import dev.fugu.gacha.CasinoWireCodec.RouletteView;
import dev.fugu.gacha.CasinoWireCodec.SlotView;
import dev.fugu.gacha.RouletteMath.BetType;
import dev.fugu.gacha.RouletteMath.PocketColor;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CasinoRebornCoreTest {
    @TempDir Path temp;

    @Test
    void crashMathEnforces97RtpCurveMonotonicityAndBounds() {
        assertEquals(100, CrashMath.crashPointFromUniform(0.0));
        assertEquals(100, CrashMath.crashPointFromUniform(0.02));
        assertEquals(5000, CrashMath.crashPointFromUniform(0.999999));
        assertTrue(CrashMath.crashPointFromUniform(0.50) >= 190 && CrashMath.crashPointFromUniform(0.50) <= 200);

        // Monte Carlo RTP check at 2.00x target (97% theoretical RTP, ~48.5% hit rate)
        Random rng = new Random(20261206L);
        int trials = 100_000;
        int winsAt2x = 0;
        int instantBusts = 0;
        for (int i = 0; i < trials; i++) {
            int cp = CrashMath.rollCrashPointBps(rng);
            assertTrue(cp >= CrashMath.MIN_MULT_BPS && cp <= CrashMath.MAX_MULT_BPS);
            if (cp == 100) instantBusts++;
            if (cp >= 200) winsAt2x++;
        }
        double empiricalRtp = (winsAt2x * 2.0) / trials;
        assertTrue(empiricalRtp > 0.94 && empiricalRtp < 1.00, "RTP out of band: " + empiricalRtp);
        assertTrue(instantBusts > 2000 && instantBusts < 4000, "instant busts: " + instantBusts);

        int prev = CrashMath.multiplierBpsAt(0);
        for (long ms = 1000; ms <= 60_000; ms += 1000) {
            int cur = CrashMath.multiplierBpsAt(ms);
            assertTrue(cur >= prev);
            prev = cur;
        }
        assertEquals(250_000L, CrashMath.payoutMinor(100_000L, 250));
        assertEquals(150_000L, CrashMath.profitMinor(100_000L, 250));
        assertEquals("2.50x", CrashMath.formatMult(250));
        assertEquals(0, CrashMath.normalizeAutoCashoutBps(0));
        assertEquals(110, CrashMath.normalizeAutoCashoutBps(50));
        assertEquals(5000, CrashMath.normalizeAutoCashoutBps(99999));
    }

    @Test
    void rouletteMathMatchesEuropeanWheelAndExactRtp() {
        assertEquals(37, RouletteMath.WHEEL_ORDER.length);
        Set<Integer> seen = new HashSet<>();
        int reds = 0;
        int blacks = 0;
        int greens = 0;
        for (int p : RouletteMath.WHEEL_ORDER) {
            assertTrue(p >= 0 && p <= 36);
            assertTrue(seen.add(p));
            PocketColor c = RouletteMath.colorOf(p);
            if (c == PocketColor.RED) reds++;
            else if (c == PocketColor.BLACK) blacks++;
            else greens++;
        }
        assertEquals(18, reds);
        assertEquals(18, blacks);
        assertEquals(1, greens);

        // Exact RTP check across all 37 pockets for every bet type = 36/37 (~97.30%)
        for (BetType bt : BetType.values()) {
            long totalReturn = 0L;
            int target = bt == BetType.STRAIGHT ? 17 : 0;
            for (int p = 0; p < 37; p++) {
                totalReturn += RouletteMath.totalPayoutMinor(100L, bt, target, p);
            }
            assertEquals(3600L, totalReturn, "Exact 36/37 RTP failed for " + bt);
        }
        assertEquals(3_500_000L, RouletteMath.profitMinor(100_000L, BetType.GREEN_ZERO, 0, 0));
        assertEquals(0L, RouletteMath.totalPayoutMinor(100_000L, BetType.RED, 0, 0));
    }

    @Test
    void sqliteStatsStoreTracksStreaksFeverAndZeroInflationJackpot() {
        File db = temp.resolve("casino.db").toFile();
        UUID player = UUID.randomUUID();
        try (CasinoStatsStore store =
                CasinoStatsStore.open(db, Logger.getLogger("CasinoTest"), 500_000L, 1000)) {
            assertEquals(0L, store.getJackpotPoolMinor());

            // Loss contributes strictly 10% of lost stake to jackpot pool
            var r1 = store.recordRound(player, 100_000L, 0L, false);
            assertEquals(10_000L, r1.jackpotPoolMinor());
            assertEquals(1L, r1.stats().losses());
            assertEquals(0, r1.stats().currentStreak());

            // 3 consecutive wins enter FEVER
            var w1 = store.recordRound(player, 100_000L, 200_000L, false);
            assertFalse(w1.enteredFever());
            var w2 = store.recordRound(player, 100_000L, 200_000L, false);
            assertFalse(w2.enteredFever());
            var w3 = store.recordRound(player, 100_000L, 300_000L, false);
            assertTrue(w3.enteredFever());
            assertTrue(w3.stats().feverActive());
            assertEquals(3, w3.stats().currentStreak());
            assertEquals(3, w3.stats().bestStreak());
            assertEquals(1L, w3.stats().feverHits());
            assertEquals(300_000L, w3.stats().bestPayoutMinor());

            // Push preserves streak
            var push = store.recordRound(player, 100_000L, 100_000L, true);
            assertEquals(3, push.stats().currentStreak());

            // Another large loss feeds pool -> 10k + 100k = 110k
            store.recordRound(player, 1_000_000L, 0L, false);
            assertEquals(110_000L, store.getJackpotPoolMinor());
            assertEquals(0, store.getStats(player).currentStreak());

            // Claim 25% mini-jackpot atomically -> 27,500 claimed, 82,500 left
            long claimed = store.claimJackpotSlice(player, 2500, 10_000L);
            assertEquals(27_500L, claimed);
            assertEquals(82_500L, store.getJackpotPoolMinor());
            assertEquals(1L, store.getStats(player).jackpotWins());

            // Refund restores pool AND rolls back player jackpot_wins cleanly
            store.refundJackpotClaim(player, claimed);
            assertEquals(110_000L, store.getJackpotPoolMinor());
            assertEquals(0L, store.getStats(player).jackpotWins());
        }

        // Reopen verifies durability across restarts
        try (CasinoStatsStore reopened =
                CasinoStatsStore.open(db, Logger.getLogger("CasinoTest"), 500_000L, 1000)) {
            assertEquals(110_000L, reopened.getJackpotPoolMinor());
            assertEquals(6L, reopened.getStats(player).gamesPlayed());
        }
    }

    @Test
    void wireCodecRoundTripsAndEnforcesAntiCheatMasking() {
        CasinoSnapshot flying =
                new CasinoSnapshot(
                        true,
                        "CRASH",
                        42L,
                        2_500_000L,
                        900_000L,
                        1_000_000L,
                        50_000L,
                        2,
                        123_456L,
                        4,
                        7,
                        true,
                        18L,
                        30L,
                        450_000L,
                        900_000L,
                        new JuiceEvent(9L, "MEGA_WIN", "✦ MEGA WIN ✦", "+5000", 500_000L, 450_000L, 0L, 1000),
                        new CrashView("FLYING", 312, 9999, 500, 50_000L, 12_340L, List.of(142, 875, 100)),
                        new RouletteView("RESULT", "RED", 0, 50_000L, 17, 777L, List.of(17, 0, 32)),
                        // Pass non-zero dealer hole card to verify codec defense-in-depth masks it to 0
                        new BlackjackView("PLAYING", 100_000L, false, true, true, List.of(0x01, 0x1D), List.of(0x2A, 0x3D), 21, true, 10, ""),
                        new SlotView("RESULT", 100_000L, 6, 6, 6, true, 50, "RARE×3"),
                        new CoinflipView("RESULT", 0, 0, 100_000L, "Friend", 50_000L),
                        "🔥 FEVER 発動中!");
        byte[] encoded = CasinoWireCodec.encodeSnapshotS2C(flying);
        CasinoSnapshot decoded = CasinoWireCodec.decodeSnapshotS2C(encoded);
        assertTrue(decoded.open());
        assertEquals("CRASH", decoded.activeGame());
        assertEquals(42L, decoded.seq());
        assertEquals(123_456L, decoded.jackpotPoolMinor());
        assertTrue(decoded.feverActive());
        assertEquals("MEGA_WIN", decoded.lastEvent().tier());
        // Anti-cheat: crashPoint MUST be stripped to 0 while FLYING
        assertEquals(0, decoded.crash().revealedCrashBps());
        assertEquals(312, decoded.crash().currentMultBps());
        assertEquals(List.of(142, 875, 100), decoded.crash().historyBps());
        assertEquals(17, decoded.roulette().winningNumber());
        assertEquals(0, decoded.blackjack().dealerCards().get(1));
        assertTrue(decoded.slot().peka());
        assertEquals("Friend", decoded.coinflip().pvpIncomingName());

        byte[] actBytes = CasinoWireCodec.encodeActionC2S(new CasinoAction("ROULETTE_SPIN", "RED", 100_000L, 7));
        CasinoAction act = CasinoWireCodec.decodeActionC2S(actBytes);
        assertEquals("ROULETTE_SPIN", act.verb());
        assertEquals("RED", act.arg1());
        assertEquals(100_000L, act.arg2());
        assertEquals(7, act.arg3());

        assertThrows(IllegalArgumentException.class, () -> CasinoWireCodec.decodeActionC2S(new byte[] {1, 2, 3}));
        assertThrows(IllegalArgumentException.class, () -> CasinoWireCodec.decodeSnapshotS2C(new byte[] {1, 2, 3, 4, 5, 6}));
    }

    @Test
    void soloCoinflipPayoutJuiceClassificationAndPluginYmlAreValid() throws Exception {
        assertEquals(196_000L, CoinflipService.soloTotalPayoutMinor(100_000L));
        assertEquals(96_000L, CoinflipService.soloProfitMinor(100_000L));
        assertEquals(CasinoJuice.Tier.JACKPOT, CasinoJuice.classifyWin(200, 10_000L));
        assertEquals(CasinoJuice.Tier.MEGA_WIN, CasinoJuice.classifyWin(1000, 0L));
        assertEquals(CasinoJuice.Tier.BIG_WIN, CasinoJuice.classifyWin(300, 0L));
        assertEquals(CasinoJuice.Tier.WIN, CasinoJuice.classifyWin(196, 0L));

        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.contains("casino:"));
        assertTrue(yml.contains("[c, kajino, gamble]"));
        assertTrue(yml.contains("fugu.casino.use"));
    }
}
