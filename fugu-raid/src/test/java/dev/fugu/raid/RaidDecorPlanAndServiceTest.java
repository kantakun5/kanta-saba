package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-159 Wave 1B tests for {@link RaidDecorPlan} and {@link RaidDecorDisplayService}: determinism,
 * per-room &amp; 320-entity hard caps, interior coordinate bounds, boss arena central 5x5
 * (ly=1..7) exclusion across all 3 tiers, 3 themes / special rooms / chests / gimmicks coverage,
 * selective PDC-scoped purge, live state transitions, and 10-tick animation/ambient updates.
 */
final class RaidDecorPlanAndServiceTest {
    private static final int FLOOR_Y = 63;

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static RaidBuildPlan synthesize3Floor(long seed) {
        return RaidModuleSynthesizer.synthesize(
                3, 4, 3, 8, 25, 256, FLOOR_Y, 9, seed, null, 12, 2);
    }

    private static RaidDecorPlan.GimmickVisualSnapshot sampleSnapshot(RaidBuildPlan plan) {
        RaidLayout layout = plan.layout();
        RaidGimmickService.BlockPos breakerPos = null;
        int breakerFloor = 0;
        RaidGimmickService.BlockPos altarPos = null;
        Set<RaidGimmickService.BlockPos> lockedChests = new LinkedHashSet<>();

        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        for (RaidCell cell : layout.cells()) {
            RaidModuleType type = layout.type(cell);
            if (type == RaidModuleType.JUNCTION && breakerPos == null) {
                breakerPos =
                        new RaidGimmickService.BlockPos(
                                RaidCoordinates.detectorX(cell, stride, sepX) + 1,
                                FLOOR_Y + 2,
                                RaidCoordinates.detectorZ(cell, stride));
                breakerFloor = cell.floor();
            } else if (type == RaidModuleType.JUNCTION && altarPos == null) {
                altarPos =
                        new RaidGimmickService.BlockPos(
                                RaidCoordinates.detectorX(cell, stride, sepX) - 1,
                                FLOOR_Y + 2,
                                RaidCoordinates.detectorZ(cell, stride));
            }
        }
        if (!plan.chests().isEmpty()) {
            RaidChestSpec first = plan.chests().get(0);
            lockedChests.add(new RaidGimmickService.BlockPos(first.x(), first.y(), first.z()));
        }
        return new RaidDecorPlan.GimmickVisualSnapshot(
                breakerPos, breakerFloor, altarPos, lockedChests, false, Set.of());
    }

    @Test
    void buildIs100PercentDeterministicAcrossRepeatedCallsAndTiers() {
        RaidBuildPlan plan = synthesize3Floor(42L);
        RaidDecorPlan.GimmickVisualSnapshot snap = sampleSnapshot(plan);

        for (RaidTier tier : RaidTier.values()) {
            RaidDecorPlan first = RaidDecorPlan.build(plan, tier, FLOOR_Y, snap);
            RaidDecorPlan second = RaidDecorPlan.build(plan, tier, FLOOR_Y, snap);
            assertEquals(first, second, "RaidDecorPlan must be deterministic for " + tier);
            assertTrue(first.totalDisplayCount() > 0, "plan must produce displays for " + tier);
        }

        RaidDecorPlan t1 = RaidDecorPlan.build(plan, RaidTier.TIER_1, FLOOR_Y, snap);
        RaidDecorPlan t2 = RaidDecorPlan.build(plan, RaidTier.TIER_2, FLOOR_Y, snap);
        RaidDecorPlan t3 = RaidDecorPlan.build(plan, RaidTier.TIER_3, FLOOR_Y, snap);
        assertNotEquals(t1, t2, "TIER_1 and TIER_2 boss monuments must differ");
        assertNotEquals(t2, t3, "TIER_2 and TIER_3 boss monuments must differ");

        RaidBuildPlan otherSeed = synthesize3Floor(777L);
        RaidDecorPlan otherDecor = RaidDecorPlan.build(otherSeed, RaidTier.TIER_1, FLOOR_Y, null);
        assertNotEquals(t1, otherDecor, "different seeds must yield distinct plans");
    }

    @Test
    void enforcesGlobal320CapAndPerRoomCapsAcrossSeedsAndStressLayout() {
        long[] seeds = {11L, 42L, 777L, 2026L};
        for (long seed : seeds) {
            RaidBuildPlan plan = synthesize3Floor(seed);
            RaidDecorPlan.GimmickVisualSnapshot snap = sampleSnapshot(plan);
            for (RaidTier tier : RaidTier.values()) {
                RaidDecorPlan decor = RaidDecorPlan.build(plan, tier, FLOOR_Y, snap);
                assertTrue(
                        decor.totalDisplayCount() <= RaidDecorPlan.MAX_TOTAL_DISPLAYS,
                        "total displays exceeded 320 for seed=" + seed + " tier=" + tier);
                assertPerRoomCaps(plan.layout(), decor);
            }
        }

        // Large 3-floor 5x5 grid stress test (75 rooms) must still stay <= 320 total displays.
        RaidBuildPlan stressPlan =
                RaidModuleSynthesizer.synthesize(
                        5, 5, 3, 8, 25, 256, FLOOR_Y, 9, 9999L, null, 12, 2);
        RaidDecorPlan stressDecor =
                RaidDecorPlan.build(
                        stressPlan, RaidTier.TIER_3, FLOOR_Y, sampleSnapshot(stressPlan));
        assertTrue(
                stressDecor.totalDisplayCount() <= RaidDecorPlan.MAX_TOTAL_DISPLAYS,
                "stress layout total displays must stay <= 320, got "
                        + stressDecor.totalDisplayCount());
        assertPerRoomCaps(stressPlan.layout(), stressDecor);
    }

    @Test
    void allDisplayAndNodeCoordinatesStayStrictlyWithinModuleBounds() {
        RaidBuildPlan plan = synthesize3Floor(42L);
        RaidDecorPlan.GimmickVisualSnapshot snap = sampleSnapshot(plan);
        RaidBuildBounds bounds = plan.moduleBounds();

        for (RaidTier tier : RaidTier.values()) {
            RaidDecorPlan decor = RaidDecorPlan.build(plan, tier, FLOOR_Y, snap);
            for (RaidDecorPlan.BlockDisplaySpec spec : decor.blockDisplays()) {
                assertWithinBounds(bounds, spec.x(), spec.y(), spec.z(), "block:" + spec.tag());
            }
            for (RaidDecorPlan.ItemDisplaySpec spec : decor.itemDisplays()) {
                assertWithinBounds(bounds, spec.x(), spec.y(), spec.z(), "item:" + spec.tag());
            }
            for (RaidDecorPlan.TextDisplaySpec spec : decor.textDisplays()) {
                assertWithinBounds(bounds, spec.x(), spec.y(), spec.z(), "text:" + spec.tag());
            }
            for (RaidDecorPlan.AmbientNode node : decor.ambientNodes()) {
                assertWithinBounds(bounds, node.x(), node.y(), node.z(), "ambient");
            }
            for (RaidDecorPlan.ExtractBeamNode beam : decor.extractBeams()) {
                assertWithinBounds(bounds, beam.x(), beam.y(), beam.z(), "extractBeam");
            }
        }
    }

    @Test
    void bossArenaMonumentsNeverIntrudeCentral5x5ZoneAcrossAllThreeTiers() {
        // Direct boundary checks on violatesBossCentralZone (strictly protects ly=1..7, y < floorY + 8.0).
        assertTrue(RaidDecorPlan.violatesBossCentralZone(100.0, FLOOR_Y + 1.0, 50.0, 100.0, 50.0, FLOOR_Y));
        assertTrue(RaidDecorPlan.violatesBossCentralZone(102.5, FLOOR_Y + 7.0, 52.5, 100.0, 50.0, FLOOR_Y));
        assertTrue(RaidDecorPlan.violatesBossCentralZone(100.0, FLOOR_Y + 7.99, 50.0, 100.0, 50.0, FLOOR_Y));
        assertFalse(RaidDecorPlan.violatesBossCentralZone(100.0, FLOOR_Y + 8.0, 50.0, 100.0, 50.0, FLOOR_Y));
        assertFalse(RaidDecorPlan.violatesBossCentralZone(103.5, FLOOR_Y + 4.2, 50.0, 100.0, 50.0, FLOOR_Y));

        long[] seeds = {42L, 101L, 2026L};
        for (long seed : seeds) {
            RaidBuildPlan plan = synthesize3Floor(seed);
            RaidLayout layout = plan.layout();
            RaidCell bossCell = layout.bossArenaCell();
            assertNotNull(bossCell, "3-floor plan must include BOSS_ARENA");

            int stride = layout.cellStride();
            int sepX = layout.floorSeparationX();
            int ox = RaidCoordinates.slotOriginX(bossCell.floor(), bossCell.x(), stride, sepX);
            int oz = RaidCoordinates.slotOriginZ(bossCell.z(), stride);
            double cx = RaidCoordinates.cellCenterX(bossCell, stride, sepX);
            double cz = RaidCoordinates.cellCenterZ(bossCell, stride);

            for (RaidTier tier : RaidTier.values()) {
                RaidDecorPlan decor = RaidDecorPlan.build(plan, tier, FLOOR_Y, null);
                List<RaidDecorPlan.BlockDisplaySpec> arenaBlocks = new ArrayList<>();
                List<RaidDecorPlan.ItemDisplaySpec> arenaItems = new ArrayList<>();
                List<RaidDecorPlan.TextDisplaySpec> arenaTexts = new ArrayList<>();

                for (RaidDecorPlan.BlockDisplaySpec b : decor.blockDisplays()) {
                    if (b.x() >= ox && b.x() < ox + stride && b.z() >= oz && b.z() < oz + stride) {
                        assertFalse(
                                RaidDecorPlan.violatesBossCentralZone(b.x(), b.y(), b.z(), cx, cz, FLOOR_Y),
                                "BOSS_ARENA BlockDisplay intruded central 5x5: " + b);
                        arenaBlocks.add(b);
                    }
                }
                for (RaidDecorPlan.ItemDisplaySpec it : decor.itemDisplays()) {
                    if (it.x() >= ox && it.x() < ox + stride && it.z() >= oz && it.z() < oz + stride) {
                        assertFalse(
                                RaidDecorPlan.violatesBossCentralZone(it.x(), it.y(), it.z(), cx, cz, FLOOR_Y),
                                "BOSS_ARENA ItemDisplay intruded central 5x5: " + it);
                        arenaItems.add(it);
                    }
                }
                for (RaidDecorPlan.TextDisplaySpec t : decor.textDisplays()) {
                    if (t.x() >= ox && t.x() < ox + stride && t.z() >= oz && t.z() < oz + stride) {
                        assertFalse(
                                RaidDecorPlan.violatesBossCentralZone(t.x(), t.y(), t.z(), cx, cz, FLOOR_Y),
                                "BOSS_ARENA TextDisplay intruded central 5x5: " + t);
                        arenaTexts.add(t);
                    }
                }

                int arenaTotal = arenaBlocks.size() + arenaItems.size() + arenaTexts.size();
                assertTrue(arenaTotal > 0, "BOSS_ARENA must have monument displays for " + tier);
                assertTrue(
                        arenaTotal <= RaidDecorPlan.MAX_DISPLAYS_BOSS_ARENA,
                        "BOSS_ARENA exceeded cap 20: " + arenaTotal);

                switch (tier) {
                    case TIER_1 -> {
                        assertTrue(arenaBlocks.stream().anyMatch(b -> b.material() == Material.WAXED_COPPER_BLOCK));
                        assertTrue(arenaBlocks.stream().anyMatch(b -> b.material() == Material.SEA_LANTERN));
                        assertTrue(arenaItems.stream().anyMatch(i -> i.itemMaterial() == Material.IRON_AXE));
                        assertTrue(arenaItems.stream().anyMatch(i -> i.itemMaterial() == Material.SHIELD));
                        assertTrue(arenaTexts.stream().anyMatch(t -> t.text().contains("アイアン・ウォーデン")));
                    }
                    case TIER_2 -> {
                        assertTrue(arenaBlocks.stream().anyMatch(b -> b.material() == Material.AMETHYST_BLOCK));
                        assertTrue(arenaBlocks.stream().anyMatch(b -> b.material() == Material.SOUL_LANTERN));
                        long tomeCount =
                                arenaItems.stream()
                                        .filter(i -> i.itemMaterial() == Material.ENCHANTED_BOOK)
                                        .count();
                        assertEquals(6L, tomeCount, "TIER_2 arena must place 6 floating ENCHANTED_BOOK displays");
                        assertTrue(arenaTexts.stream().anyMatch(t -> t.text().contains("アーク・リッチ")));
                    }
                    case TIER_3 -> {
                        assertTrue(arenaBlocks.stream().anyMatch(b -> b.material() == Material.MAGMA_BLOCK));
                        assertTrue(arenaBlocks.stream().anyMatch(b -> b.material() == Material.GOLD_BLOCK));
                        assertTrue(arenaItems.stream().anyMatch(i -> i.itemMaterial() == Material.NETHERITE_AXE));
                        assertTrue(arenaItems.stream().anyMatch(i -> i.itemMaterial() == Material.GOLDEN_HELMET));
                        assertTrue(arenaTexts.stream().anyMatch(t -> t.text().contains("フォージ・タイタン")));
                    }
                }
            }
        }
    }

    @Test
    void coversAllSpecialRoomsThreeThemesAllChestTiersAndGimmicks() {
        RaidBuildPlan plan = synthesize3Floor(42L);
        RaidLayout layout = plan.layout();
        RaidDecorPlan.GimmickVisualSnapshot lockedSnap = sampleSnapshot(plan);

        RaidDecorPlan decor = RaidDecorPlan.build(plan, RaidTier.TIER_2, FLOOR_Y, lockedSnap);

        // Entrance: title plaque + copper bulb lit + sea lantern + wall racks.
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(
                                t ->
                                        RaidDecorPlan.TAG_ENTRANCE_TITLE.equals(t.tag())
                                                && t.text().contains("1F 産業地下施設")));
        assertTrue(
                decor.blockDisplays().stream()
                        .anyMatch(
                                b ->
                                        b.material() == Material.WAXED_COPPER_BULB
                                                && "minecraft:waxed_copper_bulb[lit=true]"
                                                        .equals(b.blockDataSpec())
                                                && b.animateRotate()));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(i -> i.tag().startsWith("entrance_rack_")));

        // Elevator: label + rotating SEA_LANTERN core.
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(t -> t.tag().startsWith("elevator_floor_") && t.text().contains("昇降リフト")));
        assertTrue(
                decor.blockDisplays().stream()
                        .anyMatch(
                                b ->
                                        b.tag().startsWith("elevator_core_")
                                                && b.material() == Material.SEA_LANTERN
                                                && b.animateRotate()));

        // Exits: primary & secondary (locked initially, unlocked when snapshot marks unlocked).
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(
                                t ->
                                        RaidDecorPlan.TAG_PRIMARY_EXIT.equals(t.tag())
                                                && t.text().contains("本脱出ビーコン")));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(i -> i.itemMaterial() == Material.NETHER_STAR && i.animateRotate()));
        RaidCell secCell = layout.secondaryExit();
        assertNotNull(secCell, "3-floor layout must include SECONDARY_EXIT");
        String secTag = RaidDecorPlan.secondaryExitTag(secCell.floor());
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(t -> secTag.equals(t.tag()) && t.text().contains("施錠中")));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(i -> i.itemMaterial() == Material.ENDER_EYE && i.animateRotate()));
        assertTrue(decor.extractBeams().size() >= 2, "primary and secondary extract beams expected");

        RaidDecorPlan.GimmickVisualSnapshot unlockedSnap =
                new RaidDecorPlan.GimmickVisualSnapshot(
                        lockedSnap.breakerPos(),
                        lockedSnap.breakerFloor(),
                        lockedSnap.altarPos(),
                        lockedSnap.lockedVaultChests(),
                        true,
                        Set.of(secCell.floor()));
        RaidDecorPlan unlockedDecor =
                RaidDecorPlan.build(plan, RaidTier.TIER_2, FLOOR_Y, unlockedSnap);
        assertTrue(
                unlockedDecor.textDisplays().stream()
                        .anyMatch(t -> secTag.equals(t.tag()) && t.text().contains("解放済")));
        assertTrue(
                unlockedDecor.itemDisplays().stream()
                        .noneMatch(i -> RaidDecorPlan.TAG_VAULT_LOCK.equals(i.tag())),
                "vault_lock must not spawn when vaultUnlocked=true");

        // Gimmicks: breaker & greed altar + locked vault.
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(
                                t ->
                                        RaidDecorPlan.TAG_BREAKER_LABEL.equals(t.tag())
                                                && t.text().contains("電源ブレーカー")));
        assertTrue(
                decor.blockDisplays().stream()
                        .anyMatch(
                                b ->
                                        RaidDecorPlan.TAG_BREAKER_FRAME.equals(b.tag())
                                                && b.material() == Material.WAXED_COPPER_GRATE));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(
                                i ->
                                        RaidDecorPlan.TAG_ALTAR_CRYSTAL.equals(i.tag())
                                                && i.itemMaterial() == Material.AMETHYST_CLUSTER));
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(
                                t ->
                                        RaidDecorPlan.TAG_ALTAR_LABEL.equals(t.tag())
                                                && t.text().contains("強欲の祭壇")));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(
                                i ->
                                        RaidDecorPlan.TAG_VAULT_LOCK.equals(i.tag())
                                                && i.itemMaterial() == Material.TRIPWIRE_HOOK));
        assertTrue(
                decor.textDisplays().stream()
                        .anyMatch(
                                t ->
                                        RaidDecorPlan.TAG_VAULT_LOCK.equals(t.tag())
                                                && t.text().contains("[施錠] 金庫")));

        // All 3 floor themes covered by AmbientNodes on 3F plan, and all 4 themes including ABYSS_SANCTUM on 4F Tier 4 plan.
        Set<RaidFloorTheme> themes = EnumSet.noneOf(RaidFloorTheme.class);
        for (RaidDecorPlan.AmbientNode node : decor.ambientNodes()) {
            themes.add(node.theme());
        }
        assertEquals(
                EnumSet.of(RaidFloorTheme.FACILITY, RaidFloorTheme.ARCHIVE, RaidFloorTheme.VAULT_FORGE),
                themes,
                "all 3 base themes must be covered on 3F");
        RaidBuildPlan plan4f =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 4, 8, 25, 256, FLOOR_Y, 4, 4242L, null, 12, 1);
        RaidDecorPlan decor4f = RaidDecorPlan.build(plan4f, RaidTier.TIER_4, FLOOR_Y, null);
        Set<RaidFloorTheme> themes4f = EnumSet.noneOf(RaidFloorTheme.class);
        for (RaidDecorPlan.AmbientNode node : decor4f.ambientNodes()) {
            themes4f.add(node.theme());
        }
        assertEquals(EnumSet.allOf(RaidFloorTheme.class), themes4f, "all 4 themes must be covered on 4F");
        assertTrue(decor.blockDisplays().stream().anyMatch(b -> b.tag().startsWith("facility_duct_")));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(
                                i ->
                                        i.tag().startsWith("archive_float_")
                                                && i.itemMaterial() == Material.ENCHANTED_BOOK));
        assertTrue(
                decor.itemDisplays().stream()
                        .anyMatch(
                                i ->
                                        i.tag().startsWith("archive_float_")
                                                && i.itemMaterial() == Material.AMETHYST_SHARD));
        assertTrue(decor.blockDisplays().stream().anyMatch(b -> b.tag().startsWith("vault_treasure_")));

        // Synthetic chest-tier check covering all 4 loot tiers explicitly.
        RaidCell sampleLootCell = plan.chests().get(0).cell();
        List<RaidChestSpec> allTierChests =
                List.of(
                        new RaidChestSpec(10, FLOOR_Y + 1, 10, 1L, sampleLootCell, 0, RaidLootTier.TIER_1_FACILITY),
                        new RaidChestSpec(12, FLOOR_Y + 1, 10, 2L, sampleLootCell, 1, RaidLootTier.TIER_2_ARCHIVE),
                        new RaidChestSpec(14, FLOOR_Y + 1, 10, 3L, sampleLootCell, 2, RaidLootTier.TIER_3_VAULT),
                        new RaidChestSpec(16, FLOOR_Y + 1, 10, 4L, sampleLootCell, 3, RaidLootTier.TIER_4_ELITE_VAULT));
        RaidBuildPlan syntheticChestPlan =
                new RaidBuildPlan(
                        plan.layout(),
                        plan.moduleBounds(),
                        plan.clearBounds(),
                        plan.moduleRegions(),
                        plan.floorClearRegions(),
                        plan.clearRegions(),
                        List.of(),
                        allTierChests,
                        plan.elevatorLinks(),
                        plan.extractPoints(),
                        List.of(),
                        plan.uniqueTemplateIds(),
                        plan.bossArenaCell(),
                        plan.bossSpawn(),
                        1,
                        0L,
                        0L);
        RaidDecorPlan chestDecor = RaidDecorPlan.build(syntheticChestPlan, RaidTier.TIER_1, FLOOR_Y, null);
        assertTrue(
                chestDecor.itemDisplays().stream()
                        .anyMatch(i -> i.tag().equals(RaidDecorPlan.chestTag(10, FLOOR_Y + 1, 10)) && i.itemMaterial() == Material.GOLD_NUGGET));
        assertTrue(
                chestDecor.itemDisplays().stream()
                        .anyMatch(i -> i.tag().equals(RaidDecorPlan.chestTag(12, FLOOR_Y + 1, 10)) && i.itemMaterial() == Material.AMETHYST_SHARD));
        assertTrue(
                chestDecor.itemDisplays().stream()
                        .anyMatch(i -> i.tag().equals(RaidDecorPlan.chestTag(14, FLOOR_Y + 1, 10)) && i.itemMaterial() == Material.GOLD_INGOT));
        assertTrue(
                chestDecor.itemDisplays().stream()
                        .anyMatch(i -> i.tag().equals(RaidDecorPlan.chestTag(16, FLOOR_Y + 1, 10)) && i.itemMaterial() == Material.NETHER_STAR));
        assertTrue(
                chestDecor.textDisplays().stream()
                        .anyMatch(t -> t.tag().equals(RaidDecorPlan.chestTag(16, FLOOR_Y + 1, 10)) && t.text().contains("エリート金庫")));
    }

    @Test
    void blockDisplayTransformationCentersBlockAroundOriginUnderRotation() {
        Transformation unrotated =
                RaidDecorDisplayService.buildTransformation(
                        true, 0.65f, 0.40f, 0.80f, 0f, 0f, 0f, 0f, 0f);
        assertEquals(-0.325f, unrotated.getTranslation().x, 1e-5f);
        assertEquals(-0.200f, unrotated.getTranslation().y, 1e-5f);
        assertEquals(-0.400f, unrotated.getTranslation().z, 1e-5f);

        Transformation rotated =
                RaidDecorDisplayService.buildTransformation(
                        true, 1.35f, 1.35f, 1.35f, 45f, 30f, 45f, 0.7f, 0.12f);
        Vector3f scaledCenter = new Vector3f(0.5f * 1.35f, 0.5f * 1.35f, 0.5f * 1.35f);
        Vector3f transformedCenter =
                rotated.getLeftRotation().transform(scaledCenter).add(rotated.getTranslation());
        assertEquals(0.0f, transformedCenter.x, 1e-4f);
        assertEquals(0.12f, transformedCenter.y, 1e-4f);
        assertEquals(0.0f, transformedCenter.z, 1e-4f);

        Transformation itemTransform =
                RaidDecorDisplayService.buildTransformation(
                        false, 0.8f, 0.8f, 0.8f, 0f, 90f, 0f, 0.3f, 0.05f);
        assertEquals(0.0f, itemTransform.getTranslation().x, 1e-5f);
        assertEquals(0.05f, itemTransform.getTranslation().y, 1e-5f);
        assertEquals(0.0f, itemTransform.getTranslation().z, 1e-5f);
    }

    @Test
    void serviceSpawnsTaggedDisplaysPurgesSelectivelyAndAppliesLiveUpdates() {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            MockDecorWorld mockWorld = new MockDecorWorld("fugu_raid");
            JavaPlugin plugin =
                    TestPluginSupport.plugin(
                            new YamlConfiguration(),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidWorldService worldService =
                    new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
            RaidGimmickService gimmickService =
                    new RaidGimmickService(plugin, config, worldService, null);
            RaidDecorDisplayService decorService = new RaidDecorDisplayService(plugin, config);
            gimmickService.bindDecorService(decorService);

            RaidBuildPlan plan = synthesize3Floor(42L);
            gimmickService.startRun(mockWorld.world, plan, "run-b159", RaidTier.TIER_2, 2, 42L);
            RaidDecorPlan.GimmickVisualSnapshot snap = gimmickService.visualSnapshot();
            assertNotNull(snap.breakerPos(), "gimmick snapshot must include breakerPos");
            assertNotNull(snap.altarPos(), "gimmick snapshot must include altarPos");
            assertFalse(snap.lockedVaultChests().isEmpty(), "gimmick snapshot must include locked vault chests");

            int spawned =
                    decorService.spawnForPlan(
                            mockWorld.world, plan, RaidTier.TIER_2, "run-b159", gimmickService);
            assertTrue(spawned > 0, "displays must be spawned");
            assertEquals(decorService.lastPlan().totalDisplayCount(), spawned);
            assertEquals(spawned, decorService.activeDisplayCount());

            // Verify every spawned display carries safety flags & PDC ownership.
            for (MockDisplayState d : mockWorld.spawnedDisplays) {
                assertFalse(d.persistent, "Display must be non-persistent");
                assertTrue(d.invulnerable, "Display must be invulnerable");
                assertFalse(d.gravity, "Display must have gravity=false");
                assertEquals(0.75f, d.viewRange, 1e-4f, "Display viewRange must be 0.75f");
                assertNotNull(d.brightness, "Display brightness must be set");
                assertTrue(RaidDecorDisplayService.isOwnedDecorDisplay(d.entity));
                assertEquals("run-b159", RaidDecorDisplayService.decorRunId(d.entity));
            }

            // Live update 1: chest opened removes its chest tag display & decrements unopened count.
            int chestsBefore = decorService.unopenedChestCount();
            RaidChestSpec firstChest = plan.chests().get(0);
            RaidGimmickService.BlockPos firstChestPos =
                    new RaidGimmickService.BlockPos(firstChest.x(), firstChest.y(), firstChest.z());
            String chestTag = RaidDecorPlan.chestTag(firstChest.x(), firstChest.y(), firstChest.z());
            List<Display> chestDisplays = decorService.displaysForTag(chestTag);
            assertFalse(chestDisplays.isEmpty(), "chest display must exist before opening");
            mockWorld.particles.clear();
            decorService.onChestOpened(mockWorld.world, firstChestPos);
            assertTrue(decorService.displaysForTag(chestTag).isEmpty());
            assertEquals(chestsBefore - 1, decorService.unopenedChestCount());
            assertTrue(mockWorld.particles.contains(Particle.HAPPY_VILLAGER));
            assertTrue(mockWorld.particles.contains(Particle.TOTEM_OF_UNDYING));

            // Live update 2: vault unlocked removes vault_lock displays & emits golden burst.
            assertFalse(decorService.displaysForTag(RaidDecorPlan.TAG_VAULT_LOCK).isEmpty());
            mockWorld.particles.clear();
            decorService.onVaultUnlocked(mockWorld.world);
            assertTrue(decorService.displaysForTag(RaidDecorPlan.TAG_VAULT_LOCK).isEmpty());
            assertTrue(mockWorld.particles.contains(Particle.TOTEM_OF_UNDYING));

            // Live update 3: breaker activated updates breaker label & secondary exit label.
            RaidCell secCell = plan.layout().secondaryExit();
            assertNotNull(secCell);
            decorService.onBreakerActivated(mockWorld.world, secCell.floor());
            assertTextContains(decorService, RaidDecorPlan.TAG_BREAKER_LABEL, "起動済");
            assertTextContains(decorService, RaidDecorPlan.secondaryExitTag(secCell.floor()), "解放済");

            // Live update 4: greed altar activated updates altar label.
            decorService.onGreedAltarActivated(mockWorld.world);
            assertTextContains(decorService, RaidDecorPlan.TAG_ALTAR_LABEL, "強欲の呪い発動中");

            // 10-tick animation & ambient loop with player near entrance/primary exit.
            RaidExtractPoint primaryPt = plan.extractPoints().get(0);
            Location nearExit = new Location(mockWorld.world, primaryPt.centerX(), FLOOR_Y + 2.0, primaryPt.centerZ());
            mockWorld.players.add(mockPlayer(UUID.randomUUID(), nearExit));
            mockWorld.particles.clear();
            decorService.tickDecor();
            assertTrue(mockWorld.particles.contains(Particle.END_ROD), "extract beam must emit END_ROD");
            boolean anyInterpolated =
                    mockWorld.spawnedDisplays.stream()
                            .anyMatch(d -> !d.removed && d.interpolationDuration == 10 && d.interpolationDelay == 0);
            assertTrue(anyInterpolated, "nearby animated display must receive 10-tick interpolation update");

            // Selective purge: foreign Display without decor_display=1 must survive purgeOwnedEntities.
            MockDisplayState foreignUntagged =
                    mockWorld.createDisplay(TextDisplay.class, new Location(mockWorld.world, 0, FLOOR_Y + 2, 0));
            MockDisplayState foreignWrongByte =
                    mockWorld.createDisplay(ItemDisplay.class, new Location(mockWorld.world, 1, FLOOR_Y + 2, 0));
            foreignWrongByte.pdc.set(
                    RaidDecorDisplayService.DECOR_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 0);
            mockWorld.spawnedDisplays.add(foreignUntagged);
            mockWorld.spawnedDisplays.add(foreignWrongByte);

            int purged = decorService.purgeOwnedEntities(mockWorld.world);
            assertTrue(purged > 0);
            assertEquals(0, decorService.activeDisplayCount());
            assertFalse(foreignUntagged.removed, "untagged foreign Display must survive purge");
            assertFalse(foreignWrongByte.removed, "non-owned foreign Display must survive purge");
            for (MockDisplayState d : mockWorld.spawnedDisplays) {
                if (d != foreignUntagged && d != foreignWrongByte) {
                    assertTrue(d.removed, "every owned Display must be removed on purge");
                }
            }

            decorService.shutdown(mockWorld.world);
            assertEquals(0, decorService.activeDisplayCount());
            worldService.shutdown();
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void chunkTicketsEntitiesLoadSweepAndLivingActiveDisplayCount() {
        MockDecorWorld mockWorld = new MockDecorWorld("fugu_raid");
        MockDecorWorld otherWorld = new MockDecorWorld("world");
        TrackableServer harness = new TrackableServer(mockWorld.world, otherWorld.world);
        Server prev = BukkitServerTestSupport.install(harness.server);
        try {
            JavaPlugin plugin =
                    TestPluginSupport.enabledPlugin(
                            new YamlConfiguration(),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidDecorDisplayService decorService = new RaidDecorDisplayService(plugin, config);

            RaidBuildPlan plan = synthesize3Floor(42L);
            int spawned =
                    decorService.spawnForPlan(mockWorld.world, plan, RaidTier.TIER_2, "run-tickets", null);
            assertTrue(spawned > 0);
            assertEquals(spawned, decorService.activeDisplayCount());
            assertTrue(decorService.hasActiveTickTask(), "10-tick task must be running");
            assertEquals(1, harness.scheduledTaskCancelledFlags.size());
            assertFalse(harness.scheduledTaskCancelledFlags.get(0).get());

            // Verify chunk tickets acquired for every Display chunk.
            Set<Long> expectedChunks = collectPlanChunks(decorService.lastPlan());
            assertFalse(expectedChunks.isEmpty());
            assertEquals(expectedChunks, mockWorld.activeTickets, "all Display chunks must hold tickets");
            assertEquals(expectedChunks.size(), decorService.heldChunkTicketCount());

            // activeDisplayCount() counts only living (isValid && !isDead) Displays.
            int unloaded = Math.min(5, mockWorld.spawnedDisplays.size());
            for (int i = 0; i < unloaded; i++) {
                mockWorld.spawnedDisplays.get(i).removed = true;
            }
            assertEquals(
                    spawned - unloaded,
                    decorService.activeDisplayCount(),
                    "unloaded/dead Displays must be excluded from activeDisplayCount()");

            // EntitiesLoadEvent sweeps mismatched/null-runId owned Displays in raid world only.
            MockDisplayState activeOwned =
                    mockWorld.createOwnedDisplay(TextDisplay.class, new Location(mockWorld.world, 10, FLOOR_Y + 3, 10), "run-tickets");
            MockDisplayState staleOwned =
                    mockWorld.createOwnedDisplay(BlockDisplay.class, new Location(mockWorld.world, 12, FLOOR_Y + 3, 12), "run-old");
            MockDisplayState nullRunOwned =
                    mockWorld.createOwnedDisplay(ItemDisplay.class, new Location(mockWorld.world, 14, FLOOR_Y + 3, 14), null);
            MockDisplayState foreignDisplay =
                    mockWorld.createDisplay(TextDisplay.class, new Location(mockWorld.world, 16, FLOOR_Y + 3, 16));
            MockDisplayState otherWorldOwned =
                    otherWorld.createOwnedDisplay(BlockDisplay.class, new Location(otherWorld.world, 0, 64, 0), "run-old");

            Chunk raidChunk =
                    BukkitServerTestSupport.proxy(
                            Chunk.class,
                            (m, a) -> "getWorld".equals(m.getName()) ? mockWorld.world : null);
            Chunk otherChunk =
                    BukkitServerTestSupport.proxy(
                            Chunk.class,
                            (m, a) -> "getWorld".equals(m.getName()) ? otherWorld.world : null);

            decorService.onEntitiesLoad(
                    new EntitiesLoadEvent(
                            raidChunk,
                            List.of(
                                    activeOwned.entity,
                                    staleOwned.entity,
                                    nullRunOwned.entity,
                                    foreignDisplay.entity)));
            decorService.onEntitiesLoad(
                    new EntitiesLoadEvent(otherChunk, List.of(otherWorldOwned.entity)));

            assertFalse(activeOwned.removed, "active-run Display must survive EntitiesLoadEvent");
            assertTrue(staleOwned.removed, "stale-run owned Display must be swept on EntitiesLoadEvent");
            assertTrue(nullRunOwned.removed, "null-runId owned Display must be swept on EntitiesLoadEvent");
            assertFalse(foreignDisplay.removed, "foreign Display must survive EntitiesLoadEvent");
            assertFalse(otherWorldOwned.removed, "non-raid world Display must be ignored");

            // shutdown() cancels tickTask, releases every chunk ticket, and clears activeRunId.
            decorService.shutdown(mockWorld.world);
            assertTrue(harness.scheduledTaskCancelledFlags.get(0).get(), "shutdown must cancel tickTask");
            assertFalse(decorService.hasActiveTickTask());
            assertEquals(0, decorService.activeDisplayCount());
            assertEquals(0, decorService.heldChunkTicketCount());
            assertTrue(mockWorld.activeTickets.isEmpty(), "shutdown must release all plugin chunk tickets");
            assertEquals(mockWorld.addedTickets.size(), mockWorld.removedTickets.size());

            // After shutdown (activeRunId == null), even previously active run Display is swept.
            decorService.onEntitiesLoad(new EntitiesLoadEvent(raidChunk, List.of(activeOwned.entity)));
            assertTrue(activeOwned.removed, "after shutdown, any owned Display must be swept on load");
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void unattendedRebuildAndPreloadCancelStopTickTaskAndAvoidDecorLeak() throws Exception {
        MockDecorWorld mockWorld = new MockDecorWorld("fugu_raid");
        MockDecorWorld overworld = new MockDecorWorld("world");
        TrackableServer harness = new TrackableServer(mockWorld.world, overworld.world);
        Server prev = BukkitServerTestSupport.install(harness.server);
        RaidWorldService worldService = null;
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("mobs.enabled", false);
            yaml.set("loot.custom-treasure.enabled", false);
            JavaPlugin plugin =
                    TestPluginSupport.enabledPlugin(
                            yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidDecorDisplayService decorService = new RaidDecorDisplayService(plugin, config);
            worldService =
                    new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
            worldService.bindDecorService(decorService);

            RaidBuildPlan plan = synthesize3Floor(42L);

            // 1. Active decor & tickTask must be fully shut down when rebuildAsync starts.
            assertTrue(decorService.spawnForPlan(mockWorld.world, plan, RaidTier.TIER_1, "test-1", null) > 0);
            assertTrue(decorService.hasActiveTickTask());
            assertTrue(decorService.heldChunkTicketCount() > 0);
            AtomicBoolean firstTaskCancelled = harness.scheduledTaskCancelledFlags.get(0);

            worldService.rebuildAsync(77L, null);
            assertTrue(firstTaskCancelled.get(), "rebuildAsync must stop previous decor tickTask");
            assertFalse(decorService.hasActiveTickTask());
            assertEquals(0, decorService.activeDisplayCount());
            assertEquals(0, decorService.heldChunkTicketCount());
            assertTrue(mockWorld.activeTickets.isEmpty());

            // 2. onChunksPreloaded must call decorService.shutdown(world), stopping tickTask & tickets.
            assertTrue(decorService.spawnForPlan(mockWorld.world, plan, RaidTier.TIER_1, "test-2", null) > 0);
            AtomicBoolean secondTaskCancelled =
                    harness.scheduledTaskCancelledFlags.get(harness.scheduledTaskCancelledFlags.size() - 1);
            Field activeHandleField = RaidWorldService.class.getDeclaredField("activeHandle");
            activeHandleField.setAccessible(true);
            Object activeHandle = activeHandleField.get(worldService);
            assertNotNull(activeHandle);
            Method onChunksPreloaded =
                    RaidWorldService.class.getDeclaredMethod(
                            "onChunksPreloaded",
                            activeHandle.getClass(),
                            World.class,
                            RaidBuildPlan.class,
                            Throwable.class,
                            UUID.class);
            onChunksPreloaded.setAccessible(true);
            onChunksPreloaded.invoke(worldService, activeHandle, mockWorld.world, plan, null, null);
            assertTrue(secondTaskCancelled.get(), "onChunksPreloaded must cancel decor tickTask");
            assertFalse(decorService.hasActiveTickTask());
            assertEquals(0, decorService.activeDisplayCount());
            assertEquals(0, decorService.heldChunkTicketCount());
            assertTrue(mockWorld.activeTickets.isEmpty());

            // 3. Unattended /raid rebuild completion (0 queued, 0 in raid) must NOT spawn displays or start tickTask.
            RaidBuildPlan emptyChestPlan =
                    new RaidBuildPlan(
                            plan.layout(),
                            plan.moduleBounds(),
                            plan.clearBounds(),
                            plan.moduleRegions(),
                            plan.floorClearRegions(),
                            plan.clearRegions(),
                            List.of(),
                            List.of(),
                            plan.elevatorLinks(),
                            plan.extractPoints(),
                            List.of(),
                            plan.uniqueTemplateIds(),
                            plan.bossArenaCell(),
                            plan.bossSpawn(),
                            1,
                            0L,
                            0L);
            PaperRaidBlockApplier applier = new PaperRaidBlockApplier(mockWorld.world, false, 1.0);
            RaidBlockBatcher batcher =
                    new RaidBlockBatcher(emptyChestPlan, applier, 5_000_000L, 4096, System::nanoTime, false, 1.0);
            Method onBatchCompleted =
                    RaidWorldService.class.getDeclaredMethod(
                            "onBatchCompleted",
                            activeHandle.getClass(),
                            World.class,
                            RaidBuildPlan.class,
                            RaidBlockBatcher.class,
                            UUID.class);
            onBatchCompleted.setAccessible(true);
            onBatchCompleted.invoke(worldService, activeHandle, mockWorld.world, emptyChestPlan, batcher, null);

            assertTrue(worldService.isReadyLayoutAvailable());
            assertEquals(0, decorService.activeDisplayCount(), "unattended rebuild must not spawn Displays");
            assertEquals(0, decorService.heldChunkTicketCount(), "unattended rebuild must not hold tickets");
            assertFalse(decorService.hasActiveTickTask(), "unattended rebuild must not start tickTask");
            assertTrue(mockWorld.activeTickets.isEmpty());

            // 4. Subsequent /raid test join spawns displays on demand.
            UUID opId = UUID.randomUUID();
            Player op = mockMovablePlayer(opId, new Location(overworld.world, 0, 64, 0), true);
            harness.onlinePlayers.add(op);
            worldService.join(op);
            assertTrue(decorService.activeDisplayCount() > 0, "join must spawn decor when activeDisplayCount == 0");
            assertTrue(decorService.hasActiveTickTask());
            assertFalse(mockWorld.activeTickets.isEmpty());

            decorService.shutdown(mockWorld.world);
        } finally {
            if (worldService != null) {
                worldService.shutdown();
            }
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void spawnForPlanExceptionDegradesGracefullyWithoutBreakingRunStart(@TempDir Path tempDir)
            throws Exception {
        MockDecorWorld mockWorld = new MockDecorWorld("fugu_raid");
        MockDecorWorld overworld = new MockDecorWorld("world");
        TrackableServer harness = new TrackableServer(mockWorld.world, overworld.world);
        Server prev = BukkitServerTestSupport.install(harness.server);
        RaidWorldService worldService = null;
        RaidRunService runService = null;
        try {
            CapturingLogger logger = new CapturingLogger();
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("mobs.enabled", false);
            yaml.set("loot.custom-treasure.enabled", false);
            JavaPlugin plugin = TestPluginSupport.enabledPlugin(yaml, logger.logger);
            RaidConfig config = new RaidConfig(plugin);
            RaidDecorDisplayService decorService = new RaidDecorDisplayService(plugin, config);

            RaidBuildPlan validPlan = synthesize3Floor(42L);

            // A. Exception inside spawnForPlan body must degrade gracefully (stop tickTask, release tickets, return 0).
            RaidDecorDisplayService failingDecor = new RaidDecorDisplayService(plugin, config);
            assertTrue(failingDecor.spawnForPlan(mockWorld.world, validPlan, RaidTier.TIER_1, "run-pre", null) > 0);
            assertTrue(failingDecor.hasActiveTickTask());
            assertFalse(mockWorld.activeTickets.isEmpty());

            Field chestsField = RaidDecorDisplayService.class.getDeclaredField("unopenedChests");
            chestsField.setAccessible(true);
            chestsField.set(
                    failingDecor,
                    new HashMap<RaidGimmickService.BlockPos, RaidDecorPlan.ChestVisualNode>() {
                        @Override
                        public RaidDecorPlan.ChestVisualNode put(
                                RaidGimmickService.BlockPos key,
                                RaidDecorPlan.ChestVisualNode value) {
                            throw new IllegalStateException("simulated decor internal failure");
                        }
                    });
            logger.records.clear();
            int degraded = failingDecor.spawnForPlan(mockWorld.world, validPlan, RaidTier.TIER_1, "run-broken", null);
            assertEquals(0, degraded, "spawnForPlan exception must return 0");
            assertFalse(failingDecor.hasActiveTickTask(), "degraded spawnForPlan must stop tickTask");
            assertEquals(0, failingDecor.activeDisplayCount());
            assertTrue(mockWorld.activeTickets.isEmpty(), "degraded spawnForPlan must release tickets");
            assertTrue(
                    logger.hasRecord(Level.WARNING, "degrading gracefully"),
                    "spawnForPlan exception must log WARNING");

            // B. One throwing display.remove() in purgeOwnedEntities must not stop cleanup of others.
            int spawnedForPurge = decorService.spawnForPlan(mockWorld.world, validPlan, RaidTier.TIER_1, "run-purge", null);
            assertTrue(spawnedForPurge > 2);
            MockDisplayState firstOwned = mockWorld.spawnedDisplays.stream().filter(d -> !d.removed).findFirst().orElseThrow();
            firstOwned.throwOnRemove = true;
            int purged = decorService.purgeOwnedEntities(mockWorld.world);
            assertEquals(spawnedForPurge - 1, purged, "remaining owned Displays must still be purged");
            assertTrue(mockWorld.activeTickets.isEmpty(), "tickets must still be released");

            // C. Incomplete spawn logs WARNING and RaidRunService.onRunBuildReady still activates cleanly.
            worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
            RaidMailboxFallback mailbox =
                    new RaidMailboxFallback(
                            logger.logger,
                            (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
            RaidRecoveryStore recoveryStore =
                    new RaidRecoveryStore(tempDir.resolve("recovery.yml"), logger.logger);
            runService = new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
            runService.bindDecorService(failingDecor);

            UUID starterId = UUID.randomUUID();
            Player starter = mockMovablePlayer(starterId, new Location(overworld.world, 0, 64, 0), false);
            harness.onlinePlayers.add(starter);

            Field sessionField = RaidRunService.class.getDeclaredField("session");
            sessionField.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sessionField.get(runService);

            // C1: failingDecor triggers spawnForPlan outer catch, yet run STILL activates cleanly (no zombie run).
            assertTrue(session.beginStarting("run-exc-safe", 42L, 100L, RaidTier.TIER_1));
            assertTrue(session.enqueuePendingStarter(starterId));
            logger.records.clear();
            boolean startedWithExc =
                    runService.onRunBuildReady(100L, mockWorld.world, 42L, validPlan);
            assertTrue(startedWithExc, "decor exception must never break onRunBuildReady");
            assertEquals(RaidRunState.ACTIVE, session.state());
            assertTrue(runService.isActiveParticipant(starterId));
            assertTrue(logger.hasRecord(Level.WARNING, "degrading gracefully"));
            assertTrue(logger.hasRecord(Level.INFO, "displays=0/0"));

            // Bind healthy decorService for C2 & C3.
            runService.bindDecorService(decorService);

            // Reset session cleanly for C2: partial/all spawn failure logs WARNING + displays=0/N.
            session.tryBeginFinishing();
            session.finishToIdle();
            mockWorld.throwOnSpawn = true;
            assertTrue(session.beginStarting("run-incomplete", 42L, 101L, RaidTier.TIER_1));
            assertTrue(session.enqueuePendingStarter(starterId));
            logger.records.clear();
            boolean startedIncomplete =
                    runService.onRunBuildReady(101L, mockWorld.world, 42L, validPlan);
            assertTrue(startedIncomplete);
            assertEquals(RaidRunState.ACTIVE, session.state());
            int expectedPlanned = decorService.lastPlan().totalDisplayCount();
            assertTrue(expectedPlanned > 0);
            assertTrue(logger.hasRecord(Level.WARNING, "incomplete"));
            assertTrue(logger.hasRecord(Level.INFO, "displays=0/" + expectedPlanned));

            // Reset session cleanly for C3: healthy spawn logs displays=N/N.
            session.tryBeginFinishing();
            session.finishToIdle();
            mockWorld.throwOnSpawn = false;
            assertTrue(session.beginStarting("run-healthy", 42L, 102L, RaidTier.TIER_1));
            assertTrue(session.enqueuePendingStarter(starterId));
            logger.records.clear();
            boolean startedHealthy =
                    runService.onRunBuildReady(102L, mockWorld.world, 42L, validPlan);
            assertTrue(startedHealthy);
            assertEquals(RaidRunState.ACTIVE, session.state());
            int healthyPlanned = decorService.lastPlan().totalDisplayCount();
            assertTrue(logger.hasRecord(Level.INFO, "displays=" + healthyPlanned + "/" + healthyPlanned));

            decorService.shutdown(mockWorld.world);
        } finally {
            if (runService != null) {
                runService.shutdown();
            }
            if (worldService != null) {
                worldService.shutdown();
            }
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void boundingBoxNonEmbeddingAndSeparationAcrossBossEntrancePillarsAndProps() {
        long[] seeds = {42L, 101L, 2026L};
        for (long seed : seeds) {
            RaidBuildPlan plan = synthesize3Floor(seed);
            RaidLayout layout = plan.layout();
            RaidDecorPlan.GimmickVisualSnapshot snap = sampleSnapshot(plan);
            RaidCell bossCell = layout.bossArenaCell();
            assertNotNull(bossCell);
            int stride = layout.cellStride();
            int sepX = layout.floorSeparationX();
            int ox = RaidCoordinates.slotOriginX(bossCell.floor(), bossCell.x(), stride, sepX);
            int oz = RaidCoordinates.slotOriginZ(bossCell.z(), stride);
            RaidRoomSize bossSize = layout.roomSize(bossCell);
            int rx0 = (stride - Math.min(stride, bossSize.width())) / 2;
            int rx1 = rx0 + Math.min(stride, bossSize.width()) - 1;
            int rz0 = (stride - Math.min(stride, bossSize.depth())) / 2;
            int rz1 = rz0 + Math.min(stride, bossSize.depth()) - 1;
            double bossCx = RaidCoordinates.cellCenterX(bossCell, stride, sepX);
            double bossCz = RaidCoordinates.cellCenterZ(bossCell, stride);
            int[][] pillars = {
                {ox + rx0 + 2, oz + rz0 + 2},
                {ox + rx1 - 2, oz + rz0 + 2},
                {ox + rx0 + 2, oz + rz1 - 2},
                {ox + rx1 - 2, oz + rz1 - 2}
            };

            for (RaidTier tier : RaidTier.values()) {
                RaidDecorPlan decor = RaidDecorPlan.build(plan, tier, FLOOR_Y, snap);

                // 1. Boss core bounding box strictly clears central 5x5 (y >= floorY + 8.0) and ceiling (y <= floorY + 10.0).
                List<RaidDecorPlan.BlockDisplaySpec> bossCores =
                        decor.blockDisplays().stream()
                                .filter(
                                        b ->
                                                b.tag().contains("_reactor_")
                                                        || b.tag().contains("_crystal_")
                                                        || b.tag().contains("_furnace_")
                                                        || b.tag().contains("_abyss_"))
                                .toList();
                assertEquals(2, bossCores.size(), "expected outer+inner boss core for " + tier);
                double coreY = bossCores.get(0).y();
                for (RaidDecorPlan.BlockDisplaySpec core : bossCores) {
                    double maxScale = Math.max(core.scaleX(), Math.max(core.scaleY(), core.scaleZ()));
                    double worstHalfY = maxScale * Math.sqrt(3.0) * 0.5 + core.bobAmplitude();
                    assertTrue(
                            core.y() - worstHalfY >= FLOOR_Y + 8.0,
                            "boss core lower bound intruded central 5x5 (y < floorY+8.0): " + core);
                    assertTrue(
                            core.y() + worstHalfY <= FLOOR_Y + 10.0,
                            "boss core upper bound pierced ceiling (y > floorY+10.0): " + core);
                }

                // 2. Boss plaque completely separated from core (>= 3.5m 3D) and outside central 5x5.
                RaidDecorPlan.TextDisplaySpec plaque =
                        decor.textDisplays().stream()
                                .filter(t -> t.tag().endsWith("_plaque"))
                                .findFirst()
                                .orElseThrow();
                assertEquals(1.20f, plaque.scale(), 1e-4f);
                assertFalse(
                        RaidDecorPlan.violatesBossCentralZone(
                                plaque.x(), plaque.y(), plaque.z(), bossCx, bossCz, FLOOR_Y),
                        "boss plaque violated central 5x5: " + plaque);
                double horizFromCenter = Math.hypot(plaque.x() - bossCx, plaque.z() - bossCz);
                assertTrue(horizFromCenter > 2.5, "boss plaque must sit horizontally outside central 5x5");
                double dist3dCore =
                        Math.sqrt(
                                Math.pow(plaque.x() - bossCx, 2)
                                        + Math.pow(plaque.y() - coreY, 2)
                                        + Math.pow(plaque.z() - bossCz, 2));
                assertTrue(
                        dist3dCore >= 3.5,
                        "boss plaque must be >= 3.5m from boss core, got " + dist3dCore);

                // 3. Boss 4-pillar mounts strictly outside pillar solid blocks; Tier 3 crowns non-touching.
                List<RaidDecorPlan.ItemDisplaySpec> pillarItems =
                        decor.itemDisplays().stream()
                                .filter(i -> i.tag().contains("_pillar_"))
                                .toList();
                assertEquals(4, pillarItems.size(), "expected 4 boss pillar items for " + tier);
                for (RaidDecorPlan.ItemDisplaySpec item : pillarItems) {
                    double minDist = minDistanceToAnyBlockXZ(item.x(), item.z(), pillars);
                    assertTrue(
                            minDist >= 0.35,
                            "boss pillar item embedded in pillar block (dist=" + minDist + "): " + item);
                }
                if (tier == RaidTier.TIER_3) {
                    List<RaidDecorPlan.BlockDisplaySpec> crowns =
                            decor.blockDisplays().stream()
                                    .filter(b -> b.tag().startsWith("boss_t3_pillar_crown_"))
                                    .toList();
                    assertEquals(4, crowns.size());
                    for (RaidDecorPlan.BlockDisplaySpec crown : crowns) {
                        double rotRadius = crown.scaleX() * Math.sqrt(3.0) * 0.5;
                        double minDist = minDistanceToAnyBlockXZ(crown.x(), crown.z(), pillars);
                        assertTrue(
                                minDist > rotRadius,
                                "Tier 3 pillar crown touched SHROOMLIGHT pillar: dist="
                                        + minDist
                                        + " <= radius="
                                        + rotRadius);
                        assertTrue(
                                crown.y() + rotRadius + crown.bobAmplitude() < FLOOR_Y + 7.0,
                                "Tier 3 pillar crown touched ly=7 capital: " + crown);
                    }
                }

                // 4. Entrance title vs rotating cores: >= 0.75 block clearance.
                RaidDecorPlan.TextDisplaySpec entranceTitle =
                        decor.textDisplays().stream()
                                .filter(t -> RaidDecorPlan.TAG_ENTRANCE_TITLE.equals(t.tag()))
                                .findFirst()
                                .orElseThrow();
                double titleTop = entranceTitle.y() + 0.35;
                for (RaidDecorPlan.BlockDisplaySpec eCore : decor.blockDisplays()) {
                    if ("entrance_core_bulb".equals(eCore.tag())
                            || "entrance_core_lantern".equals(eCore.tag())) {
                        double halfY = eCore.scaleY() * Math.sqrt(3.0) * 0.5 + eCore.bobAmplitude();
                        double coreBottom = eCore.y() - halfY;
                        assertTrue(
                                coreBottom - titleTop >= 0.75,
                                "entrance core overlapped title: gap=" + (coreBottom - titleTop));
                        assertTrue(
                                eCore.y() + halfY <= FLOOR_Y + 7.0,
                                "entrance core pierced ceiling: " + eCore);
                    }
                }

                // 5. P2-02: breaker frame header above lever handle; vault_treasure_ tight & aligned on chest Z.
                RaidDecorPlan.BlockDisplaySpec breakerFrame =
                        decor.blockDisplays().stream()
                                .filter(b -> RaidDecorPlan.TAG_BREAKER_FRAME.equals(b.tag()))
                                .findFirst()
                                .orElseThrow();
                assertEquals(snap.breakerPos().y() + 0.92, breakerFrame.y(), 1e-4);
                assertEquals(0.55f, breakerFrame.scaleX(), 1e-4f);
                assertEquals(0.14f, breakerFrame.scaleY(), 1e-4f);
                assertEquals(0.55f, breakerFrame.scaleZ(), 1e-4f);

                for (RaidDecorPlan.BlockDisplaySpec treasure : decor.blockDisplays()) {
                    if (treasure.tag().startsWith("vault_treasure_")) {
                        assertEquals(0.30f, treasure.scaleX(), 1e-4f);
                        assertEquals(0.30f, treasure.scaleY(), 1e-4f);
                        assertEquals(0.30f, treasure.scaleZ(), 1e-4f);
                        boolean matchedChest =
                                plan.chests().stream()
                                        .anyMatch(
                                                c ->
                                                        Math.abs(treasure.z() - (c.z() + 0.5)) < 1e-4
                                                                && Math.abs(Math.abs(treasure.x() - (c.x() + 0.5)) - 0.72)
                                                                        < 0.25);
                        assertTrue(matchedChest, "vault_treasure_ must sit cleanly beside chest row: " + treasure);
                    }
                }
            }
        }

        // 6. Extreme small 8x8 layout: small ENTRANCE skips secondMount, small BOSS_ARENA plaque never embeds in core.
        RaidBuildPlan smallPlan =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 8, 256, FLOOR_Y, 9, 42L, null, 12, 2);
        RaidLayout smallLayout = smallPlan.layout();
        RaidDecorPlan smallDecor = RaidDecorPlan.build(smallPlan, RaidTier.TIER_3, FLOOR_Y, null);
        RaidCell smallEntrance = smallLayout.entrance();
        int solidEntranceWalls = 4 - smallLayout.connections(smallEntrance).size();
        long entranceRackCount =
                smallDecor.itemDisplays().stream()
                        .filter(i -> i.tag().startsWith("entrance_rack_"))
                        .count();
        assertTrue(
                entranceRackCount <= solidEntranceWalls,
                "small ENTRANCE (<=10) must skip secondMount: racks="
                        + entranceRackCount
                        + " solidWalls="
                        + solidEntranceWalls);

        RaidCell smallBoss = smallLayout.bossArenaCell();
        assertNotNull(smallBoss);
        double smallBossCx =
                RaidCoordinates.cellCenterX(smallBoss, smallLayout.cellStride(), smallLayout.floorSeparationX());
        double smallBossCz = RaidCoordinates.cellCenterZ(smallBoss, smallLayout.cellStride());
        RaidDecorPlan.TextDisplaySpec smallPlaque =
                smallDecor.textDisplays().stream()
                        .filter(t -> t.tag().endsWith("_plaque"))
                        .findFirst()
                        .orElseThrow();
        assertFalse(
                RaidDecorPlan.violatesBossCentralZone(
                        smallPlaque.x(), smallPlaque.y(), smallPlaque.z(), smallBossCx, smallBossCz, FLOOR_Y),
                "small BOSS_ARENA plaque violated central 5x5: " + smallPlaque);
        RaidDecorPlan.BlockDisplaySpec smallCore =
                smallDecor.blockDisplays().stream()
                        .filter(b -> b.tag().contains("_furnace_magma"))
                        .findFirst()
                        .orElseThrow();
        double smallDist =
                Math.sqrt(
                        Math.pow(smallPlaque.x() - smallCore.x(), 2)
                                + Math.pow(smallPlaque.y() - smallCore.y(), 2)
                                + Math.pow(smallPlaque.z() - smallCore.z(), 2));
        double coreRadius = smallCore.scaleX() * Math.sqrt(3.0) * 0.5 + smallCore.bobAmplitude();
        assertTrue(
                smallDist > coreRadius + 0.4,
                "small BOSS_ARENA plaque must stay clear of boss core: dist=" + smallDist);
    }

    @Test
    void noTextDisplayContainsSurrogatePairEmoji() {
        long[] seeds = {11L, 42L, 777L, 2026L};
        for (long seed : seeds) {
            RaidBuildPlan plan = synthesize3Floor(seed);
            RaidDecorPlan.GimmickVisualSnapshot lockedSnap = sampleSnapshot(plan);
            RaidCell secCell = plan.layout().secondaryExit();
            RaidDecorPlan.GimmickVisualSnapshot unlockedSnap =
                    new RaidDecorPlan.GimmickVisualSnapshot(
                            lockedSnap.breakerPos(),
                            lockedSnap.breakerFloor(),
                            lockedSnap.altarPos(),
                            lockedSnap.lockedVaultChests(),
                            true,
                            secCell != null ? Set.of(secCell.floor()) : Set.of());
            for (RaidTier tier : RaidTier.values()) {
                for (RaidDecorPlan.GimmickVisualSnapshot snap :
                        List.of(lockedSnap, unlockedSnap)) {
                    RaidDecorPlan decor = RaidDecorPlan.build(plan, tier, FLOOR_Y, snap);
                    assertFalse(decor.textDisplays().isEmpty());
                    for (RaidDecorPlan.TextDisplaySpec textSpec : decor.textDisplays()) {
                        assertTrue(
                                textSpec.text().codePoints().noneMatch(cp -> cp > 0xFFFF),
                                "TextDisplay must not contain surrogate-pair emoji: "
                                        + textSpec.tag()
                                        + " -> "
                                        + textSpec.text());
                        if (RaidDecorPlan.TAG_VAULT_LOCK.equals(textSpec.tag())) {
                            assertEquals("§c[施錠] 金庫（要: レイド鍵）", textSpec.text());
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Helpers & Test Doubles

    private static void assertTextContains(
            RaidDecorDisplayService service, String tag, String expectedSubstring) {
        List<Display> list = service.displaysForTag(tag);
        assertFalse(list.isEmpty(), "expected TextDisplay for tag=" + tag);
        boolean matched = false;
        for (Display d : list) {
            if (d instanceof TextDisplay td && td.text() != null) {
                String plain = PlainTextComponentSerializer.plainText().serialize(td.text());
                if (plain.contains(expectedSubstring)) {
                    matched = true;
                    break;
                }
            }
        }
        assertTrue(matched, "expected tag=" + tag + " text to contain '" + expectedSubstring + "'");
    }

    private static void assertWithinBounds(
            RaidBuildBounds bounds, double x, double y, double z, String label) {
        assertTrue(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z), label + " finite");
        assertTrue(
                x >= bounds.minX() && x <= bounds.maxX() + 1.0,
                label + " x out of bounds: " + x + " not in [" + bounds.minX() + "," + (bounds.maxX() + 1) + "]");
        assertTrue(
                y >= FLOOR_Y + 1.0 && y <= bounds.maxY(),
                label + " y out of bounds: " + y + " not in [" + (FLOOR_Y + 1) + "," + bounds.maxY() + "]");
        assertTrue(
                z >= bounds.minZ() && z <= bounds.maxZ() + 1.0,
                label + " z out of bounds: " + z + " not in [" + bounds.minZ() + "," + (bounds.maxZ() + 1) + "]");
    }

    private static void assertPerRoomCaps(RaidLayout layout, RaidDecorPlan decor) {
        Map<RaidCell, Integer> counts = new HashMap<>();
        for (RaidDecorPlan.BlockDisplaySpec b : decor.blockDisplays()) {
            RaidCell cell = findOwningCell(layout, b.x(), b.z());
            assertNotNull(cell, "BlockDisplay must belong to a layout cell: " + b);
            counts.merge(cell, 1, Integer::sum);
        }
        for (RaidDecorPlan.ItemDisplaySpec i : decor.itemDisplays()) {
            RaidCell cell = findOwningCell(layout, i.x(), i.z());
            assertNotNull(cell, "ItemDisplay must belong to a layout cell: " + i);
            counts.merge(cell, 1, Integer::sum);
        }
        for (RaidDecorPlan.TextDisplaySpec t : decor.textDisplays()) {
            RaidCell cell = findOwningCell(layout, t.x(), t.z());
            assertNotNull(cell, "TextDisplay must belong to a layout cell: " + t);
            counts.merge(cell, 1, Integer::sum);
        }
        for (Map.Entry<RaidCell, Integer> entry : counts.entrySet()) {
            RaidModuleType type = layout.type(entry.getKey());
            int cap = RaidDecorPlan.roomDisplayCap(type);
            assertTrue(
                    entry.getValue() <= cap,
                    "cell " + entry.getKey() + " (" + type + ") exceeded cap " + cap + ": " + entry.getValue());
        }
    }

    private static RaidCell findOwningCell(RaidLayout layout, double x, double z) {
        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        for (int f = 0; f < layout.floorCount(); f++) {
            int fx0 = RaidCoordinates.floorOriginX(f, sepX);
            if (bx >= fx0 && bx < fx0 + layout.width() * stride) {
                int cx = Math.floorDiv(bx - fx0, stride);
                int cz = Math.floorDiv(bz, stride);
                return layout.cellAt(f, cx, cz);
            }
        }
        return null;
    }

    private static Set<Long> collectPlanChunks(RaidDecorPlan decorPlan) {
        Set<Long> chunks = new LinkedHashSet<>();
        for (RaidDecorPlan.BlockDisplaySpec s : decorPlan.blockDisplays()) {
            chunks.add(chunkKey(s.x(), s.z()));
        }
        for (RaidDecorPlan.ItemDisplaySpec s : decorPlan.itemDisplays()) {
            chunks.add(chunkKey(s.x(), s.z()));
        }
        for (RaidDecorPlan.TextDisplaySpec s : decorPlan.textDisplays()) {
            chunks.add(chunkKey(s.x(), s.z()));
        }
        return chunks;
    }

    private static long chunkKey(double x, double z) {
        int cx = Math.floorDiv((int) Math.floor(x), 16);
        int cz = Math.floorDiv((int) Math.floor(z), 16);
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    private static double minDistanceToAnyBlockXZ(double x, double z, int[][] blocks) {
        double best = Double.POSITIVE_INFINITY;
        for (int[] b : blocks) {
            double dx = Math.max(0.0, Math.max(b[0] - x, x - (b[0] + 1.0)));
            double dz = Math.max(0.0, Math.max(b[1] - z, z - (b[1] + 1.0)));
            best = Math.min(best, Math.hypot(dx, dz));
        }
        return best;
    }

    private static Player mockPlayer(UUID uuid, Location loc) {
        return BukkitServerTestSupport.proxy(
                Player.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getUniqueId" -> uuid;
                            case "isOnline" -> true;
                            case "isDead" -> false;
                            case "getLocation" -> loc;
                            case "getWorld" -> loc.getWorld();
                            default -> null;
                        });
    }

    private static Player mockMovablePlayer(UUID uuid, Location initialLoc, boolean admin) {
        Location[] current = {initialLoc.clone()};
        return BukkitServerTestSupport.proxy(
                Player.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getUniqueId" -> uuid;
                            case "getName" -> "TestPlayer";
                            case "isOnline" -> true;
                            case "isDead" -> false;
                            case "hasPermission" -> admin;
                            case "getLocation" -> current[0].clone();
                            case "getWorld" -> current[0].getWorld();
                            case "teleport" -> {
                                if (a != null && a.length >= 1 && a[0] instanceof Location target) {
                                    current[0] = target.clone();
                                }
                                yield true;
                            }
                            case "closeInventory", "sendMessage", "showBossBar", "hideBossBar" -> null;
                            default -> defaultPrimitive(m.getReturnType());
                        });
    }

    private static final class CapturingLogger {
        final List<LogRecord> records = new ArrayList<>();
        final Logger logger;

        CapturingLogger() {
            this.logger = Logger.getAnonymousLogger();
            this.logger.setUseParentHandlers(false);
            this.logger.setLevel(Level.ALL);
            this.logger.addHandler(
                    new Handler() {
                        @Override
                        public void publish(LogRecord record) {
                            if (record != null) {
                                records.add(record);
                            }
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    });
        }

        boolean hasRecord(Level level, String substring) {
            for (LogRecord r : records) {
                if (r.getLevel() == level
                        && r.getMessage() != null
                        && r.getMessage().contains(substring)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class TrackableServer {
        final List<AtomicBoolean> scheduledTaskCancelledFlags = new ArrayList<>();
        final List<Player> onlinePlayers = new ArrayList<>();
        final Server server;

        TrackableServer(World raidWorld, World overworld) {
            Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
            BukkitScheduler scheduler =
                    BukkitServerTestSupport.proxy(
                            BukkitScheduler.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "runTaskTimer", "runTask" -> {
                                            AtomicBoolean cancelled = new AtomicBoolean(false);
                                            scheduledTaskCancelledFlags.add(cancelled);
                                            yield BukkitServerTestSupport.proxy(
                                                    BukkitTask.class,
                                                    (tm, ta) ->
                                                            switch (tm.getName()) {
                                                                case "cancel" -> {
                                                                    cancelled.set(true);
                                                                    yield null;
                                                                }
                                                                case "isCancelled" -> cancelled.get();
                                                                default -> defaultPrimitive(tm.getReturnType());
                                                            });
                                        }
                                        default -> defaultPrimitive(m.getReturnType());
                                    });
            this.server =
                    BukkitServerTestSupport.server(
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getScheduler" -> scheduler;
                                        case "getOnlinePlayers" -> List.copyOf(onlinePlayers);
                                        case "getPlayer" -> {
                                            if (a != null && a.length == 1 && a[0] instanceof UUID id) {
                                                for (Player p : onlinePlayers) {
                                                    if (id.equals(p.getUniqueId())) {
                                                        yield p;
                                                    }
                                                }
                                            }
                                            yield null;
                                        }
                                        case "getWorld" -> {
                                            if (a != null && a.length == 1 && a[0] instanceof String name) {
                                                if (raidWorld.getName().equals(name)) {
                                                    yield raidWorld;
                                                }
                                                if (overworld != null && overworld.getName().equals(name)) {
                                                    yield overworld;
                                                }
                                            }
                                            yield null;
                                        }
                                        case "getWorlds" ->
                                                overworld != null
                                                        ? List.of(overworld, raidWorld)
                                                        : List.of(raidWorld);
                                        case "getViewDistance" -> 8;
                                        case "getPluginManager" ->
                                                BukkitServerTestSupport.proxy(
                                                        org.bukkit.plugin.PluginManager.class,
                                                        (pm, pa) -> defaultPrimitive(pm.getReturnType()));
                                        default -> {
                                            try {
                                                yield m.invoke(delegate, a);
                                            } catch (Exception ex) {
                                                yield defaultPrimitive(m.getReturnType());
                                            }
                                        }
                                    });
        }
    }

    private static final class MockDisplayState {
        final UUID uuid = UUID.randomUUID();
        final Location location;
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Set<String> scoreboardTags = new HashSet<>();
        Display entity;
        boolean persistent = true;
        boolean invulnerable;
        boolean gravity = true;
        float viewRange = 1.0f;
        boolean shadowed;
        boolean seeThrough;
        Color backgroundColor;
        Display.Brightness brightness;
        Display.Billboard billboard;
        Transformation transformation;
        int interpolationDelay = -1;
        int interpolationDuration = -1;
        Component text;
        BlockData blockData;
        ItemStack itemStack;
        ItemDisplay.ItemDisplayTransform itemTransform;
        boolean removed;
        boolean throwOnRemove;

        MockDisplayState(Location location) {
            this.location = location.clone();
        }
    }

    private static final class MockDecorWorld {
        final World world;
        final List<MockDisplayState> spawnedDisplays = new ArrayList<>();
        final List<Player> players = new ArrayList<>();
        final List<Particle> particles = new ArrayList<>();
        final Set<Long> activeTickets = new LinkedHashSet<>();
        final List<Long> addedTickets = new ArrayList<>();
        final List<Long> removedTickets = new ArrayList<>();
        boolean throwOnSpawn;

        MockDecorWorld(String name) {
            WorldBorder border =
                    BukkitServerTestSupport.proxy(
                            WorldBorder.class, (m, a) -> defaultPrimitive(m.getReturnType()));
            World[] self = new World[1];
            this.world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getName" -> name;
                                        case "getPlayers" -> players;
                                        case "getMinHeight" -> -64;
                                        case "getMaxHeight" -> 320;
                                        case "getWorldBorder" -> border;
                                        case "getSpawnLocation" -> new Location(self[0], 0, 64, 0);
                                        case "setSpawnLocation", "setGameRule" -> true;
                                        case "getChunkAtAsync" -> CompletableFuture.completedFuture(null);
                                        case "addPluginChunkTicket" -> {
                                            long k =
                                                    (((long) (Integer) a[0]) << 32)
                                                            | (((Integer) a[1]) & 0xFFFFFFFFL);
                                            activeTickets.add(k);
                                            addedTickets.add(k);
                                            yield true;
                                        }
                                        case "removePluginChunkTicket" -> {
                                            long k =
                                                    (((long) (Integer) a[0]) << 32)
                                                            | (((Integer) a[1]) & 0xFFFFFFFFL);
                                            activeTickets.remove(k);
                                            removedTickets.add(k);
                                            yield true;
                                        }
                                        case "getBlockAt" ->
                                                BukkitServerTestSupport.proxy(
                                                        Block.class,
                                                        (bm, ba) ->
                                                                switch (bm.getName()) {
                                                                    case "getType" -> Material.AIR;
                                                                    default -> null;
                                                                });
                                        case "getEntitiesByClass" -> {
                                            Class<?> cls = (Class<?>) a[0];
                                            List<Entity> matching = new ArrayList<>();
                                            for (MockDisplayState d : spawnedDisplays) {
                                                if (!d.removed && cls.isInstance(d.entity)) {
                                                    matching.add(d.entity);
                                                }
                                            }
                                            yield matching;
                                        }
                                        case "getEntities" -> {
                                            List<Entity> all = new ArrayList<>();
                                            for (MockDisplayState d : spawnedDisplays) {
                                                if (!d.removed) {
                                                    all.add(d.entity);
                                                }
                                            }
                                            yield all;
                                        }
                                        case "spawn" -> {
                                            if (throwOnSpawn) {
                                                throw new IllegalStateException("simulated spawn failure");
                                            }
                                            Location loc = (Location) a[0];
                                            @SuppressWarnings("unchecked")
                                            Class<? extends Display> cls = (Class<? extends Display>) a[1];
                                            MockDisplayState state = createDisplay(cls, loc);
                                            if (a.length >= 3 && a[2] instanceof Consumer<?> raw) {
                                                @SuppressWarnings("unchecked")
                                                Consumer<Display> consumer = (Consumer<Display>) raw;
                                                consumer.accept(state.entity);
                                            }
                                            spawnedDisplays.add(state);
                                            yield state.entity;
                                        }
                                        case "spawnParticle" -> {
                                            if (a.length >= 1 && a[0] instanceof Particle p) {
                                                particles.add(p);
                                            }
                                            yield null;
                                        }
                                        default -> defaultPrimitive(m.getReturnType());
                                    });
            self[0] = this.world;
        }

        MockDisplayState createOwnedDisplay(Class<? extends Display> cls, Location loc, String runId) {
            MockDisplayState state = createDisplay(cls, loc);
            state.pdc.set(
                    RaidDecorDisplayService.DECOR_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
            if (runId != null) {
                state.pdc.set(
                        RaidDecorDisplayService.DECOR_RUN_ID_KEY, PersistentDataType.STRING, runId);
            }
            return state;
        }

        MockDisplayState createDisplay(Class<? extends Display> cls, Location loc) {
            MockDisplayState state = new MockDisplayState(loc);
            Display proxy =
                    cls.cast(
                            Proxy.newProxyInstance(
                                    cls.getClassLoader(),
                                    new Class<?>[] {cls},
                                    (p, method, args) ->
                                            switch (method.getName()) {
                                                case "toString" -> "Mock" + cls.getSimpleName();
                                                case "hashCode" -> System.identityHashCode(p);
                                                case "equals" -> p == args[0];
                                                case "getUniqueId" -> state.uuid;
                                                case "getLocation" -> state.location;
                                                case "getWorld" -> state.location.getWorld();
                                                case "getPersistentDataContainer" -> state.pdc;
                                                case "getScoreboardTags" -> state.scoreboardTags;
                                                case "addScoreboardTag" ->
                                                        state.scoreboardTags.add((String) args[0]);
                                                case "setPersistent" -> {
                                                    state.persistent = (Boolean) args[0];
                                                    yield null;
                                                }
                                                case "isPersistent" -> state.persistent;
                                                case "setInvulnerable" -> {
                                                    state.invulnerable = (Boolean) args[0];
                                                    yield null;
                                                }
                                                case "isInvulnerable" -> state.invulnerable;
                                                case "setGravity" -> {
                                                    state.gravity = (Boolean) args[0];
                                                    yield null;
                                                }
                                                case "hasGravity" -> state.gravity;
                                                case "setViewRange" -> {
                                                    state.viewRange = ((Number) args[0]).floatValue();
                                                    yield null;
                                                }
                                                case "getViewRange" -> state.viewRange;
                                                case "setBrightness" -> {
                                                    state.brightness = (Display.Brightness) args[0];
                                                    yield null;
                                                }
                                                case "getBrightness" -> state.brightness;
                                                case "setBillboard" -> {
                                                    state.billboard = (Display.Billboard) args[0];
                                                    yield null;
                                                }
                                                case "setTransformation" -> {
                                                    state.transformation = (Transformation) args[0];
                                                    yield null;
                                                }
                                                case "getTransformation" -> state.transformation;
                                                case "setInterpolationDelay" -> {
                                                    state.interpolationDelay = ((Number) args[0]).intValue();
                                                    yield null;
                                                }
                                                case "setInterpolationDuration" -> {
                                                    state.interpolationDuration = ((Number) args[0]).intValue();
                                                    yield null;
                                                }
                                                case "setShadowed" -> {
                                                    state.shadowed = (Boolean) args[0];
                                                    yield null;
                                                }
                                                case "setSeeThrough" -> {
                                                    state.seeThrough = (Boolean) args[0];
                                                    yield null;
                                                }
                                                case "setBackgroundColor" -> {
                                                    state.backgroundColor = (Color) args[0];
                                                    yield null;
                                                }
                                                case "text" -> {
                                                    if (args != null && args.length == 1) {
                                                        state.text = (Component) args[0];
                                                        yield null;
                                                    }
                                                    yield state.text;
                                                }
                                                case "setBlock" -> {
                                                    state.blockData = (BlockData) args[0];
                                                    yield null;
                                                }
                                                case "setItemStack" -> {
                                                    state.itemStack = (ItemStack) args[0];
                                                    yield null;
                                                }
                                                case "setItemDisplayTransform" -> {
                                                    state.itemTransform =
                                                            (ItemDisplay.ItemDisplayTransform) args[0];
                                                    yield null;
                                                }
                                                case "remove" -> {
                                                    if (state.throwOnRemove) {
                                                        throw new IllegalStateException("simulated remove failure");
                                                    }
                                                    state.removed = true;
                                                    yield null;
                                                }
                                                case "isValid" -> !state.removed;
                                                case "isDead" -> state.removed;
                                                default -> defaultPrimitive(method.getReturnType());
                                            }));
            state.entity = proxy;
            return state;
        }
    }

    private static Object defaultPrimitive(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == float.class) return 0f;
        if (rt == double.class) return 0d;
        return null;
    }
}
