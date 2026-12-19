package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.potions.PotionKind;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Color;
import org.bukkit.Particle;
import org.bukkit.potion.PotionType;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AlchemyEngineTest {
    @AfterEach
    void resetBossGate() {
        // 静的ゲートの残留防止（P2-4）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
    }

    @Test
    void vanillaBrewingRecipesAndModifierChainsWork() {
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart"), PotionType.AWKWARD, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("fermented_spider_eye"), PotionType.WEAKNESS, AlchemyRecipeCatalog.VanillaForm.NORMAL);

        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("sugar"), PotionType.SWIFTNESS, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("rabbit_foot"), PotionType.LEAPING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("blaze_powder"), PotionType.STRENGTH, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("glistering_melon_slice"), PotionType.HEALING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("ghast_tear"), PotionType.REGENERATION, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("magma_cream"), PotionType.FIRE_RESISTANCE, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("pufferfish"), PotionType.WATER_BREATHING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("golden_carrot"), PotionType.NIGHT_VISION, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("spider_eye"), PotionType.POISON, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("phantom_membrane"), PotionType.SLOW_FALLING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("turtle_helmet"), PotionType.TURTLE_MASTER, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("slime_block"), PotionType.OOZING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("cobweb"), PotionType.WEAVING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("breeze_rod"), PotionType.WIND_CHARGED, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of("stone"), PotionType.INFESTED, AlchemyRecipeCatalog.VanillaForm.NORMAL);

        // Corruption chains (invisibility, slowness, harming)
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "golden_carrot", "fermented_spider_eye", "redstone"), PotionType.LONG_INVISIBILITY, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "sugar", "fermented_spider_eye", "glowstone_dust"), PotionType.STRONG_SLOWNESS, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "glistering_melon_slice", "fermented_spider_eye", "glowstone_dust"), PotionType.STRONG_HARMING, AlchemyRecipeCatalog.VanillaForm.NORMAL);

        // Order-independent splash & lingering chain (including dragon_breath first + water/awkward)
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("dragon_breath", "gunpowder"), PotionType.WATER, AlchemyRecipeCatalog.VanillaForm.LINGERING);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "gunpowder", "dragon_breath"), PotionType.AWKWARD, AlchemyRecipeCatalog.VanillaForm.LINGERING);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("dragon_breath", "gunpowder", "redstone", "sugar", "nether_wart"), PotionType.LONG_SWIFTNESS, AlchemyRecipeCatalog.VanillaForm.LINGERING);

        // LONG_POISON + fermented_spider_eye -> HARMING (P1-4)
        assertVanilla(new AlchemyRecipeCatalog.BaseSpec(PotionType.LONG_POISON, AlchemyRecipeCatalog.VanillaForm.NORMAL, false), List.of("fermented_spider_eye"), PotionType.HARMING, AlchemyRecipeCatalog.VanillaForm.NORMAL);
        assertVanilla(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "spider_eye", "redstone", "fermented_spider_eye"), PotionType.HARMING, AlchemyRecipeCatalog.VanillaForm.NORMAL);

        assertEquals(19, AlchemyRecipeCatalog.vanillaRecipes().size());
    }

    @Test
    void all23FuguPotionsAndMysteryBrewMatchInCauldron() {
        // B-251: 王殺し霊薬の代替精錬残滓バリアントを含め 30 エントリ（27 種）。
        AlchemyRecipeCatalog.setBossPotionsEnabled(true);
        assertEquals(27, PotionKind.values().length);
        assertEquals(30, AlchemyRecipeCatalog.fuguRecipes().size());

        for (AlchemyRecipeCatalog.FuguRecipe recipe : AlchemyRecipeCatalog.fuguRecipes()) {
            AlchemyRecipeCatalog.PotMatch waterMatch =
                    AlchemyRecipeCatalog.matchPot(AlchemyRecipeCatalog.BaseSpec.WATER, recipe.ingredients());
            assertEquals(AlchemyRecipeCatalog.MatchOutcome.FUGU, waterMatch.outcome(), recipe.kind().id());
            assertEquals(recipe.kind(), waterMatch.fuguKind(), recipe.kind().id());
            assertFalse(waterMatch.mysteryFallback(), recipe.kind().id());

            if (recipe.ingredients().size() == 2) {
                List<String> reversed = List.of(recipe.ingredients().get(1), recipe.ingredients().get(0));
                AlchemyRecipeCatalog.PotMatch revMatch =
                        AlchemyRecipeCatalog.matchPot(AlchemyRecipeCatalog.BaseSpec.WATER, reversed);
                assertEquals(AlchemyRecipeCatalog.MatchOutcome.FUGU, revMatch.outcome(), recipe.kind().id());
                assertEquals(recipe.kind(), revMatch.fuguKind(), recipe.kind().id());
            }

            if (recipe.awkwardBrewable() && recipe.ingredients().contains("nether_wart")) {
                String single = recipe.ingredients().get(0).equals("nether_wart")
                        ? recipe.ingredients().get(1)
                        : recipe.ingredients().get(0);
                AlchemyRecipeCatalog.PotMatch awkwardMatch =
                        AlchemyRecipeCatalog.matchPot(AlchemyRecipeCatalog.BaseSpec.AWKWARD, List.of(single));
                assertEquals(AlchemyRecipeCatalog.MatchOutcome.FUGU, awkwardMatch.outcome(), recipe.kind().id());
                assertEquals(recipe.kind(), awkwardMatch.fuguKind(), recipe.kind().id());
            }
        }

        // Unmatched 3+ ingredients -> mystery_brew
        AlchemyRecipeCatalog.PotMatch yaminabe =
                AlchemyRecipeCatalog.matchPot(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("apple", "cobblestone", "stick"));
        assertEquals(AlchemyRecipeCatalog.MatchOutcome.FUGU, yaminabe.outcome());
        assertEquals(PotionKind.MYSTERY_BREW, yaminabe.fuguKind());
        assertTrue(yaminabe.mysteryFallback());
    }

    @Test
    void fuguPotionRejectsVanillaModifiersInCauldron() {
        for (String mod : List.of("gunpowder", "dragon_breath", "redstone", "glowstone_dust", "fermented_spider_eye")) {
            AlchemyRecipeCatalog.PotMatch existingMod =
                    AlchemyRecipeCatalog.matchPot(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("nether_wart", "amethyst_shard", mod));
            assertEquals(AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER, existingMod.outcome(), mod);

            AlchemyRecipeCatalog.PotMatch newMod =
                    AlchemyRecipeCatalog.matchPot(AlchemyRecipeCatalog.BaseSpec.WATER, List.of("redstone_block", "iron_ingot", mod));
            assertEquals(AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER, newMod.outcome(), mod);
        }

        // Fugu base bottle is also blocked
        AlchemyRecipeCatalog.PotMatch fuguBase =
                AlchemyRecipeCatalog.matchPot(new AlchemyRecipeCatalog.BaseSpec(PotionType.THICK, AlchemyRecipeCatalog.VanillaForm.NORMAL, true), List.of("gunpowder"));
        assertEquals(AlchemyRecipeCatalog.MatchOutcome.BLOCKED_FUGU_MODIFIER, fuguBase.outcome());
    }

    @Test
    void stirMinigameEvaluatesPerfectGoodMissAndBmpBar() {
        AlchemyStirMinigame perfectGame = new AlchemyStirMinigame(1_000L);
        for (int i = 0; i < 3; i++) {
            perfectGame.setCursorForTest(AlchemyStirMinigame.CENTER_INDEX);
            AlchemyStirMinigame.HitResult res = perfectGame.registerHit(1_100L + i * 200L);
            assertEquals(AlchemyStirMinigame.HitGrade.PERFECT, res.grade());
        }
        assertTrue(perfectGame.isFinished());
        assertTrue(perfectGame.isPerfect());
        String bar = perfectGame.renderActionBar();
        assertEquals(bar.length(), bar.codePointCount(0, bar.length()), "ActionBar must be pure BMP");
        String plainComponent = PlainTextComponentSerializer.plainText().serialize(perfectGame.renderActionBarComponent());
        assertEquals("✦ " + bar, plainComponent);

        AlchemyStirMinigame mixedGame = new AlchemyStirMinigame(2_000L);
        mixedGame.setCursorForTest(0);
        assertEquals(AlchemyStirMinigame.HitGrade.MISS, mixedGame.registerHit(2_100L).grade());
        mixedGame.setCursorForTest(AlchemyStirMinigame.CENTER_INDEX + AlchemyStirMinigame.GOOD_RADIUS);
        assertEquals(AlchemyStirMinigame.HitGrade.GOOD, mixedGame.registerHit(2_200L).grade());
        mixedGame.setCursorForTest(AlchemyStirMinigame.CENTER_INDEX);
        mixedGame.registerHit(2_300L);
        mixedGame.registerHit(2_400L);
        assertTrue(mixedGame.isFinished());
        assertFalse(mixedGame.isPerfect());

        // Timeout finishes cleanly
        AlchemyStirMinigame timedOut = new AlchemyStirMinigame(10_000L);
        timedOut.tick(10_000L + AlchemyStirMinigame.TIMEOUT_MS);
        assertTrue(timedOut.isFinished());
        assertTrue(timedOut.isTimedOut());
        assertFalse(timedOut.isPerfect());
    }

    @Test
    void rankTableAndConcentrationCapsMatchSpec() {
        assertEquals(1, AlchemyRank.levelForXp(0));
        assertEquals(3, AlchemyRank.levelForXp(420));
        assertEquals("中級錬金術師", AlchemyRank.titleForLevel(3));
        assertEquals(600, AlchemyRank.nextRankXp(3));
        assertEquals(10, AlchemyRank.levelForXp(99_999));
        assertEquals(5, AlchemyRank.concentrateChancePct(1, false));
        assertEquals(20, AlchemyRank.concentrateChancePct(1, true));
        assertEquals(25, AlchemyRank.concentrateChancePct(10, false));
        assertEquals(40, AlchemyRank.concentrateChancePct(10, true));
    }

    @Test
    void progressStoreRoundTripsAtomically(@TempDir Path dir) {
        Path file = dir.resolve("alchemy-progress.yml");
        Logger log = Logger.getLogger("AlchemyEngineTest");
        UUID pid = UUID.randomUUID();

        AlchemyProgressStore store = new AlchemyProgressStore(file, log);
        store.load();
        for (PotionKind kind : PotionKind.values()) {
            store.recordFuguBrew(pid, kind, kind == PotionKind.MAGNET, kind == PotionKind.ORE_SONAR);
        }
        store.recordVanillaBrew(pid, true);
        assertFalse(store.toggleMinigame(pid));
        assertTrue(store.markCompletionRewardClaimed(pid));
        assertFalse(store.markCompletionRewardClaimed(pid));
        store.shutdown();

        AlchemyProgressStore reloaded = new AlchemyProgressStore(file, log);
        reloaded.load();
        AlchemyProgressStore.ProgressSnapshot snap = reloaded.snapshot(pid);
        assertEquals(23, snap.discoveredCount());
        assertEquals(28, snap.totalBrews());
        assertEquals(1, snap.concentratedBrews());
        assertFalse(snap.minigameEnabled());
        assertTrue(snap.masterTitleUnlocked());
        assertTrue(snap.completionRewardClaimed());
        reloaded.shutdown();
    }

    @Test
    void cauldronStoreRoundTripsAtomically(@TempDir Path dir) {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        Logger log = Logger.getLogger("AlchemyEngineTest");
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        AlchemyCauldronStore store = new AlchemyCauldronStore(file, log);
        store.load();
        AlchemyCauldronStore.FurnaceRecord r1 =
                store.put("world", 10, 64, -20, AlchemyFurnaceGeometry.Facing.SOUTH, owner);
        AlchemyCauldronStore.FurnaceRecord r2 =
                store.put("world_nether", 5, 70, 5, AlchemyFurnaceGeometry.Facing.EAST, owner);
        assertEquals(2, store.countByOwner(owner));
        assertEquals(0, store.countByOwner(other));
        assertNotNull(store.removeById(r2.id()));
        assertNull(store.removeById(r2.id()));
        assertEquals(1, store.countByOwner(owner));
        store.shutdown();

        AlchemyCauldronStore reloaded = new AlchemyCauldronStore(file, log);
        reloaded.load();
        assertEquals(1, reloaded.countByOwner(owner));
        assertEquals(1, reloaded.allInWorld("world").size());
        assertEquals(0, reloaded.allInWorld("world_nether").size());
        AlchemyCauldronStore.FurnaceRecord loadedR1 = reloaded.findById(r1.id());
        assertNotNull(loadedR1);
        assertEquals(owner, loadedR1.ownerUuid());
        assertEquals(AlchemyFurnaceGeometry.Facing.SOUTH, loadedR1.facing());

        // O(1) 2x2 footprint & 2x2x3 protection index checks
        assertEquals(r1.id(), reloaded.findByFootprint("world", 10, 64, -20).id());
        assertEquals(r1.id(), reloaded.findByFootprint("world", 11, 64, -19).id());
        assertNull(reloaded.findByFootprint("world", 12, 64, -20));
        assertEquals(r1.id(), reloaded.findByProtectedBlock("world", 10, 63, -20).id());
        assertEquals(r1.id(), reloaded.findByProtectedBlock("world", 11, 65, -19).id());

        // Overlapping vs adjacent placement checks
        assertTrue(reloaded.hasOverlap("world", new AlchemyFurnaceGeometry.BlockPos(11, 64, -19), AlchemyFurnaceGeometry.Facing.SOUTH));
        assertTrue(reloaded.hasOverlap("world", new AlchemyFurnaceGeometry.BlockPos(10, 66, -20), AlchemyFurnaceGeometry.Facing.SOUTH));
        assertFalse(reloaded.hasOverlap("world", new AlchemyFurnaceGeometry.BlockPos(12, 64, -20), AlchemyFurnaceGeometry.Facing.SOUTH));
        reloaded.shutdown();
    }

    @Test
    void legacyCauldronRecordsWithoutFacingAreSkippedAndVanillaCauldronsStayUnrecognized(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("legacy-cauldrons.yml");
        Files.writeString(
                file,
                """
                cauldrons:
                  c0:
                    world: world
                    x: 100
                    y: 64
                    z: 200
                    placed-at: 12345
                """,
                StandardCharsets.UTF_8);
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, Logger.getLogger("AlchemyEngineTest"));
        store.load();
        assertTrue(store.all().isEmpty());
        assertNull(store.findByFootprint("world", 100, 64, 200));
        assertNull(store.findByProtectedBlock("world", 100, 64, 200));
        assertNull(store.findByProtectedBlock("world", 100, 63, 200));
        store.shutdown();
    }

    @Test
    void perPlayerFurnaceLimitClampsAndEnforcesEightDefault(@TempDir Path dir) {
        assertEquals(8, AlchemyCauldronManager.DEFAULT_MAX_FURNACES_PER_PLAYER);
        assertEquals(8, AlchemyCauldronManager.clampMaxFurnaces(0));
        assertEquals(8, AlchemyCauldronManager.clampMaxFurnaces(-3));
        assertEquals(8, AlchemyCauldronManager.clampMaxFurnaces(999));
        assertEquals(8, AlchemyCauldronManager.clampMaxFurnaces(8));
        assertEquals(4, AlchemyCauldronManager.clampMaxFurnaces(4));

        assertTrue(AlchemyCauldronManager.canPlaceMoreFurnaces(7, 8));
        assertFalse(AlchemyCauldronManager.canPlaceMoreFurnaces(8, 8));

        Path file = dir.resolve("limit-cauldrons.yml");
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, Logger.getLogger("AlchemyEngineTest"));
        store.load();
        UUID owner = UUID.randomUUID();
        for (int i = 0; i < 8; i++) {
            assertTrue(AlchemyCauldronManager.canPlaceMoreFurnaces(store.countByOwner(owner), 8));
            store.put("world", i * 3, 64, 0, AlchemyFurnaceGeometry.Facing.SOUTH, owner);
        }
        assertEquals(8, store.countByOwner(owner));
        assertFalse(AlchemyCauldronManager.canPlaceMoreFurnaces(store.countByOwner(owner), 8));
        store.shutdown();
    }

    @Test
    void patrolGuardsPreventStealDoubleRemoveNonReplaceableOverwriteAndEntitySuffocation(
            @TempDir Path dir) {
        // P1-1: Ingredient owner takes precedence over furnace owner/admin actor
        UUID potOwner = UUID.randomUUID();
        UUID furnaceOwnerOrAdmin = UUID.randomUUID();
        assertEquals(
                potOwner,
                AlchemyCauldronManager.resolveRefundRecipientUuid(potOwner, furnaceOwnerOrAdmin));
        assertEquals(
                furnaceOwnerOrAdmin,
                AlchemyCauldronManager.resolveRefundRecipientUuid(null, furnaceOwnerOrAdmin));

        // P1-2: Atomic single-removal guard prevents duplicate furnace item refunds
        AlchemyCauldronStore store = new AlchemyCauldronStore(
                dir.resolve("atomic-remove.yml"), Logger.getLogger("AlchemyEngineTest"));
        store.load();
        AlchemyCauldronStore.FurnaceRecord rec =
                store.put("world", 10, 64, 10, AlchemyFurnaceGeometry.Facing.NORTH, furnaceOwnerOrAdmin);
        assertEquals(1, store.countByOwner(furnaceOwnerOrAdmin));
        assertNotNull(store.removeById(rec.id()));
        assertNull(store.removeById(rec.id()));
        assertEquals(0, store.countByOwner(furnaceOwnerOrAdmin));
        store.shutdown();

        // P1-3: Only empty or replaceable non-liquid blocks can be cleared; signs/rails/torches/water fail closed
        assertTrue(AlchemyCauldronManager.isClearPlacementCell(false, true, true));
        assertTrue(AlchemyCauldronManager.isClearPlacementCell(false, false, true));
        assertFalse(AlchemyCauldronManager.isClearPlacementCell(false, false, false));
        assertFalse(AlchemyCauldronManager.isClearPlacementCell(true, false, true));
        assertFalse(AlchemyCauldronManager.isClearPlacementCell(true, true, true));

        // P2-6: 2x2 footprint bounding box covers exact 2x1x2 footprint volume across all 4 facings
        AlchemyFurnaceGeometry.BlockPos origin = new AlchemyFurnaceGeometry.BlockPos(20, 64, -10);
        for (AlchemyFurnaceGeometry.Facing facing : AlchemyFurnaceGeometry.Facing.values()) {
            BoundingBox box = AlchemyCauldronManager.footprintBoundingBox(origin, facing);
            assertEquals(2.0d, box.getWidthX(), 1e-9);
            assertEquals(1.0d, box.getHeight(), 1e-9);
            assertEquals(2.0d, box.getWidthZ(), 1e-9);
            for (AlchemyFurnaceGeometry.BlockPos bp : AlchemyFurnaceGeometry.footprint(origin, facing)) {
                assertTrue(box.contains(bp.x() + 0.5d, bp.y() + 0.5d, bp.z() + 0.5d));
            }
        }
    }

    @Test
    void particleDataTypesMatchMinecraft26Requirements() {
        assertEquals(Float.class, Particle.DRAGON_BREATH.getDataType());
        assertEquals(Particle.DustOptions.class, Particle.DUST.getDataType());
        assertEquals(Color.class, Particle.ENTITY_EFFECT.getDataType());
        for (Particle dataless : List.of(
                Particle.WITCH,
                Particle.BUBBLE_POP,
                Particle.ENCHANT,
                Particle.END_ROD,
                Particle.HAPPY_VILLAGER,
                Particle.CLOUD,
                Particle.CRIT,
                Particle.SMOKE,
                Particle.ITEM_SLIME,
                Particle.PORTAL,
                Particle.SNOWFLAKE)) {
            assertEquals(Void.class, dataless.getDataType(), dataless.name());
        }
    }

    @Test
    void wireCodecRoundTripsAndValidatesFrames() {
        AlchemyWireCodec.AlchemySnapshot snap = new AlchemyWireCodec.AlchemySnapshot(
                true,
                42L,
                "DEX",
                "magnet",
                3,
                "中級錬金術師",
                420,
                600,
                10,
                12,
                23,
                false,
                false,
                true,
                3,
                true,
                "素材 2/6・予定: 回収マグネットの霊薬",
                List.of("redstone_block", "iron_ingot"),
                false,
                "回収マグネットの霊薬",
                15221016,
                List.of(new AlchemyWireCodec.FuguEntry(
                        "magnet",
                        "回収マグネットの霊薬",
                        "回収マグネット",
                        "半径8mのドロップを足元へ穏やかに吸い寄せ",
                        "60秒・他人のピックアップ遅延中アイテムは除外",
                        60,
                        78,
                        300L,
                        15221016,
                        true,
                        2,
                        true,
                        List.of("redstone_block", "iron_ingot"),
                        List.of("レッドストーンブロック", "鉄インゴット"),
                        true)),
                List.of(new AlchemyWireCodec.VanillaEntry(
                        "swiftness",
                        "俊敏のポーション",
                        "移動速度上昇",
                        3402751,
                        List.of("nether_wart", "sugar"),
                        List.of("ネザーウォート", "砂糖"),
                        "赤石:延長 / 光石:II / 火薬:投擲 / 竜息:残留",
                        true)),
                List.of(new AlchemyWireCodec.ActiveEffect(
                        "magnet", "回収マグネットの霊薬", 42, 60, 15221016)),
                "テスト通知: \"引用\"と\\バックスラッシュ");

        byte[] encoded = AlchemyWireCodec.encodeSnapshot(snap);
        ByteBuffer header = ByteBuffer.wrap(encoded, 0, 5).order(ByteOrder.BIG_ENDIAN);
        assertEquals(AlchemyWireCodec.S2C_MAGIC, header.getInt());
        assertEquals(AlchemyWireCodec.PROTOCOL_VERSION, header.get());
        AlchemyWireCodec.AlchemySnapshot decoded = AlchemyWireCodec.decodeSnapshot(encoded);
        assertEquals(snap, decoded);

        AlchemyWireCodec.AlchemyAction action =
                new AlchemyWireCodec.AlchemyAction("BREW_VANILLA", "VANILLA", "swiftness", "SPLASH");
        byte[] c2s = AlchemyWireCodec.encodeAction(action);
        assertEquals(action, AlchemyWireCodec.decodeAction(c2s));

        // Invalid action / bad magic / oversize rejection
        assertThrows(IllegalArgumentException.class, () -> new AlchemyWireCodec.AlchemyAction("HACK", "DEX", "magnet", "NONE"));
        assertThrows(IllegalArgumentException.class, () -> new AlchemyWireCodec.AlchemyAction("SELECT", "DEX", "BadUpper", "NONE"));

        byte[] badMagic = "BAD1\u0001{}".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> AlchemyWireCodec.decodeAction(badMagic));

        byte[] badVersion = new byte[] {'F', 'A', 'K', '1', 2, '{', '}'};
        assertThrows(IllegalArgumentException.class, () -> AlchemyWireCodec.decodeAction(badVersion));

        // P2-5: invalid UTF-8, unescaped control char, invalid unicode escape, shopPrice clamp
        byte[] badUtf8 = new byte[] {'F', 'A', 'K', '1', 1, '{', (byte) 0xFF, (byte) 0xFE, '}'};
        assertThrows(IllegalArgumentException.class, () -> AlchemyWireCodec.decodeAction(badUtf8));

        byte[] ctrlChar = "FAK1\u0001{\"action\":\"OPEN\",\"tab\":\"DEX\",\"targetId\":\"\u0001\",\"modifier\":\"NONE\"}"
                .getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> AlchemyWireCodec.decodeAction(ctrlChar));

        byte[] badUnicode = "FAK1\u0001{\"action\":\"OPEN\",\"tab\":\"DEX\",\"targetId\":\"\\u12GZ\",\"modifier\":\"NONE\"}"
                .getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> AlchemyWireCodec.decodeAction(badUnicode));
    }

    @Test
    void plainIngredientGuardRejectsCustomEnchantedContainerAndEquipment() {
        assertTrue(plainCheck("amethyst_shard").isPlainIngredient());
        assertTrue(plainCheck("turtle_helmet").isPlainIngredient());
        assertTrue(plainCheck("spyglass").isPlainIngredient());

        assertFalse(plainCheck("diamond_sword").isPlainIngredient());
        assertFalse(plainCheck("netherite_pickaxe").isPlainIngredient());
        assertFalse(plainCheck("diamond_helmet").isPlainIngredient());
        assertFalse(plainCheck("shulker_box").isPlainIngredient());
        assertFalse(plainCheck("blue_shulker_box").isPlainIngredient());
        assertFalse(plainCheck("bundle").isPlainIngredient());
        assertFalse(plainCheck("lava_bucket").isPlainIngredient());
        assertFalse(plainCheck("stick").isPlainIngredient());
        assertFalse(plainCheck("glass_bottle").isPlainIngredient());

        // Enchanted / named / lored / PDC / damaged / BlockStateMeta / specialMeta Turtle Helmet or Amethyst
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("turtle_helmet", true, false, false, false, false, false, false, false, false, false, false, false, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("amethyst_shard", false, true, false, false, false, false, false, false, false, false, false, false, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("amethyst_shard", false, false, true, false, false, false, false, false, false, false, false, false, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("amethyst_shard", false, false, false, false, true, false, false, false, false, false, false, false, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("spyglass", false, false, false, false, false, true, false, false, false, false, false, false, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("amethyst_shard", false, false, false, false, false, false, true, false, false, false, false, false, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("turtle_helmet", false, false, false, false, false, false, false, false, false, false, false, true, false, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("iron_ingot", false, false, false, false, false, false, false, false, false, false, false, false, true, false).isPlainIngredient());
        assertFalse(new AlchemyRecipeCatalog.PlainItemCheck("turtle_helmet", false, false, false, false, false, false, false, false, false, false, false, false, false, true).isPlainIngredient());
    }

    @Test
    void completionRewardRetryAndConcurrentStorePersistenceAreSafe(@TempDir Path dir) throws Exception {
        Path progFile = dir.resolve("alchemy-progress.yml");
        Path cauldronFile = dir.resolve("alchemy-cauldrons.yml");
        Logger log = Logger.getLogger("AlchemyEngineTest");
        UUID pid = UUID.randomUUID();

        AlchemyProgressStore store = new AlchemyProgressStore(progFile, log);
        store.load();
        for (PotionKind kind : PotionKind.values()) {
            store.recordFuguBrew(pid, kind, false, false);
        }
        assertTrue(store.snapshot(pid).masterTitleUnlocked());
        assertFalse(store.snapshot(pid).completionRewardClaimed());
        assertTrue(store.needsCompletionReward(pid));
        store.shutdown();

        // Reload before reward claim -> needsCompletionReward must still be true for auto-retry (P0-4)
        AlchemyProgressStore retryStore = new AlchemyProgressStore(progFile, log);
        retryStore.load();
        assertTrue(retryStore.needsCompletionReward(pid));
        assertTrue(retryStore.markCompletionRewardClaimed(pid));
        assertFalse(retryStore.needsCompletionReward(pid));
        retryStore.shutdown();

        // Concurrent saves + shutdown race test (P1-2)
        AlchemyProgressStore concurrentStore = new AlchemyProgressStore(dir.resolve("concurrent-prog.yml"), log);
        concurrentStore.load();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int worker = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < 20; i++) {
                    concurrentStore.recordVanillaBrew(pid, worker % 2 == 0);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        concurrentStore.shutdown();
        pool.shutdown();
        AlchemyProgressStore verified = new AlchemyProgressStore(dir.resolve("concurrent-prog.yml"), log);
        verified.load();
        assertEquals(80, verified.snapshot(pid).totalBrews());
        verified.shutdown();

        // Corrupt YAML backup test (P2-6)
        Files.writeString(cauldronFile, ":::not: [valid: yaml", StandardCharsets.UTF_8);
        AlchemyCauldronStore corruptCauldron = new AlchemyCauldronStore(cauldronFile, log);
        corruptCauldron.load();
        try (Stream<Path> files = Files.list(dir)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().contains(".corrupt-")));
        }
        corruptCauldron.shutdown();
    }

    @Test
    void visualDisplayGeometryClearsCauldronRimAndHudOverlap() {
        assertTrue(AlchemyCauldronManager.DISPLAY_ITEM_HEIGHT_OFFSET > 1.05d);
        assertTrue(AlchemyCauldronManager.DISPLAY_ITEM_SCALE >= 0.34f && AlchemyCauldronManager.DISPLAY_ITEM_SCALE <= 0.50f);
        assertTrue(AlchemyCauldronManager.DISPLAY_ITEM_ORBIT_RADIUS >= 0.22d);
        assertTrue(AlchemyCauldronManager.HOLOGRAM_HEIGHT_OFFSET > AlchemyCauldronManager.DISPLAY_ITEM_HEIGHT_OFFSET);
        assertTrue(AlchemyCauldronManager.HOLOGRAM_SCALE >= 0.55f && AlchemyCauldronManager.HOLOGRAM_SCALE <= 0.65f);
    }

    private static AlchemyRecipeCatalog.PlainItemCheck plainCheck(String mat) {
        return new AlchemyRecipeCatalog.PlainItemCheck(
                mat, false, false, false, false, false, false, false, false, false, false, false, false, false, false);
    }

    private static void assertVanilla(
            AlchemyRecipeCatalog.BaseSpec base,
            List<String> ingredients,
            PotionType expectedType,
            AlchemyRecipeCatalog.VanillaForm expectedForm) {
        AlchemyRecipeCatalog.PotMatch match = AlchemyRecipeCatalog.matchPot(base, ingredients);
        assertEquals(AlchemyRecipeCatalog.MatchOutcome.VANILLA, match.outcome(), expectedType.name());
        assertEquals(expectedType, match.vanillaType());
        assertEquals(expectedForm, match.vanillaForm());
    }
}
