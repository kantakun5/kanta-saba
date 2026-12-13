package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.pack.UnifiedResourcePackService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.buff.BuffProtectionLogic;
import dev.fugu.cooking.buff.BuffProtectionLogic.ActiveEffect;
import dev.fugu.cooking.buff.BuffProtectionLogic.PersistedBuffState;
import dev.fugu.cooking.buff.BuffProtectionLogic.RemovalPlan;
import dev.fugu.cooking.buff.BuffProtectionLogic.TrackedEffect;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedSkilletRow;
import dev.fugu.cooking.db.CookingDatabase.PlantedCropRow;
import dev.fugu.cooking.farming.CropManager;
import dev.fugu.cooking.farming.IngredientDropListener;
import dev.fugu.cooking.farming.IngredientDropListener.DropEligibility;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import dev.fugu.cooking.pack.CookingResourcePackService;
import dev.fugu.cooking.station.CauldronCookingManager;
import dev.fugu.cooking.station.CookCompletionCallback;
import dev.fugu.cooking.station.DropAbsorptionLogic;
import dev.fugu.cooking.station.KitchenStationManager;
import dev.fugu.cooking.station.SkilletCookingManager;
import dev.fugu.cooking.station.StationListener;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression tests for all P0/P1/P2 patrol findings (B-185).
 */
class PatrolRegressionTest {
    @TempDir
    Path temp;

    @Test
    void p0_1_dropAbsorptionPreventsInfiniteLoopAndSameTickDoubleConsume() {
        UUID itemId = UUID.randomUUID();
        long now = 10_000L;
        Map<UUID, Long> rejected = new HashMap<>();
        Map<UUID, Long> cooldowns = new HashMap<>();
        Set<UUID> handledThisTick = new HashSet<>();

        // First scan in a tick succeeds and records itemId in handledThisTick
        assertTrue(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 5, false, handledThisTick, rejected, cooldowns, now));
        // Second scan in the SAME tick (scanTrackedDrops -> scanNearbyDroppedItems) must skip
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 4, false, handledThisTick, rejected, cooldowns, now));

        // Cooldown prevents rapid re-absorption in the next tick
        cooldowns.put(itemId, now + DropAbsorptionLogic.STACK_ABSORB_COOLDOWN_MS);
        Set<UUID> nextTick = new HashSet<>();
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 4, false, nextTick, rejected, cooldowns, now + 50L));
        assertTrue(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 4, false, nextTick, rejected, cooldowns, now + 350L));

        // Rejected tag or rejected map permanently blocks re-absorption during TTL
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 1, true, new HashSet<>(), rejected, cooldowns, now + 500L));
        rejected.put(itemId, now + DropAbsorptionLogic.REJECTED_DROP_TTL_MS);
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 1, false, new HashSet<>(), rejected, cooldowns, now + 500L));

        // Invalid / dead / empty stacks are rejected
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, false, false, 1, false, new HashSet<>(), Map.of(), Map.of(), now));
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, true, true, 1, false, new HashSet<>(), Map.of(), Map.of(), now));
        assertFalse(DropAbsorptionLogic.canProcessDrop(
                itemId, true, false, 0, false, new HashSet<>(), Map.of(), Map.of(), now));

        // Reject push velocity always moves outward even when centered on station
        double[] centered = DropAbsorptionLogic.computeRejectPushVelocity(10.5, 20.5, 10.0, 20.0);
        assertTrue(Math.hypot(centered[0], centered[2]) > 0.2);
        assertTrue(centered[1] > 0.0);
    }

    @Test
    void p1_1_cropManagerFindCropByIdResolvesDespiteSubBlockInteractionOffset() throws Exception {
        try (CookingDatabase db = new CookingDatabase(temp.resolve("crops.db"))) {
            String cropId = UUID.randomUUID().toString();
            db.insertCrop(new PlantedCropRow(
                    cropId, "world", 10, 65, 20, "rice", 3, UUID.randomUUID().toString(), 1000L, Long.MAX_VALUE));

            Plugin plugin = stubPlugin();
            CropManager manager = new CropManager(plugin, CookingConfig.defaults(), db);
            manager.start();

            // Interaction spawns at y = 65 - 0.0625 = 64.9375 -> getBlock().getY() == 64 (Y-1 miss!)
            // Resolving directly via Interaction PDC cropId -> findCropById(cropId) always succeeds.
            World world = stubWorld("world");
            assertTrue(manager.findCropAt(world, 10, 64, 20).isEmpty());
            PlantedCropRow resolved = manager.findCropById(cropId).orElseThrow();
            assertEquals("rice", resolved.cropType());
            assertEquals(3, resolved.stage());
            assertTrue(manager.findCropById("").isEmpty());
            assertTrue(manager.findCropById(null).isEmpty());
        }
    }

    @Test
    void r2_p1_1_tickBasedBuffPersistenceSurvivesOfflineFreezeAndReplacesOneSlot() {
        // Eat lava_steak (180s = 3600 ticks), stay online for 120s (2400 ticks) -> 1200 ticks left.
        Map<String, TrackedEffect> initial = Map.of(
                "STRENGTH", new TrackedEffect("STRENGTH", 0, 3600),
                "FIRE_RESISTANCE", new TrackedEffect("FIRE_RESISTANCE", 0, 3600));
        PersistedBuffState onlineState = BuffProtectionLogic.advancePersistedState(
                new PersistedBuffState("lava_steak", "溶岩ステーキ", 2, 3600, true, false, initial),
                2400);
        assertEquals(1200, onlineState.remainingTicks());
        String encoded = BuffProtectionLogic.encodeTrackedEffects(onlineState.trackedEffects());

        // Player disconnects for 3s, 60s, or 2 hours: Minecraft freezes PotionEffect durations at 1200 ticks.
        // restorePersistedState does NOT subtract offline wall-clock time, so remainingTicks stays 1200.
        PersistedBuffState restoredAfterOffline = BuffProtectionLogic.restorePersistedState(
                "lava_steak", "溶岩ステーキ", 2, onlineState.remainingTicks(), (byte) 1, (byte) 0, encoded)
                .orElseThrow();
        assertTrue(restoredAfterOffline.satiety());
        assertEquals("lava_steak", restoredAfterOffline.dishId());
        assertEquals(1200, restoredAfterOffline.trackedEffects().get("STRENGTH").remainingTicks());
        assertEquals(1200, restoredAfterOffline.trackedEffects().get("FIRE_RESISTANCE").remainingTicks());

        // Case 1: Rejoin after 3s/60s/2h offline -> gathering extension recognizes frozen 1200-tick cooking buff.
        assertFalse(BuffProtectionLogic.isProtectedNonCookingEffect(
                new ActiveEffect("FIRE_RESISTANCE", 0, 1200),
                restoredAfterOffline.trackedEffects().get("FIRE_RESISTANCE").toActiveEffect()));

        // Case 2: Rejoin after 3s/60s/2h offline & eat dish B -> frozen cooking FIRE_RESISTANCE (1200 ticks)
        // is cleanly removed by 1-slot rule, while a fresh 3-min (3600 ticks) STRENGTH I potion is protected!
        Map<String, ActiveEffect> currentBukkit = Map.of(
                "STRENGTH", new ActiveEffect("STRENGTH", 0, 3600),
                "FIRE_RESISTANCE", new ActiveEffect("FIRE_RESISTANCE", 0, 1195));
        Map<String, ActiveEffect> prevCooking = BuffProtectionLogic.toActiveEffectMap(restoredAfterOffline.trackedEffects());
        RemovalPlan plan = BuffProtectionLogic.planReplacement(
                currentBukkit,
                prevCooking,
                List.of(BuffSpec.potion("REGENERATION", 0, 240)));
        assertEquals(List.of("FIRE_RESISTANCE"), plan.effectsToRemove());
        assertFalse(plan.effectsToRemove().contains("STRENGTH"));

        // Case 3: Freshly eaten 6000-tick buff -> 3s/60s/2h offline -> eat dish B -> ALL dish A buffs replaced.
        PersistedBuffState fullState = BuffProtectionLogic.restorePersistedState(
                "lava_steak", "溶岩ステーキ", 2, 6000, (byte) 1, (byte) 0, "STRENGTH:0:6000;FIRE_RESISTANCE:0:6000")
                .orElseThrow();
        RemovalPlan fullReplace = BuffProtectionLogic.planReplacement(
                Map.of("STRENGTH", new ActiveEffect("STRENGTH", 0, 6000),
                        "FIRE_RESISTANCE", new ActiveEffect("FIRE_RESISTANCE", 0, 6000)),
                BuffProtectionLogic.toActiveEffectMap(fullState.trackedEffects()),
                List.of(BuffSpec.potion("REGENERATION", 0, 240)));
        assertEquals(java.util.Set.of("STRENGTH", "FIRE_RESISTANCE"), java.util.Set.copyOf(fullReplace.effectsToRemove()));
        assertEquals(2, fullReplace.effectsToRemove().size());

        // Expired (remainingTicks <= 0) state is rejected cleanly on join
        PersistedBuffState expired = BuffProtectionLogic.advancePersistedState(onlineState, 1200);
        assertTrue(BuffProtectionLogic.restorePersistedState(
                "lava_steak", "溶岩ステーキ", 2, expired.remainingTicks(), (byte) 1, (byte) 0,
                BuffProtectionLogic.encodeTrackedEffects(expired.trackedEffects()))
                .isEmpty());
    }

    @Test
    void r2_p1_2_ingredientDropEligibilityAllowsMaturePlacedCropsAndBlocksMushroomKelpLoop() {
        // Mature vanilla crop planted < 30 min ago (bone meal / quick growth): custom seed drop MUST be allowed!
        DropEligibility maturePlaced = IngredientDropListener.evaluateDropEligibility(true, true);
        assertTrue(maturePlaced.allowWildSeedDrop());
        assertFalse(maturePlaced.allowBlockIngredientDrop());

        // Recently placed mushroom / kelp / grass (not a mature vanilla crop): both blocked to prevent farm loop!
        DropEligibility placedMushroomOrKelp = IngredientDropListener.evaluateDropEligibility(false, true);
        assertFalse(placedMushroomOrKelp.allowWildSeedDrop());
        assertFalse(placedMushroomOrKelp.allowBlockIngredientDrop());

        // Natural / wild block (> 30 min or never placed by player): both drops allowed.
        DropEligibility naturalBlock = IngredientDropListener.evaluateDropEligibility(false, false);
        assertTrue(naturalBlock.allowWildSeedDrop());
        assertTrue(naturalBlock.allowBlockIngredientDrop());
    }

    @Test
    void p1_6_and_p1_7_bizarreBaseHasNoRottenFleshAndWaterBucketExcludedFromCookables() {
        Material bizarreMat = CookingItems.baseMaterialForVessel(AiVesselType.BIZARRE, true);
        assertNotEquals(Material.ROTTEN_FLESH, bizarreMat);
        assertNotEquals(Material.POISONOUS_POTATO, bizarreMat);
        assertNotEquals(Material.PUFFERFISH, bizarreMat);
        assertEquals(Material.COOKIE, bizarreMat);

        assertFalse(ItemTokenResolver.isRegisteredNonEdibleMaterial(Material.WATER_BUCKET));
        assertTrue(ItemTokenResolver.isRegisteredNonEdibleMaterial(Material.MILK_BUCKET));
        assertTrue(ItemTokenResolver.isCauldronFluidToolMaterial(Material.WATER_BUCKET));
        assertTrue(ItemTokenResolver.isCauldronFluidToolMaterial(Material.BUCKET));
        assertTrue(ItemTokenResolver.isCauldronFluidToolMaterial(Material.GLASS_BOTTLE));
        assertFalse(ItemTokenResolver.isCauldronFluidToolMaterial(Material.MILK_BUCKET));
    }

    @Test
    void p1_8_and_p2_6_stationOwnerLockAndDisallowedFeastSupport() throws Exception {
        assertTrue(FeastDisplayManager.isDisallowedSupportBlock(Material.WATER_CAULDRON));
        assertTrue(FeastDisplayManager.isDisallowedSupportBlock(Material.CAULDRON));
        assertTrue(FeastDisplayManager.isDisallowedSupportBlock(Material.CAMPFIRE));
        assertTrue(FeastDisplayManager.isDisallowedSupportBlock(Material.SOUL_CAMPFIRE));
        assertFalse(FeastDisplayManager.isDisallowedSupportBlock(Material.OAK_PLANKS));

        UUID ownerId = UUID.randomUUID();
        UUID intruderId = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("stations.db"));
             CookingAiClient ai = new CookingAiClient(CookingConfig.defaults(), temp, null, null, null)) {
            db.insertSkillet(new PlacedSkilletRow(
                    "sk-1", "world", 5, 64, 5, 0.0f, ownerId.toString(), 1000L));
            Plugin plugin = stubPlugin();
            AiRecipeService aiService = new AiRecipeService(CookingConfig.defaults(), db, ai);
            CookCompletionCallback noopCb = outcome -> {};
            SkilletCookingManager skilletMgr = new SkilletCookingManager(
                    plugin, CookingConfig.defaults(), db, aiService, noopCb);
            skilletMgr.start();

            Block campfire = stubBlock(stubWorld("world"), 5, 64, 5, Material.CAMPFIRE);
            Player owner = stubPlayer(ownerId, false, false);
            Player intruder = stubPlayer(intruderId, false, false);
            Player admin = stubPlayer(intruderId, false, true);

            assertTrue(skilletMgr.canPlayerBreak(owner, campfire));
            assertFalse(skilletMgr.canPlayerBreak(intruder, campfire));
            assertTrue(skilletMgr.canPlayerBreak(admin, campfire));

            // P1-8: refundPlayerSkillets must handle skillet owner quit without UUID.equals(String) bug
            assertDoesNotThrow(() -> skilletMgr.refundPlayerSkillets(owner));

            CauldronCookingManager cauldronMgr = new CauldronCookingManager(
                    plugin, CookingConfig.defaults(), db, aiService, noopCb);
            assertTrue(cauldronMgr.canPlayerBreak(intruder, campfire));
        }
    }

    // ---- B-185 v2 regressions ----

    @Test
    void v2_regionGuardRejectsRaidAndHuntWorldsAndNeverProbesOutsideCanPlace() {
        assertTrue(CookingRegionGuard.isForbiddenWorld("fugu_raid"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("fugu_raid_1"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("FUGU_HUNT_ARENA"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("fugu_hunt_01"));
        assertFalse(CookingRegionGuard.isForbiddenWorld("world"));
        assertFalse(CookingRegionGuard.isForbiddenWorld("world_nether"));
        assertFalse(CookingRegionGuard.isForbiddenWorld(null));
        assertFalse(CookingRegionGuard.isProbing());
        assertFalse(CookingRegionGuard.canPlace(null, null, null, null),
                "null placement arguments are always rejected");
    }

    @Test
    void v2_chefJournalExcludesBizarreDiscoveriesAndPaysZeroCoins() throws Exception {
        UUID player = UUID.randomUUID();
        long now = 1_700_000_000_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("v2-journal.db"))) {
            db.insertAiRecipeIfAbsent(new AiRecipeRecord(
                    "ai:v20000000001", dev.fugu.cooking.catalog.DishStation.CAULDRON,
                    List.of("ing:rice"), "通常創作", "コメント", 3, AiVesselType.BOWL, false,
                    List.of(BuffSpec.potion("REGENERATION", 0, 240)),
                    player.toString(), "Chef", 1, now, false, true));
            db.insertAiRecipeIfAbsent(new AiRecipeRecord(
                    "ai:v20000000002", dev.fugu.cooking.catalog.DishStation.CAULDRON,
                    List.of("mat:DIRT"), "珍味創作", "コメント", 1, AiVesselType.BIZARRE, true,
                    List.of(), player.toString(), "Chef", 1, now + 1, false, true));
            assertEquals(1, db.countAiDiscoveriesByPlayer(player),
                    "bizarre discoveries never count toward the journal AI axis");
        }

        CookingConfig cfg = CookingConfig.defaults();
        assertEquals(0L, cfg.milestone10Coins());
        assertEquals(0L, cfg.milestone20Coins());
        assertEquals(0L, cfg.milestone30Coins());
        assertEquals(0L, cfg.milestoneAll3StarCoins());
        assertEquals(100L, cfg.aiOverflowCostCoins());
        for (ChefJournalMilestone milestone : ChefJournalMilestone.values()) {
            assertFalse(milestone.rewards().isEmpty(), milestone.id());
            assertTrue(milestone.rewards().values().stream().allMatch(amount -> amount > 0), milestone.id());
        }
        List<ChefJournalMilestone> unlocked =
                ChefJournalMilestone.newlyUnlocked(Set.of(), 1, 5, 3, 3);
        assertTrue(unlocked.contains(ChefJournalMilestone.STAR3_5));
        assertTrue(unlocked.contains(ChefJournalMilestone.HOST_3));
        assertTrue(unlocked.contains(ChefJournalMilestone.STATIONS_3));
        assertFalse(unlocked.contains(ChefJournalMilestone.AI_DISCOVER_3),
                "a single (bizarre-excluded) discovery cannot unlock ai_discover_3");
    }

    @Test
    void v2_aiOverflowRefundStaysPersistedUntilLedgerRetrySucceeds() throws Exception {
        UUID player = UUID.randomUUID();
        PatrolFakeCurrency currency = new PatrolFakeCurrency(100_000L);
        CookingEconomy economy = new CookingEconomy(CookingConfig.defaults(), new CookingEconomy.LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                return Optional.of(currency);
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                return Optional.of(new ControlContext(new DeploymentId("test-deploy"), 1L));
            }
        });

        try (CookingDatabase db = new CookingDatabase(temp.resolve("v2-refunds.db"))) {
            // Exactly the row AiRecipeService persists when a refund cannot complete.
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    "cook-refund-ai_overflow-patrol", player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, 1_700_000_000_000L));

            currency.failSource = true;
            assertEquals(0, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(1, db.listPendingRefundsForPlayer(player).size(),
                    "failed retry must keep the durable refund obligation");
            assertEquals(100_000L, currency.balanceMinor);

            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(110_000L, currency.balanceMinor, "100C refunded exactly once under the same key");
            assertTrue(db.listPendingRefundsForPlayer(player).isEmpty());
        }
    }

    @Test
    void v2_b219_cookingPackDelegatesToActiveUnifiedHost() throws Exception {
        UUID playerId = UUID.randomUUID();
        PatrolFakeUnified active = new PatrolFakeUnified(true);
        try (CookingResourcePackService service = packServiceWithUnified(() -> active)) {
            service.start();
            assertTrue(service.isDelegatedToUnified());
            assertTrue(service.enabled());
            assertEquals(active.port, service.boundPort());
            service.sendTo(stubPlayer(playerId, false, false));
            assertEquals(List.of(playerId), active.sent,
                    "sendTo must delegate to unified.sendToPlayer");
        }

        PatrolFakeUnified inactive = new PatrolFakeUnified(false);
        try (CookingResourcePackService service = packServiceWithUnified(() -> inactive)) {
            service.start();
            assertFalse(service.isDelegatedToUnified(), "inactive unified host is never delegated to");
            assertTrue(inactive.sent.isEmpty());
        }
    }

    // ---- B-185 v2 Round 2 patrol regressions (P1-2/P1-3/P1-4/P2-2/P2-4) ----

    @Test
    void v2_p1_2_ingredientRefundOwnerIsLoaderNotStationPlacer() {
        UUID loaderA = UUID.randomUUID();
        UUID placerB = UUID.randomUUID();

        // A loaded ingredients into B's empty station. On A logout, on B removing
        // the station, and on stop(), refundUnfinishedIngredients resolves the
        // ingredient owner as the loader A — never the placer B.
        assertEquals(loaderA, KitchenStationManager.resolveIngredientRefundOwner(loaderA, placerB));
        assertEquals(placerB, KitchenStationManager.resolveIngredientRefundOwner(null, placerB));
        assertNull(KitchenStationManager.resolveIngredientRefundOwner(null, null));

        // Preferred-recipient cross-delivery guard: B (placer/remover) must never
        // receive A's materials; only A itself may be the deliver target.
        Player loaderPlayer = stubPlayer(loaderA, false, false);
        Player placerPlayer = stubPlayer(placerB, false, false);
        assertSame(loaderPlayer, KitchenStationManager.resolveDeliverTarget(loaderA, loaderPlayer));
        assertNull(KitchenStationManager.resolveDeliverTarget(loaderA, placerPlayer));
        assertNull(KitchenStationManager.resolveDeliverTarget(loaderA, null));
        assertNull(KitchenStationManager.resolveDeliverTarget(null, loaderPlayer));

        // Smoker snapshot variant: the job starter (loader) is the material owner.
        CookingDatabase.SmokerJobRow job = new CookingDatabase.SmokerJobRow(
                "station-1", loaderA.toString(), "LoaderA", "[]", "[]", "{}", 3, 1_000L);
        assertEquals(loaderA, KitchenStationManager.resolveIngredientRefundOwner(
                UUID.fromString(job.ownerUuid()), placerB));
    }

    @Test
    void v2_p1_3_deleteFirstTransitionsBlockAllDistributionOnSqlException() {
        // Cancel route: DB delete throws -> no refund, no memory clear, no pending write.
        List<String> cancelDelivered = new ArrayList<>();
        List<String> cancelPending = new ArrayList<>();
        boolean[] cancelJobPresent = {true};
        assertFalse(KitchenStationManager.executeSmokerCancel(
                () -> { throw new SQLException("delete failed"); },
                () -> {
                    cancelDelivered.add("refund");
                    cancelPending.add("pending");
                    cancelJobPresent[0] = false;
                }));
        assertTrue(cancelDelivered.isEmpty());
        assertTrue(cancelPending.isEmpty());
        assertTrue(cancelJobPresent[0]);

        // Claim route: DB delete throws -> no finished dish, memory/job kept.
        List<String> claimDelivered = new ArrayList<>();
        List<String> claimPending = new ArrayList<>();
        boolean[] claimJobPresent = {true};
        assertFalse(KitchenStationManager.executeSmokerClaim(
                () -> { throw new SQLException("delete failed"); },
                () -> {
                    claimDelivered.add("dish");
                    claimPending.add("pending");
                    claimJobPresent[0] = false;
                }));
        assertTrue(claimDelivered.isEmpty());
        assertTrue(claimPending.isEmpty());
        assertTrue(claimJobPresent[0]);

        // Station removal route: DB delete throws -> no utensil/ingredient
        // delivery, no memory removal, no pending write.
        List<String> removalDelivered = new ArrayList<>();
        List<String> removalPending = new ArrayList<>();
        boolean[] removalRuntimePresent = {true};
        assertFalse(KitchenStationManager.executeStationRemoval(
                () -> { throw new SQLException("delete failed"); },
                () -> {
                    removalDelivered.add("utensil+ingredients");
                    removalPending.add("pending");
                    removalRuntimePresent[0] = false;
                }));
        assertTrue(removalDelivered.isEmpty());
        assertTrue(removalPending.isEmpty());
        assertTrue(removalRuntimePresent[0]);

        // Success path: applyAfterDelete runs exactly once after the delete.
        List<String> applied = new ArrayList<>();
        assertTrue(KitchenStationManager.executeDeleteFirstTransition(
                () -> { }, () -> applied.add("applied")));
        assertEquals(List.of("applied"), applied);
        assertTrue(KitchenStationManager.executeSmokerCancel(() -> { }, () -> applied.add("cancel")));
        assertTrue(KitchenStationManager.executeSmokerClaim(() -> { }, () -> applied.add("claim")));
        assertTrue(KitchenStationManager.executeStationRemoval(() -> { }, () -> applied.add("removal")));
        assertEquals(List.of("applied", "cancel", "claim", "removal"), applied);
    }

    @Test
    void v2_p1_4_pendingDeliveriesKeptUntilSuccessfulHandover() throws Exception {
        UUID player = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("v2-p1-4.db"))) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "bad-b64", player.toString(), "item_b64", "item_b64:%%%invalid%%%", 1, 0L, 1_000L));
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "unknown-kind", player.toString(), "mystery_kind", "whatever", 1, 0L, 1_001L));
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "unknown-utensil", player.toString(), "utensil", "no_such_utensil_xyz", 1, 0L, 1_002L));
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "deliver-throws", player.toString(), "custom", "thing", 1, 0L, 1_003L));
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "good", player.toString(), "custom", "thing", 1, 0L, 1_004L));

            // Helper-level guarantees for the corrupt/unknown shapes.
            assertTrue(FuguCookingPlugin.decodeItemB64Bytes("%%%invalid%%%").isEmpty());
            assertTrue(FuguCookingPlugin.decodeItemB64Bytes(null).isEmpty());
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8),
                    FuguCookingPlugin.decodeItemB64Bytes(
                            Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8)))
                            .orElseThrow());
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8),
                    FuguCookingPlugin.decodeItemB64Bytes(
                            "item_b64:" + Base64.getEncoder()
                                    .encodeToString("hello".getBytes(StandardCharsets.UTF_8)))
                            .orElseThrow());
            assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                    new CookingDatabase.PendingDeliveryRow(
                            "x", player.toString(), "mystery_kind", "whatever", 1, 0L, 0L)).isEmpty());
            assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                    new CookingDatabase.PendingDeliveryRow(
                            "x", player.toString(), "utensil", "no_such_utensil_xyz", 1, 0L, 0L)).isEmpty());
            assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                    new CookingDatabase.PendingDeliveryRow(
                            "x", player.toString(), "item_b64", "item_b64:%%%invalid%%%", 1, 0L, 0L)).isEmpty());
            assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(null).isEmpty());

            List<String> warnings = new ArrayList<>();
            List<String> delivered = new ArrayList<>();
            // Real resolver for the corrupt/unknown rows; synthetic stacks for the
            // handover-throws and good rows (no Bukkit ItemStack needed).
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver = row -> {
                if ("deliver-throws".equals(row.id()) || "good".equals(row.id())) {
                    return Optional.of(List.of("item-" + row.id()));
                }
                return FuguCookingPlugin.resolvePendingDeliveryStacks(row)
                        .map(stacks -> stacks.stream().map(stack -> "stack").toList());
            };
            Consumer<String> deliverer = item -> {
                if (item.contains("deliver-throws")) {
                    throw new IllegalStateException("inventory handover exploded");
                }
                delivered.add(item);
            };

            int deliveredCount = FuguCookingPlugin.processPendingDeliveries(
                    player, db, resolver, deliverer, warnings::add);

            assertEquals(1, deliveredCount, "only the successfully handed-over row is deleted");
            assertEquals(List.of("item-good"), delivered);
            List<String> remainingIds = db.listPendingDeliveries(player).stream()
                    .map(CookingDatabase.PendingDeliveryRow::id)
                    .toList();
            assertEquals(
                    Set.of("bad-b64", "unknown-kind", "unknown-utensil", "deliver-throws"),
                    Set.copyOf(remainingIds),
                    "corrupt / unknown / failed-handover rows must survive for retry");
            assertFalse(remainingIds.contains("good"));
            assertFalse(warnings.isEmpty(), "every skipped row must produce a warning");
        }
    }

    @Test
    void v2_p2_2_ingredientDropListenerIgnoresProbingPlacements() throws Exception {
        assertFalse(IngredientDropListener.shouldRecordPlayerPlacedBlock(true, false));
        assertFalse(IngredientDropListener.shouldRecordPlayerPlacedBlock(true, true));
        assertFalse(IngredientDropListener.shouldRecordPlayerPlacedBlock(false, true));
        assertTrue(IngredientDropListener.shouldRecordPlayerPlacedBlock(false, false));

        IngredientDropListener listener = new IngredientDropListener();
        // Simulate a CookingRegionGuard probe on this thread (same ThreadLocal the
        // guard reads in production): a probing placement must not be recorded.
        Field probingField = CookingRegionGuard.class.getDeclaredField("PROBING");
        probingField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<Boolean> probing = (ThreadLocal<Boolean>) probingField.get(null);
        probing.set(Boolean.TRUE);
        try {
            assertTrue(CookingRegionGuard.isProbing());
            assertFalse(listener.recordPlayerPlacedBlock(
                    CookingRegionGuard.isProbing(), false, "world", 1, 2, 3));
            assertEquals(0, listener.trackedPlacedBlockCount());
        } finally {
            probing.remove();
        }
        assertFalse(CookingRegionGuard.isProbing());
        assertTrue(listener.recordPlayerPlacedBlock(
                CookingRegionGuard.isProbing(), false, "world", 1, 2, 3));
        assertEquals(1, listener.trackedPlacedBlockCount());
    }

    @Test
    void v2_p2_4_smokerCompletionRankStaysAtJobStartRankAcrossRestart() throws Exception {
        UUID starter = UUID.randomUUID();
        CookingDatabase.SmokerJobRow jobAtStart = new CookingDatabase.SmokerJobRow(
                "station-1", starter.toString(), "Starter", "[]", "[]", "{}", 1, 1_000L);

        // Started at rank 1, collected at rank 10: completion must use rank 1.
        assertEquals(1, KitchenStationManager.resolveSmokerCompletionRank(jobAtStart, 10));

        // The persisted rank survives a restart (DB round-trip) unchanged.
        try (CookingDatabase db = new CookingDatabase(temp.resolve("v2-p2-4.db"))) {
            db.upsertSmokerJob(jobAtStart);
            CookingDatabase.SmokerJobRow restored = db.findSmokerJob("station-1").orElseThrow();
            assertEquals(1, restored.rankLevel());
            assertEquals(starter.toString(), restored.ownerUuid());
            assertEquals(1, KitchenStationManager.resolveSmokerCompletionRank(restored, 10));
        }

        // Fallbacks: no job / non-positive stored rank uses the supplied current rank.
        assertEquals(10, KitchenStationManager.resolveSmokerCompletionRank(null, 10));
        CookingDatabase.SmokerJobRow noRank = new CookingDatabase.SmokerJobRow(
                "station-2", starter.toString(), "Starter", "[]", "[]", "{}", 0, 1_000L);
        assertEquals(10, KitchenStationManager.resolveSmokerCompletionRank(noRank, 10));
    }

    // ---- B-185 v2 Round 2 patrol regressions (R2-P1-1/R2-P1-2/R2-P2-1) ----

    @Test
    void r2_p1_1a_deleteFailureAfterHandoverNeverRedeliversAcrossRestart() throws Exception {
        UUID playerFalse = UUID.randomUUID();
        UUID playerThrow = UUID.randomUUID();
        Path dbPath = temp.resolve("r2-p1-1a.db");
        long now = 1_700_000_000_000L;
        List<String> deliveredRun1 = new ArrayList<>();
        List<String> warningsRun1 = new ArrayList<>();
        String falseRowId;
        String throwRowId;
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of("delivered:" + row.itemId()));

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "row-false", playerFalse.toString(), "custom", "alpha", 1, 0L, now));
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "row-throw", playerThrow.toString(), "custom", "beta", 1, 0L, now + 1));
            falseRowId = db.listPendingDeliveries(playerFalse).get(0).id();
            throwRowId = db.listPendingDeliveries(playerThrow).get(0).id();

            // Handover succeeds, then delete returns false (playerFalse) / throws (playerThrow).
            FuguCookingPlugin.processPendingDeliveries(
                    playerFalse,
                    new FailingDeleteStore(
                            FuguCookingPlugin.DeliveryStore.wrapping(db), id -> id.equals(falseRowId), false),
                    resolver, deliveredRun1::add, warningsRun1::add);
            FuguCookingPlugin.processPendingDeliveries(
                    playerThrow,
                    new FailingDeleteStore(
                            FuguCookingPlugin.DeliveryStore.wrapping(db), id -> id.equals(throwRowId), true),
                    resolver, deliveredRun1::add, warningsRun1::add);

            assertEquals(List.of("delivered:alpha", "delivered:beta"), deliveredRun1);
            assertEquals(List.of(falseRowId), db.listPendingDeliveries(playerFalse).stream()
                    .map(CookingDatabase.PendingDeliveryRow::id).toList(),
                    "false delete keeps the row, but it is journal-completed");
            assertEquals(List.of(throwRowId), db.listPendingDeliveries(playerThrow).stream()
                    .map(CookingDatabase.PendingDeliveryRow::id).toList(),
                    "throwing delete keeps the row, but it is journal-completed");
            assertTrue(db.durabilityJournal().readCompletedDeliveryKeys()
                    .containsAll(List.of(falseRowId, throwRowId)));
            assertFalse(warningsRun1.isEmpty());
        }

        // Process restart: fresh CookingDatabase + fresh DurabilityJournal over the same files.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            List<String> deliveredRun2 = new ArrayList<>();
            FuguCookingPlugin.processPendingDeliveries(
                    playerFalse, reopened, resolver, deliveredRun2::add, message -> {});
            FuguCookingPlugin.processPendingDeliveries(
                    playerThrow, reopened, resolver, deliveredRun2::add, message -> {});
            assertTrue(deliveredRun2.isEmpty(),
                    "journal-completed rows must never be redelivered after restart (total stays 1 each)");
            assertTrue(reopened.listPendingDeliveries(playerFalse).isEmpty(),
                    "replay cleanup deletes the false-delete row");
            assertTrue(reopened.listPendingDeliveries(playerThrow).isEmpty(),
                    "replay cleanup deletes the throwing-delete row");
        }
    }

    @Test
    void r2_p1_1b_partialHandoverResumesAtExactItemAcrossRestart() throws Exception {
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("r2-p1-1b.db");
        long now = 1_700_000_000_000L;
        List<String> deliveredRun1 = new ArrayList<>();
        String rowId;
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of("item1", "item2", "item3"));

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "row-multi", player.toString(), "custom_multi", "multi", 3, 0L, now));
            rowId = db.listPendingDeliveries(player).get(0).id();

            Consumer<String> failSecondItem = item -> {
                if ("item2".equals(item)) {
                    throw new IllegalStateException("handover exploded at item2");
                }
                deliveredRun1.add(item);
            };
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player, db, resolver, failSecondItem, message -> {});
            assertEquals(0, completed);
            assertEquals(List.of("item1"), deliveredRun1);
            assertEquals(1, FuguCookingPlugin.DeliveryStore.wrapping(db)
                    .readDeliveryProgress().get(rowId),
                    "item1 success must be journal-progressed before item2 is attempted");
            assertEquals(1, db.findPendingDelivery(rowId).orElseThrow().deliveredCount(),
                    "item1 success must also be DB-progressed");
            assertEquals(1, db.listPendingDeliveries(player).size(), "row survives partial handover");
        }

        // Restart with a brand-new DurabilityJournal instance over the same journal file.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            dev.fugu.cooking.db.DurabilityJournal freshJournal = new dev.fugu.cooking.db.DurabilityJournal(
                    reopened.durabilityJournal().journalPath());
            assertEquals(1, freshJournal.readDeliveryProgressByKey().get(rowId),
                    "fresh journal instance must reload persisted progress from disk");

            List<String> deliveredRun2 = new ArrayList<>();
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player, reopened, resolver, deliveredRun2::add, message -> {});
            assertEquals(1, completed);
            assertEquals(List.of("item2", "item3"), deliveredRun2,
                    "resume delivers exactly the remaining items (item1 never duplicated)");
            List<String> combined = new ArrayList<>(deliveredRun1);
            combined.addAll(deliveredRun2);
            assertEquals(List.of("item1", "item2", "item3"), combined, "no duplication, no loss");
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }
    }

    @Test
    void r2_p1_2a_outboxCommitSurvivesHandoverInterruptionForCancelClaimAndRemove() throws Exception {
        Path dbPath = temp.resolve("r2-p1-2a.db");
        long now = 1_700_000_000_000L;
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of(row.itemKind() + ":" + row.itemId()));

        // --- cancel: job deleted + refunds in pending_deliveries, handover "crashes" ---
        UUID ingredientOwner = UUID.randomUUID();
        UUID stationOwner = UUID.randomUUID();
        List<String> cancelDelivered = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            insertSmokerStationAndJob(db, "st-cancel", stationOwner, ingredientOwner, now);
            List<CookingDatabase.OutboxEntry> refundEntries = List.of(
                    new CookingDatabase.OutboxEntry(ingredientOwner, "item_b64", "item_b64:AAA=", 1),
                    new CookingDatabase.OutboxEntry(ingredientOwner, "item_b64", "item_b64:BBB=", 1));
            CookingDatabase.OutboxCommitResult result =
                    db.cancelSmokerJobToOutbox("st-cancel", refundEntries, now + 10);
            assertTrue(result.committed());
            assertEquals(2, result.deliveryIds().size());
            assertTrue(db.findSmokerJob("st-cancel").isEmpty());
            assertTrue(db.findPlacedStation("st-cancel").isPresent(), "cancel keeps the station itself");
            assertEquals(2, db.listPendingDeliveries(ingredientOwner).size());
            assertEquals(
                    Set.of(String.valueOf(result.deliveryIds().get(0)), String.valueOf(result.deliveryIds().get(1))),
                    db.listPendingDeliveries(ingredientOwner).stream()
                            .map(CookingDatabase.PendingDeliveryRow::id).collect(java.util.stream.Collectors.toSet()));
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            FuguCookingPlugin.processPendingDeliveries(
                    ingredientOwner, reopened, resolver, cancelDelivered::add, message -> {});
            assertEquals(Set.of("item_b64:item_b64:AAA=", "item_b64:item_b64:BBB="),
                    Set.copyOf(cancelDelivered), "both refunds delivered exactly once (order-independent)");
            assertTrue(reopened.listPendingDeliveries(ingredientOwner).isEmpty());
            List<String> again = new ArrayList<>();
            FuguCookingPlugin.processPendingDeliveries(
                    ingredientOwner, reopened, resolver, again::add, message -> {});
            assertTrue(again.isEmpty(), "outbox refunds are delivered exactly once");
        }

        // --- claim: job deleted + finished dish in pending_deliveries for the collector ---
        UUID collector = UUID.randomUUID();
        List<String> claimDelivered = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            insertSmokerStationAndJob(db, "st-claim", stationOwner, ingredientOwner, now);
            CookingDatabase.OutboxCommitResult result = db.claimSmokerJobToOutbox(
                    "st-claim",
                    new CookingDatabase.OutboxEntry(collector, "item_b64", "item_b64:RESULT=", 1),
                    now + 20);
            assertTrue(result.committed());
            assertEquals(1, result.deliveryIds().size());
            assertTrue(db.findSmokerJob("st-claim").isEmpty());
            assertEquals(1, db.listPendingDeliveries(collector).size());
            assertTrue(db.listPendingDeliveries(ingredientOwner).isEmpty());
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            FuguCookingPlugin.processPendingDeliveries(
                    collector, reopened, resolver, claimDelivered::add, message -> {});
            assertEquals(List.of("item_b64:item_b64:RESULT="), claimDelivered);
            assertTrue(reopened.listPendingDeliveries(collector).isEmpty());
        }

        // --- remove: station+job deleted, materials -> ingredient owner, utensil -> station owner ---
        List<String> removeIngredientDelivered = new ArrayList<>();
        List<String> removeUtensilDelivered = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            insertSmokerStationAndJob(db, "st-remove", stationOwner, ingredientOwner, now);
            List<CookingDatabase.OutboxEntry> entries = List.of(
                    new CookingDatabase.OutboxEntry(ingredientOwner, "item_b64", "item_b64:MAT=", 1),
                    new CookingDatabase.OutboxEntry(stationOwner, "utensil", "smoker_hearth", 1));
            CookingDatabase.OutboxCommitResult result =
                    db.removeStationAndJobToOutbox("st-remove", entries, now + 30);
            assertTrue(result.committed());
            assertEquals(2, result.deliveryIds().size());
            assertTrue(db.findPlacedStation("st-remove").isEmpty());
            assertTrue(db.findSmokerJob("st-remove").isEmpty());
            assertEquals(1, db.listPendingDeliveries(ingredientOwner).size());
            assertEquals(1, db.listPendingDeliveries(stationOwner).size());
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            FuguCookingPlugin.processPendingDeliveries(
                    ingredientOwner, reopened, resolver, removeIngredientDelivered::add, message -> {});
            FuguCookingPlugin.processPendingDeliveries(
                    stationOwner, reopened, resolver, removeUtensilDelivered::add, message -> {});
            assertEquals(List.of("item_b64:item_b64:MAT="), removeIngredientDelivered);
            assertEquals(List.of("utensil:smoker_hearth"), removeUtensilDelivered);
            assertTrue(reopened.listPendingDeliveries(ingredientOwner).isEmpty());
            assertTrue(reopened.listPendingDeliveries(stationOwner).isEmpty());
        }
    }

    @Test
    void r2_p1_2b_outboxInsertFailureRollsBackStationAndJobAtomically() throws Exception {
        Path dbPath = temp.resolve("r2-p1-2b.db");
        long now = 1_700_000_000_000L;
        UUID stationOwner = UUID.randomUUID();
        UUID ingredientOwner = UUID.randomUUID();
        String stationId = "st-rollback";
        List<CookingDatabase.OutboxEntry> entries = List.of(
                new CookingDatabase.OutboxEntry(ingredientOwner, "item_b64", "item_b64:MAT=", 1),
                new CookingDatabase.OutboxEntry(stationOwner, "utensil", "smoker_hearth", 1));

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            insertSmokerStationAndJob(db, stationId, stationOwner, ingredientOwner, now);

            // Inject a genuine pending_deliveries INSERT failure on a real connection.
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                 Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000");
                st.execute("CREATE TRIGGER fail_pending_insert BEFORE INSERT ON pending_deliveries "
                        + "BEGIN SELECT RAISE(ABORT, 'injected pending insert failure'); END");
            }

            boolean committed;
            try {
                committed = db.removeStationAndJobToOutbox(stationId, entries, now + 1).committed();
            } catch (SQLException expected) {
                committed = false; // rollback may surface as exception; either way nothing may commit
            }
            assertFalse(committed);
            assertTrue(db.findPlacedStation(stationId).isPresent(),
                    "station row must survive the rolled-back outbox transaction");
            assertTrue(db.findSmokerJob(stationId).isPresent(),
                    "smoker job must survive the rolled-back outbox transaction");
            assertTrue(db.listPendingDeliveries(ingredientOwner).isEmpty());
            assertTrue(db.listPendingDeliveries(stationOwner).isEmpty());

            // Recovery: drop the trigger and retry — succeeds with no natural-drop fallback involved.
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                 Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000");
                st.execute("DROP TRIGGER fail_pending_insert");
            }
            CookingDatabase.OutboxCommitResult retry =
                    db.removeStationAndJobToOutbox(stationId, entries, now + 2);
            assertTrue(retry.committed());
            assertTrue(db.findPlacedStation(stationId).isEmpty());
            assertTrue(db.findSmokerJob(stationId).isEmpty());
            assertEquals(1, db.listPendingDeliveries(ingredientOwner).size());
            assertEquals(1, db.listPendingDeliveries(stationOwner).size());
        }
    }

    @Test
    void r2_p2_1_smokerProxyCollectSeparatesChefAndCollectorAttribution() {
        UUID chef = UUID.randomUUID();
        UUID opCollector = UUID.randomUUID();
        CookingDatabase.SmokerJobRow job = new CookingDatabase.SmokerJobRow(
                "station-proxy", chef.toString(), "ChefStarter", "[]", "[]", "{}", 7, 1_000L);

        KitchenStationManager.SmokerAttribution attr =
                KitchenStationManager.resolveSmokerAttribution(job, opCollector, "OpCollector", 10);
        assertEquals(chef, attr.chefUuid(), "chef stays the job starter, not the OP collector");
        assertEquals("ChefStarter", attr.chefName());
        assertEquals(7, attr.rankLevel(), "rank stays at the job-start rank");
        assertEquals(opCollector, attr.collectorUuid(), "collector (recipient) is the OP");

        // Fallbacks: no job -> collector is the chef; non-positive stored rank -> fallback rank.
        KitchenStationManager.SmokerAttribution noJob =
                KitchenStationManager.resolveSmokerAttribution(null, opCollector, "OpCollector", 10);
        assertEquals(opCollector, noJob.chefUuid());
        assertEquals(10, noJob.rankLevel());
        CookingDatabase.SmokerJobRow zeroRank = new CookingDatabase.SmokerJobRow(
                "station-proxy-2", chef.toString(), "ChefStarter", "[]", "[]", "{}", 0, 1_000L);
        assertEquals(4, KitchenStationManager.resolveSmokerAttribution(
                zeroRank, opCollector, "OpCollector", 4).rankLevel());

        // CookComplete routing: fireCookComplete forwards the chef params
        // separately from the physical collector (OP), while chef attribution
        // + AI discoverer stay with the job starter. The dish is built without
        // an ItemStack (null item): real Bukkit item classes fail static
        // initialization in this server-free unit-test environment.
        Player opPlayer = stubPlayer(opCollector, true, true);
        AiRecipeRecord aiRecord = new AiRecipeRecord(
                "ai:proxycombo", DishStation.SMOKER_HEARTH, List.of("ing:rice"), "代理燻製", "コメント", 3,
                AiVesselType.BOWL, false, List.of(), chef.toString(), "ChefStarter", 1, 2_000L, false, false);
        StationListener.CookedDish dish = new StationListener.CookedDish(
                null,
                CookCompletionCallback.OutcomeKind.AI_CUSTOM,
                DishStation.SMOKER_HEARTH,
                3, 1, null, aiRecord, FishBonusLogic.FishEvaluation.NONE, true, 0, List.of(), false);
        CapturingChefCallback callback = new CapturingChefCallback();
        StationListener.fireCookComplete(callback, dish, attr.chefUuid(), attr.chefName(), opPlayer);

        assertEquals(chef, callback.chefUuid);
        assertEquals("ChefStarter", callback.chefName);
        assertSame(opPlayer, callback.collector);
        assertNull(callback.outcome,
                "attribution-only dish (null item) yields no CookOutcome (CookOutcome requires a non-null item)");
        assertEquals(chef.toString(), dish.aiRecord().discovererUuid(),
                "AI discoverer stays the job starter (generation/quota attribution upstream uses chefUuid too)");
        assertEquals(chef, FuguCookingPlugin.cookAttributionUuid(attr.chefUuid(), callback.outcome),
                "plugin DB attribution (XP/Dex/journal) targets the chef");
        assertEquals(opCollector, FuguCookingPlugin.cookAttributionUuid(opCollector, null),
                "explicit chef uuid always wins");
        assertNull(FuguCookingPlugin.cookAttributionUuid(null, callback.outcome),
                "no chef uuid and no outcome player -> null attribution");
    }

    // ---- B-185 v2 Round 3 patrol regressions (R3-P1-1/R3-P1-2) ----

    @Test
    void r3_p1_1a_handoverSideEffectThenThrowNeverDuplicatesOnRetryOrRestart() throws Exception {
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("r3-p1-1a.db");
        long now = 1_700_000_000_000L;
        String rowId = "row-multi-r3a";
        MemoryReceiptStore receipts = new MemoryReceiptStore();
        List<String> deliveredRun1 = new ArrayList<>();
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of("item1", "item2", "item3"));

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom_multi", "multi", 3, 0L, now));

            boolean[] thrownOnce = {false};
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                deliveredRun1.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                if ("item2".equals(item) && !thrownOnce[0]) {
                    thrownOnce[0] = true;
                    throw new IllegalStateException("threw after item2 side effect");
                }
                return true;
            };
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(db),
                    resolver, handover, receipts, message -> {}, null);
            assertEquals(0, completed);
            assertEquals(List.of("item1", "item2"), deliveredRun1,
                    "run 1 handed item1+item2 over, then threw after the item2 side effect");
            assertEquals(1, FuguCookingPlugin.DeliveryStore.wrapping(db)
                    .readDeliveryProgress().get(rowId),
                    "item2 progress was never appended (throw happened first)");
            assertTrue(receipts.hasReceipt(rowId, 1),
                    "item2 receipt was recorded right after its side effect");
        }

        // Restart: the same receipt store simulates the persisted player PDC.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            List<String> deliveredRun2 = new ArrayList<>();
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                deliveredRun2.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(reopened),
                    resolver, handover, receipts, message -> {}, null);
            assertEquals(1, completed);
            assertEquals(List.of("item3"), deliveredRun2,
                    "item2 is skipped via its receipt — never handed over twice");
            List<String> combined = new ArrayList<>(deliveredRun1);
            combined.addAll(deliveredRun2);
            assertEquals(List.of("item1", "item2", "item3"), combined, "exactly once each");
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }
    }

    @Test
    void r3_p1_1b_interruptionRightBeforeProgressAppendAndRestartNeverDuplicates() throws Exception {
        // Receipt helpers (Bukkit-free): none() semantics + escape round-trip +
        // lossless codec (R4-P1-2: uncompleted receipts are never FIFO-evicted).
        FuguCookingPlugin.RecipientReceiptStore none = FuguCookingPlugin.RecipientReceiptStore.none();
        assertFalse(none.hasReceipt("anything", 0));
        none.recordReceipt("anything", 0);
        assertFalse(none.hasReceipt("anything", 0), "none() never stores receipts");

        String specialToken = FuguCookingPlugin.receiptToken("a#b\\c\nd", 3);
        String encodedSpecial = FuguCookingPlugin.encodeReceiptRing(List.of(specialToken));
        assertFalse(encodedSpecial.contains("\n"), "embedded LF is escaped, not a separator");
        assertTrue(encodedSpecial.contains("\\#"), "# in the delivery id is escaped");
        assertTrue(encodedSpecial.contains("\\\\"), "backslash is escaped");
        assertTrue(encodedSpecial.contains("\\n"), "LF is escaped as \\n");
        assertEquals(List.of("a#b\\c\nd#3"), FuguCookingPlugin.decodeReceiptRing(encodedSpecial),
                "escape round-trip restores the raw token");

        List<String> many = new ArrayList<>();
        for (int i = 0; i < 260; i++) {
            many.add(FuguCookingPlugin.receiptToken("d" + i, i));
        }
        List<String> decodedMany =
                FuguCookingPlugin.decodeReceiptRing(FuguCookingPlugin.encodeReceiptRing(many));
        // R4-P1-2: the codec is lossless — every (uncompleted) token survives,
        // none is FIFO-evicted/truncated even beyond the 256 default capacity.
        assertEquals(260, decodedMany.size(), "codec never truncates uncompleted receipt tokens");
        assertEquals(FuguCookingPlugin.receiptToken("d0", 0), decodedMany.get(0),
                "oldest uncompleted receipt is retained, never evicted");
        assertEquals(FuguCookingPlugin.receiptToken("d259", 259), decodedMany.get(259));

        // BoundedReceiptStore: capacity blocks NEW receipts (throws) instead of
        // evicting; released slots (progress/completion durable) free capacity.
        FuguCookingPlugin.BoundedReceiptStore bounded =
                new FuguCookingPlugin.BoundedReceiptStore(4);
        for (int i = 0; i < 4; i++) {
            bounded.recordReceipt("bd" + i, i);
        }
        assertTrue(bounded.isAtCapacity());
        assertEquals(4, bounded.size());
        assertThrows(IllegalStateException.class, () -> bounded.recordReceipt("bd-overflow", 0),
                "recording beyond capacity must refuse, never evict an uncompleted receipt");
        assertEquals(4, bounded.size(), "no uncompleted receipt was evicted");
        assertTrue(bounded.hasReceipt("bd0", 0), "oldest uncompleted receipt is still held");
        bounded.releaseReceipt("bd0", 0);
        assertFalse(bounded.hasReceipt("bd0", 0));
        assertFalse(bounded.isAtCapacity(), "release (durable progress) frees a slot");
        bounded.recordReceipt("bd-overflow", 0);
        assertTrue(bounded.hasReceipt("bd-overflow", 0));
        // encode/fromEncoded round-trip preserves exactly the held tokens.
        FuguCookingPlugin.BoundedReceiptStore restored =
                FuguCookingPlugin.BoundedReceiptStore.fromEncoded(bounded.encode(), 4);
        assertEquals(4, restored.size());
        assertTrue(restored.hasReceipt("bd1", 1));
        assertTrue(restored.hasReceipt("bd-overflow", 0));
        restored.releaseDelivery("bd1");
        assertFalse(restored.hasReceipt("bd1", 1), "releaseDelivery drops the whole delivery");
        assertEquals(3, restored.size());

        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("r3-p1-1b.db");
        long now = 1_700_000_000_000L;
        String rowId = "row-multi-r3b";
        MemoryReceiptStore receipts = new MemoryReceiptStore();
        List<String> deliveredRun1 = new ArrayList<>();
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of("item1", "item2", "item3"));

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom_multi", "multi", 3, 0L, now));

            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                deliveredRun1.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };
            int[] hookCalls = {0};
            Runnable interruptBeforeItem2Progress = () -> {
                hookCalls[0]++;
                if (hookCalls[0] == 2) {
                    throw new IllegalStateException("interrupted right before item2 progress append");
                }
            };
            assertThrows(IllegalStateException.class, () -> FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(db),
                    resolver, handover, receipts, message -> {}, null, interruptBeforeItem2Progress),
                    "the hook models a crash between handover and progress append");
            assertEquals(List.of("item1", "item2"), deliveredRun1);
            assertEquals(2, hookCalls[0], "hook ran after item1 (ok) and after item2 (interrupted)");
            assertEquals(1, FuguCookingPlugin.DeliveryStore.wrapping(db)
                    .readDeliveryProgress().get(rowId),
                    "item2 handover completed but its progress was never appended");
            assertTrue(receipts.hasReceipt(rowId, 1));
        }

        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertEquals(1, reopened.durabilityJournal().readDeliveryProgressByKey().get(rowId),
                    "journal progress is still 1 after restart");
            assertEquals(1, reopened.findPendingDelivery(rowId).orElseThrow().deliveredCount(),
                    "DB progress is still 1 after restart");

            List<String> deliveredRun2 = new ArrayList<>();
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                deliveredRun2.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(reopened),
                    resolver, handover, receipts, message -> {}, null);
            assertEquals(1, completed);
            assertEquals(List.of("item3"), deliveredRun2,
                    "item2 skipped via receipt although journal progress was still 1");
            List<String> combined = new ArrayList<>(deliveredRun1);
            combined.addAll(deliveredRun2);
            assertEquals(List.of("item1", "item2", "item3"), combined, "exactly once each");
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }
    }

    @Test
    void r3_p1_1c_partialInventoryAddThenOverflowDropFailureRequeuesOnlyRemainder() throws Exception {
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("r3-p1-1c.db");
        long now = 1_700_000_000_000L;

        // (a) 3 of 5 accepted, overflow drop explodes: receipt + true, only the
        // undropped remainder (2 units) is requeued under deterministic keys.
        List<String> deliveredA = new ArrayList<>();
        MemoryReceiptStore receiptsA = new MemoryReceiptStore();
        String deliveryA = "row-ovf";
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            List<String> persistedKeys = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            boolean handled = FuguCookingPlugin.handoverWithSafeOverflow(
                    deliveryA, 0, 5,
                    stack -> {
                        for (int u = 0; u < 3; u++) {
                            deliveredA.add("unit");
                        }
                        return new FuguCookingPlugin.InventoryAddResult<>(3, List.of(1, 1));
                    },
                    extra -> {
                        throw new IllegalStateException("overflow drop exploded");
                    },
                    (remKey, extra) -> {
                        persistedKeys.add(remKey);
                        try {
                            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                                    remKey, player.toString(), "custom_unit", "unit", extra, 0L, now, 0));
                        } catch (SQLException ex) {
                            throw new IllegalStateException("remainder insert failed", ex);
                        }
                    },
                    receiptsA, warnings::add);
            assertTrue(handled,
                    "partial side effect: handled=true, exception never rethrown, no whole-item retry");
            assertTrue(receiptsA.hasReceipt(deliveryA, 0), "receipt recorded for the partial handover");
            assertEquals(List.of(deliveryA + ":ovf:0:0", deliveryA + ":ovf:0:1"), persistedKeys,
                    "only the undropped remainder is persisted, under deterministic keys");
            assertEquals(3, deliveredA.size(), "3 units reached the inventory");
            assertEquals(Set.of(deliveryA + ":ovf:0:0", deliveryA + ":ovf:0:1"),
                    Set.copyOf(db.listPendingDeliveries(player).stream()
                            .map(CookingDatabase.PendingDeliveryRow::id).toList()),
                    "exactly the 2 remainder rows are durable in pending_deliveries");

            // (b) 0 accepted + drop fails: false, no receipt, no remainder rows;
            // a whole-item retry then delivers all 5 units exactly once.
            List<String> deliveredB = new ArrayList<>();
            MemoryReceiptStore receiptsB = new MemoryReceiptStore();
            List<String> persistedKeysB = new ArrayList<>();
            boolean firstTry = FuguCookingPlugin.handoverWithSafeOverflow(
                    "row-ovf-zero", 0, 5,
                    stack -> new FuguCookingPlugin.InventoryAddResult<>(0, List.of(5)),
                    extra -> {
                        throw new IllegalStateException("drop exploded with nothing accepted");
                    },
                    (remKey, extra) -> persistedKeysB.add(remKey),
                    receiptsB, warnings::add);
            assertFalse(firstTry, "nothing handed over -> false (safe whole-item retry)");
            assertFalse(receiptsB.hasReceipt("row-ovf-zero", 0), "no receipt when nothing was handed over");
            assertTrue(persistedKeysB.isEmpty(), "no remainder rows when nothing was handed over");

            boolean retry = FuguCookingPlugin.handoverWithSafeOverflow(
                    "row-ovf-zero", 0, 5,
                    stack -> {
                        for (int u = 0; u < 5; u++) {
                            deliveredB.add("unit");
                        }
                        return new FuguCookingPlugin.InventoryAddResult<>(5, List.<Integer>of());
                    },
                    extra -> {},
                    (remKey, extra) -> persistedKeysB.add(remKey),
                    receiptsB, warnings::add);
            assertTrue(retry);
            assertTrue(receiptsB.hasReceipt("row-ovf-zero", 0));
            assertEquals(5, deliveredB.size(), "whole-item retry delivers all 5 units exactly once");
            assertTrue(persistedKeysB.isEmpty());
        }

        // (c) After reopen, only the 2 requeued units deliver: total 3 + 2 = 5.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            MemoryReceiptStore receiptsAfterRestart = new MemoryReceiptStore();
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver = row -> {
                List<String> units = new ArrayList<>();
                for (int u = 0; u < Math.max(1, row.amount()); u++) {
                    units.add("unit");
                }
                return Optional.of(units);
            };
            List<String> deliveredRemainder = new ArrayList<>();
            FuguCookingPlugin.ItemHandover<String> handover = (remDeliveryId, remIndex, item) -> {
                deliveredRemainder.add(item);
                receiptsAfterRestart.recordReceipt(remDeliveryId, remIndex);
                return true;
            };
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(reopened),
                    resolver, handover, receiptsAfterRestart, message -> {}, null);
            assertEquals(2, completed, "both remainder rows complete after restart");
            assertEquals(2, deliveredRemainder.size(), "only the 2 requeued units are delivered");
            assertEquals(5, deliveredA.size() + deliveredRemainder.size(),
                    "3 accepted + 2 requeued = 5 exactly (no duplication, no loss)");
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }
    }

    @Test
    void r3_p1_2_offlineStationRefundAtomicBatchRollsBackPrefixAcrossRetriesAndRestart() throws Exception {
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("r3-p1-2.db");
        long now = 1_700_000_000_000L;
        String batchKey = "refund:st-r3:" + UUID.randomUUID();
        List<CookingDatabase.OutboxEntry> entries = List.of(
                new CookingDatabase.OutboxEntry(player, "custom", "itemA", 1),
                new CookingDatabase.OutboxEntry(player, "custom", "itemB", 1));
        List<String> warnings = new ArrayList<>();

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertTrue(KitchenStationManager.persistPendingRefundBatchAtomic(
                    db, batchKey, List.of(), now, warnings::add),
                    "empty batch trivially succeeds");

            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                 Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000");
                st.execute("CREATE TRIGGER fail_itemB_insert BEFORE INSERT ON pending_deliveries "
                        + "WHEN NEW.item_id LIKE '%itemB%' "
                        + "BEGIN SELECT RAISE(ABORT, 'injected itemB insert failure'); END");
            }

            for (int attempt = 0; attempt < 3; attempt++) {
                assertFalse(KitchenStationManager.persistPendingRefundBatchAtomic(
                        db, batchKey, entries, now + attempt, warnings::add),
                        "attempt " + attempt + " must fail");
                assertTrue(db.listPendingDeliveries(player).isEmpty(),
                        "attempt " + attempt + ": itemA prefix rolled back, no growth across retries");
            }
            assertFalse(warnings.isEmpty(), "every failed attempt warns");

            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                 Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000");
                st.execute("DROP TRIGGER fail_itemB_insert");
            }

            assertTrue(KitchenStationManager.persistPendingRefundBatchAtomic(
                    db, batchKey, entries, now + 10, warnings::add),
                    "same stable batchKey commits once the failure clears");
            assertEquals(2, db.listPendingDeliveries(player).size());

            // Same-batchKey replay stays idempotent: still exactly 2 rows.
            KitchenStationManager.persistPendingRefundBatchAtomic(
                    db, batchKey, entries, now + 11, warnings::add);
            assertEquals(2, db.listPendingDeliveries(player).size(),
                    "same batchKey replay never duplicates");
        }

        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            List<String> delivered = new ArrayList<>();
            FuguCookingPlugin.processPendingDeliveries(
                    player, reopened,
                    row -> Optional.of(List.of(row.itemId())),
                    delivered::add, message -> {});
            assertEquals(2, delivered.size(), "both refunded items delivered exactly once");
            assertEquals(Set.of("itemA", "itemB"), Set.copyOf(delivered));
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }
    }

    // ---- B-185 v2 Round 4 patrol regressions (R4-P1-1/R4-P1-2/R4-P1-3) ----

    @Test
    void r4_p1_1_overflowRemainderInsertFailureNeverLosesRemainderSingleAndMulti() throws Exception {
        long now = 1_700_000_000_000L;

        // (a) Production-equivalent path, multi remainder: 3 of 6 accepted,
        // overflow [rem1(2), rem2(1)], every overflow drop throws, and the
        // rem2 INSERT aborts inside the atomic remainder batch. The SQLite TX
        // must roll back to 0 rows while BOTH remainders are rescued to the
        // fsync journal under deliveryId:ovf:0:0/:1; only then does the source
        // row complete. After restart (startup compaction included) exactly
        // rem1(2)+rem2(1) redeliver: 3 + 2 + 1 = 6.
        {
            UUID player = UUID.randomUUID();
            Path dbPath = temp.resolve("r4-p1-1a-multi.db");
            String deliveryId = "r4p1a-multi-row";
            List<String> accepted = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore();
            FuguCookingPlugin.UnpersistedRemainderBuffer<String> buffer =
                    new FuguCookingPlugin.UnpersistedRemainderBuffer<>();
            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        deliveryId, player.toString(), "custom6", "orig6", 6, 0L, now, 0));
                try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                     Statement st = conn.createStatement()) {
                    st.execute("PRAGMA busy_timeout = 5000");
                    st.execute("CREATE TRIGGER fail_rem2_insert BEFORE INSERT ON pending_deliveries "
                            + "WHEN NEW.item_id LIKE '%rem2%' "
                            + "BEGIN SELECT RAISE(ABORT, 'injected rem2 insert failure'); END");
                }
                Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                        row -> Optional.of(List.of(row.itemId()));
                FuguCookingPlugin.ItemHandover<String> handover = (delId, idx, item) ->
                        FuguCookingPlugin.handoverWithSafeOverflow(
                                delId, idx, item,
                                stack -> {
                                    for (int u = 0; u < 3; u++) {
                                        accepted.add("unit");
                                    }
                                    return new FuguCookingPlugin.InventoryAddResult<>(
                                            3, List.of("rem1:2", "rem2:1"));
                                },
                                extra -> {
                                    throw new IllegalStateException("overflow drop exploded");
                                },
                                (batchKey, remainders) -> {
                                    List<CookingDatabase.OutboxEntry> entries = new ArrayList<>();
                                    for (String rem : remainders) {
                                        int amt = Integer.parseInt(rem.substring(rem.indexOf(':') + 1));
                                        entries.add(new CookingDatabase.OutboxEntry(
                                                player, "custom_unit", rem, amt));
                                    }
                                    return db.persistPendingDeliveriesAtomicWithJournalFallback(
                                            batchKey, entries, now, warnings::add);
                                },
                                buffer, receipts, warnings::add);
                int completed = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(1, completed,
                        "source row completes only because both remainders became durable (journal fallback)");
                assertEquals(3, accepted.size(), "3 units reached the inventory");
                assertTrue(buffer.isEmpty(), "remainders are durable, not merely buffered");
                assertEquals(0, rawPendingDeliveryCount(dbPath),
                        "SQLite batch rolled back entirely (no partial rem1 prefix)");
                List<CookingDatabase.PendingDeliveryRow> merged = db.listPendingDeliveries(player);
                assertEquals(2, merged.size(), "both remainders survive via the journal-fallback merge");
                assertEquals(Set.of(deliveryId + ":ovf:0:0", deliveryId + ":ovf:0:1"),
                        Set.copyOf(merged.stream().map(CookingDatabase.PendingDeliveryRow::id).toList()),
                        "journal fallback keeps the stable batchKey:idx ids");
                assertEquals(Set.of("rem1:2", "rem2:1"),
                        Set.copyOf(merged.stream().map(CookingDatabase.PendingDeliveryRow::itemId).toList()));
            }
            try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
                List<String> redelivered = new ArrayList<>();
                Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver = row -> {
                    String value = row.itemId();
                    int amt = Integer.parseInt(value.substring(value.indexOf(':') + 1));
                    String token = value.substring(0, value.indexOf(':'));
                    List<String> units = new ArrayList<>();
                    for (int u = 0; u < amt; u++) {
                        units.add(token);
                    }
                    return Optional.of(units);
                };
                int completed = FuguCookingPlugin.processPendingDeliveries(
                        player, reopened, resolver, redelivered::add, warnings::add);
                assertEquals(2, completed, "both journal-rescued remainder rows complete after restart");
                assertEquals(2L, redelivered.stream().filter("rem1"::equals).count());
                assertEquals(1L, redelivered.stream().filter("rem2"::equals).count());
                assertEquals(6, accepted.size() + redelivered.size(),
                        "3 accepted + rem1(2) + rem2(1) = 6 exactly (no duplication, no loss)");
                assertTrue(reopened.listPendingDeliveries(player).isEmpty());
            }
        }

        // (a-single) Same trigger, but a SINGLE remainder stack: the sole
        // INSERT aborts, rolls back to 0 SQLite rows, and is journal-rescued.
        // 3 accepted + rem2(1) redelivered = 4 exactly.
        {
            UUID player = UUID.randomUUID();
            Path dbPath = temp.resolve("r4-p1-1a-single.db");
            String deliveryId = "r4p1a-single-row";
            List<String> accepted = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore();
            FuguCookingPlugin.UnpersistedRemainderBuffer<String> buffer =
                    new FuguCookingPlugin.UnpersistedRemainderBuffer<>();
            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        deliveryId, player.toString(), "custom4", "orig4", 4, 0L, now, 0));
                try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                     Statement st = conn.createStatement()) {
                    st.execute("PRAGMA busy_timeout = 5000");
                    st.execute("CREATE TRIGGER fail_rem2_single BEFORE INSERT ON pending_deliveries "
                            + "WHEN NEW.item_id LIKE '%rem2%' "
                            + "BEGIN SELECT RAISE(ABORT, 'injected rem2 insert failure'); END");
                }
                Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                        row -> Optional.of(List.of(row.itemId()));
                FuguCookingPlugin.ItemHandover<String> handover = (delId, idx, item) ->
                        FuguCookingPlugin.handoverWithSafeOverflow(
                                delId, idx, item,
                                stack -> {
                                    for (int u = 0; u < 3; u++) {
                                        accepted.add("unit");
                                    }
                                    return new FuguCookingPlugin.InventoryAddResult<>(
                                            3, List.of("rem2:1"));
                                },
                                extra -> {
                                    throw new IllegalStateException("overflow drop exploded");
                                },
                                (batchKey, remainders) -> {
                                    List<CookingDatabase.OutboxEntry> entries = new ArrayList<>();
                                    for (String rem : remainders) {
                                        int amt = Integer.parseInt(rem.substring(rem.indexOf(':') + 1));
                                        entries.add(new CookingDatabase.OutboxEntry(
                                                player, "custom_unit", rem, amt));
                                    }
                                    return db.persistPendingDeliveriesAtomicWithJournalFallback(
                                            batchKey, entries, now, warnings::add);
                                },
                                buffer, receipts, warnings::add);
                int completed = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(1, completed, "single remainder journal-rescued; source row completes");
                assertEquals(3, accepted.size());
                assertEquals(0, rawPendingDeliveryCount(dbPath), "SQLite rolled back the aborted single insert");
                List<CookingDatabase.PendingDeliveryRow> merged = db.listPendingDeliveries(player);
                assertEquals(1, merged.size());
                assertEquals(deliveryId + ":ovf:0:0", merged.get(0).id());
                assertEquals("rem2:1", merged.get(0).itemId());
            }
            try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
                List<String> redelivered = new ArrayList<>();
                int completed = FuguCookingPlugin.processPendingDeliveries(
                        player, reopened,
                        row -> Optional.of(List.of(row.itemId().substring(0, row.itemId().indexOf(':')))),
                        redelivered::add, warnings::add);
                assertEquals(1, completed);
                assertEquals(List.of("rem2"), redelivered);
                assertEquals(4, accepted.size() + redelivered.size(), "3 accepted + rem2(1) = 4 exactly");
                assertTrue(reopened.listPendingDeliveries(player).isEmpty());
            }
        }

        // (b) Direct persister failure (DB + journal fallback both unavailable,
        // modelled as persistRemainders == false): no receipt, source row kept
        // uncompleted, retries NEVER re-call addToInventory, and only the
        // buffered remainder is persisted once the persister recovers.
        // 3 accepted + remA(2) redelivered after restart = 5 exactly.
        {
            UUID player = UUID.randomUUID();
            Path dbPath = temp.resolve("r4-p1-1b.db");
            String deliveryId = "r4p1b-row";
            List<String> accepted = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            boolean[] failPersist = {true};
            int[] addCalls = {0};
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore();
            FuguCookingPlugin.UnpersistedRemainderBuffer<String> buffer =
                    new FuguCookingPlugin.UnpersistedRemainderBuffer<>();
            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        deliveryId, player.toString(), "custom5", "orig5", 5, 0L, now, 0));
                Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                        row -> Optional.of(List.of(row.itemId()));
                FuguCookingPlugin.ItemHandover<String> handover = (delId, idx, item) ->
                        FuguCookingPlugin.handoverWithSafeOverflow(
                                delId, idx, item,
                                stack -> {
                                    addCalls[0]++;
                                    for (int u = 0; u < 3; u++) {
                                        accepted.add("unit");
                                    }
                                    return new FuguCookingPlugin.InventoryAddResult<>(
                                            3, List.of("remA:2"));
                                },
                                extra -> {
                                    throw new IllegalStateException("overflow drop exploded");
                                },
                                (batchKey, remainders) -> {
                                    if (failPersist[0]) {
                                        return false;
                                    }
                                    List<CookingDatabase.OutboxEntry> entries = new ArrayList<>();
                                    for (String rem : remainders) {
                                        int amt = Integer.parseInt(rem.substring(rem.indexOf(':') + 1));
                                        entries.add(new CookingDatabase.OutboxEntry(
                                                player, "custom_unit", rem, amt));
                                    }
                                    return db.persistPendingDeliveriesAtomicWithJournalFallback(
                                            batchKey, entries, now, warnings::add);
                                },
                                buffer, receipts, warnings::add);

                int run1 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, run1, "persist failure must not complete the source row");
                assertEquals(1, addCalls[0]);
                assertEquals(3, accepted.size());
                assertFalse(receipts.hasReceipt(deliveryId, 0),
                        "no receipt while the remainder is unpersisted");
                assertEquals(List.of("remA:2"), buffer.get(deliveryId, 0),
                        "only the undropped remainder is buffered");
                assertEquals(List.of(deliveryId),
                        db.listPendingDeliveries(player).stream()
                                .map(CookingDatabase.PendingDeliveryRow::id).toList(),
                        "source row kept uncompleted; no remainder rows exist yet");

                int run2 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, run2, "second persist failure still keeps the row uncompleted");
                assertEquals(1, addCalls[0],
                        "retry must NEVER re-call addToInventory (accepted units would duplicate)");
                assertEquals(3, accepted.size());
                assertFalse(receipts.hasReceipt(deliveryId, 0));
                assertEquals(List.of("remA:2"), buffer.get(deliveryId, 0));

                failPersist[0] = false;
                int run3 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(1, run3, "recovered persister completes the source row via the remainder row");
                assertEquals(1, addCalls[0], "addToInventory call count stays 1 across every retry");
                assertTrue(buffer.isEmpty(), "buffered remainder is durable now");
                assertEquals(0, receipts.size(),
                        "receipt released once progress/completion became durable");
                List<CookingDatabase.PendingDeliveryRow> remainders = db.listPendingDeliveries(player);
                assertEquals(1, remainders.size(), "only the persisted remainder row remains");
                assertEquals(deliveryId + ":ovf:0:0", remainders.get(0).id());
                assertEquals("remA:2", remainders.get(0).itemId());
            }
            try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
                List<String> redelivered = new ArrayList<>();
                int completed = FuguCookingPlugin.processPendingDeliveries(
                        player, reopened,
                        row -> Optional.of(List.of("remA", "remA")),
                        redelivered::add, warnings::add);
                assertEquals(1, completed);
                assertEquals(2, redelivered.size());
                assertEquals(5, accepted.size() + redelivered.size(),
                        "3 accepted + remA(2) = 5 exactly (no duplication, no loss)");
                assertTrue(reopened.listPendingDeliveries(player).isEmpty());
            }
        }
    }

    @Test
    void r4_p1_2_uncompletedReceiptNeverEvictedAfter300DeliveriesAndCapacityGuard() throws Exception {
        long now = 1_700_000_000_000L;
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of(row.itemId()));

        // Part 1 (production capacity 256): Row A's side effect + receipt are
        // followed by a throw (no progress/completion). 300 subsequent rows
        // deliver normally — receipts released on durable progress keep the
        // store at size 1, Row A's receipt is never evicted, and its retry
        // hands over nothing twice.
        {
            UUID player = UUID.randomUUID();
            Path dbPath = temp.resolve("r4-p1-2.db");
            String rowAId = "r4p1-2-rowA";
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore(256);
            List<String> sideEffects = new ArrayList<>();
            Set<String> throwAfterSideEffect = new HashSet<>(List.of(rowAId));
            List<String> warnings = new ArrayList<>();
            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        rowAId, player.toString(), "custom", "itemA", 1, 0L, now, 0));
                for (int i = 0; i < 300; i++) {
                    db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                            "r4p1-2-rowB" + i, player.toString(), "custom", "itemB" + i, 1, 0L, now + 1 + i, 0));
                }
                FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                    sideEffects.add(item);
                    receipts.recordReceipt(deliveryId, itemIndex);
                    if (throwAfterSideEffect.contains(deliveryId)) {
                        throw new IllegalStateException("threw after Row A side effect");
                    }
                    return true;
                };
                int run1 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(300, run1, "all 300 subsequent rows complete despite stuck Row A");
                assertEquals(301, sideEffects.size(), "Row A once + 300 B rows once each");
                assertEquals(301, Set.copyOf(sideEffects).size(), "every item handed over exactly once");
                assertTrue(receipts.hasReceipt(rowAId, 0),
                        "Row A receipt survives 300 later deliveries (never evicted)");
                assertEquals(1, receipts.size(),
                        "only Row A's uncompleted receipt remains; B receipts released on progress");
                assertEquals(List.of(rowAId),
                        db.listPendingDeliveries(player).stream()
                                .map(CookingDatabase.PendingDeliveryRow::id).toList());

                List<String> beforeRetry = List.copyOf(sideEffects);
                throwAfterSideEffect.clear();
                int run2 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(1, run2, "Row A resumes (receipt-skip) and completes");
                assertEquals(beforeRetry, sideEffects, "Row A is never handed over a second time");
                assertEquals(0, receipts.size(), "receipt released after durable progress/completion");
                assertTrue(db.listPendingDeliveries(player).isEmpty());
            }
        }

        // Part 2 (capacity guard, BoundedReceiptStore(4)): four rows saturate
        // the store with uncompleted receipts; the 5th row must NOT be handed
        // over (and no receipt evicted) until the first four resume+release.
        {
            UUID player = UUID.randomUUID();
            Path dbPath = temp.resolve("r4-p1-2-cap.db");
            List<String> rowIds = List.of(
                    "r4p1-2-capC0", "r4p1-2-capC1", "r4p1-2-capC2", "r4p1-2-capC3", "r4p1-2-capC4");
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore(4);
            Set<String> throwAfterSideEffect = new HashSet<>(rowIds.subList(0, 4));
            List<String> sideEffects = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                for (int i = 0; i < rowIds.size(); i++) {
                    db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                            rowIds.get(i), player.toString(), "custom", "itemC" + i, 1, 0L, now + i, 0));
                }
                FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                    sideEffects.add(item);
                    receipts.recordReceipt(deliveryId, itemIndex);
                    if (throwAfterSideEffect.contains(deliveryId)) {
                        throw new IllegalStateException("threw after side effect for " + deliveryId);
                    }
                    return true;
                };
                int run1 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, run1);
                assertEquals(List.of("itemC0", "itemC1", "itemC2", "itemC3"), sideEffects,
                        "5th row is never handed over while receipts are saturated");
                assertEquals(4, receipts.size());
                assertTrue(receipts.isAtCapacity());
                for (int i = 0; i < 4; i++) {
                    assertTrue(receipts.hasReceipt(rowIds.get(i), 0),
                            "uncompleted receipt " + i + " retained at capacity");
                }
                assertFalse(receipts.hasReceipt(rowIds.get(4), 0));
                assertThrows(IllegalStateException.class,
                        () -> receipts.recordReceipt(rowIds.get(4), 0),
                        "direct recording at capacity refuses instead of evicting");
                assertEquals(4, receipts.size(), "still no eviction");

                throwAfterSideEffect.clear();
                int run2 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(5, run2, "first four resume+release, then the 5th row delivers");
                assertEquals(1L, sideEffects.stream().filter("itemC4"::equals).count(),
                        "5th row handed over exactly once, only after capacity freed");
                for (int i = 0; i < 4; i++) {
                    String expected = "itemC" + i;
                    assertEquals(1L, sideEffects.stream().filter(expected::equals).count(),
                            expected + " handed over exactly once in total");
                }
                assertEquals(0, receipts.size());
                assertTrue(db.listPendingDeliveries(player).isEmpty());
            }
        }
    }

    @Test
    void r4_p1_3_shutdownRefundInsertFailureRescuedToJournalSurvivesRestartAndDeliversOnce() throws Exception {
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("r4-p1-3.db");
        long now = 1_700_000_000_000L;
        String batchKey = "refund:st-r4p13:r4p13batch";
        List<CookingDatabase.OutboxEntry> entries = List.of(
                new CookingDatabase.OutboxEntry(player, "custom", "itemA", 1),
                new CookingDatabase.OutboxEntry(player, "custom", "itemB", 1));
        List<String> warnings = new ArrayList<>();

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                 Statement st = conn.createStatement()) {
                st.execute("PRAGMA busy_timeout = 5000");
                st.execute("CREATE TRIGGER fail_itemB_insert BEFORE INSERT ON pending_deliveries "
                        + "WHEN NEW.item_id LIKE '%itemB%' "
                        + "BEGIN SELECT RAISE(ABORT, 'injected itemB insert failure'); END");
            }

            // Off-shutdown (tick/quit) semantics unchanged: failure keeps the
            // batch for a later in-memory retry — nothing durable yet.
            assertFalse(KitchenStationManager.persistPendingRefundBatchWithShutdownFallback(
                    db, batchKey, entries, now, false, warnings::add),
                    "non-shutdown path still fails cleanly under the trigger");
            assertEquals(0, rawPendingDeliveryCount(dbPath));

            // stop() equivalent: the SQLite TX rolls back (itemB aborts), but
            // BOTH entries are fsynced to the DurabilityJournal under the same
            // stable batchKey:idx ids before stop() may discard its memory.
            assertTrue(KitchenStationManager.persistPendingRefundBatchWithShutdownFallback(
                    db, batchKey, entries, now, true, warnings::add),
                    "shutdown fallback rescues the whole batch to the journal");
            assertEquals(0, rawPendingDeliveryCount(dbPath),
                    "SQLite table itself rolled back to 0 rows (prefix discarded)");
            List<CookingDatabase.PendingDeliveryRow> merged = db.listPendingDeliveries(player);
            assertEquals(2, merged.size(), "both entries visible via journal-fallback merge");
            assertEquals(Set.of(batchKey + ":0", batchKey + ":1"),
                    Set.copyOf(merged.stream().map(CookingDatabase.PendingDeliveryRow::id).toList()));
        }

        // Full memory discard + trigger removal, then reopen (startup
        // compaction runs inside the CookingDatabase constructor and must
        // retain the unresolved journal rows).
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute("DROP TRIGGER fail_itemB_insert");
        }
        List<String> delivered = new ArrayList<>();
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player, reopened,
                    row -> Optional.of(List.of(row.itemId())),
                    delivered::add, warnings::add);
            assertEquals(2, completed);
            assertEquals(Set.of("itemA", "itemB"), Set.copyOf(delivered),
                    "each shutdown-rescued material delivered exactly once after restart");
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }
        try (CookingDatabase reopenedAgain = new CookingDatabase(dbPath)) {
            assertTrue(reopenedAgain.listPendingDeliveries(player).isEmpty(),
                    "no resurrection after a second reopen");
            List<String> again = new ArrayList<>();
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player, reopenedAgain,
                    row -> Optional.of(List.of(row.itemId())),
                    again::add, warnings::add);
            assertEquals(0, completed);
            assertTrue(again.isEmpty(), "shutdown refunds deliver exactly once, never twice");
        }
    }

    @Test
    void r5_p1_1_journalFsyncFailureOnProgressOrDoneKeepsReceiptAndNeverRedeliversAfterRecovery() throws Exception {
        long now = 1_700_000_000_000L;
        Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                row -> Optional.of(List.of(row.itemId()));

        // ---- Case A: PROGRESS real disk fsync failure (journal path is a directory) ----
        {
            UUID player = UUID.randomUUID();
            Path caseDir = temp.resolve("r5-p1-1-case-a");
            Path dbPath = caseDir.resolve("cooking.db");
            Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
            // Real disk failure: the journal path blocked as a directory before DB open,
            // so FileChannel.open(CREATE, APPEND) + force(true) genuinely fails.
            Files.createDirectories(journalPath);
            String rowA = "r5p1-1-rowA";
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore(256);
            List<String> sideEffects = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };

            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                assertTrue(Files.isDirectory(journalPath), "journal must start blocked as a directory");
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        rowA, player.toString(), "custom", "itemA", 1, 0L, now, 0));

                int run1 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, run1, "PROGRESS fsync failure must keep the row uncompleted");
                assertEquals(List.of("itemA"), sideEffects, "item 0 handed over exactly once");
                assertTrue(receipts.hasReceipt(rowA, 0),
                        "receipt must be HELD when PROGRESS fsync fails (never released early)");
                assertEquals(1, receipts.size());
                assertEquals(0, db.durabilityJournal().readDeliveryProgressByKey()
                                .getOrDefault(rowA, 0),
                        "failed PROGRESS must not pollute journal memory");
                assertFalse(db.durabilityJournal().readCompletedDeliveryKeys().contains(rowA));
                assertEquals(0, db.findPendingDelivery(rowA).orElseThrow().deliveredCount(),
                        "DB progress must stay 0 when journal PROGRESS fsync fails");
                assertTrue(warnings.stream().anyMatch(m -> m.contains("disk fsync failed")),
                        "PROGRESS fsync failure must surface as a warning: " + warnings);

                // Same-process retry while still blocked: receipt prevents any re-handover.
                int retry = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, retry);
                assertEquals(List.of("itemA"), sideEffects,
                        "still-blocked retry must hand over nothing twice (total stays 1)");
                assertTrue(receipts.hasReceipt(rowA, 0), "receipt still held while blocked");
                assertEquals(1, receipts.size());
            }

            // Unblock (remove the directory) and reopen DB/Journal; receipts carry over
            // as the playerdata-persisted store would.
            Files.delete(journalPath);
            assertFalse(Files.exists(journalPath));
            try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
                int run2 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(reopened),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(1, run2, "recovery run completes the held delivery");
                assertEquals(List.of("itemA"), sideEffects,
                        "no redelivery after recovery (total stays 1)");
                assertEquals(1, reopened.durabilityJournal().readDeliveryProgressByKey()
                                .getOrDefault(rowA, 0),
                        "DELIVERY_PROG fsync succeeds after recovery");
                assertTrue(reopened.durabilityJournal().readCompletedDeliveryKeys().contains(rowA),
                        "DELIVERY_DONE fsync succeeds after recovery");
                assertTrue(reopened.listPendingDeliveries(player).isEmpty(), "DB row deleted");
                assertTrue(reopened.findPendingDelivery(rowA).isEmpty());
                assertEquals(0, receipts.size(),
                        "receipt released only after DELIVERY_DONE fsync succeeded");
                assertFalse(receipts.hasReceipt(rowA, 0));
            }
        }

        // ---- Case B: DONE real disk fsync failure (+ failing delete installed) ----
        {
            UUID player = UUID.randomUUID();
            Path caseDir = temp.resolve("r5-p1-1-case-b");
            Path dbPath = caseDir.resolve("cooking.db");
            Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
            String rowB = "r5p1-1-rowB";
            FuguCookingPlugin.BoundedReceiptStore receipts =
                    new FuguCookingPlugin.BoundedReceiptStore(256);
            List<String> sideEffects = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };

            try (CookingDatabase db = new CookingDatabase(dbPath)) {
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        rowB, player.toString(), "custom", "itemB", 1, 0L, now + 1, 0));

                FuguCookingPlugin.DeliveryStore realStore =
                        FuguCookingPlugin.DeliveryStore.wrapping(db);
                boolean[] blockOnDone = {true};
                // Real-store decorator: on the DELIVERY_DONE append (which the engine
                // only reaches after DELIVERY_PROG succeeded) it deletes the journal
                // file and replaces it with a same-name directory, so the real
                // appendDeliveryCompleted write+fsync genuinely fails with IOException.
                FuguCookingPlugin.DeliveryStore blockingStore = new FuguCookingPlugin.DeliveryStore() {
                    @Override
                    public List<CookingDatabase.PendingDeliveryRow> listPendingDeliveries(UUID playerUuid)
                            throws SQLException {
                        return realStore.listPendingDeliveries(playerUuid);
                    }

                    @Override
                    public boolean deletePendingDelivery(String deliveryId) throws SQLException {
                        return realStore.deletePendingDelivery(deliveryId);
                    }

                    @Override
                    public boolean updatePendingDeliveryProgress(String deliveryId, int deliveredCount)
                            throws SQLException {
                        return realStore.updatePendingDeliveryProgress(deliveryId, deliveredCount);
                    }

                    @Override
                    public void appendDeliveryProgress(String deliveryId, int deliveredCount) {
                        realStore.appendDeliveryProgress(deliveryId, deliveredCount);
                    }

                    @Override
                    public void appendDeliveryCompleted(String deliveryId) {
                        if (blockOnDone[0]) {
                            blockOnDone[0] = false;
                            try {
                                Path jp = db.durabilityJournal().journalPath();
                                Files.deleteIfExists(jp);
                                Files.createDirectories(jp);
                            } catch (java.io.IOException ex) {
                                throw new IllegalStateException(
                                        "failed to block journal path for DONE failure injection", ex);
                            }
                        }
                        realStore.appendDeliveryCompleted(deliveryId);
                    }

                    @Override
                    public Map<String, Integer> readDeliveryProgress() {
                        return realStore.readDeliveryProgress();
                    }

                    @Override
                    public Set<String> readCompletedDeliveryIds() {
                        return realStore.readCompletedDeliveryIds();
                    }
                };
                // Failing delete (false) installed underneath as well: with DONE
                // failing, finalize must return false before any delete is reached.
                FuguCookingPlugin.DeliveryStore failingDeleteStore =
                        new FailingDeleteStore(blockingStore, id -> id.equals(rowB), false);

                int run1 = FuguCookingPlugin.processPendingDeliveries(
                        player, failingDeleteStore,
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, run1,
                        "DONE fsync failure must keep the row uncompleted (finalize false, delete unreached)");
                assertEquals(List.of("itemB"), sideEffects, "item handed over exactly once");
                assertTrue(receipts.hasReceipt(rowB, 0),
                        "final receipt must be HELD until DELIVERY_DONE fsync succeeds");
                assertEquals(1, receipts.size());
                assertEquals(1, db.durabilityJournal().readDeliveryProgressByKey()
                                .getOrDefault(rowB, 0),
                        "DELIVERY_PROG succeeded before the journal was blocked");
                assertFalse(db.durabilityJournal().readCompletedDeliveryKeys().contains(rowB),
                        "failed DONE must not pollute completed memory");
                assertEquals(1, db.listPendingDeliveries(player).size(),
                        "DB row must remain when DONE fsync fails");
                assertEquals(rowB, db.listPendingDeliveries(player).get(0).id());
                assertEquals(1, db.findPendingDelivery(rowB).orElseThrow().deliveredCount(),
                        "DB progress mirror recorded the handed-over item");
                assertTrue(warnings.stream().anyMatch(m -> m.contains("disk fsync failed")),
                        "DONE fsync failure must surface as a warning: " + warnings);
            }

            // Unblock: remove the directory that replaced the journal file, then reopen
            // DB/Journal with the playerdata-equivalent receipts carried over.
            assertTrue(Files.isDirectory(journalPath), "journal path must be the blocking directory");
            Files.delete(journalPath);
            try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
                int run2 = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(reopened),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(1, run2, "recovery run finalizes from persisted progress");
                assertEquals(List.of("itemB"), sideEffects,
                        "no redelivery after recovery (total stays 1)");
                assertTrue(reopened.durabilityJournal().readCompletedDeliveryKeys().contains(rowB),
                        "DELIVERY_DONE fsync succeeds after recovery");
                assertTrue(reopened.listPendingDeliveries(player).isEmpty(), "DB row deleted");
                assertEquals(0, receipts.size(),
                        "receipt released only after DELIVERY_DONE fsync succeeded");
                assertFalse(receipts.hasReceipt(rowB, 0));
            }
        }
    }

    @Test
    void liveRun1_pendingDeliveryNotificationDistinguishesOnlineOutboxOfflineRecoveryAndShopPurchase() {
        String playerUuid = UUID.randomUUID().toString();
        String aboard = "檜まな板・包丁台";

        // 1: item_b64 outbox delivered immediately to an online player -> suppressed
        // (KitchenStationManager already sent its canonical message; no duplicate /
        // wrong "offline shop purchase" chat).
        CookingDatabase.PendingDeliveryRow outboxByKind = new CookingDatabase.PendingDeliveryRow(
                "live-outbox-kind", playerUuid, "item_b64", "item_b64:AAA=", 1, 0L, 1_000L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxByKind, aboard, true),
                "immediate online outbox delivery must never re-notify");

        // 2: same outbox row recovered at login / restart -> "held item" wording.
        assertEquals("預かり中の料理・調理器具「檜まな板・包丁台」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxByKind, aboard, false));

        // 3: itemId "item_b64:" prefix alone (any kind) is also an outbox item.
        CookingDatabase.PendingDeliveryRow outboxByPrefix = new CookingDatabase.PendingDeliveryRow(
                "live-outbox-prefix", playerUuid, "custom_kind", "item_b64:BBB=", 1, 0L, 1_001L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxByPrefix, aboard, true));
        assertEquals("預かり中の料理・調理器具「檜まな板・包丁台」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxByPrefix, aboard, false));
        CookingDatabase.PendingDeliveryRow outboxUpperKind = new CookingDatabase.PendingDeliveryRow(
                "live-outbox-upper", playerUuid, "ITEM_B64", "item_b64:CCC=", 1, 0L, 1_002L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxUpperKind, aboard, true),
                "outbox kind matching is case-insensitive");

        // 3b: station recovery uses the dedicated station_utensil kind (never the
        // shop-purchase utensil kind), so it is an outbox item in both wordings.
        CookingDatabase.OutboxEntry stationUtensilEntry = KitchenStationManager.toUtensilOutboxEntry(
                UUID.fromString(playerUuid), UtensilType.CUTTING_BOARD);
        assertNotNull(stationUtensilEntry);
        assertEquals("station_utensil", stationUtensilEntry.kind());
        assertEquals("cutting_board", stationUtensilEntry.itemId());
        assertEquals(1, stationUtensilEntry.amount());
        CookingDatabase.PendingDeliveryRow stationUtensil = new CookingDatabase.PendingDeliveryRow(
                "live-station-utensil", playerUuid, "station_utensil", "cutting_board", 1, 0L, 1_006L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(stationUtensil, aboard, true));
        assertEquals("預かり中の料理・調理器具「檜まな板・包丁台」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(stationUtensil, aboard, false));
        CookingDatabase.PendingDeliveryRow stationUtensilUpper = new CookingDatabase.PendingDeliveryRow(
                "live-station-utensil-upper", playerUuid, "STATION_UTENSIL", "cutting_board", 1, 0L, 1_007L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(stationUtensilUpper, aboard, true),
                "station_utensil kind matching is case-insensitive");
        assertEquals("預かり中の料理・調理器具「檜まな板・包丁台」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(stationUtensilUpper, aboard, false));
        CookingDatabase.PendingDeliveryRow unknownStationUtensil = new CookingDatabase.PendingDeliveryRow(
                "live-station-utensil-unknown", playerUuid, "station_utensil", "unknown_utensil_xyz", 1, 0L, 1_008L);
        assertEquals(Optional.empty(),
                FuguCookingPlugin.resolvePendingDeliveryStacks(unknownStationUtensil),
                "unknown station_utensil id must keep the row pending");

        // 4: genuine shop purchases (utensil / seasoning / skillet) always use the
        // offline shop-purchase wording, immediate or not.
        CookingDatabase.PendingDeliveryRow shopUtensil = new CookingDatabase.PendingDeliveryRow(
                "live-shop-utensil", playerUuid, "utensil", "cutting_board", 1, 0L, 1_003L);
        CookingDatabase.PendingDeliveryRow shopSeasoning = new CookingDatabase.PendingDeliveryRow(
                "live-shop-seasoning", playerUuid, "seasoning", "salt", 1, 0L, 1_004L);
        CookingDatabase.PendingDeliveryRow shopSkillet = new CookingDatabase.PendingDeliveryRow(
                "live-shop-skillet", playerUuid, "skillet", "iron_skillet", 1, 0L, 1_005L);
        for (CookingDatabase.PendingDeliveryRow shopRow
                : List.of(shopUtensil, shopSeasoning, shopSkillet)) {
            assertEquals("オフライン中のショップ購入品「檜まな板・包丁台」を受け取りました！",
                    FuguCookingPlugin.pendingDeliveryNotificationMessage(shopRow, aboard, true),
                    shopRow.itemKind() + " must stay a shop purchase even when immediate");
            assertEquals("オフライン中のショップ購入品「檜まな板・包丁台」を受け取りました！",
                    FuguCookingPlugin.pendingDeliveryNotificationMessage(shopRow, aboard, false));
        }

        // 5: null / blank labels fall back to 「預かり品」 in every wording.
        assertEquals("オフライン中のショップ購入品「預かり品」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(shopUtensil, null, false));
        assertEquals("オフライン中のショップ購入品「預かり品」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(shopSeasoning, "  ", true));
        assertEquals("預かり中の料理・調理器具「預かり品」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxByKind, null, false));
        assertEquals("預かり中の料理・調理器具「預かり品」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(outboxByPrefix, "", false));
        // A null row is never an outbox item, so it falls back to the shop wording.
        assertEquals("オフライン中のショップ購入品「預かり品」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(null, null, true));
    }

    @Test
    void r7_p2_1_suppressedOutboxNoticeOnlyForActorCommittedRowsAndNonActorStillNotified() {
        UUID actor = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        String label = "檜まな板・包丁台";
        String heldMessage = "預かり中の料理・調理器具「" + label + "」を受け取りました！";
        String shopMessage = "オフライン中のショップ購入品「" + label + "」を受け取りました！";

        // Only the actor's own just-committed rows are suppressed.
        Set<String> suppressed = KitchenStationManager.suppressedOutboxRowIdsFor(
                actor, actor, List.of(10L, 11L));
        assertEquals(Set.of("10", "11"), suppressed);
        assertTrue(KitchenStationManager.suppressedOutboxRowIdsFor(
                        owner, UUID.randomUUID(), List.of(10L)).isEmpty(),
                "OP proxy collect / other-player refund must still notify");
        assertTrue(KitchenStationManager.suppressedOutboxRowIdsFor(
                        owner, null, List.of(10L)).isEmpty(),
                "actor-less removal (support break / explosion) must still notify");
        assertTrue(KitchenStationManager.suppressedOutboxRowIdsFor(
                        owner, owner, List.of()).isEmpty());
        assertTrue(KitchenStationManager.suppressedOutboxRowIdsFor(
                        owner, owner, null).isEmpty());

        String actorUuid = actor.toString();
        String ownerUuid = owner.toString();

        // Just-committed rows ("10") delivered to the actor are suppressed.
        CookingDatabase.PendingDeliveryRow committedStationUtensil =
                new CookingDatabase.PendingDeliveryRow(
                        "10", actorUuid, "station_utensil", "cutting_board", 1, 0L, 2_000L);
        CookingDatabase.PendingDeliveryRow committedItemB64 =
                new CookingDatabase.PendingDeliveryRow(
                        "10", actorUuid, "item_b64", "item_b64:AAA=", 1, 0L, 2_001L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(
                committedStationUtensil, label, suppressed));
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(
                committedItemB64, label, suppressed));

        // An older leftover row ("99") for the same player still notifies.
        CookingDatabase.PendingDeliveryRow leftoverItemB64 =
                new CookingDatabase.PendingDeliveryRow(
                        "99", actorUuid, "item_b64", "item_b64:BBB=", 1, 0L, 2_002L);
        CookingDatabase.PendingDeliveryRow leftoverStationUtensil =
                new CookingDatabase.PendingDeliveryRow(
                        "99", actorUuid, "station_utensil", "cutting_board", 1, 0L, 2_003L);
        assertEquals(heldMessage, FuguCookingPlugin.pendingDeliveryNotificationMessage(
                leftoverItemB64, label, suppressed));
        assertEquals(heldMessage, FuguCookingPlugin.pendingDeliveryNotificationMessage(
                leftoverStationUtensil, label, suppressed));

        // Non-actor / actor-null deliveries (empty suppressed set) still notify.
        CookingDatabase.PendingDeliveryRow ownerRow =
                new CookingDatabase.PendingDeliveryRow(
                        "10", ownerUuid, "item_b64", "item_b64:AAA=", 1, 0L, 2_004L);
        assertEquals(Set.of(), KitchenStationManager.suppressedOutboxRowIdsFor(
                owner, null, List.of(10L)));
        assertEquals(heldMessage, FuguCookingPlugin.pendingDeliveryNotificationMessage(
                ownerRow, label, Set.of()));

        // Genuine shop purchases always use the shop wording, even if their id
        // happens to be inside the suppressed set.
        CookingDatabase.PendingDeliveryRow shopUtensil =
                new CookingDatabase.PendingDeliveryRow(
                        "10", actorUuid, "utensil", "cutting_board", 1, 0L, 2_005L);
        CookingDatabase.PendingDeliveryRow shopSeasoning =
                new CookingDatabase.PendingDeliveryRow(
                        "11", actorUuid, "seasoning", "salt", 1, 0L, 2_006L);
        CookingDatabase.PendingDeliveryRow shopSkillet =
                new CookingDatabase.PendingDeliveryRow(
                        "10", actorUuid, "skillet", "iron_skillet", 1, 0L, 2_007L);
        for (CookingDatabase.PendingDeliveryRow shopRow
                : List.of(shopUtensil, shopSeasoning, shopSkillet)) {
            assertEquals(shopMessage, FuguCookingPlugin.pendingDeliveryNotificationMessage(
                    shopRow, label, suppressed), shopRow.itemKind());
        }
    }

    @Test
    void r7_p2_2_resolvePendingDeliveryStacksMatchesCaseInsensitiveKindContract() {
        String playerUuid = UUID.randomUUID().toString();

        // Uppercase / whitespace-padded kinds resolve exactly like the
        // (normalized) notification decision: unknown ids stay empty so the
        // row is kept pending instead of being misclassified or dropped.
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                new CookingDatabase.PendingDeliveryRow(
                        "x", playerUuid, "STATION_UTENSIL", "unknown_utensil_xyz", 1, 0L, 0L)).isEmpty());
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                new CookingDatabase.PendingDeliveryRow(
                        "x", playerUuid, "ITEM_B64", "item_b64:%%%invalid%%%", 1, 0L, 0L)).isEmpty());
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                new CookingDatabase.PendingDeliveryRow(
                        "x", playerUuid, "  Utensil  ", "no_such_utensil_xyz", 1, 0L, 0L)).isEmpty());
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                new CookingDatabase.PendingDeliveryRow(
                        "x", playerUuid, "SEASONING", "unknown_seasoning_xyz", 1, 0L, 0L)).isEmpty());
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(
                new CookingDatabase.PendingDeliveryRow(
                        "x", playerUuid, "unknown", "whatever", 1, 0L, 0L)).isEmpty());

        // Notification normalization agrees: uppercase station_utensil is an
        // outbox item (suppressed only when its exact row id is suppressed).
        CookingDatabase.PendingDeliveryRow upperStationUtensil =
                new CookingDatabase.PendingDeliveryRow(
                        "10", playerUuid, "STATION_UTENSIL", "cutting_board", 1, 0L, 0L);
        assertNull(FuguCookingPlugin.pendingDeliveryNotificationMessage(
                upperStationUtensil, "檜まな板・包丁台", Set.of("10")));
        assertEquals("預かり中の料理・調理器具「檜まな板・包丁台」を受け取りました！",
                FuguCookingPlugin.pendingDeliveryNotificationMessage(
                        upperStationUtensil, "檜まな板・包丁台", Set.of()));
    }

    /** Raw {@code pending_deliveries} table count, bypassing any journal merge (R4 rollback proof). */
    private static int rawPendingDeliveryCount(Path dbPath) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
            try (java.sql.ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM pending_deliveries")) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static void insertSmokerStationAndJob(
            CookingDatabase db, String stationId, UUID stationOwner, UUID jobOwner, long now) throws Exception {
        db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                stationId, DishStation.SMOKER_HEARTH, "world", 1, 64, 1, 0.0f, stationOwner.toString(), now));
        db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                stationId, jobOwner.toString(), "JobOwner", "[]", "[]", "{}", 3, now));
    }

    /** In-memory receipt store simulating the persisted player PDC across restarts (R3-P1-1, R4-P1-2 releases). */
    private static final class MemoryReceiptStore implements FuguCookingPlugin.RecipientReceiptStore {
        private final Set<String> tokens = new HashSet<>();

        @Override
        public boolean hasReceipt(String deliveryId, int itemIndex) {
            return tokens.contains(FuguCookingPlugin.receiptToken(deliveryId, itemIndex));
        }

        @Override
        public void recordReceipt(String deliveryId, int itemIndex) {
            tokens.add(FuguCookingPlugin.receiptToken(deliveryId, itemIndex));
        }

        @Override
        public void releaseReceipt(String deliveryId, int itemIndex) {
            tokens.remove(FuguCookingPlugin.receiptToken(deliveryId, itemIndex));
        }

        @Override
        public void releaseDelivery(String deliveryId) {
            String prefix = (deliveryId == null ? "" : deliveryId) + "#";
            tokens.removeIf(token -> token.startsWith(prefix));
        }

        @Override
        public int size() {
            return tokens.size();
        }
    }

    /** DeliveryStore decorator injecting delete failures (false or SQLException) for selected ids. */
    private static final class FailingDeleteStore implements FuguCookingPlugin.DeliveryStore {
        private final FuguCookingPlugin.DeliveryStore delegate;
        private final java.util.function.Predicate<String> failIds;
        private final boolean throwSql;

        FailingDeleteStore(
                FuguCookingPlugin.DeliveryStore delegate,
                java.util.function.Predicate<String> failIds,
                boolean throwSql) {
            this.delegate = delegate;
            this.failIds = failIds;
            this.throwSql = throwSql;
        }

        @Override
        public List<CookingDatabase.PendingDeliveryRow> listPendingDeliveries(UUID playerUuid)
                throws SQLException {
            return delegate.listPendingDeliveries(playerUuid);
        }

        @Override
        public boolean deletePendingDelivery(String deliveryId) throws SQLException {
            if (failIds.test(deliveryId)) {
                if (throwSql) {
                    throw new SQLException("injected delete failure");
                }
                return false;
            }
            return delegate.deletePendingDelivery(deliveryId);
        }

        @Override
        public boolean updatePendingDeliveryProgress(String deliveryId, int deliveredCount) throws SQLException {
            return delegate.updatePendingDeliveryProgress(deliveryId, deliveredCount);
        }

        @Override
        public void appendDeliveryProgress(String deliveryId, int deliveredCount) {
            delegate.appendDeliveryProgress(deliveryId, deliveredCount);
        }

        @Override
        public void appendDeliveryCompleted(String deliveryId) {
            delegate.appendDeliveryCompleted(deliveryId);
        }

        @Override
        public Map<String, Integer> readDeliveryProgress() {
            return delegate.readDeliveryProgress();
        }

        @Override
        public Set<String> readCompletedDeliveryIds() {
            return delegate.readCompletedDeliveryIds();
        }
    }

    /** Captures chef/collector separation exactly as StationListener.fireCookComplete passes it. */
    private static final class CapturingChefCallback implements StationListener.ChefAttributionCallback {
        CookCompletionCallback.CookOutcome outcome;
        UUID chefUuid;
        String chefName;
        Player collector;

        @Override
        public void onCookCompleteWithChef(
                CookCompletionCallback.CookOutcome outcome, UUID chefUuid, String chefName, Player collector) {
            this.outcome = outcome;
            this.chefUuid = chefUuid;
            this.chefName = chefName;
            this.collector = collector;
        }
    }

    private CookingResourcePackService packServiceWithUnified(
            java.util.function.Supplier<UnifiedResourcePackService> loader) throws Exception {
        // The injecting constructor is package-private in dev.fugu.cooking.pack; patrol
        // tests live in dev.fugu.cooking, so instantiate it reflectively.
        var ctor = CookingResourcePackService.class.getDeclaredConstructor(
                CookingConfig.class, Path.class, int.class, Logger.class, java.util.function.Supplier.class);
        ctor.setAccessible(true);
        return ctor.newInstance(CookingConfig.defaults(), temp, 1125, null, loader);
    }

    private static final class PatrolFakeUnified implements UnifiedResourcePackService {
        private final boolean active;
        private final String url = "http://unified.test/FuguUnifiedPack.zip";
        private final String sha1 = "0123456789abcdef0123456789abcdef01234567";
        private final int port = 8165;
        private final List<UUID> sent = new ArrayList<>();

        PatrolFakeUnified(boolean active) {
            this.active = active;
        }

        @Override
        public boolean isActive() {
            return active;
        }

        @Override
        public boolean sendToPlayer(UUID playerId) {
            sent.add(playerId);
            return true;
        }

        @Override
        public String downloadUrl() {
            return url;
        }

        @Override
        public String sha1Hex() {
            return sha1;
        }

        @Override
        public int boundPort() {
            return port;
        }
    }

    private static final class PatrolFakeCurrency implements CurrencyService {
        long balanceMinor;
        boolean failSource;
        final Map<String, PostingResult> seen = new HashMap<>();
        final List<String> ops = new ArrayList<>();

        PatrolFakeCurrency(long initialMinor) {
            this.balanceMinor = initialMinor;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(dev.fugu.contracts.money.Money.ofMinor(new CurrencyId("fugu_coin"), balanceMinor));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            if (failSource) {
                return PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED);
            }
            balanceMinor += request.amount().amountMinor();
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            long amt = request.amount().amountMinor();
            if (balanceMinor < amt) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balanceMinor -= amt;
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }
    }

    @Test
    void cookingGuiPlayerFacingFishLabelHasNoInternalBatchId() throws Exception {
        Path guiSource = Path.of("src/main/java/dev/fugu/cooking/gui/CookingGui.java");
        if (!Files.exists(guiSource)) {
            guiSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/gui/CookingGui.java");
        }
        assumeTrue(Files.exists(guiSource), "CookingGui source not on disk (test working dir differs)");
        String source = Files.readString(guiSource, StandardCharsets.UTF_8);
        assertFalse(source.contains("優遇魚(B-184)"));
        assertTrue(source.contains("相性の良い魚: "));
    }

    private static Plugin stubPlugin() {
        BukkitScheduler scheduler = (BukkitScheduler) Proxy.newProxyInstance(
                BukkitScheduler.class.getClassLoader(),
                new Class<?>[] {BukkitScheduler.class},
                (p, m, a) -> null);
        Server server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getWorlds" -> List.of();
                    case "getScheduler" -> scheduler;
                    case "getOnlinePlayers" -> List.of();
                    default -> null;
                });
        Logger logger = Logger.getLogger("PatrolRegressionTest");
        return (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getServer" -> server;
                    case "getLogger" -> logger;
                    case "isEnabled" -> true;
                    case "getName" -> "FuguCookingTest";
                    default -> null;
                });
    }

    private static World stubWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getName" -> name;
                    case "isChunkLoaded" -> false;
                    case "getEntitiesByClasses" -> List.of();
                    default -> null;
                });
    }

    private static Block stubBlock(World world, int x, int y, int z, Material type) {
        return (Block) Proxy.newProxyInstance(
                Block.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getWorld" -> world;
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getType" -> type;
                    default -> null;
                });
    }

    private static Player stubPlayer(UUID uuid, boolean isOp, boolean hasAdminPerm) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> uuid;
                    case "isOp" -> isOp;
                    case "hasPermission" -> hasAdminPerm && a != null && a.length == 1
                            && "fugu.cooking.admin".equals(a[0]);
                    default -> null;
                });
    }
}
