package dev.fugu.lounge.cards;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import dev.fugu.lounge.cards.DaifugoEngine.ComboType;
import dev.fugu.lounge.cards.DaifugoEngine.DaifugoRulesConfig;
import dev.fugu.lounge.cards.DaifugoEngine.PlayValidation;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DaifugoEngineTest {

    private static List<SeatPlayer> threeBots() {
        return List.of(
                SeatPlayer.bot("P0", BotDifficulty.NORMAL),
                SeatPlayer.bot("P1", BotDifficulty.NORMAL),
                SeatPlayer.bot("P2", BotDifficulty.NORMAL));
    }

    @Test
    void deck54IntegrityAndRoundTrip() {
        List<PlayingCard> deck = PlayingCard.standardDeck54();
        assertEquals(54, deck.size());
        Set<PlayingCard> unique = new HashSet<>(deck);
        assertEquals(54, unique.size());
        for (PlayingCard c : deck) {
            assertEquals(c, PlayingCard.parse(c.code()));
        }
    }

    @Test
    void revolutionReversesStrengthWhileJokerStaysHighest() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("H5"), PlayingCard.parse("D5"), PlayingCard.parse("C5"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("S2"), PlayingCard.parse("S3"), PlayingCard.parse("JR")),
                List.of(PlayingCard.parse("S7"), PlayingCard.parse("S8")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        // P0 plays quad 5s -> Revolution + field clears when P1/P2 pass
        PlayValidation v = engine.play(0, List.of(0, 1, 2, 3));
        assertTrue(v.triggersRevolution());
        assertTrue(engine.isRevolutionActive());
        engine.pass(1);
        engine.pass(2);
        // P0 leads S9
        engine.play(0, List.of(0));
        // Under Revolution, S2 is weakest -> cannot beat S9, while S3 is strongest normal -> beats S9!
        int s2Idx = engine.hand(1).indexOf(PlayingCard.parse("S2"));
        int s3Idx = engine.hand(1).indexOf(PlayingCard.parse("S3"));
        int jrIdx = engine.hand(1).indexOf(PlayingCard.parse("JR"));
        assertFalse(engine.validatePlay(1, List.of(s2Idx)).valid());
        assertTrue(engine.validatePlay(1, List.of(s3Idx)).valid());
        assertTrue(engine.validatePlay(1, List.of(jrIdx)).valid());
    }

    @Test
    void eightClearClearsFieldAndKeepsTurn() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S8"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("HA"), PlayingCard.parse("H2")),
                List.of(PlayingCard.parse("CA"), PlayingCard.parse("C2")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        PlayValidation v = engine.play(0, List.of(0));
        assertTrue(v.triggersEightClear());
        assertNull(engine.fieldComboType());
        assertEquals(0, engine.currentSeat());
    }

    @Test
    void suitShibariLocksSuitAfterTwoConsecutiveMatchingSuits() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S4"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("S6"), PlayingCard.parse("H7")),
                List.of(PlayingCard.parse("HA"), PlayingCard.parse("SA")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        engine.play(0, List.of(0)); // S4
        assertFalse(engine.isShibariActive());
        PlayValidation v = engine.play(1, List.of(0)); // S6 -> locks SPADE!
        assertTrue(v.triggersShibari());
        assertTrue(engine.isShibariActive());
        assertEquals(Set.of(Suit.SPADE), engine.lockedSuits());
        int haIdx = engine.hand(2).indexOf(PlayingCard.parse("HA"));
        int saIdx = engine.hand(2).indexOf(PlayingCard.parse("SA"));
        assertFalse(engine.validatePlay(2, List.of(haIdx)).valid());
        assertTrue(engine.validatePlay(2, List.of(saIdx)).valid());
    }

    @Test
    void stairsWithJokerAndSpadeThreeCounterWorkCorrectly() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S3"), PlayingCard.parse("S5"), PlayingCard.parse("JR"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("S6"), PlayingCard.parse("S7"), PlayingCard.parse("S8"), PlayingCard.parse("JB"), PlayingCard.parse("H9")),
                List.of(PlayingCard.parse("S3"), PlayingCard.parse("C4")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        // P0 plays S3-S5-JR as 3-card stairs (S3-S4-S5)
        int i3 = engine.hand(0).indexOf(PlayingCard.parse("S3"));
        int i5 = engine.hand(0).indexOf(PlayingCard.parse("S5"));
        int iJr = engine.hand(0).indexOf(PlayingCard.parse("JR"));
        PlayValidation v = engine.play(0, List.of(i3, i5, iJr));
        assertEquals(ComboType.STAIRS, v.comboType());

        // P1 beats with S6-S7-S8 (and triggers Spade shibari!)
        int i6 = engine.hand(1).indexOf(PlayingCard.parse("S6"));
        int i7 = engine.hand(1).indexOf(PlayingCard.parse("S7"));
        int i8 = engine.hand(1).indexOf(PlayingCard.parse("S8"));
        PlayValidation v2 = engine.play(1, List.of(i6, i7, i8));
        assertEquals(ComboType.STAIRS, v2.comboType());
        assertTrue(v2.triggersEightClear()); // contains 8 -> clears field!
        assertEquals(1, engine.currentSeat());

        // P1 plays single Black Joker -> P2 counters with Spade 3!
        int jbIdx = engine.hand(1).indexOf(PlayingCard.parse("JB"));
        engine.play(1, List.of(jbIdx));
        int p2S3 = engine.hand(2).indexOf(PlayingCard.parse("S3"));
        PlayValidation counter = engine.play(2, List.of(p2S3));
        assertTrue(counter.triggersSpadeThreeCounter());
        assertNull(engine.fieldComboType());
        assertEquals(2, engine.currentSeat());
    }

    @Test
    void forbiddenFinishPlacesPlayerAtBottomRank() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S2")),
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("H6"), PlayingCard.parse("HK")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        PlayValidation v = engine.play(0, List.of(0)); // finishing on S2 = foul finish!
        assertTrue(v.forbiddenFinish());
        assertTrue(engine.isSeatFinished(0));
        // Play out remaining seats
        Random rng = new Random(7L);
        int guard = 0;
        while (!engine.isFinished() && guard++ < 50) {
            engine.stepBot(engine.currentSeat(), rng);
        }
        assertTrue(engine.isFinished());
        assertEquals("大貧民", engine.rankTitle(0));
    }

    @Test
    void fullBotGamesCompleteAcrossMultipleSeeds() {
        List<SeatPlayer> seats = List.of(
                SeatPlayer.bot("B0", BotDifficulty.EASY),
                SeatPlayer.bot("B1", BotDifficulty.NORMAL),
                SeatPlayer.bot("B2", BotDifficulty.HARD),
                SeatPlayer.bot("B3", BotDifficulty.NORMAL));
        for (long seed = 1; seed <= 10; seed++) {
            Random rng = new Random(seed);
            DaifugoEngine engine = new DaifugoEngine(seats, DaifugoRulesConfig.DEFAULT, rng);
            int steps = 0;
            while (!engine.isFinished() && steps < 1500) {
                engine.stepBot(engine.currentSeat(), rng);
                steps++;
            }
            assertTrue(engine.isFinished(), "Seed " + seed + " failed to finish");
            assertEquals(4, engine.rankings().size());
            assertEquals("大富豪", engine.rankTitle(engine.rankings().get(0)));
            assertEquals("大貧民", engine.rankTitle(engine.rankings().get(3)));
        }
    }

    @Test
    void eightFinishForbiddenOnlyWhenEightClearEnabled() {
        List<List<PlayingCard>> handsAllowed = List.of(
                List.of(PlayingCard.parse("S8")),
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("H6"), PlayingCard.parse("HK")));
        DaifugoRulesConfig noEightClear = new DaifugoRulesConfig(true, false, true, true, true, true);
        DaifugoEngine allowedEngine = new DaifugoEngine(threeBots(), noEightClear, handsAllowed, 0);
        PlayValidation vAllowed = allowedEngine.play(0, List.of(0));
        assertFalse(vAllowed.forbiddenFinish(), "Finishing on 8 must be allowed when eightClear=false");
        assertEquals(0, allowedEngine.rankings().get(0));

        List<List<PlayingCard>> handsForbidden = List.of(
                List.of(PlayingCard.parse("S8")),
                List.of(PlayingCard.parse("S5"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("H6"), PlayingCard.parse("HK")));
        DaifugoEngine forbiddenEngine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, handsForbidden, 0);
        PlayValidation vForbidden = forbiddenEngine.play(0, List.of(0));
        assertTrue(vForbidden.forbiddenFinish(), "Finishing on 8 must be forbidden when eightClear=true");
    }

    @Test
    void forfeitSeatIsWorstRankSkippedAndGameFinishesWithOneLeft() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S3"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("H4"), PlayingCard.parse("H9")),
                List.of(PlayingCard.parse("C5"), PlayingCard.parse("CA")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        assertTrue(engine.eliminateOrForfeitSeat(2));
        assertTrue(engine.isSeatForfeited(2));
        assertEquals(0, engine.handSize(2));
        assertEquals(2, engine.rankings().get(engine.rankings().size() - 1),
                "forfeited seat is fixed at the worst rank");
        assertFalse(engine.isFinished());

        // Current-seat forfeit advances safely (field empty here)
        assertTrue(engine.eliminateOrForfeitSeat(0));
        assertTrue(engine.isFinished(), "one active seat left finishes the game");
        assertEquals(1, engine.rankings().get(0));
        assertEquals("大富豪", engine.rankTitle(1));
        assertEquals("大貧民", engine.rankTitle(engine.rankings().get(2)));
    }

    @Test
    void forfeitFieldLeaderFlowsField() {
        List<List<PlayingCard>> hands = List.of(
                List.of(PlayingCard.parse("S3"), PlayingCard.parse("S9")),
                List.of(PlayingCard.parse("H4"), PlayingCard.parse("H9")),
                List.of(PlayingCard.parse("C5"), PlayingCard.parse("CA")));
        DaifugoEngine engine = new DaifugoEngine(threeBots(), DaifugoRulesConfig.DEFAULT, hands, 0);
        engine.play(0, List.of(0)); // S3 played, seat1 to act
        assertEquals(1, engine.currentSeat());
        assertTrue(engine.eliminateOrForfeitSeat(0));
        assertNull(engine.fieldComboType(), "field flows when its leader forfeits");
        assertEquals(1, engine.currentSeat());
        assertFalse(engine.isFinished());
    }
}
