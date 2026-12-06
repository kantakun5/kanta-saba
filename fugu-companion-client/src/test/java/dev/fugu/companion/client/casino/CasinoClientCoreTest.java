package dev.fugu.companion.client.casino;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.casino.CasinoSnapshot.BlackjackView;
import dev.fugu.companion.client.casino.CasinoSnapshot.CoinflipView;
import dev.fugu.companion.client.casino.CasinoSnapshot.CrashView;
import dev.fugu.companion.client.casino.CasinoSnapshot.JuiceEvent;
import dev.fugu.companion.client.casino.CasinoSnapshot.RouletteView;
import dev.fugu.companion.client.casino.CasinoSnapshot.SlotView;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CasinoClientCoreTest {

    @Test
    void snapshotCodecRoundTripPreservesAllFields() {
        CasinoSnapshot orig =
                new CasinoSnapshot(
                        true,
                        "CRASH",
                        42L,
                        500_000L,
                        2_000_000L,
                        5_000_000L,
                        50_000L,
                        2,
                        1_234_500L,
                        4,
                        7,
                        true,
                        19L,
                        35L,
                        88_000L,
                        250_000L,
                        new JuiceEvent(9L, "MEGA_WIN", "MEGA WIN!!", "12.50x 利確!", 625_000L, 575_000L, 100_000L, 1250),
                        new CrashView("FLYING", 345, 0, 500, 50_000L, 4200L, List.of(120, 480, 1050)),
                        new RouletteView("RESULT", "RED", 0, 10_000L, 32, 999L, List.of(0, 32, 15)),
                        new BlackjackView(
                                "PLAYING",
                                20_000L,
                                false,
                                true,
                                true,
                                List.of(1, 13),
                                List.of(26, 0),
                                21,
                                true,
                                10,
                                ""),
                        new SlotView("RESULT", 10_000L, 6, 6, 6, true, 50, "LEGENDARY x3"),
                        new CoinflipView("RESULT", 0, 0, 10_000L, "Alice", 25_000L),
                        "FEVER 発動中!");

        byte[] wire = CasinoProtocolCodec.encodeSnapshotS2CForTest(orig);
        CasinoSnapshot decoded = CasinoProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
    }

    @Test
    void actionEncodeProducesFck1Header() {
        byte[] bytes = CasinoProtocolCodec.encodeActionC2S(CasinoAction.crashStart(25_000L, 300));
        assertTrue(bytes.length > 10);
        assertEquals('F', (char) bytes[0]);
        assertEquals('C', (char) bytes[1]);
        assertEquals('K', (char) bytes[2]);
        assertEquals('1', (char) bytes[3]);
        assertEquals(0, bytes[4]);
        assertEquals(1, bytes[5]);
    }

    @Test
    void rejectBadMagicAndInvalidAction() {
        assertThrows(
                IllegalArgumentException.class,
                () -> CasinoProtocolCodec.decodeSnapshotS2C(new byte[] {1, 2, 3, 4, 0, 1}));
        assertThrows(
                IllegalArgumentException.class,
                () -> CasinoProtocolCodec.encodeActionC2S(new CasinoAction("", "", 0L, 0)));
    }

    @Test
    void juiceEngineSpawnsParticlesShakesAndRollsUp() {
        CasinoJuiceEngine engine = new CasinoJuiceEngine(new Random(7L));
        engine.primeEventId(1L);
        CasinoSnapshot snap =
                new CasinoSnapshot(
                        true,
                        "SLOT",
                        2L,
                        100_000L,
                        100_000L,
                        100_000L,
                        10_000L,
                        2,
                        50_000L,
                        3,
                        3,
                        true,
                        3L,
                        3L,
                        50_000L,
                        50_000L,
                        new JuiceEvent(2L, "JACKPOT", "JACKPOT!!", "トーテム揃い", 500_000L, 490_000L, 100_000L, 5000),
                        CrashView.IDLE,
                        RouletteView.IDLE,
                        BlackjackView.IDLE,
                        SlotView.IDLE,
                        CoinflipView.IDLE,
                        "");
        assertEquals("JACKPOT", engine.onSnapshot(snap, 200f, 120f, false));
        assertTrue(engine.isBannerActive());
        assertTrue(engine.particles().size() > 50);
        assertTrue(engine.particles().size() <= CasinoJuiceEngine.MAX_PARTICLES);
        assertEquals(0L, engine.displayedWinMinor(false));

        // Duplicate eventId does not re-trigger
        assertNull(engine.onSnapshot(snap, 200f, 120f, false));

        engine.step(0.05f, false);
        assertTrue(engine.displayedWinMinor(false) > 0L);
        assertTrue(
                Math.abs(engine.shakeOffsetX(false)) > 0f
                        || Math.abs(engine.shakeOffsetY(false)) > 0f);

        // clearBanner dismisses active banner immediately without re-triggering same eventId
        engine.clearBanner();
        assertFalse(engine.isBannerActive());
        assertNull(engine.onSnapshot(snap, 200f, 120f, false));
    }

    @Test
    void juiceEngineHonorsReduceMotion() {
        CasinoJuiceEngine engine = new CasinoJuiceEngine(new Random(11L));
        engine.primeEventId(0L);
        JuiceEvent ev = new JuiceEvent(5L, "JACKPOT", "JACKPOT", "sub", 250_000L, 240_000L, 50_000L, 2500);
        engine.trigger(ev, 100f, 100f, true);
        assertTrue(engine.isBannerActive());
        assertTrue(engine.particles().isEmpty());
        assertEquals(0f, engine.shakeOffsetX(true));
        assertEquals(0f, engine.shakeOffsetY(true));
        assertEquals(0f, engine.flashAlpha());
        assertEquals(250_000L, engine.displayedWinMinor(true));
    }

    @Test
    void paletteAndCoinFormattingHelpers() {
        assertEquals("1,234", CasinoSnapshot.formatCoins(123_400L, 2));
        assertEquals("12.50", CasinoSnapshot.formatCoins(1_250L, 2));
        assertEquals("-500", CasinoSnapshot.formatCoins(-50_000L, 2));
        int rb = CasinoThemePalette.rainbowArgb(0.25f, 1.0f, 1.0f, 200);
        assertEquals(200, (rb >>> 24) & 0xFF);
        assertEquals(
                CasinoThemePalette.GOLD,
                CasinoThemePalette.lerpColor(CasinoThemePalette.GOLD, CasinoThemePalette.NEON_CYAN, 0f));
        assertEquals(
                CasinoThemePalette.NEON_CYAN,
                CasinoThemePalette.lerpColor(CasinoThemePalette.GOLD, CasinoThemePalette.NEON_CYAN, 1f));
    }
}
