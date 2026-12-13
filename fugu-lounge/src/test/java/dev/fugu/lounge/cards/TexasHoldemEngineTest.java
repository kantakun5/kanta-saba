package dev.fugu.lounge.cards;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.TexasHoldemEngine.EvaluatedHand;
import dev.fugu.lounge.cards.TexasHoldemEngine.HandCategory;
import dev.fugu.lounge.cards.TexasHoldemEngine.HandEvaluator;
import dev.fugu.lounge.cards.TexasHoldemEngine.HoldemConfig;
import dev.fugu.lounge.cards.TexasHoldemEngine.Phase;
import dev.fugu.lounge.cards.TexasHoldemEngine.Street;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TexasHoldemEngineTest {

    private static List<PlayingCard> cards(String... codes) {
        List<PlayingCard> list = new ArrayList<>(codes.length);
        for (String code : codes) {
            list.add(PlayingCard.parse(code));
        }
        return list;
    }

    @Test
    void handEvaluatorRanksAllTenCategoriesWheelAndKickersCorrectly() {
        EvaluatedHand royal = HandEvaluator.evaluate(cards("SA", "SK", "SQ", "SJ", "ST", "D2", "C3"));
        EvaluatedHand sf = HandEvaluator.evaluate(cards("H9", "H8", "H7", "H6", "H5", "SA", "DK"));
        EvaluatedHand sfWheel = HandEvaluator.evaluate(cards("CA", "C2", "C3", "C4", "C5", "DK", "SQ"));
        EvaluatedHand quads = HandEvaluator.evaluate(cards("SA", "HA", "DA", "CA", "SK", "D2", "C3"));
        EvaluatedHand fullHouse = HandEvaluator.evaluate(cards("SK", "HK", "DK", "SQ", "HQ", "D2", "C3"));
        EvaluatedHand flush = HandEvaluator.evaluate(cards("DA", "DJ", "D9", "D5", "D2", "SK", "CQ"));
        EvaluatedHand straight = HandEvaluator.evaluate(cards("S9", "H8", "D7", "C6", "S5", "SA", "DK"));
        EvaluatedHand wheel = HandEvaluator.evaluate(cards("SA", "H2", "D3", "C4", "S5", "DK", "CQ"));
        EvaluatedHand trips = HandEvaluator.evaluate(cards("ST", "HT", "DT", "SA", "CK", "D2", "C3"));
        EvaluatedHand twoPair = HandEvaluator.evaluate(cards("SA", "HA", "SK", "HK", "DQ", "D2", "C3"));
        EvaluatedHand onePair = HandEvaluator.evaluate(cards("SJ", "HJ", "SA", "DK", "CQ", "D2", "C3"));
        EvaluatedHand highCard = HandEvaluator.evaluate(cards("SA", "DK", "CQ", "HJ", "S9", "D2", "C3"));

        assertEquals(HandCategory.ROYAL_FLUSH, royal.category());
        assertEquals("ロイヤルフラッシュ", royal.jpName());
        assertEquals(HandCategory.STRAIGHT_FLUSH, sf.category());
        assertEquals(HandCategory.STRAIGHT_FLUSH, sfWheel.category());
        assertEquals(HandCategory.FOUR_OF_A_KIND, quads.category());
        assertEquals(HandCategory.FULL_HOUSE, fullHouse.category());
        assertEquals(HandCategory.FLUSH, flush.category());
        assertEquals(HandCategory.STRAIGHT, straight.category());
        assertEquals(HandCategory.STRAIGHT, wheel.category());
        assertEquals(HandCategory.THREE_OF_A_KIND, trips.category());
        assertEquals(HandCategory.TWO_PAIR, twoPair.category());
        assertEquals(HandCategory.ONE_PAIR, onePair.category());
        assertEquals(HandCategory.HIGH_CARD, highCard.category());

        List<EvaluatedHand> ordered = List.of(
                highCard, onePair, twoPair, trips, wheel, straight, flush, fullHouse, quads, sfWheel, sf, royal);
        for (int i = 0; i < ordered.size() - 1; i++) {
            assertTrue(ordered.get(i).compareTo(ordered.get(i + 1)) < 0,
                    ordered.get(i).category() + " should be < " + ordered.get(i + 1).category());
        }

        // Kicker tie-break test (A-K vs A-Q on A-7-4-2-9)
        EvaluatedHand ak = HandEvaluator.evaluate(cards("SA", "SK", "HA", "D7", "C4", "S2", "H9"));
        EvaluatedHand aq = HandEvaluator.evaluate(cards("SA", "SQ", "HA", "D7", "C4", "S2", "H9"));
        assertTrue(ak.compareTo(aq) > 0);

        // Exact tie (playing the board)
        EvaluatedHand tie1 = HandEvaluator.evaluate(cards("SA", "SK", "SQ", "SJ", "ST", "H2", "C3"));
        EvaluatedHand tie2 = HandEvaluator.evaluate(cards("SA", "SK", "SQ", "SJ", "ST", "D4", "C5"));
        assertEquals(0, tie1.compareTo(tie2));
    }

    @Test
    void headsUpUsesDealerAsSmallBlindAndActsFirstPreFlop() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("Dealer", BotDifficulty.NORMAL),
                SeatPlayer.bot("BigBlind", BotDifficulty.NORMAL));
        TexasHoldemEngine engine = new TexasHoldemEngine(seats, 10, 20, 1000, new Random(1L));
        assertEquals(0, engine.dealerSeat());
        assertEquals(0, engine.smallBlindSeat());
        assertEquals(1, engine.bigBlindSeat());
        assertEquals(0, engine.currentSeat()); // Dealer/SB acts first pre-flop
        assertEquals(10, engine.streetBet(0));
        assertEquals(20, engine.streetBet(1));

        engine.call(0); // SB calls 20
        assertEquals(1, engine.currentSeat());
        engine.check(1); // BB checks -> Flop!
        assertEquals(Street.FLOP, engine.street());
        assertEquals(3, engine.communityCards().size());
        assertEquals(1, engine.currentSeat()); // BB (non-dealer) acts first post-flop!
    }

    @Test
    void threeWayMultiAllInSidePotsConserveEveryChip() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0-Short", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1-Mid", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2-Deep", BotDifficulty.NORMAL));
        // Deal order starting left of dealer (seat 1, seat 2, seat 0) x2, then 5 board cards
        // P1 gets (SA, HK) -> Top Pair Ace + Kicker K (beats P2 on Main+Side? Wait: let's make P0 win Main, P1 win Side!)
        // P0 gets (D2, C2) -> Set of 2s (strongest!) with 100 chips
        // P1 gets (SA, SK) -> Two Pair A+K with 300 chips
        // P2 gets (HQ, JQ) -> Pair of Qs with 600 chips
        // Board: S2, HA, CK, D5, C9
        List<PlayingCard> fixedDeck = new ArrayList<>();
        // Round 1 (seats 1, 2, 0)
        fixedDeck.add(PlayingCard.parse("SA"));
        fixedDeck.add(PlayingCard.parse("HQ"));
        fixedDeck.add(PlayingCard.parse("D2"));
        // Round 2 (seats 1, 2, 0)
        fixedDeck.add(PlayingCard.parse("SK"));
        fixedDeck.add(PlayingCard.parse("DQ"));
        fixedDeck.add(PlayingCard.parse("C2"));
        // Community (5 cards)
        fixedDeck.add(PlayingCard.parse("S2"));
        fixedDeck.add(PlayingCard.parse("HA"));
        fixedDeck.add(PlayingCard.parse("CK"));
        fixedDeck.add(PlayingCard.parse("D5"));
        fixedDeck.add(PlayingCard.parse("C9"));
        // Pad rest of deck
        for (PlayingCard c : PlayingCard.standardDeck52()) {
            if (!fixedDeck.contains(c)) fixedDeck.add(c);
        }

        HoldemConfig cfg = new HoldemConfig(10, 20, 1000);
        long[] stacks = {100L, 300L, 600L};
        TexasHoldemEngine engine = TexasHoldemEngine.withCustomStacksForTest(
                seats, cfg, stacks, fixedDeck, new Random(1L));
        long totalChips = engine.totalStackSum() + engine.totalPot();
        assertEquals(1000L, totalChips);

        // Action: dealer=0, SB=1 (10), BB=2 (20). First to act = seat 0.
        engine.allIn(0); // P0 all-in for 100
        engine.allIn(1); // P1 all-in for 300
        engine.call(2);  // P2 calls 300 (has 300 left behind)

        assertTrue(engine.isHandOver());
        assertEquals(Street.SHOWDOWN, engine.street());
        // Main pot: 100 * 3 = 300 -> won by P0 (Three of a kind 2s)
        // Side pot: (300 - 100) * 2 = 400 -> won by P1 (Two pair A+K > Qs)
        assertEquals(300L, engine.chips(0));
        assertEquals(400L, engine.chips(1));
        assertEquals(300L, engine.chips(2));
        assertEquals(1000L, engine.totalStackSum());
    }

    @Test
    void splitPotDistributesChipsAndOddChipCorrectly() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        // Board has Royal Flush -> all active players tie!
        List<PlayingCard> fixedDeck = new ArrayList<>();
        fixedDeck.add(PlayingCard.parse("D2")); // P1
        fixedDeck.add(PlayingCard.parse("C2")); // P2
        fixedDeck.add(PlayingCard.parse("H2")); // P0
        fixedDeck.add(PlayingCard.parse("D3")); // P1
        fixedDeck.add(PlayingCard.parse("C3")); // P2
        fixedDeck.add(PlayingCard.parse("H3")); // P0
        fixedDeck.addAll(cards("SA", "SK", "SQ", "SJ", "ST"));
        for (PlayingCard c : PlayingCard.standardDeck52()) {
            if (!fixedDeck.contains(c)) fixedDeck.add(c);
        }

        HoldemConfig cfg = new HoldemConfig(5, 10, 500);
        TexasHoldemEngine oddEngine = new TexasHoldemEngine(seats, cfg, fixedDeck, new Random(1L));
        oddEngine.call(0); // P0 calls 10
        oddEngine.fold(1); // P1 folds (SB=5 stays in pot)
        oddEngine.check(2); // P2 checks (BB=10)
        // Check down to showdown -> pot = 25 split between P0 and P2!
        while (!oddEngine.isHandOver()) {
            oddEngine.check(oddEngine.currentSeat());
        }
        // Pot = 25, winners = [P0, P2]. Clockwise from dealer(0): seat 1 (folded), seat 2 (gets odd chip!), seat 0.
        assertEquals(495L, oddEngine.chips(1));
        assertEquals(503L, oddEngine.chips(2)); // 500 - 10 + 13 = 503
        assertEquals(502L, oddEngine.chips(0)); // 500 - 10 + 12 = 502
        assertEquals(1500L, oddEngine.totalStackSum());
    }

    @Test
    void fullMultiHandBotMatchConservesTotalChipsOnEverySingleStep() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("Bot0", BotDifficulty.EASY),
                SeatPlayer.bot("Bot1", BotDifficulty.NORMAL),
                SeatPlayer.bot("Bot2", BotDifficulty.HARD),
                SeatPlayer.bot("Bot3", BotDifficulty.NORMAL));
        for (long seed = 1; seed <= 5; seed++) {
            Random rng = new Random(seed);
            TexasHoldemEngine engine = new TexasHoldemEngine(seats, 25, 50, 500, rng);
            long expectedTotal = engine.initialTotalChips();
            assertEquals(2000L, expectedTotal);

            int hands = 0;
            while (!engine.isMatchFinished() && hands < 200) {
                int guard = 0;
                while (!engine.isHandOver() && guard < 200) {
                    assertEquals(expectedTotal, engine.totalStackSum() + engine.totalPot());
                    engine.stepBot(engine.currentSeat(), rng);
                    guard++;
                }
                assertTrue(engine.isHandOver());
                assertEquals(0L, engine.totalPot());
                assertEquals(expectedTotal, engine.totalStackSum());
                if (!engine.isMatchFinished()) {
                    engine.startNextHand(rng);
                }
                hands++;
            }
            assertEquals(expectedTotal, engine.totalStackSum());
            if (engine.isMatchFinished()) {
                assertEquals(expectedTotal, engine.chips(engine.matchWinnerSeat()));
            }
        }
    }

    @Test
    void forceFoldSeatOutOfTurnAwardsPotToSurvivorAndConservesChips() {
        // 2-player: seat 0 is currentSeat (dealer/SB), seat 1 is NOT currentSeat (BB)
        List<SeatPlayer> two = List.of(
                SeatPlayer.bot("Alice", BotDifficulty.NORMAL),
                SeatPlayer.bot("Bob", BotDifficulty.NORMAL));
        TexasHoldemEngine hu = new TexasHoldemEngine(two, 10, 20, 1000, new Random(3L));
        assertEquals(0, hu.currentSeat());
        hu.raiseTo(0, 100); // seat 0 puts 100 in pot; now seat 1 is currentSeat
        // Now seat 0 (NOT currentSeat!) force-folds
        assertEquals(1, hu.currentSeat());
        assertTrue(hu.forceFoldSeat(0));
        assertEquals(Phase.MATCH_OVER, hu.phase());
        assertEquals(1, hu.matchWinnerSeat());
        assertEquals(1100L, hu.chips(1));
        assertEquals(900L, hu.chips(0));
        assertEquals(2000L, hu.totalStackSum());

        // 3-player: seat 0 bets more than everyone else, seat 1 & 2 call less/all-in, seat 0 force-folds
        List<SeatPlayer> three = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        TexasHoldemEngine tri = new TexasHoldemEngine(three, 10, 20, 1000, new Random(5L));
        // Dealer=0, SB=1(10), BB=2(20), first=0
        tri.raiseTo(0, 200);
        tri.call(1);
        tri.call(2);
        // Flop: SB=1 acts first. P1 checks, P2 checks, P0 raises to 300, P1 folds, P2 is currentSeat
        tri.check(1);
        tri.check(2);
        tri.raiseTo(0, 300);
        tri.fold(1);
        assertEquals(2, tri.currentSeat());
        // P0 (NOT currentSeat) force-folds -> P2 is sole non-folded survivor and wins entire pot!
        assertTrue(tri.forceFoldSeat(0));
        assertTrue(tri.isHandOver());
        assertEquals(3000L, tri.totalStackSum());
        assertTrue(tri.chips(2) > 1000L, "Survivor P2 must win the pot, not quitter P0");
        assertEquals(500L, tri.chips(0)); // lost 200 preflop + 300 flop
    }

    @Test
    void forceFoldHighestCommittedSeatInSidePotShowdownConservesAllChips() {
        List<SeatPlayer> three = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        TexasHoldemEngine engine = TexasHoldemEngine.withCustomStacksForTest(
                three,
                new HoldemConfig(10, 20, 1000),
                new long[] {100L, 500L, 500L},
                PlayingCard.standardDeck52(),
                new Random(11L));
        // Dealer=0, SB=1(10), BB=2(20). P0 all-in 100, P1 raises 300, P2 calls 300 (now flop), then P1 bets 200 all-in
        engine.allIn(0);
        engine.raiseTo(1, 300);
        engine.call(2);
        // Flop: P1 (all-in? no, 200 left) goes all-in 200 -> P2 has to act
        engine.allIn(1);
        assertEquals(2, engine.currentSeat());
        // P1 force-folds out of turn while holding the highest commitment (500 vs P2's 300 & P0's 100)
        assertTrue(engine.forceFoldSeat(1));
        assertTrue(engine.isHandOver());
        assertEquals(1100L, engine.totalStackSum());
    }

    private static void finishHandByCheckCall(TexasHoldemEngine engine) {
        int guard = 0;
        while (engine.phase() == Phase.BETTING && guard++ < 1000) {
            int seat = engine.currentSeat();
            assertTrue(seat >= 0, "betting phase without a current seat");
            if (engine.canCheck(seat)) {
                engine.check(seat);
            } else {
                engine.call(seat);
            }
        }
    }

    @Test
    void cashOutSeatDuringHandOverConservesChipsAndEndsAtOneSurvivor() {
        List<SeatPlayer> three = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        TexasHoldemEngine engine = new TexasHoldemEngine(three, 10, 20, 1000, new Random(3L));
        long initial = engine.initialTotalChips();
        assertThrows(IllegalStateException.class, () -> engine.cashOutSeat(1),
                "personal cash-out mid-hand must be rejected");

        finishHandByCheckCall(engine);
        assertEquals(Phase.HAND_OVER, engine.phase());
        long chips1 = engine.chips(1);
        long paid1 = engine.cashOutSeat(1);
        assertEquals(chips1, paid1);
        assertEquals(0L, engine.chips(1));
        assertTrue(engine.isCashedOut(1));
        assertTrue(engine.isEliminated(1));
        assertEquals(paid1, engine.cashOutChips(1));
        assertEquals(initial, engine.totalStackSum() + engine.cashOutChips(1),
                "chip conservation after first cash-out");
        assertThrows(IllegalStateException.class, () -> engine.cashOutSeat(1),
                "double cash-out must be rejected");

        engine.startNextHand(new Random(4L));
        assertEquals(Phase.BETTING, engine.phase());
        assertTrue(engine.holeCards(1).isEmpty(), "cashed-out seat receives no cards");
        assertTrue(engine.smallBlindSeat() != 1 && engine.bigBlindSeat() != 1,
                "cashed-out seat posts no blinds");

        finishHandByCheckCall(engine);
        assertEquals(Phase.HAND_OVER, engine.phase());
        int survivor = engine.chips(0) > 0 ? 0 : 2;
        int leaver = survivor == 0 ? 2 : 0;
        engine.cashOutSeat(leaver);
        assertEquals(Phase.MATCH_OVER, engine.phase(), "one survivor ends the match");
        assertEquals(survivor, engine.matchWinnerSeat());
        assertEquals(initial,
                engine.cashOutChips(1) + engine.cashOutChips(leaver) + engine.chips(survivor),
                "cash-outs + survivor stack must equal the initial pool exactly");
    }

    @Test
    void proportionalShareUsesFloorWithBigInteger() {
        assertEquals(33_333L, TexasHoldemEngine.proportionalShareMinor(100_000L, 1L, 3L));
        assertEquals(66L, TexasHoldemEngine.proportionalShareMinor(100L, 2L, 3L));
        assertEquals(0L, TexasHoldemEngine.proportionalShareMinor(100L, 0L, 3L));
        assertEquals(0L, TexasHoldemEngine.proportionalShareMinor(100L, 5L, 0L));
        // Large values that would overflow long multiplication stay exact.
        assertEquals(3_000_000L, TexasHoldemEngine.proportionalShareMinor(
                3_000_000L, Long.MAX_VALUE / 4L, Long.MAX_VALUE / 4L));
    }

    @Test
    void blindsEscalateEveryFiveHandsCappedAt200And400() {
        List<SeatPlayer> two = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL));
        TexasHoldemEngine engine = new TexasHoldemEngine(
                two, new HoldemConfig(10, 20, 100_000), new Random(9L));
        assertEquals(10L, engine.currentSmallBlind());
        assertEquals(20L, engine.currentBigBlind());
        Random rng = new Random(10L);
        for (int hand = 2; hand <= 41; hand++) {
            finishHandByCheckCall(engine);
            assertEquals(Phase.HAND_OVER, engine.phase(), "expected hand over before hand " + hand);
            engine.startNextHand(rng);
            assertEquals(hand, engine.handNumber());
            if (hand == 6) {
                assertEquals(15L, engine.currentSmallBlind());
                assertEquals(30L, engine.currentBigBlind());
            }
            if (hand == 11) {
                assertEquals(22L, engine.currentSmallBlind());
                assertEquals(45L, engine.currentBigBlind());
            }
            if (hand == 41) {
                assertEquals(200L, engine.currentSmallBlind(), "small blind capped at 200");
                assertEquals(400L, engine.currentBigBlind(), "big blind capped at 400");
            }
        }
        // stays at the cap afterwards
        finishHandByCheckCall(engine);
        engine.startNextHand(rng);
        assertEquals(200L, engine.currentSmallBlind());
        assertEquals(400L, engine.currentBigBlind());
    }
}
