package dev.fugu.playerux.plaza;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaCookingSeeder;
import dev.fugu.api.plaza.PlazaLoungeSeeder;
import dev.fugu.api.plaza.PlazaPotionSeeder;
import dev.fugu.api.plaza.PlazaTraderSeeder;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-304 Lane C2: 広場ランタイムの純判定ルール網羅
 * （制限ワールド・交戦 Fail-Closed・移動キャンセル・帰還安全性・
 * 練習キット検出・適正ツール・OFF時フォールバック分岐）。
 */
class PlazaRuntimeRulesTest {

    private static final UUID WORLD_UID =
            UUID.fromString("00000000-0000-0000-0000-000000000304");

    // ------------------------------------------------------------------ config

    @Test
    void plazaConfigDefaultsAreOffAndSanitized() {
        PlazaConfig defaults = PlazaConfig.defaults();
        assertFalse(defaults.enabled(), "plaza.enabled 既定は false 必須");
        assertEquals("fugu_hub", defaults.worldName());
        assertEquals(60L, defaults.castTicks());
        assertEquals(10_000L, defaults.cooldownMs());
        assertTrue(defaults.trialKitEnabled());
        assertTrue(defaults.regenPracticeEnabled());

        PlazaConfig fromNull = PlazaConfig.from(null);
        assertFalse(fromNull.enabled());

        PlazaConfig badName = new PlazaConfig(true, "bad/name", 0L, -5L, true, true);
        assertEquals(AdventurePlazaConstants.DEFAULT_WORLD_NAME, badName.worldName());
        assertEquals(60L, badName.castTicks());
        assertEquals(0L, badName.cooldownMs());

        PlazaConfig capped = new PlazaConfig(true, "fugu_hub", 99_999L, 1L, false, false);
        assertEquals(PlazaConfig.MAX_CAST_TICKS, capped.castTicks());
        assertFalse(capped.trialKitEnabled());
        assertFalse(capped.regenPracticeEnabled());
    }

    // ------------------------------------------------------------------ restricted worlds

    @Test
    void restrictedWorldsAreCaseInsensitiveAndConfigAware() {
        assertTrue(PlazaTeleportService.isRestrictedWorldName("fugu_raid", null, null));
        assertTrue(PlazaTeleportService.isRestrictedWorldName("FUGU_RAID_T2", null, null));
        assertTrue(PlazaTeleportService.isRestrictedWorldName("fugu_hunt_arena", null, null));
        assertTrue(PlazaTeleportService.isRestrictedWorldName("Fugu_Hunt_Arena", null, null));
        assertFalse(PlazaTeleportService.isRestrictedWorldName("fugu_hunt_arena_2", null, null));
        assertFalse(PlazaTeleportService.isRestrictedWorldName("fugu_hub", null, null));
        assertFalse(PlazaTeleportService.isRestrictedWorldName("world", null, null));
        assertFalse(PlazaTeleportService.isRestrictedWorldName(null, null, null));

        assertTrue(PlazaTeleportService.isRestrictedWorldName("MyRaidWorld", "myraidworld", null));
        assertTrue(PlazaTeleportService.isRestrictedWorldName("arena_x", null, "ARENA_X"));
        assertFalse(PlazaTeleportService.isRestrictedWorldName("arena_x2", null, "arena_x"));
    }

    // ------------------------------------------------------------------ combat fail-closed

    @Test
    void combatGateIsFailClosedWhenCombatEnabled() {
        // 自プラグインの交戦記録は常に拒否。
        assertTrue(PlazaTeleportService.combatDenied(true, false, false, false, false));
        // FuguCombat 無効時は SPI を要求しない。
        assertFalse(PlazaTeleportService.combatDenied(false, false, false, false, false));
        // FuguCombat 有効時: SPI 不在は Fail-Closed。
        assertTrue(PlazaTeleportService.combatDenied(false, true, false, false, false));
        // SPI はあるが利用不可（providerId 空/generation<=0 相当）は Fail-Closed。
        assertTrue(PlazaTeleportService.combatDenied(false, true, true, false, false));
        // 利用可能でも交戦中なら拒否。
        assertTrue(PlazaTeleportService.combatDenied(false, true, true, true, true));
        // 利用可能かつ非交戦なら許可（isCombatMode 単独では拒否しない契約）。
        assertFalse(PlazaTeleportService.combatDenied(false, true, true, true, false));
    }

    // ------------------------------------------------------------------ movement cancellation

    @Test
    void movementDetectionIgnoresLookOnlyAndToleratesSubEpsilon() {
        // 視線回転のみ（座標不変）は中断しない。
        assertFalse(PlazaTeleportService.isMovement(
                "world", "world", 1.0, 65.0, 2.0, 1.0, 65.0, 2.0));
        // 1e-4 未満の微小変化は中断しない。
        assertFalse(PlazaTeleportService.isMovement(
                "world", "world", 1.0, 65.0, 2.0, 1.0 + 5e-5, 65.0, 2.0));
        // 1e-4 以上で中断（1.0 + 1e-4 は IEEE 754 の丸めで差分が 1e-4 未満になるため
        // 原点基準のちょうど 1e-4 と、十分大きい 2e-4 で境界を検証する）。
        assertTrue(PlazaTeleportService.isMovement(
                "world", "world", 0.0, 65.0, 2.0, 1.0e-4, 65.0, 2.0));
        assertTrue(PlazaTeleportService.isMovement(
                "world", "world", 1.0, 65.0, 2.0, 1.0 + 2.0e-4, 65.0, 2.0));
        assertTrue(PlazaTeleportService.isMovement(
                "world", "world", 1.0, 65.0, 2.0, 1.0, 64.0, 2.0));
        // 別ワールド・null・非有限は安全側に倒して移動扱い。
        assertTrue(PlazaTeleportService.isMovement(
                "world", "world_nether", 1.0, 65.0, 2.0, 1.0, 65.0, 2.0));
        assertTrue(PlazaTeleportService.isMovement(
                null, "world", 1.0, 65.0, 2.0, 1.0, 65.0, 2.0));
        assertTrue(PlazaTeleportService.isMovement(
                "world", "world", Double.NaN, 65.0, 2.0, 1.0, 65.0, 2.0));
    }

    // ------------------------------------------------------------------ return safety

    @Test
    void safeArrivalRejectsDangerousGroundAndOccupiedCells() {
        assertTrue(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "STONE_BRICKS", "AIR", "AIR"));
        assertTrue(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "GRASS_BLOCK", "SHORT_GRASS", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "LAVA", "AIR", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "MAGMA_BLOCK", "AIR", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "CACTUS", "AIR", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "AIR", "AIR", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "STONE", "WATER", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "STONE", "AIR", "STONE"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, "STONE", "FIRE", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                Double.NaN, 65.0, 0.5, -64, 320, "STONE", "AIR", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 1000.0, 0.5, -64, 320, "STONE", "AIR", "AIR"));
        assertFalse(PlazaTeleportService.isSafeArrival(
                0.5, 65.0, 0.5, -64, 320, null, "AIR", "AIR"));
    }

    // ------------------------------------------------------------------ spawn reasons & ranch enclosure

    @Test
    void blockedSpawnReasonsCoverPlayerAndNaturalSpawns() {
        // プラグイン管理生成のみ許可。
        assertFalse(PlazaProtectionListener.isBlockedPlazaSpawnReason("CUSTOM"));
        assertFalse(PlazaProtectionListener.isBlockedPlazaSpawnReason("DEFAULT"));
        assertFalse(PlazaProtectionListener.isBlockedPlazaSpawnReason("custom"));

        for (String reason : List.of(
                "SPAWNER_EGG", "DISPENSE_EGG", "EGG", "BREEDING", "NATURAL", "JOCKEY",
                "PATROL", "RAID", "REINFORCEMENTS", "VILLAGE_DEFENSE", "VILLAGE_INVASION",
                "NETHER_PORTAL", "LIGHTNING", "BUILD_SNOWMAN", "BUILD_IRONGOLEM",
                "BUILD_WITHER", "CURED", "INFECTION", "TRAP", "SILVERFISH_BLOCK",
                "ENDER_PEARL")) {
            assertTrue(PlazaProtectionListener.isBlockedPlazaSpawnReason(reason), reason);
        }
        // 未知・null・空白は Fail-Closed で遮断。
        assertTrue(PlazaProtectionListener.isBlockedPlazaSpawnReason("UNKNOWN_REASON"));
        assertTrue(PlazaProtectionListener.isBlockedPlazaSpawnReason(null));
        assertTrue(PlazaProtectionListener.isBlockedPlazaSpawnReason(""));
    }

    @Test
    void ranchEnclosureOutsideBoundaries() {
        PlazaBlueprint.Aabb structure = new PlazaBlueprint.Aabb(0, 64, 0, 5, 70, 5);
        // 区画内および XZ+1.0 / Y+1.5 の境界ちょうどは外扱いしない。
        assertFalse(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 0.0, 64.0, 0.0));
        assertFalse(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 2.5, 67.0, 2.5));
        assertFalse(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 6.0, 71.5, 6.0));
        assertFalse(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 5.9, 71.4, 0.0));

        // 境界の外側（各軸）は外扱い。
        assertTrue(PlazaPetRanchController.isOutsideRanchEnclosure(structure, -0.1, 67.0, 2.5));
        assertTrue(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 6.1, 67.0, 2.5));
        assertTrue(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 2.5, 63.9, 2.5));
        assertTrue(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 2.5, 71.6, 2.5));
        assertTrue(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 2.5, 67.0, -0.1));
        assertTrue(PlazaPetRanchController.isOutsideRanchEnclosure(structure, 2.5, 67.0, 6.1));
    }

    @Test
    void strandedEvacuationOnlyWhenPlazaUnavailableInPlazaNamedWorld() {
        assertTrue(PlazaTeleportService.shouldEvacuateStranded(false, "fugu_hub", "fugu_hub"));
        assertFalse(PlazaTeleportService.shouldEvacuateStranded(true, "fugu_hub", "fugu_hub"));
        assertFalse(PlazaTeleportService.shouldEvacuateStranded(false, "world", "fugu_hub"));
        assertFalse(PlazaTeleportService.shouldEvacuateStranded(false, null, "fugu_hub"));
    }

    // ------------------------------------------------------------------ hub fallback & visibility

    @Test
    void hubFallbackToMenuOnlyWhenUnavailable() {
        assertTrue(PlazaCommand.shouldFallbackHubToMenu(false, "hub"));
        assertTrue(PlazaCommand.shouldFallbackHubToMenu(false, "HUB"));
        assertTrue(PlazaCommand.shouldFallbackHubToMenu(false, "fuguplayerux:hub"));
        assertFalse(PlazaCommand.shouldFallbackHubToMenu(true, "hub"));
        assertFalse(PlazaCommand.shouldFallbackHubToMenu(false, "plaza"));
        assertFalse(PlazaCommand.shouldFallbackHubToMenu(false, "tutorial"));
        assertFalse(PlazaCommand.shouldFallbackHubToMenu(false, null));

        assertTrue(PlazaCommand.isUnavailableRouteLabel("plaza"));
        assertTrue(PlazaCommand.isUnavailableRouteLabel("fuguplayerux:tutorial"));
        assertFalse(PlazaCommand.isUnavailableRouteLabel("hub"));
    }

    @Test
    void hiddenCommandsKeepPlainHubForMenuFallback() {
        assertTrue(PlazaCommand.HIDDEN_COMMANDS.containsAll(List.of(
                "plaza", "tutorial", "fuguplayerux:plaza",
                "fuguplayerux:tutorial", "fuguplayerux:hub")));
        assertFalse(PlazaCommand.HIDDEN_COMMANDS.contains("hub"),
                "素の hub は /menu フォールバックのために残す");
    }

    // ------------------------------------------------------------------ trial kit protection

    @Test
    void trialKitPdcDetectionIsNamespaceExactAndCaseInsensitive() {
        assertEquals("fugu:trial_kit_item", AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY);
        assertEquals("§7[冒険者練習キット・売却/取引不可]",
                AdventurePlazaConstants.TRIAL_KIT_LORE_LINE);
        assertTrue(TrialKitProtectionListener.hasTrialKitPdcKey(
                List.of("fugu:trial_kit_item")));
        assertTrue(TrialKitProtectionListener.hasTrialKitPdcKey(
                List.of("FUGU:TRIAL_KIT_ITEM")));
        assertFalse(TrialKitProtectionListener.hasTrialKitPdcKey(
                List.of("other:trial_kit_item")));
        assertFalse(TrialKitProtectionListener.hasTrialKitPdcKey(List.of()));
        assertFalse(TrialKitProtectionListener.hasTrialKitPdcKey(null));

        // 入れ子容器の純判定: 子スタックのキー集合に trial があれば全体を危険とみなす。
        assertTrue(TrialKitProtectionListener.containsTrialKitPdcKeys(List.of(
                List.of("minecraft:bundle_contents"), List.of("fugu:trial_kit_item"))));
        assertFalse(TrialKitProtectionListener.containsTrialKitPdcKeys(List.of(
                List.of("minecraft:bundle_contents"), List.of("fugu:other"))));
    }

    @Test
    void nestedContainersProcessingAndDecorativeCategories() {
        assertTrue(TrialKitProtectionListener.isNestedContainerMaterial("BUNDLE"));
        assertTrue(TrialKitProtectionListener.isNestedContainerMaterial("SHULKER_BOX"));
        assertTrue(TrialKitProtectionListener.isNestedContainerMaterial("BLUE_SHULKER_BOX"));
        assertFalse(TrialKitProtectionListener.isNestedContainerMaterial("CHEST"));
        assertFalse(TrialKitProtectionListener.isNestedContainerMaterial(null));

        for (String type : List.of("WORKBENCH", "ANVIL", "GRINDSTONE", "SMITHING",
                "STONECUTTER", "FURNACE", "BLAST_FURNACE", "SMOKER", "BREWING", "CRAFTER")) {
            assertTrue(TrialKitProtectionListener.isProcessingInventoryType(type), type);
        }
        assertFalse(TrialKitProtectionListener.isProcessingInventoryType("CHEST"));
        assertFalse(TrialKitProtectionListener.isProcessingInventoryType("PLAYER"));
        assertFalse(TrialKitProtectionListener.isProcessingInventoryType(null));

        for (String block : List.of("DECORATED_POT", "CHISELED_BOOKSHELF", "JUKEBOX",
                "LECTERN", "COMPOSTER")) {
            assertTrue(TrialKitProtectionListener.isDecorativeBlockMaterial(block), block);
        }
        assertFalse(TrialKitProtectionListener.isDecorativeBlockMaterial("STONE_BRICKS"));
    }

    @Test
    void allayHandoffBlockedOnlyWhenNotSneaking() {
        assertTrue(TrialKitProtectionListener.blocksAllayHandoff(false, true, "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(true, true, "ALLAY"),
                "スニーク時は PetInteractListener の契約処理へ通す");
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(false, false, "ALLAY"));
        assertFalse(TrialKitProtectionListener.blocksAllayHandoff(false, true, "WOLF"));
    }

    @Test
    void kitClaimRequiresSevenEmptyStorageSlots() {
        assertEquals(7, PlazaTrialKit.REQUIRED_EMPTY_SLOTS);
        boolean[] empty = {true, false, true, true, false, true, true, true, true};
        assertEquals(7, PlazaTrialKit.countEmptySlots(empty));
        assertEquals(List.of(0, 2, 3, 5, 6, 7, 8),
                PlazaTrialKit.firstEmptyIndexes(empty, 7));

        boolean[] almostFull = {true, true, true, true, true, true, false};
        assertEquals(6, PlazaTrialKit.countEmptySlots(almostFull));
        assertTrue(PlazaTrialKit.firstEmptyIndexes(almostFull, 7).isEmpty());
        assertEquals(0, PlazaTrialKit.countEmptySlots(null));
        assertTrue(PlazaTrialKit.firstEmptyIndexes(null, 7).isEmpty());
    }

    // ------------------------------------------------------------------ regen practice

    @Test
    void properToolRulesByCategory() {
        assertTrue(PlazaRegenResourceController.isProperTool("STONE", "WOODEN_PICKAXE"));
        assertTrue(PlazaRegenResourceController.isProperTool("COAL_ORE", "STONE_PICKAXE"));
        assertFalse(PlazaRegenResourceController.isProperTool("STONE", "WOODEN_AXE"));
        assertFalse(PlazaRegenResourceController.isProperTool("STONE", "AIR"));
        assertFalse(PlazaRegenResourceController.isProperTool("STONE", null));

        assertTrue(PlazaRegenResourceController.isProperTool("OAK_LOG", "STONE_AXE"));
        assertFalse(PlazaRegenResourceController.isProperTool("OAK_LOG", "STONE_PICKAXE"));
        assertFalse(PlazaRegenResourceController.isProperTool("OAK_LOG", "AIR"));

        // 作物は素手でも可。
        assertTrue(PlazaRegenResourceController.isProperTool("WHEAT", "AIR"));
        assertTrue(PlazaRegenResourceController.isProperTool("CARROTS", ""));
        assertTrue(PlazaRegenResourceController.isProperTool("POTATOES", "WOODEN_HOE"));
        assertFalse(PlazaRegenResourceController.isProperTool("UNKNOWN", "WOODEN_PICKAXE"));
        assertFalse(PlazaRegenResourceController.isProperTool(null, "WOODEN_PICKAXE"));
    }

    @Test
    void regenSpotsLookupAndCropClassification() {
        PlazaBlueprint.RegenResourceSpot stone =
                PlazaRegenResourceController.spotAt(24, 65, -26);
        assertNotNull(stone);
        assertEquals("STONE", stone.material());
        assertFalse(PlazaRegenResourceController.isCropSpot(stone));

        PlazaBlueprint.RegenResourceSpot wheat =
                PlazaRegenResourceController.spotAt(22, 65, 32);
        assertNotNull(wheat);
        assertEquals("WHEAT", wheat.material());
        assertTrue(PlazaRegenResourceController.isCropSpot(wheat));

        assertNull(PlazaRegenResourceController.spotAt(0, 65, 0));
        assertEquals(22, PlazaBlueprint.regenResources().size());
    }

    // ------------------------------------------------------------------ seeders & kiosks

    @Test
    void seederSpecsAreBoundToOwnedWorldUidAndGeneration() {
        List<PlazaTraderSeeder.StallSpec> traders =
                PlazaSeederCoordinator.traderSpecs("fugu_hub", WORLD_UID);
        assertEquals(9, traders.size());
        for (PlazaTraderSeeder.StallSpec spec : traders) {
            assertEquals(WORLD_UID, spec.worldUid());
            assertEquals("fugu_hub", spec.worldName());
            assertEquals(AdventurePlazaConstants.BLUEPRINT_GENERATION,
                    spec.blueprintGeneration());
        }

        List<PlazaCookingSeeder.StationSpec> cooking =
                PlazaSeederCoordinator.cookingSpecs("fugu_hub", WORLD_UID);
        assertEquals(EnumSet.allOf(PlazaCookingSeeder.StationKind.class),
                EnumSet.copyOf(cooking.stream().map(PlazaCookingSeeder.StationSpec::kind).toList()));

        List<PlazaLoungeSeeder.TableSpec> lounge =
                PlazaSeederCoordinator.loungeSpecs("fugu_hub", WORLD_UID);
        assertEquals(EnumSet.allOf(PlazaLoungeSeeder.TableKind.class),
                EnumSet.copyOf(lounge.stream().map(PlazaLoungeSeeder.TableSpec::kind).toList()));

        PlazaPotionSeeder.FurnaceSpec furnace =
                PlazaSeederCoordinator.potionSpec("fugu_hub", WORLD_UID);
        assertEquals(46, furnace.originX());
        assertEquals(65, furnace.originY());
        assertEquals(-28, furnace.originZ());
        assertEquals("SOUTH", furnace.facing());
        assertEquals(WORLD_UID, furnace.worldUid());
    }

    @Test
    void kioskCellLookupCoversPedestalsAndGatesOnly() {
        PlazaBlueprint.KioskSpec kit = PlazaKioskService.kioskAt(4, 65, -4);
        assertNotNull(kit);
        assertEquals(PlazaBlueprint.KioskAction.TRIAL_KIT_DISPENSER, kit.action());

        PlazaBlueprint.KioskSpec gate = PlazaKioskService.kioskAt(0, 65, 12);
        assertNotNull(gate);
        assertEquals(PlazaBlueprint.KioskAction.RETURN_GATE, gate.action());

        // ゲートは3マス幅で反応し、対象外セルには反応しない。
        assertNotNull(PlazaKioskService.kioskAt(1, 66, 12));
        assertNull(PlazaKioskService.kioskAt(0, 64, 0));
    }

    @Test
    void kioskLabelYClearsGateObsidianLintel() {
        assertEquals(19, PlazaBlueprint.kiosks().size());
        for (PlazaBlueprint.KioskSpec spec : PlazaBlueprint.kiosks()) {
            double labelY = PlazaKioskService.labelYForKiosk(spec);
            assertTrue(labelY >= spec.footprint().maxY() + 1.0,
                    spec.id() + " labelY=" + labelY);
            if ("return_gate".equals(spec.id())
                    || "survival_spawn_gate".equals(spec.id())) {
                assertTrue(labelY >= 68.4, spec.id() + " labelY=" + labelY);
            }
        }
    }

    @Test
    void stallLabelClearsRoofEaveAndFullBrightnessIsMax() {
        assertEquals(15, PlazaKioskService.FULL_LABEL_BRIGHTNESS.getBlockLight());
        assertEquals(15, PlazaKioskService.FULL_LABEL_BRIGHTNESS.getSkyLight());

        assertEquals(9, PlazaBlueprint.traderStalls().size());
        for (PlazaBlueprint.TraderStallSpec stall : PlazaBlueprint.traderStalls()) {
            double labelY = PlazaKioskService.labelYForStall(stall);
            assertTrue(labelY >= stall.footprint().maxY() + 1.1,
                    stall.traderId() + " labelY=" + labelY);
            assertTrue(labelY >= 69.1, stall.traderId() + " labelY=" + labelY);
            assertTrue(PlazaKioskService.STALL_LABEL_Z > stall.footprint().maxZ() + 1.0,
                    stall.traderId() + " labelZ=" + PlazaKioskService.STALL_LABEL_Z);
            assertEquals(-43 >> 4, Location.locToBlock(PlazaKioskService.STALL_LABEL_Z) >> 4,
                    stall.traderId() + " label chunk cz");
        }
    }

    // ------------------------------------------------------------------ plaza world dir layout

    @Test
    void plazaWorldDirExistsOldLayout(@TempDir Path tempDir) throws IOException {
        Path container = tempDir.resolve("container");
        Path primary = tempDir.resolve("world");
        Files.createDirectories(container.resolve("fugu_hub"));
        assertTrue(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), "fugu_hub"));
    }

    @Test
    void plazaWorldDirExistsMinecraftDimensionLayout(@TempDir Path tempDir) throws IOException {
        Path container = tempDir.resolve("container");
        Path primary = tempDir.resolve("world");
        Files.createDirectories(primary.resolve("dimensions").resolve("minecraft")
                .resolve("fugu_hub"));
        Files.createFile(primary.resolve("level.dat"));
        assertTrue(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), "fugu_hub"));
    }

    @Test
    void plazaWorldDirExistsBukkitDimensionLayout(@TempDir Path tempDir) throws IOException {
        Path container = tempDir.resolve("container");
        Path primary = tempDir.resolve("world");
        Files.createDirectories(primary.resolve("dimensions").resolve("bukkit")
                .resolve("fugu_hub"));
        Files.createFile(primary.resolve("level.dat"));
        assertTrue(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), "fugu_hub"));
    }

    @Test
    void plazaWorldDirRegularFileAndMissingAreFalse(@TempDir Path tempDir) throws IOException {
        Path container = tempDir.resolve("container");
        Path primary = tempDir.resolve("world");
        Files.createDirectories(container);
        Files.createDirectories(primary.resolve("dimensions").resolve("minecraft"));
        // 通常ファイルはディレクトリではないので false。
        Files.createFile(container.resolve("fugu_hub"));
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), "fugu_hub"));
        // 未存在も false。
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), "missing_world"));
        // null/blank 安全。
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(null, null, "fugu_hub"));
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), null));
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primary.toFile(), "  "));
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(
                (File) null, primary.toFile(), "missing_world"));
    }

    @Test
    void resolveLevelRootAndPlazaWorldDirExistsFromOverworldFolderWithLevelDat(
            @TempDir Path tempDir) throws IOException {
        // Paper 26.2 実機レイアウト: getWorldFolder() は dimensions/minecraft/overworld を返す。
        Path container = tempDir.resolve("container");
        File primaryWorldFolder = tempDir.resolve("world/dimensions/minecraft/overworld").toFile();
        Files.createDirectories(primaryWorldFolder.toPath());
        Files.createFile(tempDir.resolve("world/level.dat"));
        Files.createDirectories(tempDir.resolve("world/dimensions/minecraft/fugu_hub"));

        assertEquals(tempDir.resolve("world").toFile(),
                PlazaWorldService.resolveLevelRoot(primaryWorldFolder));
        assertTrue(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primaryWorldFolder, "fugu_hub"));
        assertFalse(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primaryWorldFolder, "missing_world"));
    }

    @Test
    void resolveLevelRootRecognizesPlayersDirectory(@TempDir Path tempDir) throws IOException {
        Path container = tempDir.resolve("container");
        File primaryWorldFolder = tempDir.resolve("world/dimensions/minecraft/overworld").toFile();
        Files.createDirectories(primaryWorldFolder.toPath());
        Files.createDirectories(tempDir.resolve("world/players"));
        Files.createDirectories(tempDir.resolve("world/dimensions/bukkit/fugu_hub"));

        assertEquals(tempDir.resolve("world").toFile(),
                PlazaWorldService.resolveLevelRoot(primaryWorldFolder));
        assertTrue(PlazaWorldService.resolvePlazaWorldDirExists(
                container.toFile(), primaryWorldFolder, "fugu_hub"));
    }

    @Test
    void resolveLevelRootReturnsNullWhenNoMarkerWithinEightLevels(@TempDir Path tempDir)
            throws IOException {
        Path deep = tempDir.resolve("deep/a/b/c/d/e/f/g/h");
        Files.createDirectories(deep);
        assertNull(PlazaWorldService.resolveLevelRoot(deep.toFile()));
        assertNull(PlazaWorldService.resolveLevelRoot(null));
    }
}
