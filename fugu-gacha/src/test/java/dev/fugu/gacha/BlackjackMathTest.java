package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlackjackMathTest {
    @Test
    void softAceTotals() {
        List<BlackjackMath.Card> hand =
                List.of(
                        new BlackjackMath.Card(1, BlackjackMath.Suit.S),
                        new BlackjackMath.Card(6, BlackjackMath.Suit.H));
        assertEquals(17, BlackjackMath.value(hand).total());
        assertTrue(BlackjackMath.value(hand).soft());
    }

    @Test
    void blackjackIsTwoCard21() {
        List<BlackjackMath.Card> bj =
                List.of(
                        new BlackjackMath.Card(1, BlackjackMath.Suit.S),
                        new BlackjackMath.Card(12, BlackjackMath.Suit.H));
        assertTrue(BlackjackMath.isBlackjack(bj));
        List<BlackjackMath.Card> three =
                new ArrayList<>(
                        List.of(
                                new BlackjackMath.Card(7, BlackjackMath.Suit.S),
                                new BlackjackMath.Card(7, BlackjackMath.Suit.H),
                                new BlackjackMath.Card(7, BlackjackMath.Suit.D)));
        assertEquals(21, BlackjackMath.value(three).total());
        assertFalse(BlackjackMath.isBlackjack(three));
    }

    @Test
    void dealerStandsOnSoft17() {
        List<BlackjackMath.Card> shoe = new ArrayList<>();
        // If dealer drew, would get a 2 — but S17 must stand
        shoe.add(new BlackjackMath.Card(2, BlackjackMath.Suit.C));
        List<BlackjackMath.Card> dealer =
                new ArrayList<>(
                        List.of(
                                new BlackjackMath.Card(1, BlackjackMath.Suit.S),
                                new BlackjackMath.Card(6, BlackjackMath.Suit.H)));
        BlackjackMath.dealerPlay(shoe, dealer);
        assertEquals(2, dealer.size());
        assertEquals(17, BlackjackMath.value(dealer).total());
        assertEquals(1, shoe.size());
    }

    @Test
    void payoutRatios() {
        assertEquals(1500L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PLAYER_BJ, 1000L));
        assertEquals(1000L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PLAYER_WIN, 1000L));
        assertEquals(0L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PUSH, 1000L));
        assertEquals(0L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.DEALER_WIN, 1000L));
    }

    @Test
    void forceDealerUpAceSwapsNonAce() {
        List<BlackjackMath.Card> shoe =
                new ArrayList<>(
                        List.of(
                                new BlackjackMath.Card(1, BlackjackMath.Suit.H),
                                new BlackjackMath.Card(5, BlackjackMath.Suit.C)));
        List<BlackjackMath.Card> dealer =
                new ArrayList<>(
                        List.of(
                                new BlackjackMath.Card(10, BlackjackMath.Suit.S),
                                new BlackjackMath.Card(9, BlackjackMath.Suit.D)));
        BlackjackService.forceDealerUpAce(shoe, dealer);
        assertEquals(1, dealer.get(0).rank());
        assertTrue(shoe.stream().anyMatch(c -> c.rank() == 10));
    }
}
