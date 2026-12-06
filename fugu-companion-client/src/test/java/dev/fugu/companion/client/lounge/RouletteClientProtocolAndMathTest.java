package dev.fugu.companion.client.lounge;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.RouletteLayoutMath.Point;
import dev.fugu.companion.client.lounge.RouletteLayoutMath.RouletteLayout;
import dev.fugu.companion.client.lounge.RouletteSnapshot.RouletteSeatView;
import dev.fugu.companion.client.lounge.RouletteSnapshot.SpotBetView;
import dev.fugu.companion.client.lounge.RouletteSpotCatalog.SpotInfo;
import dev.fugu.companion.client.lounge.RouletteWheelAnimator.FrameState;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RouletteClientProtocolAndMathTest {

    @Test
    void spotCatalogHasAll157CanonicalSpotsAndExactEuropeanWheelProperties() {
        List<SpotInfo> all = RouletteSpotCatalog.allSpots();
        assertEquals(157, all.size());

        Set<String> ids = new HashSet<>();
        int straights = 0;
        int splits = 0;
        int streets = 0;
        int corners = 0;
        int sixLines = 0;
        int dozens = 0;
        int columns = 0;
        int evenMoney = 0;

        for (SpotInfo spot : all) {
            assertTrue(ids.add(spot.id()), () -> "Duplicate spot ID: " + spot.id());
            assertEquals(spot, RouletteSpotCatalog.byId(spot.id()));
            assertEquals(36, spot.coveredNumbers().length * spot.totalMultiplier());
            for (int n : spot.coveredNumbers()) {
                assertTrue(spot.covers(n));
            }
            if (spot.id().startsWith("S_")) {
                straights++;
            } else if (spot.id().startsWith("H_")) {
                splits++;
            } else if (spot.id().startsWith("ST_")) {
                streets++;
            } else if (spot.id().startsWith("C_")) {
                corners++;
            } else if (spot.id().startsWith("L_")) {
                sixLines++;
            } else if (spot.id().startsWith("DOZ_")) {
                dozens++;
            } else if (spot.id().startsWith("COL_")) {
                columns++;
            } else {
                evenMoney++;
            }
        }
        assertEquals(37, straights);
        assertEquals(60, splits);
        assertEquals(14, streets);
        assertEquals(23, corners);
        assertEquals(11, sixLines);
        assertEquals(3, dozens);
        assertEquals(3, columns);
        assertEquals(6, evenMoney);

        int redCount = 0;
        int blackCount = 0;
        int greenCount = 0;
        for (int n = 0; n <= 36; n++) {
            boolean r = RouletteSpotCatalog.isRed(n);
            boolean b = RouletteSpotCatalog.isBlack(n);
            boolean g = RouletteSpotCatalog.isGreen(n);
            assertEquals(1, (r ? 1 : 0) + (b ? 1 : 0) + (g ? 1 : 0));
            if (r) redCount++;
            if (b) blackCount++;
            if (g) greenCount++;
        }
        assertEquals(18, redCount);
        assertEquals(18, blackCount);
        assertEquals(1, greenCount);

        int[] wheel = RouletteSpotCatalog.wheelSequence();
        assertEquals(37, wheel.length);
        Set<Integer> seenPockets = new HashSet<>();
        for (int i = 0; i < wheel.length; i++) {
            int p = wheel[i];
            assertTrue(seenPockets.add(p));
            assertEquals(i, RouletteSpotCatalog.wheelIndex(p));
            assertEquals(i * (360.0 / 37.0), RouletteSpotCatalog.pocketAngleDeg(p), 1e-6);
        }
    }

    @Test
    void flr1AndFlc1RoundTripAndRejectInvalidPayloads() throws IOException {
        RouletteSnapshot emptyDecoded =
                RouletteProtocolCodec.decodeSnapshotS2C(
                        RouletteProtocolCodec.encodeSnapshotS2C(RouletteSnapshot.EMPTY));
        assertEquals(RouletteSnapshot.EMPTY, emptyDecoded);

        RouletteSnapshot full =
                new RouletteSnapshot(
                        true,
                        "roul-01",
                        "ヨーロピアンルーレット",
                        "WINE",
                        true,
                        false,
                        "RESULT",
                        12,
                        0,
                        100,
                        100,
                        987654321L,
                        17,
                        250_000L,
                        50_000L,
                        450_000L,
                        500_000L,
                        50_000L,
                        6_000L,
                        36_000L,
                        30_000L,
                        true,
                        false,
                        true,
                        true,
                        "17 黒 的中！ +¥36,000",
                        42,
                        "WIN",
                        List.of(
                                new SpotBetView("S_17", 1_000L, 500L, true),
                                new SpotBetView("C_16_17_19_20", 5_000L, 0L, true),
                                new SpotBetView("RED", 0L, 2_000L, false)),
                        List.of(
                                new RouletteSeatView("Taro", true, false, true, 6_000L, 36_000L, 30_000L),
                                new RouletteSeatView("Momo", false, true, false, 2_000L, 0L, -2_000L)),
                        List.of(17, 0, 32, 15, 19, 4, 21, 2, 25, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10, 5),
                        List.of(17, 32, 0, 21, 15),
                        List.of(12, 35, 3, 26, 28));

        byte[] s2cWire = RouletteProtocolCodec.encodeSnapshotS2C(full);
        assertEquals('F', (char) s2cWire[0]);
        assertEquals('L', (char) s2cWire[1]);
        assertEquals('R', (char) s2cWire[2]);
        assertEquals('1', (char) s2cWire[3]);
        assertEquals(1, Byte.toUnsignedInt(s2cWire[4]));
        assertEquals(full, RouletteProtocolCodec.decodeSnapshotS2C(s2cWire));

        String id = "roul-01";
        List<RouletteAction> actions =
                List.of(
                        RouletteAction.placeBet(id, "S_17", 1_000L),
                        RouletteAction.removeBet(id, "S_17", 500L),
                        RouletteAction.removeBet(id, "RED"),
                        RouletteAction.undoBet(id),
                        RouletteAction.clearBets(id),
                        RouletteAction.rebet(id),
                        RouletteAction.doubleBets(id),
                        RouletteAction.setMode(id, true),
                        RouletteAction.setMode(id, false),
                        RouletteAction.resetPracticeChips(id),
                        RouletteAction.spin(id),
                        RouletteAction.openLauncher(id),
                        RouletteAction.openClassic(id),
                        RouletteAction.leaveTable(id),
                        RouletteAction.close(id));
        for (RouletteAction act : actions) {
            assertTrue(act.isValid(), () -> "Expected valid: " + act);
            byte[] c2sWire = RouletteProtocolCodec.encodeActionC2S(act);
            assertEquals('F', (char) c2sWire[0]);
            assertEquals('L', (char) c2sWire[1]);
            assertEquals('C', (char) c2sWire[2]);
            assertEquals('1', (char) c2sWire[3]);
            assertEquals(1, Byte.toUnsignedInt(c2sWire[4]));
            assertEquals(act, RouletteProtocolCodec.decodeActionC2S(c2sWire));
        }

        // Invalid actions
        assertFalse(RouletteAction.placeBet(id, "", 100L).isValid());
        assertFalse(RouletteAction.placeBet(id, "S_0", 0L).isValid());
        assertFalse(RouletteAction.removeBet(id, "", 0L).isValid());
        assertFalse(RouletteAction.removeBet(id, "S_0", -1L).isValid());
        assertFalse(RouletteAction.setMode(id, 2).isValid());
        assertFalse(new RouletteAction(id, "DROP", "", 0, 0L).isValid());

        // Corrupt magic / version / truncated / oversized / trailing
        byte[] badMagic = s2cWire.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeSnapshotS2C(badMagic));
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeActionC2S(s2cWire));

        byte[] validC2s = RouletteProtocolCodec.encodeActionC2S(RouletteAction.spin(id));
        byte[] badVer = validC2s.clone();
        badVer[4] = 9;
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeActionC2S(badVer));

        byte[] oversizedS2c = new byte[RouletteProtocolCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedS2c).putInt(RouletteProtocolCodec.S2C_MAGIC).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeSnapshotS2C(oversizedS2c));

        byte[] oversizedC2s = new byte[RouletteProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedC2s).putInt(RouletteProtocolCodec.C2S_MAGIC).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeActionC2S(oversizedC2s));

        byte[] truncated = new byte[s2cWire.length - 5];
        System.arraycopy(s2cWire, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeSnapshotS2C(truncated));

        byte[] trailing = new byte[validC2s.length + 1];
        System.arraycopy(validC2s, 0, trailing, 0, validC2s.length);
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeActionC2S(trailing));

        // Bad UTF-8 length overflow
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(RouletteProtocolCodec.C2S_MAGIC);
        dos.writeByte(RouletteProtocolCodec.PROTOCOL_VERSION);
        dos.writeShort(9999);
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> RouletteProtocolCodec.decodeActionC2S(baos.toByteArray()));

        // Client state singleton
        RouletteClientState state = RouletteClientState.get();
        state.clear();
        long v0 = state.version();
        assertEquals(RouletteSnapshot.EMPTY, state.current());
        state.onSnapshotBytes(s2cWire);
        assertEquals(full, state.current());
        assertEquals(v0 + 1, state.version());
        state.clear();
        assertEquals(RouletteSnapshot.EMPTY, state.current());
    }

    @Test
    void layoutHasZeroOverlapsAndAll157SpotAnchorsRoundTripHitTestAcrossResolutions() {
        int[][] sizes = {
            {240, 150},
            {255, 160},
            {285, 160},
            {320, 200},
            {427, 240},
            {480, 270},
            {640, 360},
            {854, 480},
            {960, 540},
            {1280, 720}
        };

        List<SpotInfo> allSpots = RouletteSpotCatalog.allSpots();
        assertEquals(157, allSpots.size());

        for (int[] wh : sizes) {
            RouletteLayout layout = RouletteLayoutMath.computeLayout(wh[0], wh[1]);
            Rect panel = layout.panel();
            String dimLabel = wh[0] + "x" + wh[1];

            // Top-level regions contained & non-overlapping
            List<Rect> topRegions =
                    List.of(
                            layout.header(),
                            layout.wheelArea(),
                            layout.historyBar(),
                            layout.boardArea(),
                            layout.seatStrip(),
                            layout.deckBar());
            assertNoOverlapsContained(panel, topRegions, "topRegions@" + dimLabel);

            // Header buttons
            assertNoOverlapsContained(
                    layout.header(),
                    List.of(layout.settingsButton(), layout.classicButton(), layout.closeButton()),
                    "headerButtons@" + dimLabel);

            // Deck buttons
            List<Rect> deckItems = new java.util.ArrayList<>();
            deckItems.add(layout.modeToggleRect());
            deckItems.add(layout.practiceResetRect());
            deckItems.addAll(layout.chipButtons());
            deckItems.add(layout.undoButton());
            deckItems.add(layout.clearButton());
            deckItems.add(layout.rebetButton());
            deckItems.add(layout.doubleButton());
            deckItems.add(layout.spinButton());
            assertEquals(5, layout.chipButtons().size());
            assertNoOverlapsContained(layout.deckBar(), deckItems, "deckBar@" + dimLabel);

            // Felt boxes
            List<Rect> feltBoxes =
                    List.of(
                            layout.zeroCell(),
                            layout.gridArea(),
                            layout.col3Rect(),
                            layout.col2Rect(),
                            layout.col1Rect(),
                            layout.doz1Rect(),
                            layout.doz2Rect(),
                            layout.doz3Rect(),
                            layout.lowRect(),
                            layout.evenRect(),
                            layout.redRect(),
                            layout.blackRect(),
                            layout.oddRect(),
                            layout.highRect());
            assertNoOverlapsContained(layout.boardArea(), feltBoxes, "feltBoxes@" + dimLabel);

            // All 157 spots round-trip from spotAnchor -> hitTestSpot
            for (SpotInfo spot : allSpots) {
                Point anchor = RouletteLayoutMath.spotAnchor(layout, spot.id());
                assertNotNull(anchor, () -> "Null anchor for " + spot.id() + " at " + dimLabel);
                String hit = RouletteLayoutMath.hitTestSpot(layout, anchor.x(), anchor.y());
                assertEquals(
                        spot.id(),
                        hit,
                        () ->
                                "Hit-test mismatch for "
                                        + spot.id()
                                        + " at "
                                        + dimLabel
                                        + " anchor=("
                                        + anchor.x()
                                        + ","
                                        + anchor.y()
                                        + ")");
            }
            assertNull(RouletteLayoutMath.hitTestSpot(layout, 0, 0));
        }
    }

    @Test
    void wheelAnimatorConvergesToEveryPocketWithinHalfDegreeAndHonorsReduceMotion() {
        int totalTicks = 100;
        long seed = 424242L;

        for (int pocket = 0; pocket < RouletteSpotCatalog.POCKET_COUNT; pocket++) {
            FrameState end =
                    RouletteWheelAnimator.compute(
                            "SPINNING", pocket, seed, totalTicks, 0f, totalTicks, false, 1000L);
            assertTrue(end.ballVisible());
            assertTrue(end.settled());
            assertEquals(RouletteWheelAnimator.POCKET_RADIUS, end.ballRadiusNorm(), 1e-6);

            double expectedBall =
                    RouletteWheelAnimator.normalizeDeg(
                            end.wheelAngleDeg() + RouletteSpotCatalog.pocketAngleDeg(pocket));
            double err = RouletteWheelAnimator.angularDiffDeg(end.ballAngleDeg(), expectedBall);
            assertTrue(
                    err < 0.5,
                    "Pocket " + pocket + " angular error too large: " + err);
        }

        // Radius drops from outer track (0.90) to pocket radius (0.62)
        FrameState start =
                RouletteWheelAnimator.compute("SPINNING", 17, seed, 0, 0f, totalTicks, false, 0L);
        FrameState mid =
                RouletteWheelAnimator.compute("SPINNING", 17, seed, 70, 0f, totalTicks, false, 0L);
        FrameState locked =
                RouletteWheelAnimator.compute("SPINNING", 17, seed, 90, 0f, totalTicks, false, 0L);
        assertEquals(RouletteWheelAnimator.OUTER_TRACK_RADIUS, start.ballRadiusNorm(), 1e-6);
        assertTrue(mid.ballRadiusNorm() < start.ballRadiusNorm());
        assertEquals(RouletteWheelAnimator.POCKET_RADIUS, locked.ballRadiusNorm(), 1e-6);

        // Reduce motion snaps cleanly and holds steady
        FrameState reducedSpin =
                RouletteWheelAnimator.compute("SPINNING", 23, seed, 25, 0f, totalTicks, true, 500L);
        assertTrue(reducedSpin.settled());
        assertEquals(RouletteWheelAnimator.POCKET_RADIUS, reducedSpin.ballRadiusNorm(), 1e-6);
        double expectedReduced =
                RouletteWheelAnimator.normalizeDeg(
                        reducedSpin.wheelAngleDeg() + RouletteSpotCatalog.pocketAngleDeg(23));
        assertTrue(RouletteWheelAnimator.angularDiffDeg(reducedSpin.ballAngleDeg(), expectedReduced) < 0.01);

        FrameState reducedResult =
                RouletteWheelAnimator.compute("RESULT", 23, seed, 0, 0f, totalTicks, true, 500L);
        assertTrue(reducedResult.settled());
        assertEquals(1.0, reducedResult.winGlowPulse(), 1e-6);

        FrameState bettingIdle =
                RouletteWheelAnimator.compute("BETTING", -1, seed, 0, 0f, totalTicks, true, 500L);
        assertFalse(bettingIdle.ballVisible());
        assertEquals(0.0, bettingIdle.wheelAngleDeg(), 1e-6);

        // Non-finite partialTick must never produce NaN
        for (float badPartial : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            FrameState guarded =
                    RouletteWheelAnimator.compute("SPINNING", 17, seed, 10, badPartial, totalTicks, false, 500L);
            assertTrue(Double.isFinite(guarded.wheelAngleDeg()));
            assertTrue(Double.isFinite(guarded.ballAngleDeg()));
            assertTrue(Double.isFinite(guarded.ballRadiusNorm()));
            assertTrue(Double.isFinite(guarded.winGlowPulse()));
        }
    }

    private static void assertNoOverlapsContained(
            Rect container, List<Rect> items, String context) {
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            Rect a = items.get(i);
            assertFalse(a.isEmpty(), () -> "Empty rect at index " + idx + " in " + context);
            assertTrue(
                    container.containsRect(a),
                    () -> "Rect " + idx + " " + a + " escapes " + container + " in " + context);
            for (int j = i + 1; j < items.size(); j++) {
                final int jdx = j;
                Rect b = items.get(j);
                assertFalse(
                        a.intersects(b),
                        () -> "Rect " + idx + " " + a + " overlaps " + jdx + " " + b + " in " + context);
            }
        }
    }
}
