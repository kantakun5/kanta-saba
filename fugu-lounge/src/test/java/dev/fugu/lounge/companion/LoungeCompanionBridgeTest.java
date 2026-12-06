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
import java.util.List;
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
        assertEquals("SHOWDOWN", showdownAlice.phase());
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
}
