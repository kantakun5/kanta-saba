package dev.fugu.lounge.blackjack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.blackjack.BlackjackCard.Rank;
import dev.fugu.lounge.blackjack.BlackjackCard.Suit;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.ActionResult;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.DealStep;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.Outcome;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.Phase;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.PlayerHand;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.SeatSettlement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BlackjackTableEngineTest {
    private static final long MAX_WAGER = BlackjackTableEngine.DEFAULT_MAX_ROUND_WAGER_MINOR;

    private static BlackjackCard card(Suit suit, Rank rank) {
        return new BlackjackCard(suit, rank);
    }

    @Test
    void cardModelIdsLabelsAndSixDeckShoeMatchContract() {
        assertEquals("bj_card_back", BlackjackCard.MODEL_BACK);

        List<BlackjackCard> deck = BlackjackCard.standardDeck();
        assertEquals(52, deck.size());

        Set<String> modelIds = new HashSet<>();
        for (BlackjackCard c : deck) {
            assertTrue(modelIds.add(c.modelId()), "Duplicate modelId: " + c.modelId());
            assertEquals(c, BlackjackCard.fromModelId(c.modelId()).orElseThrow());
        }

        BlackjackCard aceSpades = card(Suit.SPADES, Rank.ACE);
        assertEquals("bj_card_s_a", aceSpades.modelId());
        assertEquals("A♠", aceSpades.label());
        assertEquals(11, aceSpades.blackjackValue());
        assertFalse(aceSpades.isTenValue());
        assertFalse(aceSpades.isRed());

        BlackjackCard tenHearts = card(Suit.HEARTS, Rank.TEN);
        assertEquals("bj_card_h_t", tenHearts.modelId());
        assertEquals("10♥", tenHearts.label());
        assertEquals(10, tenHearts.blackjackValue());
        assertTrue(tenHearts.isTenValue());
        assertTrue(tenHearts.isRed());

        BlackjackCard kingClubs = card(Suit.CLUBS, Rank.KING);
        assertEquals("bj_card_c_k", kingClubs.modelId());
        assertEquals("K♣", kingClubs.label());
        assertTrue(kingClubs.isTenValue());
        assertFalse(kingClubs.isRed());

        assertEquals(312, BlackjackCard.multiDeckShoe(6).size());
    }

    @Test
    void naturalBlackjackPaysThreeToTwo() {
        UUID p1 = UUID.randomUUID();
        // Deal order: P1-1, D-up, P1-2, D-hole
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.ACE),
                card(Suit.CLUBS, Rank.NINE),
                card(Suit.HEARTS, Rank.KING),
                card(Suit.DIAMONDS, Rank.EIGHT)));

        assertTrue(engine.placeBet(2, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());

        // Single seat with natural BJ auto-settles without needing player action
        assertEquals(Phase.RESULT, engine.phase());
        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(1, settlement.handSettlements().size());
        assertEquals(Outcome.PLAYER_BJ, settlement.handSettlements().get(0).outcome());
        assertEquals(1_000L, settlement.totalWagerMinor());
        assertEquals(2_500L, settlement.totalPayoutMinor());
        assertEquals(1_500L, settlement.netMinor());
    }

    @Test
    void dealerTenUpcardWithNaturalBlackjackSettlesImmediatelyAndPushesPlayerBj() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        // Order: P1-1, P2-1, D-up(K), P1-2, P2-2, D-hole(A)
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.ACE),
                card(Suit.CLUBS, Rank.TEN),
                card(Suit.HEARTS, Rank.KING),
                card(Suit.DIAMONDS, Rank.QUEEN),
                card(Suit.SPADES, Rank.NINE),
                card(Suit.CLUBS, Rank.ACE)));

        assertTrue(engine.placeBet(0, p1, "Alice", 2_000L, false, MAX_WAGER).ok());
        assertTrue(engine.placeBet(1, p2, "Bob", 2_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());

        assertEquals(Phase.RESULT, engine.phase());
        assertTrue(engine.isDealerHoleCardRevealed());
        assertEquals(2, engine.visibleDealerCards().size());

        SeatSettlement s1 = engine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.PUSH, s1.handSettlements().get(0).outcome());
        assertEquals(2_000L, s1.totalPayoutMinor());
        assertEquals(0L, s1.netMinor());

        SeatSettlement s2 = engine.settlementFor(p2).orElseThrow();
        assertEquals(Outcome.DEALER_BJ, s2.handSettlements().get(0).outcome());
        assertEquals(0L, s2.totalPayoutMinor());
        assertEquals(-2_000L, s2.netMinor());
    }

    @Test
    void dealerStandsOnSoftSeventeenS17() {
        UUID p1 = UUID.randomUUID();
        // P1: 10+8 = 18; Dealer: 6 (up) + A (hole) = Soft 17 -> must stand on 17!
        // Next card in shoe is 4 (would make dealer 21 if H17 were used)
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.SIX),
                card(Suit.CLUBS, Rank.EIGHT),
                card(Suit.DIAMONDS, Rank.ACE),
                card(Suit.SPADES, Rank.FOUR)));

        assertTrue(engine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());
        assertEquals(Phase.PLAYER_TURN, engine.phase());
        assertTrue(engine.stand(p1).ok());

        assertEquals(Phase.RESULT, engine.phase());
        assertEquals(2, engine.visibleDealerCards().size(), "Dealer must stand on Soft 17 (S17)");
        assertEquals(17, engine.visibleDealerHandValue().total());
        assertTrue(engine.visibleDealerHandValue().soft());

        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.PLAYER_WIN, settlement.handSettlements().get(0).outcome());
        assertEquals(2_000L, settlement.totalPayoutMinor());
        assertEquals(1_000L, settlement.netMinor());
    }

    @Test
    void hitStandAndBustAndDealerSkipsDrawWhenAllBust() {
        UUID p1 = UUID.randomUUID();
        // P1: 10+6=16, hits 8 -> 24 bust. Dealer: 6+5=11 (would draw if needed, but must skip)
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.SIX),
                card(Suit.CLUBS, Rank.SIX),
                card(Suit.DIAMONDS, Rank.FIVE),
                card(Suit.SPADES, Rank.EIGHT),
                card(Suit.HEARTS, Rank.TEN)));

        assertTrue(engine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());
        assertTrue(engine.hit(p1).ok());

        assertEquals(Phase.RESULT, engine.phase());
        assertEquals(2, engine.visibleDealerCards().size(), "Dealer must not draw when all players bust");
        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.PLAYER_BUST, settlement.handSettlements().get(0).outcome());
        assertEquals(0L, settlement.totalPayoutMinor());
        assertEquals(-1_000L, settlement.netMinor());
    }

    @Test
    void doubleDownRulesAndValidation() {
        UUID p1 = UUID.randomUUID();
        // P1: 5+6=11, doubles and draws 10 -> 21, auto-stands. Dealer: 7+9=16, draws 10 -> 26 bust.
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.FIVE),
                card(Suit.HEARTS, Rank.SEVEN),
                card(Suit.CLUBS, Rank.SIX),
                card(Suit.DIAMONDS, Rank.NINE),
                card(Suit.SPADES, Rank.TEN),
                card(Suit.CLUBS, Rank.TEN)));

        assertTrue(engine.placeBet(0, p1, "Alice", 5_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());

        // Reject if maxRoundWagerMinor is insufficient for doubling
        ActionResult capFail = engine.doubleDown(p1, 8_000L);
        assertFalse(capFail.ok());
        assertEquals("MAX_WAGER_EXCEEDED", capFail.eventKind());

        // Succeed with sufficient cap
        assertTrue(engine.doubleDown(p1, MAX_WAGER).ok());
        assertEquals(Phase.RESULT, engine.phase());

        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(10_000L, settlement.totalWagerMinor());
        assertEquals(20_000L, settlement.totalPayoutMinor());
        assertEquals(10_000L, settlement.netMinor());
        assertTrue(settlement.handSettlements().get(0).doubled());
        assertEquals(Outcome.DEALER_BUST, settlement.handSettlements().get(0).outcome());

        // Verify double down is rejected on 3+ cards
        BlackjackTableEngine engine2 = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.FIVE),
                card(Suit.HEARTS, Rank.SEVEN),
                card(Suit.CLUBS, Rank.FOUR),
                card(Suit.DIAMONDS, Rank.NINE),
                card(Suit.SPADES, Rank.TWO)));
        assertTrue(engine2.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine2.startDeal().ok());
        assertTrue(engine2.hit(p1).ok()); // Now 3 cards (total 11)
        ActionResult threeCardFail = engine2.doubleDown(p1, MAX_WAGER);
        assertFalse(threeCardFail.ok());
        assertEquals("DOUBLE_ONLY_ON_TWO_CARDS", threeCardFail.eventKind());
    }

    @Test
    void splitRegularPairAndForbidResplit() {
        UUID p1 = UUID.randomUUID();
        // P1: 8+8. Dealer: 7+10=17.
        // Split draws: Hand0 gets 10 (18), Hand1 gets 2 (10) -> hits 6 (16) -> stands.
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.EIGHT),
                card(Suit.HEARTS, Rank.SEVEN),
                card(Suit.CLUBS, Rank.EIGHT),
                card(Suit.DIAMONDS, Rank.TEN),
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.TWO),
                card(Suit.CLUBS, Rank.SIX)));

        assertTrue(engine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());

        // Reject split if max wager exceeded
        assertFalse(engine.split(p1, 1_500L).ok());
        assertTrue(engine.split(p1, MAX_WAGER).ok());
        assertEquals(2, engine.seat(0).hands().size());
        assertEquals(0, engine.activeHandIndex());

        // Re-split is forbidden even if another pair occurred
        ActionResult resplit = engine.split(p1, MAX_WAGER);
        assertFalse(resplit.ok());
        assertEquals("ALREADY_SPLIT", resplit.eventKind());

        // Hand 0 (18) stands
        assertTrue(engine.stand(p1).ok());
        assertEquals(1, engine.activeHandIndex());

        // Hand 1 (10) hits 6 -> 16, stands
        assertTrue(engine.hit(p1).ok());
        assertTrue(engine.stand(p1).ok());

        assertEquals(Phase.RESULT, engine.phase());
        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(2, settlement.handSettlements().size());
        assertEquals(Outcome.PLAYER_WIN, settlement.handSettlements().get(0).outcome()); // 18 vs 17
        assertEquals(Outcome.DEALER_WIN, settlement.handSettlements().get(1).outcome()); // 16 vs 17
        assertEquals(2_000L, settlement.totalWagerMinor());
        assertEquals(2_000L, settlement.totalPayoutMinor());
        assertEquals(0L, settlement.netMinor());
    }

    @Test
    void splitAcesAutoStandAndTwentyOnePaysOneToOneNotBlackjack() {
        UUID p1 = UUID.randomUUID();
        // P1: A+A. Dealer: 8+10=18.
        // Ace split draws: Hand0 gets K (21, pays 1:1 NOT 3:2!), Hand1 gets 9 (20). Both auto-stand!
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.ACE),
                card(Suit.HEARTS, Rank.EIGHT),
                card(Suit.CLUBS, Rank.ACE),
                card(Suit.DIAMONDS, Rank.TEN),
                card(Suit.SPADES, Rank.KING),
                card(Suit.HEARTS, Rank.NINE)));

        assertTrue(engine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());
        ActionResult splitRes = engine.split(p1, MAX_WAGER);
        assertTrue(splitRes.ok());
        assertEquals("SPLIT_ACES", splitRes.eventKind());

        // Both hands auto-stand immediately -> resolves dealer and enters RESULT
        assertEquals(Phase.RESULT, engine.phase());
        List<PlayerHand> hands = engine.seat(0).hands();
        assertTrue(hands.get(0).isSplitFromAces());
        assertTrue(hands.get(1).isSplitFromAces());
        assertFalse(hands.get(0).isNaturalBlackjack(), "21 after split is NOT natural blackjack");

        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.PLAYER_WIN, settlement.handSettlements().get(0).outcome());
        assertEquals(2_000L, settlement.handSettlements().get(0).payoutMinor(), "Split 21 must pay 1:1");
        assertEquals(Outcome.PLAYER_WIN, settlement.handSettlements().get(1).outcome());
        assertEquals(2_000L, settlement.handSettlements().get(1).payoutMinor());
        assertEquals(2_000L, settlement.totalWagerMinor());
        assertEquals(4_000L, settlement.totalPayoutMinor());
        assertEquals(2_000L, settlement.netMinor());
    }

    @Test
    void surrenderRefundsHalfAndRejectsAfterHitOrSplit() {
        UUID p1 = UUID.randomUUID();
        // P1: 10+6=16, Dealer: 9+6=15 -> surrender returns 500 of 1000, dealer skips draw
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.NINE),
                card(Suit.CLUBS, Rank.SIX),
                card(Suit.DIAMONDS, Rank.SIX),
                card(Suit.SPADES, Rank.TEN)));

        assertTrue(engine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());
        assertTrue(engine.surrender(p1).ok());

        assertEquals(Phase.RESULT, engine.phase());
        assertEquals(2, engine.visibleDealerCards().size(), "Dealer skips draw if all surrendered");
        SeatSettlement settlement = engine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.SURRENDER, settlement.handSettlements().get(0).outcome());
        assertEquals(500L, settlement.totalPayoutMinor());
        assertEquals(-500L, settlement.netMinor());

        // Reject surrender after hit (3 cards)
        BlackjackTableEngine engine2 = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.FIVE),
                card(Suit.HEARTS, Rank.NINE),
                card(Suit.CLUBS, Rank.SIX),
                card(Suit.DIAMONDS, Rank.SIX),
                card(Suit.SPADES, Rank.TWO)));
        assertTrue(engine2.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine2.startDeal().ok());
        assertTrue(engine2.hit(p1).ok());
        ActionResult fail = engine2.surrender(p1);
        assertFalse(fail.ok());
        assertEquals("SURRENDER_ONLY_ON_TWO_CARDS", fail.eventKind());
    }

    @Test
    void insurancePaysTwoToOneOnDealerBjAndForfeitsWhenDealerHasNoBj() {
        UUID p1 = UUID.randomUUID();
        // Case 1: Dealer has A (up) + K (hole) -> Dealer BJ
        BlackjackTableEngine bjEngine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.ACE),
                card(Suit.CLUBS, Rank.NINE),
                card(Suit.DIAMONDS, Rank.KING)));

        assertTrue(bjEngine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(bjEngine.startDeal().ok());
        assertEquals(Phase.INSURANCE, bjEngine.phase());
        // Anti-cheat: hole card MUST remain hidden during INSURANCE
        assertEquals(1, bjEngine.visibleDealerCards().size());
        assertEquals(Rank.ACE, bjEngine.visibleDealerCards().get(0).rank());

        assertTrue(bjEngine.decideInsurance(p1, true, MAX_WAGER).ok());
        assertEquals(Phase.RESULT, bjEngine.phase());
        SeatSettlement s1 = bjEngine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.DEALER_BJ, s1.handSettlements().get(0).outcome());
        assertEquals(500L, s1.insuranceBetMinor());
        assertEquals(1_500L, s1.insurancePayoutMinor());
        assertEquals(1_000L, s1.insuranceNetMinor());
        assertEquals(1_500L, s1.totalWagerMinor());
        assertEquals(1_500L, s1.totalPayoutMinor());
        assertEquals(0L, s1.netMinor());

        // Case 2: Dealer has A (up) + 7 (hole) -> Soft 18, NOT BJ -> insurance forfeited
        BlackjackTableEngine noBjEngine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.ACE),
                card(Suit.CLUBS, Rank.NINE),
                card(Suit.DIAMONDS, Rank.SEVEN)));

        assertTrue(noBjEngine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(noBjEngine.startDeal().ok());
        assertEquals(Phase.INSURANCE, noBjEngine.phase());
        assertTrue(noBjEngine.decideInsurance(p1, true, MAX_WAGER).ok());
        assertEquals(Phase.PLAYER_TURN, noBjEngine.phase());
        assertEquals(1, noBjEngine.visibleDealerCards().size(), "Hole card stays hidden in PLAYER_TURN");

        assertTrue(noBjEngine.stand(p1).ok());
        assertEquals(Phase.RESULT, noBjEngine.phase());
        SeatSettlement s2 = noBjEngine.settlementFor(p1).orElseThrow();
        assertEquals(Outcome.PLAYER_WIN, s2.handSettlements().get(0).outcome()); // 19 vs 18
        assertEquals(500L, s2.insuranceBetMinor());
        assertEquals(0L, s2.insurancePayoutMinor());
        assertEquals(-500L, s2.insuranceNetMinor());
        assertEquals(1_500L, s2.totalWagerMinor());
        assertEquals(2_000L, s2.totalPayoutMinor());
        assertEquals(500L, s2.netMinor());
    }

    @Test
    void fiveSeatConcurrentRoundAndDealOrderAndHoleCardAntiCheat() {
        UUID[] players = new UUID[5];
        for (int i = 0; i < 5; i++) {
            players[i] = UUID.randomUUID();
        }
        // Deal order for 5 seats:
        // Round 1 cards: S0(10), S1(9), S2(A), S3(7), S4(10), DealerUp(8)
        // Round 2 cards: S0(10)=20, S1(8)=17, S2(K)=BJ!, S3(9)=16, S4(6)=16, DealerHole(10)=18
        // Extra draws: S3 hits 10 -> 26 bust; S4 surrenders
        BlackjackTableEngine engine = new BlackjackTableEngine(List.of(
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.NINE),
                card(Suit.CLUBS, Rank.ACE),
                card(Suit.DIAMONDS, Rank.SEVEN),
                card(Suit.SPADES, Rank.TEN),
                card(Suit.HEARTS, Rank.EIGHT),
                card(Suit.CLUBS, Rank.TEN),
                card(Suit.DIAMONDS, Rank.EIGHT),
                card(Suit.SPADES, Rank.KING),
                card(Suit.HEARTS, Rank.NINE),
                card(Suit.CLUBS, Rank.SIX),
                card(Suit.DIAMONDS, Rank.TEN),
                card(Suit.SPADES, Rank.TEN)));

        for (int i = 0; i < 5; i++) {
            assertTrue(engine.placeBet(i, players[i], "P" + i, 1_000L, i % 2 == 0, MAX_WAGER).ok());
        }
        assertTrue(engine.startDeal().ok());

        // Verify 12 deal steps and that dealer hole card is null in DealStep
        List<DealStep> steps = engine.lastDealSteps();
        assertEquals(12, steps.size());
        assertEquals(0, steps.get(0).seatIndex());
        assertTrue(steps.get(5).dealer());
        assertTrue(steps.get(5).faceUp());
        assertEquals(Rank.EIGHT, steps.get(5).visibleCard().rank());
        assertTrue(steps.get(11).dealer());
        assertFalse(steps.get(11).faceUp());
        assertNull(steps.get(11).visibleCard(), "Hole card MUST NOT leak in DealStep");

        // Anti-cheat during PLAYER_TURN
        assertEquals(1, engine.visibleDealerCards().size());
        assertFalse(engine.isDealerHoleCardRevealed());

        // Seat 0 stands (20)
        assertEquals(0, engine.activeSeatIndex());
        assertFalse(engine.stand(players[1]).ok(), "Out-of-turn action must be rejected");
        assertTrue(engine.stand(players[0]).ok());

        // Seat 1 stands (17)
        assertEquals(1, engine.activeSeatIndex());
        assertTrue(engine.stand(players[1]).ok());

        // Seat 2 has natural BJ -> skipped automatically to Seat 3
        assertEquals(3, engine.activeSeatIndex());
        assertTrue(engine.hit(players[3]).ok()); // 16 + 10 = 26 bust

        // Seat 4 surrenders
        assertEquals(4, engine.activeSeatIndex());
        assertTrue(engine.surrender(players[4]).ok());

        assertEquals(Phase.RESULT, engine.phase());
        assertTrue(engine.isDealerHoleCardRevealed());
        assertEquals(2, engine.visibleDealerCards().size());

        assertEquals(Outcome.PLAYER_WIN, engine.settlementFor(players[0]).orElseThrow().handSettlements().get(0).outcome());
        assertEquals(Outcome.DEALER_WIN, engine.settlementFor(players[1]).orElseThrow().handSettlements().get(0).outcome());
        assertEquals(Outcome.PLAYER_BJ, engine.settlementFor(players[2]).orElseThrow().handSettlements().get(0).outcome());
        assertEquals(Outcome.PLAYER_BUST, engine.settlementFor(players[3]).orElseThrow().handSettlements().get(0).outcome());
        assertEquals(Outcome.SURRENDER, engine.settlementFor(players[4]).orElseThrow().handSettlements().get(0).outcome());
    }

    @Test
    void sixDeckShoeAutoReshufflesAtSeventyEightCardsOrFewer() {
        UUID p1 = UUID.randomUUID();
        // Start with 80 cards and autoReshuffle = true
        List<BlackjackCard> initial = new ArrayList<>();
        List<BlackjackCard> full = BlackjackCard.multiDeckShoe(2); // 104 cards
        for (int i = 0; i < 80; i++) {
            initial.add(full.get(i));
        }
        BlackjackTableEngine engine = new BlackjackTableEngine(initial, new Random(42L), true);
        assertEquals(80, engine.remainingCards());

        // Round 1: 80 > 78 -> no reshuffle; deals at least 4 cards -> remaining <= 76
        assertTrue(engine.placeBet(0, p1, "Alice", 500L, true, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());
        assertFalse(engine.lastRoundReshuffled());
        if (engine.phase() == Phase.INSURANCE) {
            assertTrue(engine.decideInsurance(p1, false, MAX_WAGER).ok());
        }
        if (engine.phase() == Phase.PLAYER_TURN) {
            assertTrue(engine.stand(p1).ok());
        }
        assertEquals(Phase.RESULT, engine.phase());
        assertTrue(engine.remainingCards() <= BlackjackTableEngine.RESHUFFLE_THRESHOLD);

        // Round 2: remaining <= 78 -> auto-reshuffles to 312 before dealing!
        assertTrue(engine.rebet(p1, MAX_WAGER).ok());
        assertTrue(engine.startDeal().ok());
        assertTrue(engine.lastRoundReshuffled());
        assertEquals(1, engine.reshuffleCount());
        assertTrue(engine.remainingCards() > 290, "Fresh 312-card shoe should have ~308 cards left");
    }

    @Test
    void bettingControlsAndWorstCaseTreasuryLiabilityHelpers() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        BlackjackTableEngine engine = new BlackjackTableEngine(new Random(7L));

        assertTrue(engine.placeBet(0, p1, "Alice", 1_000L, false, MAX_WAGER).ok());
        assertTrue(engine.placeBet(0, p1, "Alice", 500L, false, MAX_WAGER).ok());
        assertEquals(1_500L, engine.seat(0).stagedBetMinor());

        // Same player cannot sit at another seat simultaneously
        assertFalse(engine.placeBet(1, p1, "Alice", 100L, false, MAX_WAGER).ok());
        // Another player cannot take occupied seat
        assertFalse(engine.placeBet(0, p2, "Bob", 100L, true, MAX_WAGER).ok());

        // Remove last chip pops 500
        assertTrue(engine.removeLastChip(p1).ok());
        assertEquals(1_000L, engine.seat(0).stagedBetMinor());

        // Practice seat does not contribute to real treasury liability
        assertTrue(engine.placeBet(1, p2, "Bob", 10_000L, true, MAX_WAGER).ok());
        assertEquals(1_500L, engine.computeWorstCaseRealNetPayoutMinor());

        // Clear bet
        assertTrue(engine.clearBet(p1).ok());
        assertEquals(0L, engine.seat(0).stagedBetMinor());

        // Static worstCaseNetPayoutMinor overflow-safe checks
        assertEquals(0L, BlackjackTableEngine.worstCaseNetPayoutMinor(0L));
        assertEquals(1_500L, BlackjackTableEngine.worstCaseNetPayoutMinor(1_000L));
        assertEquals(75_000L, BlackjackTableEngine.worstCaseNetPayoutMinor(50_000L));
        assertEquals(
                3_500L,
                BlackjackTableEngine.worstCaseNetPayoutMinor(1_000L, 1_000L, 500L));
        // Large value that would overflow wager * 3L if naively multiplied
        long large = Long.MAX_VALUE / 2L;
        assertEquals(large + (large / 2L), BlackjackTableEngine.worstCaseNetPayoutMinor(large));
    }

    @Test
    void rejectsOddOrSubMinimumBetAmountsToPreserveExactPayoutsAndInsurance() {
        UUID p1 = UUID.randomUUID();
        BlackjackTableEngine engine = new BlackjackTableEngine(new Random(11L));

        assertFalse(BlackjackTableEngine.isValidBetAmount(0L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(-100L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(1L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(50L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(99L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(101L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(150L));
        assertFalse(BlackjackTableEngine.isValidBetAmount(250L));
        assertTrue(BlackjackTableEngine.isValidBetAmount(100L));
        assertTrue(BlackjackTableEngine.isValidBetAmount(200L));
        assertTrue(BlackjackTableEngine.isValidBetAmount(500L));
        assertTrue(BlackjackTableEngine.isValidBetAmount(10_000L));

        for (long invalid : new long[] {0L, -100L, 1L, 50L, 99L, 101L, 150L}) {
            ActionResult res = engine.placeBet(0, p1, "Alice", invalid, false, MAX_WAGER);
            assertFalse(res.ok(), "Expected bet " + invalid + " to be rejected");
            assertEquals("INVALID_BET", res.eventKind());
        }

        assertTrue(engine.placeBet(0, p1, "Alice", 200L, false, MAX_WAGER).ok());
        assertEquals(200L, engine.seat(0).stagedBetMinor());
    }
}
