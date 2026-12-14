package dev.fugu.lounge.cards;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.UnoCard;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.cards.CardModels.UnoValue;
import dev.fugu.lounge.cards.UnoEngine.Phase;
import dev.fugu.lounge.cards.UnoEngine.UnoRulesConfig;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class UnoEngineTest {

    @Test
    void officialDeckHasExact108CardsAndCodesRoundTrip() {
        List<UnoCard> deck = UnoCard.officialDeck108();
        assertEquals(108, deck.size());
        Map<String, Integer> counts = new HashMap<>();
        for (UnoCard card : deck) {
            assertEquals(card, UnoCard.parse(card.code()));
            counts.merge(card.code(), 1, Integer::sum);
        }
        for (UnoColor c : UnoColor.standardColors()) {
            assertEquals(1, counts.get("U:" + c.code() + "0"));
            for (int n = 1; n <= 9; n++) {
                assertEquals(2, counts.get("U:" + c.code() + n));
            }
            assertEquals(2, counts.get("U:" + c.code() + "SK"));
            assertEquals(2, counts.get("U:" + c.code() + "RV"));
            assertEquals(2, counts.get("U:" + c.code() + "D2"));
        }
        assertEquals(4, counts.get("U:WWD"));
        assertEquals(4, counts.get("U:WW4"));
        assertEquals(CardGameType.UNO, CardGameType.valueOf("UNO"));
    }

    @Test
    void initialDealHasSevenCardsEachAndNonWildFourStarter() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("A", BotDifficulty.NORMAL),
                SeatPlayer.bot("B", BotDifficulty.NORMAL),
                SeatPlayer.bot("C", BotDifficulty.NORMAL),
                SeatPlayer.bot("D", BotDifficulty.NORMAL));
        UnoEngine engine = new UnoEngine(seats, UnoRulesConfig.DEFAULT, new Random(42L));
        int total = engine.drawPileSize() + engine.discardPileSize();
        for (int i = 0; i < 4; i++) {
            assertEquals(7, engine.handSize(i));
            total += engine.handSize(i);
        }
        assertEquals(108, total);
        assertNotEquals(UnoValue.WILD_DRAW_FOUR, engine.topDiscard().value());
        assertTrue(engine.activeColor().isColored());
        assertFalse(engine.lastEvent().contains("U:"), () -> "Raw UNO code leaked: " + engine.lastEvent());
        assertEquals("青7", UnoEngine.formatCardJp(UnoCard.parse("U:B7")));
        assertEquals("緑スキップ", UnoEngine.formatCardJp(UnoCard.parse("U:GSK")));
        assertEquals("黄+2", UnoEngine.formatCardJp(UnoCard.parse("U:YD2")));
        assertEquals("ワイルド", UnoEngine.formatCardJp(UnoCard.parse("U:WWD")));
        assertEquals("ワイルド+4", UnoEngine.formatCardJp(UnoCard.parse("U:WW4")));
    }

    @Test
    void drawStackingAllowsD2OnD2AndW4OnD2AndOnlyW4OnW4() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL),
                SeatPlayer.bot("P3", BotDifficulty.NORMAL));
        List<List<UnoCard>> hands = List.of(
                List.of(UnoCard.parse("U:RD2"), UnoCard.parse("U:R5")),
                List.of(UnoCard.parse("U:BD2"), UnoCard.parse("U:B9")),
                List.of(UnoCard.parse("U:WW4"), UnoCard.parse("U:GD2")),
                List.of(UnoCard.parse("U:YD2"), UnoCard.parse("U:Y3")));
        List<UnoCard> drawPile = List.of(
                UnoCard.parse("U:R1"), UnoCard.parse("U:R2"), UnoCard.parse("U:R3"), UnoCard.parse("U:R4"),
                UnoCard.parse("U:G1"), UnoCard.parse("U:G2"), UnoCard.parse("U:G3"), UnoCard.parse("U:G4"));
        UnoEngine engine = new UnoEngine(
                seats, UnoRulesConfig.DEFAULT, hands, drawPile, UnoCard.parse("U:R7"), UnoColor.RED, new Random(1L));

        // P0 plays RD2 -> pending +2
        engine.playCard(0, 0);
        assertEquals(2, engine.pendingDrawCount());
        assertEquals(1, engine.currentSeat());
        // P1 can only play BD2 (index 0), not B9
        assertEquals(List.of(0), engine.legalCardIndices(1));
        engine.playCard(1, 0);
        assertEquals(4, engine.pendingDrawCount());
        assertEquals(2, engine.currentSeat());
        // P2 can play WW4 or GD2 on D2
        assertEquals(List.of(0, 1), engine.legalCardIndices(2));
        engine.playCard(2, 0); // WW4
        assertEquals(Phase.PICK_WILD_COLOR, engine.phase());
        engine.pickWildColor(2, UnoColor.YELLOW);
        assertEquals(8, engine.pendingDrawCount());
        assertEquals(3, engine.currentSeat());
        // On WW4, P3 cannot stack YD2! Must draw 8 cards.
        assertTrue(engine.legalCardIndices(3).isEmpty());
        List<UnoCard> drawn = engine.drawCard(3);
        assertEquals(8, drawn.size());
        assertEquals(10, engine.handSize(3));
        assertEquals(0, engine.pendingDrawCount());
        assertEquals(0, engine.currentSeat());
    }

    @Test
    void sevenSwapsHandsAndZeroRotatesHandsInPlayDirection() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        List<List<UnoCard>> hands = List.of(
                List.of(UnoCard.parse("U:R7"), UnoCard.parse("U:R1")),
                List.of(UnoCard.parse("U:B0"), UnoCard.parse("U:B2"), UnoCard.parse("U:B3")),
                List.of(UnoCard.parse("U:G9"), UnoCard.parse("U:G8"), UnoCard.parse("U:G4"), UnoCard.parse("U:G5")));
        UnoEngine engine = new UnoEngine(
                seats, new UnoRulesConfig(true, true, false), hands, List.of(), UnoCard.parse("U:R2"), UnoColor.RED, new Random(1L));

        // P0 plays R7 and swaps with P2
        engine.playCard(0, 0);
        assertEquals(Phase.PICK_SWAP_TARGET, engine.phase());
        engine.pickSwapTarget(0, 2);
        assertEquals(4, engine.handSize(0));
        assertEquals(List.of(UnoCard.parse("U:R1")), engine.hand(2));

        // P1 plays B0 (matching? No, activeColor is RED, wait: B0 is BLUE; let's verify legal vs illegal and test 0 rotate)
        assertEquals(1, engine.currentSeat());
        // P1 can't play B0 on RED R7, let's test with a fresh engine where P0 plays R0
        List<List<UnoCard>> handsZero = List.of(
                List.of(UnoCard.parse("U:R0"), UnoCard.parse("U:R1")),
                List.of(UnoCard.parse("U:B2")),
                List.of(UnoCard.parse("U:G3"), UnoCard.parse("U:G4")));
        UnoEngine zeroEngine = new UnoEngine(
                seats, UnoRulesConfig.DEFAULT, handsZero, List.of(), UnoCard.parse("U:R9"), UnoColor.RED, new Random(1L));
        zeroEngine.playCard(0, 0);
        // Direction is +1: P0's [R1] -> P1, P1's [B2] -> P2, P2's [G3,G4] -> P0
        assertEquals(List.of(UnoCard.parse("U:G3"), UnoCard.parse("U:G4")), zeroEngine.hand(0));
        assertEquals(List.of(UnoCard.parse("U:R1")), zeroEngine.hand(1));
        assertEquals(List.of(UnoCard.parse("U:B2")), zeroEngine.hand(2));
    }

    @Test
    void twoPlayerReverseActsAsSkip() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL));
        List<List<UnoCard>> hands = List.of(
                List.of(UnoCard.parse("U:RRV"), UnoCard.parse("U:R4")),
                List.of(UnoCard.parse("U:B1"), UnoCard.parse("U:B2")));
        UnoEngine engine = new UnoEngine(
                seats, UnoRulesConfig.DEFAULT, hands, List.of(), UnoCard.parse("U:R2"), UnoColor.RED, new Random(1L));
        engine.playCard(0, 0);
        assertEquals(0, engine.currentSeat());
    }

    @Test
    void unoCallAndCatchPenalizesForgetfulPlayerPlusTwo() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        List<List<UnoCard>> hands = List.of(
                List.of(UnoCard.parse("U:R3"), UnoCard.parse("U:R4")),
                List.of(UnoCard.parse("U:R5"), UnoCard.parse("U:R6")),
                List.of(UnoCard.parse("U:B1"), UnoCard.parse("U:B2")));
        List<UnoCard> draw = List.of(UnoCard.parse("U:Y1"), UnoCard.parse("U:Y2"), UnoCard.parse("U:Y3"));
        UnoEngine engine = new UnoEngine(
                seats, UnoRulesConfig.DEFAULT, hands, draw, UnoCard.parse("U:R2"), UnoColor.RED, new Random(1L));

        // P0 calls UNO before playing down to 1 -> safe from catch
        assertTrue(engine.callUno(0));
        engine.playCard(0, 0);
        assertEquals(1, engine.handSize(0));
        assertFalse(engine.catchUno(1, 0));

        // P1 forgets to call UNO -> P2 catches P1 (+2 cards!)
        engine.playCard(1, 0);
        assertEquals(1, engine.handSize(1));
        assertTrue(engine.isUnoVulnerable(1));
        assertTrue(engine.catchUno(2, 1));
        assertEquals(3, engine.handSize(1));
        assertFalse(engine.isUnoVulnerable(1));
    }

    @Test
    void fullBotGamesCompleteDeterministicallyAcrossSeeds() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("Bot1", BotDifficulty.EASY),
                SeatPlayer.bot("Bot2", BotDifficulty.NORMAL),
                SeatPlayer.bot("Bot3", BotDifficulty.HARD),
                SeatPlayer.bot("Bot4", BotDifficulty.NORMAL));
        for (long seed = 1; seed <= 10; seed++) {
            Random rng = new Random(seed);
            UnoEngine engine = new UnoEngine(seats, UnoRulesConfig.DEFAULT, rng);
            int steps = 0;
            while (!engine.isFinished() && steps < 2000) {
                engine.stepBot(engine.currentSeat(), rng);
                steps++;
            }
            assertTrue(engine.isFinished(), "Seed " + seed + " did not finish");
            assertTrue(engine.winnerSeat() >= 0 && engine.winnerSeat() < 4);
            assertEquals(0, engine.handSize(engine.winnerSeat()));
        }
    }

    private static UnoEngine unoFixture(List<List<UnoCard>> hands, UnoCard top) {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
        List<UnoCard> draw = List.of(
                UnoCard.parse("U:Y1"), UnoCard.parse("U:Y2"), UnoCard.parse("U:Y3"), UnoCard.parse("U:Y4"));
        return new UnoEngine(seats, UnoRulesConfig.DEFAULT, hands, draw, top, UnoColor.RED, new Random(1L));
    }

    private static int unoTotalCards(UnoEngine e) {
        int total = e.drawPileSize() + e.discardPileSize();
        for (int i = 0; i < 3; i++) {
            total += e.handSize(i);
        }
        return total;
    }

    @Test
    void forfeitReturnsCardsAndAdvancesTurnSafely() {
        UnoEngine engine = unoFixture(List.of(
                List.of(UnoCard.parse("U:R1"), UnoCard.parse("U:R2")),
                List.of(UnoCard.parse("U:B1"), UnoCard.parse("U:B2"), UnoCard.parse("U:G3")),
                List.of(UnoCard.parse("U:Y1"))), UnoCard.parse("U:R5"));
        int before = unoTotalCards(engine);
        int discardBefore = engine.discardPileSize();
        int drawBefore = engine.drawPileSize();
        assertEquals(0, engine.currentSeat());
        assertTrue(engine.eliminateOrForfeitSeat(1));
        assertTrue(engine.isSeatForfeited(1));
        assertEquals(0, engine.handSize(1));
        assertEquals(before, unoTotalCards(engine), "forfeited cards recycle into the discard pile bottom");
        assertEquals(discardBefore + 3, engine.discardPileSize(), "hand returns to discard pile bottom");
        assertEquals(drawBefore, engine.drawPileSize(), "draw pile untouched by the return");
        assertEquals(0, engine.currentSeat(), "non-current forfeit keeps the turn");
        assertTrue(engine.legalCardIndices(1).isEmpty());
        assertThrows(IllegalStateException.class, () -> engine.playCard(1, 0));

        // Current-seat forfeit advances to the next active seat (4-player fixture).
        List<SeatPlayer> fourSeats = List.of(
                SeatPlayer.bot("Q0", BotDifficulty.NORMAL),
                SeatPlayer.bot("Q1", BotDifficulty.NORMAL),
                SeatPlayer.bot("Q2", BotDifficulty.NORMAL),
                SeatPlayer.bot("Q3", BotDifficulty.NORMAL));
        UnoEngine four = new UnoEngine(fourSeats, UnoRulesConfig.DEFAULT, List.of(
                List.of(UnoCard.parse("U:R1")),
                List.of(UnoCard.parse("U:B1")),
                List.of(UnoCard.parse("U:Y1")),
                List.of(UnoCard.parse("U:G1"))),
                List.of(UnoCard.parse("U:Y2")), UnoCard.parse("U:R5"), UnoColor.RED, new Random(1L));
        assertTrue(four.eliminateOrForfeitSeat(0));
        assertEquals(1, four.currentSeat());
        assertTrue(four.eliminateOrForfeitSeat(1));
        assertEquals(2, four.currentSeat());

        // Down to one active seat -> that seat wins.
        UnoEngine e2 = unoFixture(List.of(
                List.of(UnoCard.parse("U:R1")),
                List.of(UnoCard.parse("U:B1"), UnoCard.parse("U:B2")),
                List.of(UnoCard.parse("U:Y1"), UnoCard.parse("U:Y2"))), UnoCard.parse("U:R5"));
        assertTrue(e2.eliminateOrForfeitSeat(1));
        assertFalse(e2.isFinished());
        assertTrue(e2.eliminateOrForfeitSeat(2));
        assertTrue(e2.isFinished());
        assertEquals(0, e2.winnerSeat());
    }

    @Test
    void forfeitDuringWildPickAndSwapPickAndZeroRotationExcludesSeat() {
        // Wild colour pick in progress
        UnoEngine wild = unoFixture(List.of(
                List.of(UnoCard.parse("U:WWD"), UnoCard.parse("U:R2")),
                List.of(UnoCard.parse("U:B1")),
                List.of(UnoCard.parse("U:Y1"), UnoCard.parse("U:Y3"))), UnoCard.parse("U:R5"));
        wild.playCard(0, 0);
        assertEquals(Phase.PICK_WILD_COLOR, wild.phase());
        assertTrue(wild.eliminateOrForfeitSeat(0));
        assertEquals(Phase.PLAYING, wild.phase());
        assertEquals(1, wild.currentSeat());

        // Swap pick in progress: forfeited target rejected
        UnoEngine swap = unoFixture(List.of(
                List.of(UnoCard.parse("U:R7"), UnoCard.parse("U:R2")),
                List.of(UnoCard.parse("U:B1")),
                List.of(UnoCard.parse("U:Y1"), UnoCard.parse("U:Y3"))), UnoCard.parse("U:R5"));
        swap.playCard(0, 0);
        assertEquals(Phase.PICK_SWAP_TARGET, swap.phase());
        assertTrue(swap.eliminateOrForfeitSeat(2));
        assertThrows(IllegalArgumentException.class, () -> swap.pickSwapTarget(0, 2));
        assertTrue(swap.eliminateOrForfeitSeat(0));
        assertEquals(Phase.FINISHED, swap.phase(), "only seat1 remains active");
        assertEquals(1, swap.winnerSeat());

        // Zero rotation skips the forfeited seat entirely
        UnoEngine zero = unoFixture(List.of(
                List.of(UnoCard.parse("U:R0"), UnoCard.parse("U:R2")),
                List.of(UnoCard.parse("U:B1"), UnoCard.parse("U:B2"), UnoCard.parse("U:B3")),
                List.of(UnoCard.parse("U:Y1"))), UnoCard.parse("U:R5"));
        assertTrue(zero.eliminateOrForfeitSeat(1));
        zero.playCard(0, 0);
        assertEquals(0, zero.handSize(1), "forfeited seat keeps empty hand through rotation");
        assertEquals(1, zero.handSize(0), "hands rotate only among active seats");
        assertEquals(1, zero.handSize(2));
        assertFalse(zero.isSeatForfeited(0));
    }

    @Test
    void reverseActsAsSkipWhenEffectivelyTwoPlayersRemain() {
        UnoEngine engine = unoFixture(List.of(
                List.of(UnoCard.parse("U:RRV"), UnoCard.parse("U:R2")),
                List.of(UnoCard.parse("U:B1"), UnoCard.parse("U:B2")),
                List.of(UnoCard.parse("U:Y1"))), UnoCard.parse("U:R5"));
        assertTrue(engine.eliminateOrForfeitSeat(2));
        assertEquals(1, engine.direction());
        engine.playCard(0, 0); // REVERSE with only seats 0,1 active
        assertEquals(1, engine.direction(), "direction must not flip with effectively 2 players");
        assertEquals(0, engine.currentSeat(), "reverse acts as skip back to self in 2-player play");
    }
}
