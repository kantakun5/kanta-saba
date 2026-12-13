package dev.fugu.lounge.cards;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.Rank;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class OldMaidSevensSpeedTest {

    @Test
    void oldMaidDropsPairsLeavesSingleJokerLoserAndFinishesForBots() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("A", BotDifficulty.NORMAL),
                SeatPlayer.bot("B", BotDifficulty.NORMAL),
                SeatPlayer.bot("C", BotDifficulty.NORMAL),
                SeatPlayer.bot("D", BotDifficulty.NORMAL));
        for (long seed = 1; seed <= 10; seed++) {
            Random rng = new Random(seed);
            OldMaidEngine engine = new OldMaidEngine(seats, rng);
            int totalCards = 0;
            int jokers = 0;
            for (int i = 0; i < 4; i++) {
                totalCards += engine.handSize(i);
                for (PlayingCard c : engine.hand(i)) {
                    if (c.isJoker()) jokers++;
                }
            }
            assertEquals(1, jokers);
            assertTrue(totalCards >= 1);

            int steps = 0;
            while (!engine.isFinished() && steps < 1000) {
                engine.stepBot(engine.currentSeat(), rng);
                steps++;
            }
            assertTrue(engine.isFinished());
            assertEquals(4, engine.finishOrder().size());
            int loser = engine.loserSeat();
            assertEquals("ビリ(ババ)", engine.rankLabel(loser));
            assertEquals(List.of(PlayingCard.redJoker()), engine.hand(loser));
        }
    }

    @Test
    void sevensPassLimitBurstsAndPlacesRemainingCardsWithoutDeadlock() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        // P0 has S5, S9, H2 (cannot play initially); P1 has S6, S8; P2 has HA, HK, C6, C8
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("S9"), PlayingCard.parse("H2")),
                List.of(PlayingCard.parse("S6"), PlayingCard.parse("S8"), PlayingCard.parse("C5")),
                List.of(PlayingCard.parse("C6"), PlayingCard.parse("C8"), PlayingCard.parse("D6")));
        SevensEngine engine = new SevensEngine(seats, hands, 0);
        assertEquals(7, engine.minRank(Suit.SPADE));
        assertEquals(7, engine.maxRank(Suit.SPADE));
        assertTrue(engine.legalCardIndices(0).isEmpty());

        // P0 uses 3 passes (turns cycle via P1 & P2 playing or passing)
        assertFalse(engine.pass(0)); // pass 1 (2 left)
        assertEquals(2, engine.passesRemaining(0));
        engine.playCard(1, engine.legalCardIndices(1).get(0)); // P1 plays S6
        engine.playCard(2, engine.legalCardIndices(2).get(0)); // P2 plays C6

        // Note: now P0 CAN play S5, so let's instead test pass until burst directly on a forced-pass player (H2 only)
        List<List<PlayingCard>> burstHands = List.of(
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("H2")),
                List.of(PlayingCard.parse("S6"), PlayingCard.parse("D8"), PlayingCard.parse("C8"), PlayingCard.parse("C9")),
                List.of(PlayingCard.parse("D6"), PlayingCard.parse("H8"), PlayingCard.parse("H9"), PlayingCard.parse("H3")));
        SevensEngine burstEngine = new SevensEngine(seats, burstHands, 0);
        assertFalse(burstEngine.pass(0)); // 1
        burstEngine.playCard(1, burstEngine.hand(1).indexOf(PlayingCard.parse("D8")));
        burstEngine.playCard(2, burstEngine.hand(2).indexOf(PlayingCard.parse("D6")));
        assertFalse(burstEngine.pass(0)); // 2
        burstEngine.playCard(1, burstEngine.hand(1).indexOf(PlayingCard.parse("C8")));
        burstEngine.playCard(2, burstEngine.hand(2).indexOf(PlayingCard.parse("H8")));
        assertFalse(burstEngine.pass(0)); // 3 (0 left)
        assertEquals(0, burstEngine.passesRemaining(0));
        burstEngine.playCard(1, burstEngine.hand(1).indexOf(PlayingCard.parse("C9")));
        burstEngine.playCard(2, burstEngine.hand(2).indexOf(PlayingCard.parse("H9")));

        // 4th pass -> BURST! S5 & H2 placed on board!
        assertTrue(burstEngine.pass(0));
        assertTrue(burstEngine.isBursted(0));
        assertTrue(burstEngine.isOnBoard(Suit.SPADE, 5));
        assertTrue(burstEngine.isOnBoard(Suit.HEART, 2));
        assertEquals(0, burstEngine.handSize(0));

        // Now P1 plays S6 -> Spade minRank immediately bridges past S5 down to 5!
        int s6Idx = burstEngine.hand(1).indexOf(PlayingCard.parse("S6"));
        burstEngine.playCard(1, s6Idx);
        assertEquals(5, burstEngine.minRank(Suit.SPADE));
    }

    @Test
    void sevensFullBotGamesNeverDeadlock() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("B0", BotDifficulty.EASY),
                SeatPlayer.bot("B1", BotDifficulty.NORMAL),
                SeatPlayer.bot("B2", BotDifficulty.HARD),
                SeatPlayer.bot("B3", BotDifficulty.NORMAL));
        for (long seed = 1; seed <= 10; seed++) {
            Random rng = new Random(seed);
            SevensEngine engine = new SevensEngine(seats, rng);
            int steps = 0;
            while (!engine.isFinished() && steps < 500) {
                engine.stepBot(engine.currentSeat(), rng);
                steps++;
            }
            assertTrue(engine.isFinished(), "Seed " + seed + " failed to finish");
            assertEquals(4, engine.rankings().size());
        }
    }

    @Test
    void speedWrapAroundAceKingAndFlipAndBotMatchWork() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("FastBot", BotDifficulty.HARD),
                SeatPlayer.bot("SlowBot", BotDifficulty.EASY));
        // Verify A-K and A-2 wrap
        assertTrue(SpeedEngine.isRankAdjacent(PlayingCard.parse("SA"), PlayingCard.parse("HK")));
        assertTrue(SpeedEngine.isRankAdjacent(PlayingCard.parse("SA"), PlayingCard.parse("C2")));
        assertFalse(SpeedEngine.isRankAdjacent(PlayingCard.parse("S2"), PlayingCard.parse("SK")));

        // Deterministic flip & refill test
        PlayingCard[][] slots = {
            {PlayingCard.parse("SA"), PlayingCard.parse("S9"), PlayingCard.parse("S9"), PlayingCard.parse("S9")},
            {PlayingCard.parse("H5"), PlayingCard.parse("H5"), PlayingCard.parse("H5"), PlayingCard.parse("H5")}
        };
        SpeedEngine custom = new SpeedEngine(
                seats,
                slots,
                List.of(PlayingCard.parse("D2")),
                List.of(PlayingCard.parse("D3")),
                PlayingCard.parse("SK"),
                PlayingCard.parse("H8"),
                List.of(PlayingCard.parse("C4")),
                List.of(PlayingCard.parse("C7")),
                new Random(1L));
        // SA plays onto SK (wrap!) and refills from personal deck (D2)
        assertTrue(custom.playCard(0, 0, 0));
        assertEquals(PlayingCard.parse("SA"), custom.centerTop(0));
        assertEquals(PlayingCard.parse("D2"), custom.handSlot(0, 0));
        // Flip when both ready
        assertFalse(custom.requestFlip(0));
        assertTrue(custom.requestFlip(1));
        assertEquals(PlayingCard.parse("C4"), custom.centerTop(0));
        assertEquals(PlayingCard.parse("C7"), custom.centerTop(1));

        // Full bot vs bot real-time simulation
        Random rng = new Random(99L);
        SpeedEngine match = new SpeedEngine(seats, rng);
        assertEquals(21, match.remainingCards(0));
        assertEquals(21, match.remainingCards(1));
        assertEquals(4, match.sideStackSize(0));
        assertEquals(4, match.sideStackSize(1));
        long now = 1000L;
        int ticks = 0;
        while (!match.isFinished() && ticks < 2000) {
            match.tickBot(rng, now);
            now += 300L;
            ticks++;
        }
        assertTrue(match.isFinished());
        assertEquals(0, match.remainingCards(match.winnerSeat()));
    }

    @Test
    void oldMaidForfeitDistributesCardsKeepsJokerAndEndsAtOneSurvivor() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("A", BotDifficulty.NORMAL),
                SeatPlayer.bot("B", BotDifficulty.NORMAL),
                SeatPlayer.bot("C", BotDifficulty.NORMAL),
                SeatPlayer.bot("D", BotDifficulty.NORMAL));
        OldMaidEngine engine = new OldMaidEngine(seats, new Random(42L));
        int victim = engine.currentSeat();
        assertTrue(engine.eliminateOrForfeitSeat(victim));
        assertTrue(engine.isSeatForfeited(victim));
        assertEquals(0, engine.handSize(victim));
        assertFalse(engine.isSeatForfeited(engine.currentSeat()), "turn must rest on an active seat");
        long jokers = 0;
        for (int i = 0; i < 4; i++) {
            for (PlayingCard c : engine.hand(i)) {
                if (c.isJoker()) jokers++;
            }
        }
        assertEquals(1, jokers, "joker must never disappear on forfeit distribution");

        // Eliminate everyone but one survivor -> game finishes, joker stays with the loser
        int guard = 0;
        while (!engine.isFinished() && guard++ < 10) {
            for (int i = 0; i < 4; i++) {
                if (!engine.isSeatForfeited(i) && !engine.isSeatFinished(i)) {
                    engine.eliminateOrForfeitSeat(i);
                    break;
                }
            }
        }
        assertTrue(engine.isFinished());
        assertTrue(engine.hand(engine.loserSeat()).contains(PlayingCard.redJoker()));
    }

    @Test
    void sevensForfeitIsWorstRankAndAdvancesTurn() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S6"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("H6"), PlayingCard.parse("H9")),
                List.of(PlayingCard.parse("C6"), PlayingCard.parse("C9")));
        SevensEngine engine = new SevensEngine(seats, hands, 0);
        assertTrue(engine.eliminateOrForfeitSeat(2));
        assertEquals(0, engine.handSize(2));
        assertEquals(2, engine.rankings().get(engine.rankings().size() - 1));
        assertEquals(0, engine.currentSeat());
        assertTrue(engine.eliminateOrForfeitSeat(0));
        assertTrue(engine.isFinished());
        assertEquals(0, engine.rankings().indexOf(1));
    }

    @Test
    void sevensForfeitExpandsHandOntoBoardOpeningLane() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("H9")),
                List.of(PlayingCard.parse("H6"), PlayingCard.parse("H8")),
                List.of(PlayingCard.parse("S6"), PlayingCard.parse("C9")));
        SevensEngine engine = new SevensEngine(seats, hands, 0);
        assertEquals(7, engine.minRank(Suit.SPADE));
        assertTrue(engine.eliminateOrForfeitSeat(2));
        assertTrue(engine.isOnBoard(Suit.SPADE, 6), "forfeited S6 must be placed on the board");
        assertEquals(6, engine.minRank(Suit.SPADE), "lane must open instead of sealing at 7");
        // Seat0 can now play S5 (lane no longer permanently blocked)
        int s5 = engine.hand(0).indexOf(PlayingCard.parse("S5"));
        assertTrue(engine.legalCardIndices(0).contains(s5));
        engine.playCard(0, s5);
        assertEquals(5, engine.minRank(Suit.SPADE));
    }

    @Test
    void speedAutoFlipAfterFiveSecondsAndInactivityFinishAtNinetySeconds() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("FastBot", BotDifficulty.HARD),
                SeatPlayer.bot("SlowBot", BotDifficulty.EASY));
        PlayingCard[][] slots = {
            {PlayingCard.parse("SA"), PlayingCard.parse("S9"), PlayingCard.parse("S9"), PlayingCard.parse("S9")},
            {PlayingCard.parse("H5"), PlayingCard.parse("H5"), PlayingCard.parse("H5"), PlayingCard.parse("H5")}
        };
        SpeedEngine engine = new SpeedEngine(
                seats, slots,
                List.of(PlayingCard.parse("D2")), List.of(PlayingCard.parse("D3")),
                PlayingCard.parse("SK"), PlayingCard.parse("H8"),
                List.of(PlayingCard.parse("C4")), List.of(PlayingCard.parse("C7")),
                new Random(1L));
        engine.tickTimers(0L); // establishes baseline
        assertFalse(engine.requestFlip(0));
        engine.tickTimers(1_000L); // one-sided readiness observed
        engine.tickTimers(5_999L);
        assertEquals(PlayingCard.parse("SK"), engine.centerTop(0), "no auto-flip before 5s");
        engine.tickTimers(6_000L);
        assertEquals(PlayingCard.parse("C4"), engine.centerTop(0), "auto-flip executes at 5s");
        assertEquals(PlayingCard.parse("C7"), engine.centerTop(1));

        // Inactivity: seat0 has fewer remaining cards (4 slots + 1 deck = 5 vs 7)
        SpeedEngine idle = new SpeedEngine(
                seats, slots,
                List.of(PlayingCard.parse("D2")),
                List.of(PlayingCard.parse("D3"), PlayingCard.parse("D4"), PlayingCard.parse("D5")),
                PlayingCard.parse("SK"), PlayingCard.parse("H8"),
                List.of(PlayingCard.parse("C4")), List.of(PlayingCard.parse("C7")),
                new Random(1L));
        idle.tickTimers(0L);
        idle.tickTimers(89_999L);
        assertFalse(idle.isFinished());
        idle.tickTimers(90_000L);
        assertTrue(idle.isFinished());
        assertEquals(0, idle.winnerSeat(), "fewer remaining cards wins on inactivity timeout");
        assertFalse(idle.isDraw());

        // Equal remaining cards -> draw
        SpeedEngine tied = new SpeedEngine(
                seats, slots,
                List.of(PlayingCard.parse("D2")), List.of(PlayingCard.parse("D3")),
                PlayingCard.parse("SK"), PlayingCard.parse("H8"),
                List.of(PlayingCard.parse("C4")), List.of(PlayingCard.parse("C7")),
                new Random(1L));
        tied.tickTimers(0L);
        tied.tickTimers(90_000L);
        assertTrue(tied.isFinished());
        assertTrue(tied.isDraw());
        assertEquals(-1, tied.winnerSeat());
    }
}
