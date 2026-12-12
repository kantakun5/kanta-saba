package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HuntB190BossAndColosseumTest {
    @Test
    void allFourBossKitsParseWithAliasesScalesAndMetadata() {
        assertEquals(5, HuntKitKind.values().length);
        assertEquals(HuntKitKind.IGNIS_REX, HuntKitKind.parse("ignis_rex").orElseThrow());
        assertEquals(HuntKitKind.IGNIS_REX, HuntKitKind.parse("ignis").orElseThrow());
        assertEquals(HuntKitKind.IGNIS_REX, HuntKitKind.parse("rex").orElseThrow());
        assertEquals(HuntKitKind.IGNIS_REX, HuntKitKind.parse("イグニス").orElseThrow());
        assertEquals(HuntKitKind.IGNIS_REX, HuntKitKind.parse("紅蓮竜帝").orElseThrow());
        assertEquals(HuntKitKind.IGNIS_REX, HuntKitKind.parse("紅蓮竜帝・イグニスレックス").orElseThrow());

        assertEquals(HuntKitKind.GLACIES_MECH, HuntKitKind.parse("glacies_mech").orElseThrow());
        assertEquals(HuntKitKind.GLACIES_MECH, HuntKitKind.parse("glacies").orElseThrow());
        assertEquals(HuntKitKind.GLACIES_MECH, HuntKitKind.parse("mech").orElseThrow());
        assertEquals(HuntKitKind.GLACIES_MECH, HuntKitKind.parse("グラキエス").orElseThrow());
        assertEquals(HuntKitKind.GLACIES_MECH, HuntKitKind.parse("氷結機神").orElseThrow());
        assertEquals(HuntKitKind.GLACIES_MECH, HuntKitKind.parse("氷結機神・グラキエス").orElseThrow());

        assertEquals(1.0d, HuntKitKind.NIKILLUM.hpMultiplier(), 1.0e-9d);
        assertEquals(1.1d, HuntKitKind.CHOGATH.hpMultiplier(), 1.0e-9d);
        assertEquals(1.25d, HuntKitKind.IGNIS_REX.hpMultiplier(), 1.0e-9d);
        assertEquals(1.35d, HuntKitKind.GLACIES_MECH.hpMultiplier(), 1.0e-9d);

        assertEquals(Material.IRON_SWORD, HuntKitKind.NIKILLUM.icon());
        assertEquals(Material.AMETHYST_SHARD, HuntKitKind.CHOGATH.icon());
        assertEquals(Material.BLAZE_POWDER, HuntKitKind.IGNIS_REX.icon());
        assertEquals(Material.BLUE_ICE, HuntKitKind.GLACIES_MECH.icon());

        assertFalse(HuntKitKind.NIKILLUM.hasDefeatClip());
        assertTrue(HuntKitKind.CHOGATH.hasDefeatClip());
        assertTrue(HuntKitKind.IGNIS_REX.hasDefeatClip());
        assertTrue(HuntKitKind.GLACIES_MECH.hasDefeatClip());

        for (HuntKitKind kind : HuntKitKind.values()) {
            assertEquals(4, kind.moveLoreLines().size(), "4 move lore lines for " + kind.id());
            assertFalse(kind.difficulty().isBlank());
            assertFalse(kind.recommendedPlayers().isBlank());
        }

        YamlConfiguration cfg = new YamlConfiguration();
        assertEquals(1.85d, HuntKitKind.IGNIS_REX.bossScale(cfg), 1.0e-9d);
        assertEquals(1.80d, HuntKitKind.GLACIES_MECH.bossScale(cfg), 1.0e-9d);
        cfg.set("hunt.ignis-scale", 2.10d);
        cfg.set("hunt.glacies-scale", 2.05d);
        assertEquals(2.10d, HuntKitKind.IGNIS_REX.bossScale(cfg), 1.0e-9d);
        assertEquals(2.05d, HuntKitKind.GLACIES_MECH.bossScale(cfg), 1.0e-9d);
        cfg.set("hunt.ignis-scale", -3.0d);
        cfg.set("hunt.glacies-scale", 0.0d);
        assertEquals(1.85d, HuntKitKind.IGNIS_REX.bossScale(cfg), 1.0e-9d);
        assertEquals(1.80d, HuntKitKind.GLACIES_MECH.bossScale(cfg), 1.0e-9d);
    }

    @Test
    void ignisAndGlaciesMovesGateByPhase() {
        assertEquals(2, HuntIgnisMove.pooledCount(HuntPhase.ONE));
        assertEquals(3, HuntIgnisMove.pooledCount(HuntPhase.TWO));
        assertEquals(4, HuntIgnisMove.pooledCount(HuntPhase.THREE));
        assertTrue(HuntIgnisMove.FLAME_SWEEP.unlocked(HuntPhase.ONE));
        assertTrue(HuntIgnisMove.TAIL_WHIP.unlocked(HuntPhase.ONE));
        assertFalse(HuntIgnisMove.METEOR_STOMP.unlocked(HuntPhase.ONE));
        assertTrue(HuntIgnisMove.METEOR_STOMP.unlocked(HuntPhase.TWO));
        assertFalse(HuntIgnisMove.INFERNO_NOVA.unlocked(HuntPhase.TWO));
        assertTrue(HuntIgnisMove.INFERNO_NOVA.unlocked(HuntPhase.THREE));

        assertEquals(2, HuntGlaciesMove.pooledCount(HuntPhase.ONE));
        assertEquals(3, HuntGlaciesMove.pooledCount(HuntPhase.TWO));
        assertEquals(4, HuntGlaciesMove.pooledCount(HuntPhase.THREE));
        assertTrue(HuntGlaciesMove.FROST_LANCE.unlocked(HuntPhase.ONE));
        assertTrue(HuntGlaciesMove.CRYO_PRISON.unlocked(HuntPhase.ONE));
        assertFalse(HuntGlaciesMove.BLIZZARD_RING.unlocked(HuntPhase.ONE));
        assertTrue(HuntGlaciesMove.BLIZZARD_RING.unlocked(HuntPhase.TWO));
        assertFalse(HuntGlaciesMove.ABSOLUTE_ZERO.unlocked(HuntPhase.TWO));
        assertTrue(HuntGlaciesMove.ABSOLUTE_ZERO.unlocked(HuntPhase.THREE));

        Random rng = new Random(190);
        for (int i = 0; i < 40; i++) {
            assertTrue(HuntIgnisMove.pick(HuntPhase.ONE, rng).unlocked(HuntPhase.ONE));
            assertTrue(HuntGlaciesMove.pick(HuntPhase.TWO, rng).unlocked(HuntPhase.TWO));
        }
    }

    @Test
    void cuesHaveExactClipNamesAndDefeatHoldsLast() {
        assertEquals("flame_sweep", HuntCues.FLAME_SWEEP.clip());
        assertEquals("meteor_stomp", HuntCues.METEOR_STOMP.clip());
        assertEquals("tail_whip", HuntCues.TAIL_WHIP.clip());
        assertEquals("inferno_nova", HuntCues.INFERNO_NOVA.clip());
        assertEquals("frost_lance", HuntCues.FROST_LANCE.clip());
        assertEquals("blizzard_ring", HuntCues.BLIZZARD_RING.clip());
        assertEquals("cryo_prison", HuntCues.CRYO_PRISON.clip());
        assertEquals("absolute_zero", HuntCues.ABSOLUTE_ZERO.clip());
        assertEquals("fugu_cue_inferno_nova", HuntCues.INFERNO_NOVA.tag());
        assertEquals("fugu_cue_absolute_zero", HuntCues.ABSOLUTE_ZERO.tag());

        for (HuntCues cue : HuntCues.values()) {
            assertEquals(cue == HuntCues.DEFEAT, cue.holdLast(), "holdLast mismatch for " + cue);
        }
    }

    @Test
    void scaledBossHealthAppliesPartyAndBossMultipliersAndClamps() {
        assertEquals(400.0d, HuntRules.scaledBossHealth(400.0d, 1, HuntKitKind.NIKILLUM), 1.0e-9d);
        assertEquals(580.0d, HuntRules.scaledBossHealth(400.0d, 2, HuntKitKind.NIKILLUM), 1.0e-9d);
        assertEquals(500.0d, HuntRules.scaledBossHealth(400.0d, 1, HuntKitKind.IGNIS_REX), 1.0e-9d);
        assertEquals(1269.0d, HuntRules.scaledBossHealth(400.0d, 4, HuntKitKind.GLACIES_MECH), 1.0e-9d);
        assertEquals(400.0d, HuntRules.scaledBossHealth(400.0d, 0, HuntKitKind.NIKILLUM), 1.0e-9d);
        assertEquals(HuntRules.MIN_BOSS_HEALTH, HuntRules.scaledBossHealth(-10.0d, 3, HuntKitKind.CHOGATH), 1.0e-9d);
        assertEquals(HuntRules.MIN_BOSS_HEALTH, HuntRules.scaledBossHealth(Double.NaN, 2, HuntKitKind.IGNIS_REX), 1.0e-9d);
        assertEquals(HuntRules.MAX_BOSS_HEALTH, HuntRules.scaledBossHealth(400.0d, 250, HuntKitKind.GLACIES_MECH), 1.0e-9d);
    }

    @Test
    void colosseumGeometryAndReturnTrackingWorkPurely() {
        assertEquals(HuntColosseumService.BlockRole.FLOOR_EMBLEM, HuntColosseumService.classify(0, -1, 0));
        assertEquals(HuntColosseumService.BlockRole.FLOOR_STONE, HuntColosseumService.classify(10, -1, 0));
        assertEquals(HuntColosseumService.BlockRole.FLOOR_RIM, HuntColosseumService.classify(24, -1, 0));
        assertTrue(HuntColosseumService.isInsideBattleFloor(24, 0));
        assertFalse(HuntColosseumService.isInsideBattleFloor(25, 0));

        assertTrue(HuntColosseumService.isCornerPillar(17, 17));
        assertTrue(HuntColosseumService.isCornerPillar(-17, 17));
        assertEquals(HuntColosseumService.BlockRole.PILLAR_COLUMN, HuntColosseumService.classify(17, 3, -17));
        assertEquals(HuntColosseumService.BlockRole.PILLAR_LIGHT, HuntColosseumService.classify(-17, 7, -17));

        assertEquals(1, HuntColosseumService.seatingHeightForRadius(25.0d));
        assertEquals(3, HuntColosseumService.seatingHeightForRadius(26.0d));
        assertEquals(5, HuntColosseumService.seatingHeightForRadius(27.0d));
        assertEquals(8, HuntColosseumService.seatingHeightForRadius(28.0d));
        assertEquals(HuntColosseumService.BlockRole.SEATING_TIER, HuntColosseumService.classify(26, 2, 0));
        assertEquals(HuntColosseumService.BlockRole.OUTER_WALL, HuntColosseumService.classify(28, 6, 0));
        assertEquals(
                HuntColosseumService.BlockRole.BARRIER_CONTAINMENT,
                HuntColosseumService.classify(0, HuntColosseumService.CONTAINMENT_HEIGHT, 0));
        assertTrue(HuntColosseumService.isColosseumWorldName("fugu_hunt_arena", null));
        assertFalse(HuntColosseumService.isColosseumWorldName("world", null));

        HuntColosseumService svc = new HuntColosseumService(null);
        UUID playerId = UUID.randomUUID();
        Location first = new Location(null, 100.0d, 70.0d, -50.0d);
        Location second = new Location(null, 200.0d, 80.0d, 10.0d);
        svc.rememberReturnLocation(playerId, first);
        svc.rememberReturnLocation(playerId, second);
        assertTrue(svc.hasReturnLocation(playerId));
        assertEquals(100.0d, svc.peekReturnLocation(playerId).orElseThrow().getX(), 1.0e-9d);
        svc.clearReturnLocation(playerId);
        assertFalse(svc.hasReturnLocation(playerId));
    }

    @Test
    void komaLootPlannerSupportsNewBossesCleanly() {
        assertEquals("ignis_rex", HuntKomaLootPlanner.normalizeBossKitId("ignis"));
        assertEquals("glacies_mech", HuntKomaLootPlanner.normalizeBossKitId("グラキエス"));
        assertEquals(
                "紅蓮竜帝・イグニスレックス お宝コマバトル",
                HuntKomaLootPlanner.battleTitle("ignis_rex", ""));
        RandomGenerator zeroRng =
                new RandomGenerator() {
                    @Override
                    public long nextLong() {
                        return 0L;
                    }

                    @Override
                    public int nextInt(int bound) {
                        return 0;
                    }
                };
        HuntKomaLootPlanner.PlannedEntry gear =
                HuntKomaLootPlanner.rollEntry(
                        "e1",
                        HuntKomaLootPlanner.PlannedTier.GRAND,
                        HuntKitKind.GLACIES_MECH.id(),
                        HuntKitKind.GLACIES_MECH.displayName(),
                        zeroRng);
        assertEquals(HuntKomaLootPlanner.RewardKind.CRAZY_GEAR_HUNT_BOSS, gear.kind());
        assertTrue(gear.displayName().contains("氷結機神・グラキエス"));
        assertTrue(gear.loreLines().stream().anyMatch(l -> l.contains("glacies_mech")));
    }

    @Test
    void p0SpawnerHealthClampsToLiveAttributeMax() {
        assertEquals(2048.0d, HuntSpawner.clampHealth(2241.0d, 2048.0d), 1.0e-9d);
        assertEquals(1024.0d, HuntSpawner.clampHealth(1269.0d, 1024.0d), 1.0e-9d);
        assertEquals(500.0d, HuntSpawner.clampHealth(500.0d, 2048.0d), 1.0e-9d);
        assertEquals(1.0d, HuntSpawner.clampHealth(-50.0d, 2048.0d), 1.0e-9d);
        assertEquals(1.0d, HuntSpawner.clampHealth(Double.NaN, 2048.0d), 1.0e-9d);
        assertEquals(20.0d, HuntSpawner.clampHealth(400.0d, 0.0d), 1.0e-9d);
    }

    @Test
    void p1StaleUnlockGuardBlocksAfterShutdownOrInterrupt() {
        assertTrue(HuntBossKit.shouldUnlock(false, true, 5, 5, true));
        assertFalse(HuntBossKit.shouldUnlock(true, true, 5, 5, true));
        assertFalse(HuntBossKit.shouldUnlock(false, false, 5, 5, true));
        assertFalse(HuntBossKit.shouldUnlock(false, true, 6, 5, true));
        assertFalse(HuntBossKit.shouldUnlock(false, true, 5, 5, false));
    }

    @Test
    void p1VoidRescueThresholdAndCustomArenaPersistence(@TempDir Path tempDir) throws Exception {
        assertTrue(HuntColosseumService.shouldRescueFromVoid(53.9d));
        assertTrue(HuntColosseumService.shouldRescueFromVoid(-10.0d));
        assertFalse(HuntColosseumService.shouldRescueFromVoid(54.0d));
        assertFalse(HuntColosseumService.shouldRescueFromVoid(64.0d));

        File dataFolder = tempDir.toFile();
        HuntStateStore emptyStore = new HuntStateStore(dataFolder, Logger.getLogger("test"));
        assertFalse(emptyStore.hasStoredArena());
        assertTrue(HuntService.shouldPersistAutoColosseum(emptyStore.hasStoredArena()));

        Files.writeString(
                tempDir.resolve("hunt-state.yml"),
                "arena:\n  world: custom_raid_world\n  x: 10.0\n  y: 70.0\n  z: -20.0\n");
        HuntStateStore customStore = new HuntStateStore(dataFolder, Logger.getLogger("test"));
        assertTrue(customStore.hasStoredArena());
        assertEquals("custom_raid_world", customStore.storedArenaWorld().orElseThrow());
        assertTrue(customStore.arena().isEmpty());
        assertFalse(HuntService.shouldPersistAutoColosseum(customStore.hasStoredArena()));
    }

    @Test
    void p1ArenaClampsBlinkLandingsAndSummonAddsInsideFloor() {
        Location center = new Location(null, 0.5d, 64.0d, 0.5d);
        Location wildBlink = new Location(null, 42.0d, 78.0d, 0.5d);
        Location clampedBlink = HuntBossKit.clampBlinkLanding(center, wildBlink, 24.0d, 24.0d);
        double blinkDist = Math.hypot(clampedBlink.getX() - center.getX(), clampedBlink.getZ() - center.getZ());
        assertTrue(blinkDist <= 21.0d, "Blink landing must stay within BOSS_INSET");
        assertEquals(64.0d, clampedBlink.getY(), 1.0e-9d);

        Location voidAdd = new Location(null, 0.5d, 60.0d, 35.0d);
        Location clampedAdd = HuntBossKit.clampAddSpawn(center, voidAdd, 24.0d, 24.0d);
        double addDist = Math.hypot(clampedAdd.getX() - center.getX(), clampedAdd.getZ() - center.getZ());
        assertTrue(addDist <= 22.0d, "Add spawn must stay inside safe floor radius");
        assertEquals(64.0d, clampedAdd.getY(), 1.0e-9d);
    }

    @Test
    void option1aInitialAddsSoloForB190BossesAndThemedAddNames() {
        assertEquals(0, HuntKitKind.IGNIS_REX.initialAdds(4));
        assertEquals(0, HuntKitKind.GLACIES_MECH.initialAdds(4));
        assertEquals(0, HuntKitKind.IGNIS_REX.initialAdds(10));
        assertEquals(0, HuntKitKind.GLACIES_MECH.initialAdds(1));
        assertEquals(4, HuntKitKind.NIKILLUM.initialAdds(4));
        assertEquals(4, HuntKitKind.CHOGATH.initialAdds(4));
        assertEquals(0, HuntKitKind.NIKILLUM.initialAdds(-2));
        assertEquals(0, HuntKitKind.CHOGATH.initialAdds(-5));

        TextComponent ignisName = (TextComponent) HuntSpawner.addDisplayName(HuntKitKind.IGNIS_REX, false);
        assertEquals("紅蓮眷属", ignisName.content());
        assertEquals(NamedTextColor.RED, ignisName.color());

        TextComponent glaciesName = (TextComponent) HuntSpawner.addDisplayName(HuntKitKind.GLACIES_MECH, false);
        assertEquals("氷結眷属", glaciesName.content());
        assertEquals(NamedTextColor.AQUA, glaciesName.color());

        TextComponent stealthName = (TextComponent) HuntSpawner.addDisplayName(HuntKitKind.IGNIS_REX, true);
        assertEquals("潜伏眷属", stealthName.content());

        TextComponent legacyName = (TextComponent) HuntSpawner.addDisplayName(HuntKitKind.NIKILLUM, false);
        assertEquals("ゾンビ眷属", legacyName.content());
    }

    @Test
    void colosseumIntactSentinelsCoverAllFourPillarsFourOuterWallsAndPreloadChunks() {
        HuntColosseumService.BlockPos emblem = HuntColosseumService.centerEmblemSentinel();
        assertEquals(new HuntColosseumService.BlockPos(0, 63, 0), emblem);
        assertEquals(
                HuntColosseumService.BlockRole.FLOOR_EMBLEM,
                HuntColosseumService.classify(emblem.x(), emblem.y() - HuntColosseumService.FLOOR_Y, emblem.z()));

        HuntColosseumService.BlockPos roof = HuntColosseumService.containmentRoofSentinel();
        assertEquals(
                new HuntColosseumService.BlockPos(0, HuntColosseumService.FLOOR_Y + HuntColosseumService.CONTAINMENT_HEIGHT, 0),
                roof);
        assertEquals(
                HuntColosseumService.BlockRole.BARRIER_CONTAINMENT,
                HuntColosseumService.classify(roof.x(), roof.y() - HuntColosseumService.FLOOR_Y, roof.z()));

        List<HuntColosseumService.BlockPos> pillars = HuntColosseumService.cornerPillarSentinels();
        assertEquals(4, pillars.size());
        assertEquals(4, new HashSet<>(pillars).size());
        assertTrue(
                Set.copyOf(pillars)
                        .equals(
                                Set.of(
                                        new HuntColosseumService.BlockPos(-17, 68, -17),
                                        new HuntColosseumService.BlockPos(-17, 68, 17),
                                        new HuntColosseumService.BlockPos(17, 68, -17),
                                        new HuntColosseumService.BlockPos(17, 68, 17))));
        for (HuntColosseumService.BlockPos p : pillars) {
            assertTrue(HuntColosseumService.isCornerPillar(p.x(), p.z()));
            assertEquals(
                    HuntColosseumService.BlockRole.PILLAR_COLUMN,
                    HuntColosseumService.classify(p.x(), p.y() - HuntColosseumService.FLOOR_Y, p.z()));
        }

        List<HuntColosseumService.BlockPos> walls = HuntColosseumService.outerWallSentinels();
        assertEquals(4, walls.size());
        assertEquals(4, new HashSet<>(walls).size());
        assertTrue(
                Set.copyOf(walls)
                        .equals(
                                Set.of(
                                        new HuntColosseumService.BlockPos(28, 68, 0),
                                        new HuntColosseumService.BlockPos(-28, 68, 0),
                                        new HuntColosseumService.BlockPos(0, 68, 28),
                                        new HuntColosseumService.BlockPos(0, 68, -28))));
        for (HuntColosseumService.BlockPos w : walls) {
            assertEquals(
                    HuntColosseumService.BlockRole.OUTER_WALL,
                    HuntColosseumService.classify(w.x(), w.y() - HuntColosseumService.FLOOR_Y, w.z()));
        }

        assertTrue(
                HuntColosseumService.coversColosseumChunks(
                        HuntColosseumService.PRELOAD_CHUNK_MIN,
                        HuntColosseumService.PRELOAD_CHUNK_MAX,
                        HuntColosseumService.PRELOAD_CHUNK_MIN,
                        HuntColosseumService.PRELOAD_CHUNK_MAX));
        assertFalse(HuntColosseumService.coversColosseumChunks(-1, 1, -1, 1));
    }

    @Test
    void lobbyGuiPolishDifficultyColorsCopyAndFrameBorders() {
        assertEquals(TextColor.color(0xFF5555), HuntKitKind.IGNIS_REX.difficultyColor());
        assertEquals(NamedTextColor.AQUA, HuntKitKind.GLACIES_MECH.difficultyColor());
        assertTrue(HuntKitKind.IGNIS_REX.difficulty().contains("紅蓮"));
        assertTrue(HuntKitKind.GLACIES_MECH.difficulty().contains("氷結"));

        assertTrue(
                HuntKitKind.IGNIS_REX.moveLoreLines().stream()
                        .anyMatch(line -> line.contains("距離を取る / 建築で耐える")));
        for (HuntKitKind kind : HuntKitKind.values()) {
            for (String line : kind.moveLoreLines()) {
                assertFalse(line.contains("／"), "Full-width slash left in " + kind.id() + ": " + line);
                assertFalse(line.contains("建築で耐え）"), "Truncated verb in " + kind.id() + ": " + line);
            }
        }

        for (int col = 0; col < 9; col++) {
            assertTrue(HuntGui.isFrameSlot(col), "Row 0 col " + col + " should be frame");
            assertTrue(HuntGui.isFrameSlot(45 + col), "Row 5 col " + col + " should be frame");
        }
        assertFalse(HuntGui.isFrameSlot(19));
    }
}
