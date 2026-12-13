package dev.fugu.lounge.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.cards.CardGameSession;
import dev.fugu.lounge.cards.CardGameSession.State;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.UnoCard;
import dev.fugu.lounge.cards.DaifugoEngine;
import dev.fugu.lounge.cards.OldMaidEngine;
import dev.fugu.lounge.cards.SevensEngine;
import dev.fugu.lounge.cards.SpeedEngine;
import dev.fugu.lounge.cards.TexasHoldemEngine;
import dev.fugu.lounge.cards.TexasHoldemEngine.HoldemConfig;
import dev.fugu.lounge.cards.UnoEngine;
import dev.fugu.lounge.companion.LoungeWireSnapshot.LauncherView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.SeatView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.StatRow;
import dev.fugu.lounge.companion.LoungeWireSnapshot.TableView;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoungeCompanionBridgeTest {

    private static InstallationRecord install(String id, LoungeType type) {
        return new InstallationRecord(
                id,
                type,
                UUID.randomUUID(),
                "world",
                10,
                64,
                20,
                Facing.SOUTH,
                FeltTheme.GREEN,
                true,
                1_000L,
                1_000L);
    }

    private static CardGameSession startedSession(
            String installId, LoungeType tableType, CardGameType gameType, UUID p1, UUID p2, UUID p3, long seed) {
        CardGameSession session = new CardGameSession(
                UUID.randomUUID(),
                install(installId, tableType),
                gameType,
                State.LOBBY,
                p1,
                "Alice",
                p3 == null ? 2 : 3,
                0L,
                false,
                BotDifficulty.NORMAL);
        assertTrue(session.addHumanSeat(p2, "Bob"));
        if (p3 != null) {
            assertTrue(session.addHumanSeat(p3, "Charlie"));
        }
        session.startEngines(new Random(seed), 10_000L);
        return session;
    }

    @Test
    void enforcesPrivateHandAntiCheatIsolationForUnoDaifugoOldMaidSevensAndSpeed() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID spectator = UUID.randomUUID();

        // 1. UNO
        CardGameSession unoSession = startedSession("ct-uno", LoungeType.CARD_TABLE, CardGameType.UNO, alice, bob, null, 11L);
        UnoEngine uno = unoSession.unoEngine();
        List<String> aliceUnoCodes = uno.hand(0).stream().map(UnoCard::code).toList();
        List<String> bobUnoCodes = uno.hand(1).stream().map(UnoCard::code).toList();
        assertNotEquals(aliceUnoCodes, bobUnoCodes);

        TableView unoAlice = LoungeCompanionBridge.buildTableViewForViewer(unoSession, alice, 10_500L);
        TableView unoBob = LoungeCompanionBridge.buildTableViewForViewer(unoSession, bob, 10_500L);
        TableView unoSpec = LoungeCompanionBridge.buildTableViewForViewer(unoSession, spectator, 10_500L);
        assertEquals(aliceUnoCodes, unoAlice.viewerHand());
        assertEquals(bobUnoCodes, unoBob.viewerHand());
        assertTrue(unoSpec.viewerHand().isEmpty());
        assertTrue(unoSpec.playableCardIndices().isEmpty());
        for (SeatView sv : unoAlice.seats()) {
            assertTrue(sv.revealedCards().isEmpty(), "UNO must never populate revealedCards");
        }

        // 2. Daifugo
        CardGameSession dfSession = startedSession("ct-df", LoungeType.CARD_TABLE, CardGameType.DAIFUGO, alice, bob, null, 22L);
        DaifugoEngine df = dfSession.daifugoEngine();
        List<String> aliceDfCodes = df.hand(0).stream().map(PlayingCard::code).toList();
        List<String> bobDfCodes = df.hand(1).stream().map(PlayingCard::code).toList();

        TableView dfAlice = LoungeCompanionBridge.buildTableViewForViewer(dfSession, alice, 10_500L);
        TableView dfBob = LoungeCompanionBridge.buildTableViewForViewer(dfSession, bob, 10_500L);
        TableView dfSpec = LoungeCompanionBridge.buildTableViewForViewer(dfSession, spectator, 10_500L);
        assertEquals(aliceDfCodes, dfAlice.viewerHand());
        assertEquals(bobDfCodes, dfBob.viewerHand());
        assertTrue(dfSpec.viewerHand().isEmpty());
        for (String card : bobDfCodes) {
            assertFalse(dfAlice.viewerHand().contains(card), "Alice must never see Bob's Daifugo card " + card);
        }
        for (SeatView sv : dfAlice.seats()) {
            assertTrue(sv.revealedCards().isEmpty());
        }

        // 3. Old Maid
        CardGameSession omSession = startedSession("ct-om", LoungeType.CARD_TABLE, CardGameType.OLD_MAID, alice, bob, null, 33L);
        OldMaidEngine om = omSession.oldMaidEngine();
        List<String> aliceOmCodes = om.hand(0).stream().map(PlayingCard::code).toList();
        List<String> bobOmCodes = om.hand(1).stream().map(PlayingCard::code).toList();

        TableView omAlice = LoungeCompanionBridge.buildTableViewForViewer(omSession, alice, 10_500L);
        TableView omBob = LoungeCompanionBridge.buildTableViewForViewer(omSession, bob, 10_500L);
        TableView omSpec = LoungeCompanionBridge.buildTableViewForViewer(omSession, spectator, 10_500L);
        assertEquals(aliceOmCodes, omAlice.viewerHand());
        assertEquals(bobOmCodes, omBob.viewerHand());
        assertTrue(omSpec.viewerHand().isEmpty());
        assertEquals(-1, omSpec.oldMaidPickTargetSeat());
        for (String card : bobOmCodes) {
            assertFalse(omAlice.viewerHand().contains(card), "Alice must never see Bob's Old Maid card " + card);
        }
        for (SeatView sv : omAlice.seats()) {
            assertTrue(sv.revealedCards().isEmpty());
        }

        // 4. Sevens & Speed round-trip checks
        CardGameSession svSession = startedSession("ct-sv", LoungeType.CARD_TABLE, CardGameType.SEVENS, alice, bob, null, 44L);
        SevensEngine sv = svSession.sevensEngine();
        TableView svAlice = LoungeCompanionBridge.buildTableViewForViewer(svSession, alice, 10_500L);
        assertEquals(sv.hand(0).stream().map(PlayingCard::code).toList(), svAlice.viewerHand());
        assertEquals(4, svAlice.sevensBoard().size());

        CardGameSession spSession = startedSession("ct-sp", LoungeType.CARD_TABLE, CardGameType.SPEED, alice, bob, null, 55L);
        SpeedEngine sp = spSession.speedEngine();
        TableView spAlice = LoungeCompanionBridge.buildTableViewForViewer(spSession, alice, 10_500L);
        assertEquals(sp.handSlots(0).stream().map(PlayingCard::code).toList(), spAlice.viewerHand());
        assertEquals(2, spAlice.centerCards().size());
    }

    @Test
    void enforcesPokerHoleCardPrivacyDuringBettingAndRevealsOnlyNonFoldedAtShowdown() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();
        UUID spectator = UUID.randomUUID();

        CardGameSession pokerSession = startedSession(
                "pt-1", LoungeType.POKER_TABLE, CardGameType.TEXAS_HOLDEM, alice, bob, charlie, 99L);
        TexasHoldemEngine th = pokerSession.holdemEngine();

        List<String> aliceHole = th.holeCards(0).stream().map(PlayingCard::code).toList();
        List<String> bobHole = th.holeCards(1).stream().map(PlayingCard::code).toList();
        List<String> charlieHole = th.holeCards(2).stream().map(PlayingCard::code).toList();
        assertEquals(2, aliceHole.size());
        assertEquals(2, bobHole.size());
        assertEquals(2, charlieHole.size());

        // During PRE_FLOP betting: each viewer sees ONLY own hole cards; revealedCards MUST be empty
        TableView preAlice = LoungeCompanionBridge.buildTableViewForViewer(pokerSession, alice, 10_500L);
        TableView preBob = LoungeCompanionBridge.buildTableViewForViewer(pokerSession, bob, 10_500L);
        TableView preSpec = LoungeCompanionBridge.buildTableViewForViewer(pokerSession, spectator, 10_500L);

        assertEquals(aliceHole, preAlice.viewerHand());
        assertEquals(bobHole, preBob.viewerHand());
        assertTrue(preSpec.viewerHand().isEmpty());
        for (SeatView sv : preAlice.seats()) {
            assertTrue(sv.revealedCards().isEmpty(), "No hole cards may be revealed before SHOWDOWN");
        }
        for (String c : bobHole) {
            assertFalse(preAlice.viewerHand().contains(c));
            assertFalse(preAlice.centerCards().contains(c));
        }

        // Play hand to SHOWDOWN where one seat (seat 0 Alice) folds, and seats 1 & 2 check/call down
        while (th.phase() == TexasHoldemEngine.Phase.BETTING) {
            int actor = th.currentSeat();
            if (actor == 0 && th.street() == TexasHoldemEngine.Street.PRE_FLOP) {
                th.fold(0);
            } else if (th.canCheck(actor)) {
                th.check(actor);
            } else {
                th.call(actor);
            }
        }
        assertEquals(TexasHoldemEngine.Street.SHOWDOWN, th.street());

        TableView showdownAlice = LoungeCompanionBridge.buildTableViewForViewer(pokerSession, alice, 11_000L);
        // Hand is complete with 2+ players alive, so the engine sits in HAND_OVER (cash-out
        // window); showdown hole cards must still be revealed below.
        assertEquals("HAND_OVER", showdownAlice.phase());
        assertEquals(5, showdownAlice.centerCards().size());

        SeatView seat0 = showdownAlice.seats().get(0); // Folded Alice
        SeatView seat1 = showdownAlice.seats().get(1); // Showdown Bob
        SeatView seat2 = showdownAlice.seats().get(2); // Showdown Charlie
        assertTrue(seat0.folded());
        assertTrue(seat0.revealedCards().isEmpty(), "Folded seat cards must stay hidden even at SHOWDOWN");
        assertEquals("", seat0.rankBadgeJp());
        assertEquals(bobHole, seat1.revealedCards());
        assertEquals(charlieHole, seat2.revealedCards());
        assertFalse(seat1.rankBadgeJp().isBlank());
        assertFalse(seat2.rankBadgeJp().isBlank());
    }

    @Test
    void roundTripsLauncherAndLiveEngineSnapshotsThroughWireCodec() {
        for (LoungeType type : LoungeType.values()) {
            LauncherView lv = new LauncherView(
                    type.name(),
                    4,
                    true,
                    2,
                    "NORMAL",
                    true,
                    false,
                    true,
                    10L,
                    1_000L,
                    "IDLE",
                    type.displayName() + " — 開始できます",
                    false,
                    true,
                    List.of("Alice"),
                    List.of(new StatRow("ビリヤード勝/戦", "3勝 / 5戦"), new StatRow("ポーカー優勝", "2勝")));
            LoungeWireSnapshot snap = new LoungeWireSnapshot(
                    true,
                    "LAUNCHER",
                    "inst-" + type.key(),
                    type.name(),
                    type.displayName(),
                    "GREEN",
                    true,
                    true,
                    150_000L,
                    500L,
                    "PLAY",
                    "準備完了",
                    1,
                    "OPEN",
                    lv,
                    null);
            byte[] encoded = LoungeWireCodec.encodeSnapshotS2C(snap);
            LoungeWireSnapshot decoded = LoungeWireCodec.decodeSnapshotS2C(encoded);
            assertEquals(snap, decoded);
        }

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        for (CardGameType gt : CardGameType.values()) {
            LoungeType tbl = gt.isPokerTable() ? LoungeType.POKER_TABLE : LoungeType.CARD_TABLE;
            CardGameSession session = startedSession("inst-" + gt.name(), tbl, gt, p1, p2, null, 77L);
            TableView tv = LoungeCompanionBridge.buildTableViewForViewer(session, p1, 12_000L);
            String screenKind = tbl == LoungeType.POKER_TABLE ? "POKER_TABLE" : "CARD_TABLE";
            LoungeWireSnapshot snap = new LoungeWireSnapshot(
                    true,
                    screenKind,
                    session.installId(),
                    tbl.name(),
                    tbl.displayName() + " — " + gt.displayNameJp(),
                    "NAVY",
                    true,
                    true,
                    25_000L,
                    0L,
                    "PLAY",
                    session.lastEvent(),
                    5,
                    "DEAL",
                    null,
                    tv);
            byte[] wire = LoungeWireCodec.encodeSnapshotS2C(snap);
            LoungeWireSnapshot decoded = LoungeWireCodec.decodeSnapshotS2C(wire);
            assertEquals(snap, decoded);
        }
    }

    @Test
    void pokerMatchOverSendsFinishedPhaseWhilePreservingShowdownCards() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        CardGameSession poker = startedSession(
                "pt-fin", LoungeType.POKER_TABLE, CardGameType.TEXAS_HOLDEM, alice, bob, null, 7L);
        TexasHoldemEngine th = poker.holdemEngine();
        th.allIn(0);
        th.call(1);
        assertEquals(TexasHoldemEngine.Street.SHOWDOWN, th.street());
        assertEquals(TexasHoldemEngine.Phase.MATCH_OVER, th.phase());

        TableView view = LoungeCompanionBridge.buildTableViewForViewer(poker, alice, 15_000L);
        assertEquals("FINISHED", view.phase(), "MATCH_OVER must send phase=FINISHED even at SHOWDOWN");
        assertFalse(view.seats().get(0).revealedCards().isEmpty(), "Showdown hole cards must still render");
        assertFalse(view.seats().get(1).revealedCards().isEmpty(), "Showdown hole cards must still render");
    }

    @Test
    void nonTurnUnoViewerReceivesPickWildColorAndForfeitedViewerGetsEmptyHand() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        CardGameSession unoSession = startedSession(
                "ct-wild", LoungeType.CARD_TABLE, CardGameType.UNO, alice, bob, null, 11L);
        UnoEngine uno = unoSession.unoEngine();

        // Advance until active seat holds a wild card and plays it
        int guard = 0;
        while (uno.phase() == UnoEngine.Phase.PLAYING && guard++ < 80) {
            int actor = uno.currentSeat();
            List<UnoCard> hand = uno.hand(actor);
            int wildIdx = -1;
            for (int idx : uno.legalCardIndices(actor)) {
                UnoCard c = hand.get(idx);
                if (c.code().equals("U:WWD") || c.code().equals("U:WW4")) {
                    wildIdx = idx;
                    break;
                }
            }
            if (wildIdx >= 0 && hand.size() > 1) {
                uno.playCard(actor, wildIdx);
                break;
            }
            uno.drawCard(actor);
        }
        assertEquals(UnoEngine.Phase.PICK_WILD_COLOR, uno.phase());

        int turnSeat = uno.currentSeat();
        UUID nonTurnViewer = turnSeat == 0 ? bob : alice;
        TableView nonTurnView = LoungeCompanionBridge.buildTableViewForViewer(unoSession, nonTurnViewer, 15_000L);
        assertEquals("PICK_WILD_COLOR", nonTurnView.phase());

        // Forfeited viewer must never receive private hand or action buttons
        unoSession.markForfeited(0);
        TableView forfeitedView = LoungeCompanionBridge.buildTableViewForViewer(unoSession, alice, 15_000L);
        assertTrue(forfeitedView.viewerHand().isEmpty());
        assertTrue(forfeitedView.playableCardIndices().isEmpty());
        assertFalse(forfeitedView.canDraw());
    }

    @Test
    void pokerHandOverSendsHandOverPhaseWhilePreservingShowdownCards() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();

        CardGameSession pokerSession = startedSession(
                "pt-over", LoungeType.POKER_TABLE, CardGameType.TEXAS_HOLDEM, alice, bob, charlie, 4242L);
        TexasHoldemEngine th = pokerSession.holdemEngine();
        List<String> bobHole = th.holeCards(1).stream().map(PlayingCard::code).toList();
        List<String> charlieHole = th.holeCards(2).stream().map(PlayingCard::code).toList();

        while (th.phase() == TexasHoldemEngine.Phase.BETTING) {
            int actor = th.currentSeat();
            if (actor == 0 && th.street() == TexasHoldemEngine.Street.PRE_FLOP) {
                th.fold(0);
            } else if (th.canCheck(actor)) {
                th.check(actor);
            } else {
                th.call(actor);
            }
        }
        assertEquals(TexasHoldemEngine.Phase.HAND_OVER, th.phase());

        TableView view = LoungeCompanionBridge.buildTableViewForViewer(pokerSession, alice, 20_000L);
        assertEquals("HAND_OVER", view.phase(), "HAND_OVER must be sent literally for the cash-out UI");
        assertTrue(view.seats().get(0).folded());
        assertTrue(view.seats().get(0).revealedCards().isEmpty(), "Folded seat stays hidden");
        assertEquals(bobHole, view.seats().get(1).revealedCards(),
                "Showdown cards stay revealed during HAND_OVER");
        assertEquals(charlieHole, view.seats().get(2).revealedCards(),
                "Showdown cards stay revealed during HAND_OVER");
    }

    @Test
    void statRowsIncludeBlackjackCoinTossAndChinchiro() {
        StatsRecord sample = new StatsRecord(
                UUID.randomUUID(), "Tester",
                1, 2, 3, 4, 5,
                6, 7, 8, 9, 10,
                11L, 1000L,
                1, 2, 3, 4, 5,
                6, 7,
                8, 9L,
                10, 11, 12L, 13L,
                21, 22, 23, 24L,
                31, 32, 33L,
                41, 42, 43L,
                51, 52, 53L, 54L);
        List<StatRow> rows = LoungeCompanionBridge.buildStatRows(sample);
        assertTrue(rows.stream().anyMatch(r -> r.label().contains("ブラックジャック")
                && r.value().contains("22")), rows.toString());
        assertTrue(rows.stream().anyMatch(r -> r.label().contains("コイントス")
                && r.value().contains("32")), rows.toString());
        assertTrue(rows.stream().anyMatch(r -> r.label().contains("チンチロ")
                && r.value().contains("42")), rows.toString());

        List<StatRow> empty = LoungeCompanionBridge.buildStatRows(null);
        assertTrue(empty.stream().anyMatch(r -> r.label().contains("ブラックジャック")), empty.toString());
        assertTrue(empty.stream().anyMatch(r -> r.label().contains("コイントス")), empty.toString());
        assertTrue(empty.stream().anyMatch(r -> r.label().contains("チンチロ")), empty.toString());
    }

    @Test
    void closeGenerationGateAppliesOnlyToCurrentGeneration() {
        // P4 [P1-2] baseline semantics: open@10, same-screen push@11, CLOSE(10) is accepted
        // (tolerates the 1-RTT race); a delayed CLOSE(11) after reopen@12 is rejected.
        assertTrue(LoungeCompanionBridge.shouldApplyCloseGeneration(10L, 10L));
        assertTrue(LoungeCompanionBridge.shouldApplyCloseGeneration(11L, 10L));
        assertTrue(LoungeCompanionBridge.shouldApplyCloseGeneration(12L, 10L));
        assertFalse(LoungeCompanionBridge.shouldApplyCloseGeneration(11L, 12L),
                "delayed CLOSE from the previous screen must be ignored");
        assertFalse(LoungeCompanionBridge.shouldApplyCloseGeneration(9L, 10L));
        // No screen opened yet: baseline 0, generation-0 legacy CLOSE applies.
        assertTrue(LoungeCompanionBridge.shouldApplyCloseGeneration(0L, 0L));
        assertFalse(LoungeCompanionBridge.shouldApplyCloseGeneration(0L, 5L));
    }

    /**
     * Simulates the bridge's per-player seq counter and open-baseline bookkeeping using the same
     * pure decision helpers as {@code pushLauncherSnapshot} / {@code pushTableSnapshot} /
     * {@code noteUiScreenPush}.
     */
    private static final class UiGenerationSim {
        private int seqCounter;
        private LoungeCompanionBridge.UiBase base;
        private int subscribeCalls;

        int push(String installId, String kind, String eventKind, boolean bumpSeq) {
            boolean screenOpened = LoungeCompanionBridge.isUiScreenOpenEvent(eventKind);
            boolean newScreen = LoungeCompanionBridge.isNewUiScreen(base, installId, kind);
            if (LoungeCompanionBridge.requiresUiGenerationBump(bumpSeq, screenOpened, newScreen)) {
                seqCounter++;
            }
            int seq = seqCounter;
            boolean sameScreen = base != null && !newScreen;
            if (LoungeCompanionBridge.shouldAdvanceUiBase(sameScreen, screenOpened)) {
                base = new LoungeCompanionBridge.UiBase(installId, kind, seq);
                if (!sameScreen) {
                    subscribeCalls++;
                }
            }
            return seq;
        }

        void closeSubscription() {
            base = null;
        }

        boolean applyClose(long generation) {
            long baseGeneration = base == null ? 0L : base.baseSeq();
            return LoungeCompanionBridge.shouldApplyCloseGeneration(generation, baseGeneration);
        }

        long baseSeq() {
            return base == null ? 0L : base.baseSeq();
        }
    }

    @Test
    void launcherReopenAdvancesBaselineAndRejectsDelayedCloseFromPreviousOpen() {
        UiGenerationSim sim = new UiGenerationSim();

        // First launcher open (bumpSeq=false path): seq must still advance to >= 1.
        int firstSeq = sim.push("inst-1", "LAUNCHER", "OPEN", false);
        assertTrue(firstSeq >= 1, "first open seq must be >= 1, was " + firstSeq);
        assertEquals(firstSeq, sim.baseSeq());

        assertTrue(sim.applyClose(firstSeq));
        sim.closeSubscription();

        // Reopen the same launcher: baseline advances beyond the first open's seq.
        int secondSeq = sim.push("inst-1", "LAUNCHER", "OPEN", false);
        assertTrue(secondSeq > firstSeq, "reopen seq must advance: " + firstSeq + " -> " + secondSeq);
        assertEquals(secondSeq, sim.baseSeq());

        assertFalse(sim.applyClose(firstSeq),
                "delayed CLOSE from the previous open must be rejected");
        assertTrue(sim.applyClose(secondSeq));
    }

    @Test
    void tableToLauncherSwitchAdvancesBaselineAndRejectsDelayedTableClose() {
        UiGenerationSim sim = new UiGenerationSim();

        int tableOpenSeq = sim.push("inst-1", "CARD_TABLE", "OPEN", true);
        int tablePushSeq = sim.push("inst-1", "CARD_TABLE", "LOBBY_UPDATE", true);
        assertEquals(tableOpenSeq, sim.baseSeq(), "same-screen re-push must not move the baseline");

        // TABLE -> LAUNCHER switch on the same install uses bumpSeq=false in production;
        // the kind switch alone must advance both seq and baseline.
        int launcherSeq = sim.push("inst-1", "LAUNCHER", "LOBBY_UPDATE", false);
        assertTrue(launcherSeq > tablePushSeq,
                "switch seq must advance: " + tablePushSeq + " -> " + launcherSeq);
        assertEquals(launcherSeq, sim.baseSeq());

        assertFalse(sim.applyClose(tablePushSeq),
                "delayed CLOSE from the previous TABLE screen must be rejected");
        assertFalse(sim.applyClose(tableOpenSeq));
        assertTrue(sim.applyClose(launcherSeq));
    }

    @Test
    void explicitReopenOfSameScreenAdvancesBaselineWithoutResubscribing() {
        UiGenerationSim sim = new UiGenerationSim();

        int openSeq = sim.push("inst-1", "LAUNCHER", "OPEN", false);
        assertEquals(1, sim.subscribeCalls);

        // Plain same-screen re-push (bumpSeq=false): seq and baseline stay put.
        int repushSeq = sim.push("inst-1", "LAUNCHER", "", false);
        assertEquals(openSeq, repushSeq);
        assertEquals(openSeq, sim.baseSeq());

        // Explicit OPEN of the already-open screen (baseline still present): seq + baseline
        // advance, but the existing UI subscription is not re-registered.
        int reopenSeq = sim.push("inst-1", "LAUNCHER", "OPEN", false);
        assertTrue(reopenSeq > openSeq);
        assertEquals(reopenSeq, sim.baseSeq());
        assertEquals(1, sim.subscribeCalls,
                "same-screen reopen must not duplicate the UI subscription");

        assertFalse(sim.applyClose(openSeq),
                "CLOSE issued before the reopen must be rejected");
        assertTrue(sim.applyClose(reopenSeq));
    }

    @Test
    void playingTablePushContractHonoursDismissedMatch() {
        // Locally dismissed match: seated viewer gets NO re-push (bot/opponent turns must not
        // resurrect the closed table UI); seat + reservation stay server-side regardless.
        assertFalse(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(0, false, false, "LAUNCHER", true));
        assertFalse(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(2, false, false, null, true));
        assertFalse(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(-1, false, false, null, true));

        // New match / explicit reopen (dismissal cleared or different match): seated viewer pushes.
        assertTrue(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(0, false, false, "LAUNCHER", false));
        assertTrue(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(2, false, false, null, false));

        // Already displaying the table: updates always push (even mid-dismissal guard inputs).
        assertTrue(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(0, false, true, "TABLE", true));
        assertTrue(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(-1, false, true, "TABLE", false));

        // Forfeited viewers and non-seated viewers without the table open never push.
        assertFalse(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(0, true, true, "LAUNCHER", false));
        assertFalse(LoungeCompanionBridge.shouldPushPlayingTableSnapshot(-1, false, false, null, false));
    }

    @Test
    void dismissedTableUiClearsOnlyForMatchingInstallOrMatch() {
        UUID matchA = UUID.randomUUID();
        UUID matchB = UUID.randomUUID();
        LoungeCompanionBridge.DismissedTableUi dismissedA =
                new LoungeCompanionBridge.DismissedTableUi("inst-1", matchA);

        // Opening/closing another table (inst-2 / matchB) must keep table A's suppression.
        assertFalse(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, "inst-2", null));
        assertFalse(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, "inst-2", matchB));
        assertFalse(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, null, null));
        assertFalse(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, "", null));
        assertFalse(LoungeCompanionBridge.shouldClearDismissedTableUi(null, "inst-1", matchA));

        // Explicit reopen of the same install, or the dismissed match ending, clears it.
        assertTrue(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, "inst-1", null));
        assertTrue(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, null, matchA));
        assertTrue(LoungeCompanionBridge.shouldClearDismissedTableUi(dismissedA, "inst-1", matchA));

        // Map-level simulation of the production computeIfPresent clear path.
        Map<UUID, LoungeCompanionBridge.DismissedTableUi> byPlayer = new HashMap<>();
        UUID player = UUID.randomUUID();
        byPlayer.put(player, dismissedA);
        byPlayer.computeIfPresent(
                player,
                (ignored, dismissed) ->
                        LoungeCompanionBridge.shouldClearDismissedTableUi(dismissed, "inst-2", null)
                                ? null
                                : dismissed);
        assertEquals(dismissedA, byPlayer.get(player),
                "operating table B must retain table A's dismissal");
        byPlayer.computeIfPresent(
                player,
                (ignored, dismissed) ->
                        LoungeCompanionBridge.shouldClearDismissedTableUi(dismissed, "inst-1", null)
                                ? null
                                : dismissed);
        assertFalse(byPlayer.containsKey(player),
                "explicit reopen of table A clears its dismissal");
    }

    @Test
    void maxPlayersCapAndPokerBlindBuyInValidationMatchFurnitureLimits() {
        assertEquals(2, LoungeCompanionBridge.maxPlayersCap(LoungeType.BILLIARDS, "EIGHT_BALL"));
        assertEquals(2, LoungeCompanionBridge.maxPlayersCap(LoungeType.CARD_TABLE, "SPEED"));
        assertEquals(4, LoungeCompanionBridge.maxPlayersCap(LoungeType.DARTS, "X01_501_DO"));
        assertEquals(6, LoungeCompanionBridge.maxPlayersCap(LoungeType.CARD_TABLE, "UNO"));
        assertEquals(6, LoungeCompanionBridge.maxPlayersCap(LoungeType.POKER_TABLE, "TEXAS_HOLDEM"));

        assertEquals(new HoldemConfig(10L, 20L, 1_000L), LoungeCompanionBridge.buildHoldemConfig(999L, 50L));
        assertEquals(new HoldemConfig(50L, 100L, 1_000L), LoungeCompanionBridge.buildHoldemConfig(50L, 1_000L));
        assertEquals(new HoldemConfig(250L, 500L, 5_000L), LoungeCompanionBridge.buildHoldemConfig(250L, 1_000L));
        assertEquals(new HoldemConfig(250L, 500L, 10_000L), LoungeCompanionBridge.buildHoldemConfig(250L, 99_999L));
    }

    @Test
    void sameWorldAndDismissalRecordDecisionsAreStrict() {
        assertTrue(LoungeCompanionBridge.isSameWorld("world", "world"));
        assertFalse(LoungeCompanionBridge.isSameWorld("world_nether", "world"));
        assertFalse(LoungeCompanionBridge.isSameWorld(null, "world"));
        assertFalse(LoungeCompanionBridge.isSameWorld("world", null));
        assertFalse(LoungeCompanionBridge.isSameWorld(null, null));

        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID spectator = UUID.randomUUID();
        CardGameSession playing = startedSession("ct-dm", LoungeType.CARD_TABLE, CardGameType.UNO, alice, bob, null, 77L);
        assertTrue(LoungeCompanionBridge.shouldRecordDismissal(playing, alice),
                "seated non-forfeited viewer records a dismissal");
        assertFalse(LoungeCompanionBridge.shouldRecordDismissal(playing, spectator),
                "non-seated spectator close must not overwrite dismissal records");
        playing.markForfeited(0);
        assertFalse(LoungeCompanionBridge.shouldRecordDismissal(playing, alice),
                "forfeited viewer records no dismissal");

        CardGameSession lobby = new CardGameSession(
                UUID.randomUUID(), install("ct-dm-lobby", LoungeType.CARD_TABLE), CardGameType.UNO,
                State.LOBBY, alice, "Alice", 2, 0L, false, BotDifficulty.NORMAL);
        assertFalse(LoungeCompanionBridge.shouldRecordDismissal(lobby, alice),
                "non-playing sessions record no dismissal");
        assertFalse(LoungeCompanionBridge.shouldRecordDismissal(null, alice));
    }

    @Test
    void worldChangeClosesTableUiAndSuppressesRepopUntilExplicitReopen(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        dev.fugu.lounge.economy.LoungeEconomy.Ledger stubLedger =
                new dev.fugu.lounge.economy.LoungeEconomy.Ledger() {
                    @Override
                    public java.util.concurrent.CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                        return java.util.concurrent.CompletableFuture.completedFuture(5_000_000L);
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> sinkCharge(
                            UUID opId, String step, UUID player, long minor) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> sourceRefund(
                            UUID opId, String step, UUID player, long minor) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> holdFunds(
                            UUID opId, String step, UUID from, UUID to, long minor) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                dev.fugu.lounge.economy.LoungeEconomy.Pay.good("h-1"));
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> captureHold(
                            UUID opId, String step, String holdOperationId) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> releaseHold(
                            UUID opId, String step, String holdOperationId) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
                    }
                };

        org.bukkit.World world = stubWorldForTest("world");
        org.bukkit.World nether = stubWorldForTest("world_nether");
        java.util.concurrent.atomic.AtomicReference<org.bukkit.Location> locRef =
                new java.util.concurrent.atomic.AtomicReference<>(
                        new org.bukkit.Location(world, 10.5, 65.0, 22.0));
        java.util.List<byte[]> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.bukkit.entity.Player alicePlayer = stubPlayerForTest(alice, "Alice", locRef, sent);

        try (dev.fugu.lounge.db.LoungeDatabase db =
                new dev.fugu.lounge.db.LoungeDatabase(tempDir.resolve("bridge-world.db"), 0)) {
            db.completeStartupRecovery();
            dev.fugu.lounge.economy.WagerEscrowCoordinator escrow =
                    new dev.fugu.lounge.economy.WagerEscrowCoordinator(stubLedger, db);
            dev.fugu.lounge.cards.CardGameManager cardMgr = new dev.fugu.lounge.cards.CardGameManager(
                    null, dev.fugu.lounge.core.LoungeConfig.defaults(), db, escrow, new Random(5L));
            InstallationRecord rec = install("ct-world", LoungeType.CARD_TABLE);

            assertTrue(cardMgr.openLobby(rec, alice, "Alice", CardGameType.UNO, 2, 0L, false, BotDifficulty.NORMAL));
            assertTrue(cardMgr.joinLobby("ct-world", bob, "Bob"));
            CardGameSession session = cardMgr.sessionForInstall("ct-world").orElseThrow();
            assertEquals(State.PLAYING, session.state());

            LoungeCompanionBridge bridge = new LoungeCompanionBridge(cardMgr);
            assertTrue(bridge.openForPlayer(alicePlayer, rec));
            assertEquals(1, sent.size());
            assertTrue(LoungeWireCodec.decodeSnapshotS2C(sent.get(0)).open());

            // (a) Positive control: a same-world push really sends an update.
            bridge.pushTableSnapshotIfOpenOrSeated(alicePlayer, "ct-world");
            assertEquals(2, sent.size(), "same-world push must actually send");
            assertTrue(LoungeWireCodec.decodeSnapshotS2C(sent.get(1)).open());

            // (b1) Dimension move while still open: the push gate closes the
            // subscription and never sends open=true in the other world.
            locRef.set(new org.bukkit.Location(nether, 10.5, 65.0, 22.0));
            bridge.pushTableSnapshotIfOpenOrSeated(alicePlayer, "ct-world");
            assertEquals(3, sent.size());
            assertFalse(LoungeWireCodec.decodeSnapshotS2C(sent.get(2)).open(),
                    "cross-world push must close, never open=true");
            assertEquals(State.PLAYING, session.state());
            assertFalse(session.isForfeited(0), "seat must survive the dimension move");

            // (b2) World-change handler afterwards: dismissal is still recorded
            // (seat preserved server-side) and nothing extra is sent.
            bridge.handlePlayerChangedWorld(alicePlayer);
            assertEquals(3, sent.size());

            // (c) Back in the table's world: dismissal still suppresses re-pop...
            locRef.set(new org.bukkit.Location(world, 10.5, 65.0, 22.0));
            bridge.pushTableSnapshotIfOpenOrSeated(alicePlayer, "ct-world");
            assertEquals(3, sent.size(), "dismissed match stays suppressed until explicit reopen");

            // ...until an explicit reopen, after which pushes flow again.
            assertTrue(bridge.openForPlayer(alicePlayer, rec));
            assertEquals(4, sent.size());
            assertTrue(LoungeWireCodec.decodeSnapshotS2C(sent.get(3)).open());
            bridge.pushTableSnapshotIfOpenOrSeated(alicePlayer, "ct-world");
            assertEquals(5, sent.size(), "pushes flow again after explicit reopen");
            assertTrue(LoungeWireCodec.decodeSnapshotS2C(sent.get(4)).open());
        }
    }

    private static org.bukkit.World stubWorldForTest(String name) {
        return (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.World.class.getClassLoader(),
                new Class<?>[] {org.bukkit.World.class},
                (w, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args != null && args.length == 1 && w == args[0];
                    case "hashCode" -> name.hashCode();
                    case "toString" -> "StubWorld[" + name + "]";
                    default -> null;
                });
    }

    private static org.bukkit.entity.Player stubPlayerForTest(
            UUID playerId,
            String name,
            java.util.concurrent.atomic.AtomicReference<org.bukkit.Location> locRef,
            java.util.List<byte[]> sent) {
        return (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[] {org.bukkit.entity.Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getGameMode" -> org.bukkit.GameMode.SURVIVAL;
                    case "getLocation", "getEyeLocation" -> locRef.get();
                    case "getWorld" -> locRef.get().getWorld();
                    case "getListeningPluginChannels" -> java.util.Set.of(LoungeWireCodec.S2C_CHANNEL);
                    case "hasPermission" -> false;
                    case "sendPluginMessage" -> {
                        if (args != null && args.length == 3 && args[2] instanceof byte[] payload) {
                            sent.add(payload);
                        }
                        yield null;
                    }
                    case "equals" -> args != null && args.length == 1 && p == args[0];
                    case "hashCode" -> playerId.hashCode();
                    case "toString" -> "StubPlayer[" + name + "]";
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) {
                            yield false;
                        }
                        if (rt == int.class) {
                            yield 0;
                        }
                        if (rt == long.class) {
                            yield 0L;
                        }
                        if (rt == double.class) {
                            yield 0.0;
                        }
                        if (rt == float.class) {
                            yield 0.0f;
                        }
                        yield null;
                    }
                });
    }
}
