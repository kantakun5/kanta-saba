package dev.fugu.companion.client.lounge;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.lounge.LoungeCardJuiceEngine.FlyingCard;
import dev.fugu.companion.client.lounge.LoungeCardJuiceEngine.FlyingChip;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.CardSlot;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.LauncherLayout;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.TableLayout;
import dev.fugu.companion.client.lounge.LoungeSnapshot.TableView;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LoungeCardLayoutAndJuiceTest {

    @Test
    void launcherLayoutHasNonOverlappingContainedRectsAcrossResolutionsAndGuiScales() {
        // 1280x720 (raw, scale 2: 640x360, scale 3: 426x240) and 854x480 (scale 2: 427x240, scale 3: 285x160)
        int[][] sizes = {{1280, 720}, {640, 360}, {427, 240}, {426, 240}, {285, 160}};
        for (int[] wh : sizes) {
            LauncherLayout layout = LoungeCardLayoutMath.computeLauncherLayout(wh[0], wh[1]);
            Rect panel = layout.panel();
            assertTrue(panel.w() <= LoungeCardLayoutMath.LAUNCHER_W);
            assertTrue(panel.h() <= LoungeCardLayoutMath.LAUNCHER_H);
            assertTrue(panel.containsRect(layout.header()));
            assertTrue(panel.containsRect(layout.tabBar()));
            assertTrue(panel.containsRect(layout.leftDeck()));
            assertTrue(panel.containsRect(layout.rightColumn()));
            assertTrue(panel.containsRect(layout.footer()));

            // Tabs must not overlap
            assertFalse(layout.tabPlay().intersects(layout.tabCustom()));
            assertFalse(layout.tabCustom().intersects(layout.tabStats()));
            assertFalse(layout.tabPlay().intersects(layout.tabStats()));

            // Header buttons must not overlap
            assertFalse(layout.balanceBadge().intersects(layout.classicButton()));
            assertFalse(layout.classicButton().intersects(layout.closeButton()));

            // Major regions must not overlap
            assertFalse(layout.header().intersects(layout.tabBar()));
            assertFalse(layout.tabBar().intersects(layout.leftDeck()));
            assertFalse(layout.leftDeck().intersects(layout.rightColumn()));
            assertFalse(layout.leftDeck().intersects(layout.footer()));
            assertFalse(layout.rightColumn().intersects(layout.footer()));
            assertFalse(layout.previewArea().intersects(layout.lobbyArea()));
            assertFalse(layout.lobbyArea().intersects(layout.primaryActionButton()));
            assertFalse(layout.primaryActionButton().intersects(layout.secondaryActionButton()));

            List<Rect> rows = layout.leftDeckRows(6);
            assertFalse(rows.isEmpty());
            for (int i = 0; i < rows.size(); i++) {
                assertTrue(layout.leftDeck().containsRect(rows.get(i)));
                if (i > 0) {
                    assertFalse(rows.get(i - 1).intersects(rows.get(i)));
                }
            }
        }
    }

    @Test
    void tableLayoutSeatsAndPanelsNeverOverlapAt1280x720And854x480Scales() {
        int[][] sizes = {{1280, 720}, {640, 360}, {427, 240}, {285, 160}};
        for (int[] wh : sizes) {
            for (int opponents = 1; opponents <= 5; opponents++) {
                final int oppCount = opponents;
                TableLayout layout =
                        LoungeCardLayoutMath.computeTableLayout(
                                wh[0], wh[1], opponents, 7, 2, Set.of(4));
                Rect panel = layout.panel();
                assertTrue(panel.w() <= LoungeCardLayoutMath.TABLE_W);
                assertTrue(panel.h() <= LoungeCardLayoutMath.TABLE_H);
                assertTrue(panel.containsRect(layout.header()));
                assertTrue(panel.containsRect(layout.tableFrame()));
                assertTrue(panel.containsRect(layout.handArea()));
                assertTrue(panel.containsRect(layout.actionBar()));

                assertFalse(layout.header().intersects(layout.tableFrame()));
                assertFalse(layout.tableFrame().intersects(layout.handArea()));
                assertFalse(layout.tableFrame().intersects(layout.actionBar()));
                assertFalse(layout.handArea().intersects(layout.actionBar()));
                assertFalse(layout.statusStrip().intersects(layout.classicButton()));
                assertFalse(layout.classicButton().intersects(layout.closeButton()));

                assertEquals(opponents, layout.opponentSeats().size());
                for (int i = 0; i < opponents; i++) {
                    Rect seat = layout.opponentSeats().get(i);
                    assertTrue(layout.feltArea().containsRect(seat));
                    assertFalse(seat.intersects(layout.centerFelt()));
                    for (int j = i + 1; j < opponents; j++) {
                        assertFalse(
                                seat.intersects(layout.opponentSeats().get(j)),
                                () -> "Seat overlap at " + wh[0] + "x" + wh[1] + " opp=" + oppCount);
                    }
                }

                assertTrue(layout.centerFelt().containsRect(layout.drawPileRect()));
                assertTrue(layout.centerFelt().containsRect(layout.discardPileRect()));
                assertTrue(layout.centerFelt().containsRect(layout.potArea()));
                assertTrue(layout.centerFelt().containsRect(layout.communityCardsArea()));
                assertTrue(layout.centerFelt().containsRect(layout.sevensBoardArea()));
                assertFalse(layout.drawPileRect().intersects(layout.discardPileRect()));
                assertFalse(layout.speedPileLeft().intersects(layout.speedPileRight()));

                // Hand cards remain contained in handArea even with hover & select lift
                for (CardSlot slot : layout.handCards()) {
                    assertTrue(layout.handArea().containsRect(slot.rect()));
                }
            }
        }
    }

    @Test
    void rightToLeftFanHitTestingSelectsTopmostCardAndAppliesHoverSelectLifts() {
        TableLayout layout =
                LoungeCardLayoutMath.computeTableLayout(640, 360, 3, 12, 5, Set.of(8));
        List<CardSlot> cards = layout.handCards();
        assertEquals(12, cards.size());

        CardSlot neutral = cards.get(4);
        CardSlot hovered = cards.get(5);
        CardSlot selected = cards.get(8);
        assertTrue(hovered.hovered());
        assertFalse(hovered.selected());
        assertTrue(selected.selected());
        assertEquals(LoungeCardLayoutMath.HOVER_LIFT_PX, neutral.y() - hovered.y(), 2);
        assertTrue(selected.y() < hovered.y());

        // Click in the overlap region of card 0 and card 1 -> topmost card (index 1) must win
        CardSlot c0 = cards.get(0);
        CardSlot c1 = cards.get(1);
        assertTrue(c0.rect().intersects(c1.rect()), "Expected overlapping fan with 12 cards");
        double overlapX = c1.x() + 1.0;
        double overlapY = Math.max(c0.y(), c1.y()) + 4.0;
        assertEquals(1, LoungeCardLayoutMath.hitTestHandCard(cards, overlapX, overlapY));
        assertEquals(-1, LoungeCardLayoutMath.hitTestHandCard(cards, 0, 0));
    }

    @Test
    void sixtyFourCardHandStaysInsideHandAreaAndBottomGapHitTestsWithoutFlicker() {
        int[][] sizes = {{1280, 720}, {640, 360}, {427, 240}, {426, 240}, {285, 160}};
        for (int[] wh : sizes) {
            TableLayout layout =
                    LoungeCardLayoutMath.computeTableLayout(wh[0], wh[1], 5, 64, 31, Set.of(0, 63));
            assertEquals(64, layout.handCards().size());
            for (CardSlot slot : layout.handCards()) {
                assertTrue(
                        layout.handArea().containsRect(slot.rect()),
                        () -> "64-card slot overflow at " + wh[0] + "x" + wh[1] + ": " + slot.rect());
            }
        }

        TableLayout baseLayout =
                LoungeCardLayoutMath.computeTableLayout(640, 360, 3, 10, -1, Set.of());
        CardSlot target = baseLayout.handCards().get(4);
        double bottomGapY = baseLayout.handArea().bottom() - 2.0;
        assertEquals(
                4,
                LoungeCardLayoutMath.hitTestHandCardInArea(
                        baseLayout.handCards(),
                        baseLayout.handArea(),
                        target.x() + 1.0,
                        bottomGapY));
    }

    @Test
    void actionBarRowsStayContainedEvenAt40PxHeight() {
        Rect compactBar = new Rect(300, 190, 96, 40);
        for (int rowCount = 1; rowCount <= 3; rowCount++) {
            List<Rect> rows = LoungeCardLayoutMath.computeActionBarRows(compactBar, rowCount);
            assertEquals(rowCount, rows.size());
            for (int i = 0; i < rows.size(); i++) {
                assertTrue(compactBar.containsRect(rows.get(i)));
                if (i > 0) {
                    assertFalse(rows.get(i - 1).intersects(rows.get(i)));
                }
            }
        }

        TableLayout compact285 = LoungeCardLayoutMath.computeTableLayout(285, 160, 5, 7, -1, Set.of());
        assertEquals(40, compact285.actionBar().h());
        for (Rect row : LoungeCardLayoutMath.computeActionBarRows(compact285.actionBar(), 3)) {
            assertTrue(compact285.actionBar().containsRect(row));
        }
        TableLayout compact426 = LoungeCardLayoutMath.computeTableLayout(426, 240, 5, 7, -1, Set.of());
        for (Rect row : LoungeCardLayoutMath.computeActionBarRows(compact426.actionBar(), 3)) {
            assertTrue(compact426.actionBar().containsRect(row));
        }
    }

    @Test
    void playCardEventUsesTopDiscardAtEndOfCenterCards() {
        LoungeCardJuiceEngine engine = new LoungeCardJuiceEngine(new Random(11L));
        TableView tv =
                new TableView(
                        "UNO", "PLAYING", 1, 1, 0, 0, 15, "G", 0, false, false, "", 40,
                        List.of("U:R3", "U:B7", "U:G9"), List.of(), List.of("U:G1"), List.of(0),
                        true, false, false, -1, false, -1, 0, 0L, 0L, 0L, 0L, 0,
                        "", false, false, false, false, false, false, List.of(), List.of(), "");
        LoungeSnapshot next =
                new LoungeSnapshot(
                        true, "TABLE", "inst-uno", "CARD_TABLE", "UNO", "GREEN", true, true,
                        0L, 0L, "PLAY", "U:G9", 5, "PLAY_CARD", null, tv);
        assertTrue(engine.onSnapshot(LoungeSnapshot.EMPTY, next, false));
        assertEquals(1, engine.flyingCards().size());
        assertEquals("U:G9", engine.flyingCards().get(0).cardCode());
    }

    @Test
    void juiceEngineAnimatesFlyingCardAndChipConvergenceAndCapsSparks() {
        LoungeCardJuiceEngine engine = new LoungeCardJuiceEngine(new Random(42L));
        engine.setAnchors(230f, 120f, 220f, 230f, 96f);

        engine.spawnFlyingCard("SA", 100f, 220f, 230f, 120f, 0.30f);
        engine.spawnFlyingChip(LoungeCardJuiceEngine.COLOR_GOLD, 120f, 210f, 230f, 96f, 0.30f);

        // Step 60fps frames to mid-flight
        for (int i = 0; i < 9; i++) {
            engine.tick(0.016f, false);
        }
        FlyingCard midCard = engine.flyingCards().get(0);
        FlyingChip midChip = engine.flyingChips().get(0);
        assertTrue(midCard.x() > 100f && midCard.x() < 230f);
        assertTrue(midCard.y() < 220f && midCard.y() > 120f);
        assertTrue(midChip.x() > 120f && midChip.x() < 230f);

        // Step remaining frames to completion
        for (int i = 0; i < 12; i++) {
            engine.tick(0.016f, false);
        }
        assertTrue(engine.flyingCards().isEmpty());
        assertTrue(engine.flyingChips().isEmpty());

        // Verify spark particle cap <= 64 even under repeated bursts
        for (int i = 0; i < 5; i++) {
            engine.spawnCelebrationSparks(230f, 120f, 40);
        }
        assertTrue(engine.sparks().size() <= LoungeCardJuiceEngine.MAX_SPARK_PARTICLES);
    }

    @Test
    void onSnapshotTriggersOnSeqAdvanceAndReduceMotionSuppressesParticles() {
        LoungeCardJuiceEngine engine = new LoungeCardJuiceEngine(new Random(7L));
        LoungeSnapshot s1 = snapshotWithEvent(1, "PLAY_CARD", "You が SA をプレイ");
        LoungeSnapshot s2 = snapshotWithEvent(2, "WIN", "大勝利！ +¥5,000");

        assertTrue(engine.onSnapshot(LoungeSnapshot.EMPTY, s1, false));
        assertFalse(engine.flyingCards().isEmpty());
        assertTrue(engine.isBannerActive());
        assertEquals("You が SA をプレイ", engine.bannerText());

        // Duplicate seq does not re-trigger
        assertFalse(engine.onSnapshot(s1, s1, false));

        assertTrue(engine.onSnapshot(s1, s2, false));
        assertFalse(engine.sparks().isEmpty());
        assertTrue(engine.sparks().size() <= LoungeCardJuiceEngine.MAX_SPARK_PARTICLES);

        // Banner expires cleanly after 2.4s
        for (int i = 0; i < 25; i++) {
            engine.tick(0.1f, false);
        }
        assertFalse(engine.isBannerActive());

        // Reduce motion clears/suppresses particles & flying items while keeping banner
        LoungeSnapshot s3 = snapshotWithEvent(3, "POKER_ALL_IN", "オールイン！");
        LoungeSnapshot s4 = snapshotWithEvent(4, "REVOLUTION", "革命発動！");
        assertTrue(engine.onSnapshot(s2, s3, true));
        assertTrue(engine.flyingChips().isEmpty());
        assertTrue(engine.sparks().isEmpty());
        assertTrue(engine.isBannerActive());

        assertTrue(engine.onSnapshot(s3, s4, true));
        assertTrue(engine.sparks().isEmpty());
        assertTrue(engine.flyingCards().isEmpty());
        assertEquals("革命発動！", engine.bannerText());
    }

    private static LoungeSnapshot snapshotWithEvent(int seq, String eventKind, String banner) {
        TableView tv =
                new TableView(
                        "POKER", "PLAYING", 1, 1, 0, 0, 15, "", 0, false, false, "", 40,
                        List.of("SA"), List.of(), List.of("SK", "SQ"), List.of(0, 1),
                        false, false, false, -1, false, -1, 0, 500L, 100L, 200L, 100L, 0,
                        "ワンペア", true, true, true, true, true, false, List.of(), List.of(), "");
        return new LoungeSnapshot(
                true, "TABLE", "inst-1", "POKER_TABLE", "ポーカー", "GREEN", true, true,
                10_000L, 100L, "PLAY", banner, seq, eventKind, null, tv);
    }
}
