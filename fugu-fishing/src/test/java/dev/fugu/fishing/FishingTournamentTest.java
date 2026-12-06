package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.fishing.FishingTournamentService.LeaderboardEntry;
import dev.fugu.fishing.FishingTournamentService.Mode;
import dev.fugu.fishing.FishingTournamentService.PureSession;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FishingTournamentTest {
    @Test
    void biggestSizeModeRanksMaxSizeAndBreaksTiesByEarlierCatch() {
        PureSession session = new PureSession(Mode.BIGGEST_SIZE, "", "", 1_000L, 600);
        UUID p1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID p2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        FishSpecies maguro = FishCatalog.find("kuromaguro").orElseThrow();

        session.recordCatch(p1, "Alice", new StoredFish("kuromaguro", FishRarity.RARE, 120.0, 30.0, p1, "Alice", 2_000L, false), maguro, 2_000L);
        session.recordCatch(p1, "Alice", new StoredFish("kuromaguro", FishRarity.RARE, 90.0, 15.0, p1, "Alice", 3_000L, false), maguro, 3_000L);
        session.recordCatch(p2, "Bob", new StoredFish("kuromaguro", FishRarity.RARE, 120.0, 30.0, p2, "Bob", 4_000L, false), maguro, 4_000L);

        List<LeaderboardEntry> board = session.leaderboard();
        assertEquals(2, board.size());
        assertEquals(p1, board.get(0).playerId());
        assertEquals(120.0, board.get(0).score(), 1e-6);
        assertEquals("120.0 cm", board.get(0).scoreText());
        assertEquals(2, board.get(0).catches());
        assertEquals(p2, board.get(1).playerId());
    }

    @Test
    void rarityPointsAndTargetSpeciesModesScoreAccurately() {
        UUID p1 = UUID.fromString("33333333-3333-3333-3333-333333333333");
        UUID p2 = UUID.fromString("44444444-4444-4444-4444-444444444444");
        FishSpecies funa = FishCatalog.find("funa").orElseThrow();
        FishSpecies whale = FishCatalog.find("starlight_whale").orElseThrow();

        PureSession ptsSession = new PureSession(Mode.RARITY_POINTS, "", "", 1_000L, 600);
        ptsSession.recordCatch(p1, "Alice", new StoredFish("funa", FishRarity.COMMON, 25.0, 0.2, p1, "Alice", 2_000L, false), funa, 2_000L);
        ptsSession.recordCatch(p2, "Bob", new StoredFish("starlight_whale", FishRarity.LEGENDARY, 300.0, 500.0, p2, "Bob", 3_000L, false), whale, 3_000L);
        List<LeaderboardEntry> ptsBoard = ptsSession.leaderboard();
        assertEquals(p2, ptsBoard.get(0).playerId());
        assertEquals(50.0, ptsBoard.get(0).score(), 1e-6);
        assertEquals("50 pt", ptsBoard.get(0).scoreText());
        assertEquals(1.0, ptsBoard.get(1).score(), 1e-6);

        PureSession targetSession = new PureSession(Mode.TARGET_SPECIES, "funa", "フナ", 1_000L, 600);
        assertFalse(targetSession.recordCatch(p2, "Bob", new StoredFish("starlight_whale", FishRarity.LEGENDARY, 300.0, 500.0, p2, "Bob", 3_000L, false), whale, 3_000L));
        assertTrue(targetSession.recordCatch(p1, "Alice", new StoredFish("funa", FishRarity.COMMON, 25.0, 0.2, p1, "Alice", 4_000L, false), funa, 4_000L));
        List<LeaderboardEntry> targetBoard = targetSession.leaderboard();
        assertEquals(1, targetBoard.size());
        assertEquals("1 匹", targetBoard.get(0).scoreText());
    }

    @Test
    void modeParsingVoteThresholdAndPrizesMatchSpec() {
        assertEquals(Mode.BIGGEST_SIZE, Mode.parse("LARGEST").orElseThrow());
        assertEquals(Mode.RARITY_POINTS, Mode.parse("points").orElseThrow());
        assertEquals(Mode.TARGET_SPECIES, Mode.parse("TARGET_SPECIES").orElseThrow());
        assertTrue(Mode.parse("unknown").isEmpty());

        assertEquals(1, FishingTournamentService.voteNeeded(1));
        assertEquals(2, FishingTournamentService.voteNeeded(2));
        assertEquals(2, FishingTournamentService.voteNeeded(10));

        FishingConfig cfg = FishingConfig.defaults();
        assertEquals(5_000L, FishingTournamentService.prizeForRank(cfg, 1));
        assertEquals(2_500L, FishingTournamentService.prizeForRank(cfg, 2));
        assertEquals(1_200L, FishingTournamentService.prizeForRank(cfg, 3));
        assertEquals(500L, FishingTournamentService.prizeForRank(cfg, 4));

        String barTitle =
                FishingTournamentService.formatBossBarTitle(
                        Mode.BIGGEST_SIZE, "", 595, List.of());
        assertTrue(barTitle.startsWith("§e§l釣り大会 §f最大サイズ部門 §7[09:55]"));
    }
}
