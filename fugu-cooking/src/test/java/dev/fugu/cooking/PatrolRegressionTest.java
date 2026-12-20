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
import dev.fugu.cooking.db.CookingOperationJournal;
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
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
        // B-271 (LCO01) supersedes the R5 expectation for this case: with a directory-blocked
        // (incomplete/frozen) journal the engine now refuses BEFORE any handover, so no item
        // or receipt is produced while blocked; the item is handed over exactly once by the
        // recovery run after the block is removed. Case B below (failure injected mid-run,
        // after a clean entry) keeps the original receipt-held expectations unchanged.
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
                assertEquals(0, run1, "blocked journal must keep the row uncompleted");
                assertTrue(sideEffects.isEmpty(),
                        "B-271: an incomplete journal stops the engine before any handover");
                assertFalse(receipts.hasReceipt(rowA, 0),
                        "no receipt is recorded when no handover happened");
                assertEquals(0, receipts.size());
                assertEquals(0, db.durabilityJournal().readDeliveryProgressByKey()
                                .getOrDefault(rowA, 0),
                        "failed PROGRESS must not pollute journal memory");
                assertFalse(db.durabilityJournal().readCompletedDeliveryKeys().contains(rowA));
                assertEquals(0, db.findPendingDelivery(rowA).orElseThrow().deliveredCount(),
                        "DB progress must stay 0 when journal PROGRESS fsync fails");
                assertTrue(warnings.stream().anyMatch(m -> m.contains("incomplete")),
                        "the incomplete-journal refusal must surface as a warning: " + warnings);

                // Same-process retry while still blocked: still no handover at all.
                int retry = FuguCookingPlugin.processPendingDeliveries(
                        player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                        resolver, handover, receipts, warnings::add, null);
                assertEquals(0, retry);
                assertTrue(sideEffects.isEmpty(),
                        "still-blocked retry must hand over nothing (total stays 0)");
                assertFalse(receipts.hasReceipt(rowA, 0), "no receipt is held while blocked");
                assertEquals(0, receipts.size());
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
    void b271_deliveryProgressFailureRecordedUnknownReceiptReconcilesWithoutRedelivery() throws Exception {
        // B-271 §8.3/§8.7 boundary (c): handover happened and its PDC-style receipt was
        // recorded, then the journal progress append failed. The operation is retained
        // as recorded UNKNOWN; the next run reconciles from the receipt (progress +
        // DONE + OP_CONFIRMED) with NO second handover, and only then notifies.
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-delivery-op-receipt.db");
        long now = 1_700_001_400_000L;
        String rowId = "b271-op-row-receipt";
        FuguCookingPlugin.BoundedReceiptStore receipts = new FuguCookingPlugin.BoundedReceiptStore(256);
        List<String> sideEffects = new ArrayList<>();
        List<String> notifications = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String operationId = FuguCookingPlugin.deliveryOperationId(rowId);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, now, 0));
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                    row -> Optional.of(List.of("itemA"));

            var failingProgress = new ProgressFailOnceStore(
                    FuguCookingPlugin.DeliveryStore.wrapping(db));
            int run1 = FuguCookingPlugin.processPendingDeliveries(
                    player, failingProgress, resolver, handover, receipts, warnings::add,
                    row -> notifications.add(row.id()));
            assertEquals(0, run1, "progress fsync failure must not complete the row");
            assertEquals(List.of("itemA"), sideEffects, "item handed over exactly once");
            assertTrue(receipts.hasReceipt(rowId, 0), "receipt held while progress is not durable");
            assertTrue(notifications.isEmpty(), "no success notification before durable completion");
            assertTrue(db.operationJournal().isOperationUnknownRecorded(operationId),
                    "post-handover journal failure records OP_UNKNOWN instead of exception-retry");
            assertEquals(0, db.durabilityJournal().readDeliveryProgressByKey().getOrDefault(rowId, 0));

            int run2 = FuguCookingPlugin.processPendingDeliveries(
                    player, FuguCookingPlugin.DeliveryStore.wrapping(db), resolver, handover, receipts,
                    warnings::add, row -> notifications.add(row.id()));
            assertEquals(1, run2, "receipt-covered UNKNOWN reconciles to completion");
            assertEquals(List.of("itemA"), sideEffects, "receipt reconciliation never re-hands the item");
            assertEquals(List.of(rowId), notifications,
                    "notification fires only after DONE + OP_CONFIRMED are durable");
            assertTrue(db.listPendingDeliveries(player).isEmpty());
            assertEquals(0, receipts.size(), "receipt released after durable completion");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.CONFIRMED,
                    db.operationJournal().readOperation(operationId).orElseThrow().status());
        }
    }

    @Test
    void b271_deliveryUnknownWithoutReceiptIsRetainedWithoutRedelivery() throws Exception {
        // B-271 §8.3/§8.7 boundary (c): same progress failure, but no recipient receipt
        // exists for the handed item. The recorded UNKNOWN operation is retained: the
        // next run must not re-deliver, complete, or notify; the row stays pending.
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-delivery-op-noreceipt.db");
        long now = 1_700_001_500_000L;
        String rowId = "b271-op-row-noreceipt";
        FuguCookingPlugin.BoundedReceiptStore receipts = new FuguCookingPlugin.BoundedReceiptStore(256);
        List<String> sideEffects = new ArrayList<>();
        List<String> notifications = new ArrayList<>();
        String operationId = FuguCookingPlugin.deliveryOperationId(rowId);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, now, 0));
            // Handover side effect without recording a receipt (legacy-style deliverer).
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                return true;
            };
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                    row -> Optional.of(List.of("itemA"));

            var failingProgress = new ProgressFailOnceStore(
                    FuguCookingPlugin.DeliveryStore.wrapping(db));
            int run1 = FuguCookingPlugin.processPendingDeliveries(
                    player, failingProgress, resolver, handover, receipts, message -> {},
                    row -> notifications.add(row.id()));
            assertEquals(0, run1);
            assertEquals(List.of("itemA"), sideEffects);
            assertFalse(receipts.hasReceipt(rowId, 0));
            assertTrue(db.operationJournal().isOperationUnknownRecorded(operationId));

            int run2 = FuguCookingPlugin.processPendingDeliveries(
                    player, FuguCookingPlugin.DeliveryStore.wrapping(db), resolver, handover, receipts,
                    message -> {}, row -> notifications.add(row.id()));
            assertEquals(0, run2, "UNKNOWN without receipt coverage never auto-redelivers");
            assertEquals(List.of("itemA"), sideEffects, "no second handover attempt");
            assertTrue(notifications.isEmpty(), "no success notification for a retained UNKNOWN");
            assertEquals(1, db.listPendingDeliveries(player).size(), "row retained pending");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    db.operationJournal().readOperation(operationId).orElseThrow().status());
        }
    }

    @Test
    void b271_deliveryPartialHandoverThrowingAfterReceiptRetainsUnknownThenReconciles() throws Exception {
        // B-271 revised §8.3/§8.7 partial handover: item 0 is handed over with durable
        // progress; item 1's handover records its receipt and then throws (side effect may
        // have landed). The operation is retained UNKNOWN/HANDOVER_UNKNOWN with NO progress
        // for item 1, no completion, and no notification. The next run reconciles item 1
        // from its receipt by persisting progress + DONE (both read back) and only then
        // CONFIRMED + notification — neither item is ever handed over twice.
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-delivery-op-partial.db");
        long now = 1_700_001_600_000L;
        String rowId = "b271-op-row-partial";
        FuguCookingPlugin.BoundedReceiptStore receipts = new FuguCookingPlugin.BoundedReceiptStore(256);
        List<String> sideEffects = new ArrayList<>();
        List<String> notifications = new ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean throwOnSecond = new java.util.concurrent.atomic.AtomicBoolean(true);
        String operationId = FuguCookingPlugin.deliveryOperationId(rowId);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, now, 0));
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                if (itemIndex == 1 && throwOnSecond.get()) {
                    throw new IllegalStateException("boom after receipt");
                }
                return true;
            };
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                    row -> Optional.of(List.of("itemA", "itemB"));

            int run1 = FuguCookingPlugin.processPendingDeliveries(
                    player, FuguCookingPlugin.DeliveryStore.wrapping(db), resolver, handover, receipts,
                    message -> {}, row -> notifications.add(row.id()));
            assertEquals(0, run1, "partial handover must not complete the row");
            assertEquals(List.of("itemA", "itemB"), sideEffects, "each item attempted exactly once");
            assertEquals(1, db.durabilityJournal().readDeliveryProgressByKey().getOrDefault(rowId, 0),
                    "only the durably-progressed first item is recorded");
            assertTrue(notifications.isEmpty(), "no success notification for a partial handover");
            var unknown = db.operationJournal().readOperation(operationId).orElseThrow();
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    unknown.status());
            assertEquals("HANDOVER_UNKNOWN", unknown.reasonCode());

            throwOnSecond.set(false);
            int run2 = FuguCookingPlugin.processPendingDeliveries(
                    player, FuguCookingPlugin.DeliveryStore.wrapping(db), resolver, handover, receipts,
                    message -> {}, row -> notifications.add(row.id()));
            assertEquals(1, run2, "receipt-covered partial handover reconciles to completion");
            assertEquals(List.of("itemA", "itemB"), sideEffects,
                    "reconciliation never re-hands either item");
            assertEquals(List.of(rowId), notifications,
                    "notification fires only after progress + DONE readbacks and CONFIRMED");
            assertTrue(db.listPendingDeliveries(player).isEmpty());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.CONFIRMED,
                    db.operationJournal().readOperation(operationId).orElseThrow().status());
        }
    }

    @Test
    void b271_deliveryReceiptAloneNeverCompletesBeforeDurableProgress() throws Exception {
        // B-271 revised §8.3/§8.7 receipt-only (先書き票だけ): a recipient receipt exists
        // before any handover in this run. While progress persistence keeps failing, the
        // receipt alone must not progress, complete, confirm, or notify (UNKNOWN retained).
        // Only a later run that persists + reads back progress and DONE may confirm —
        // and the handover itself is never called on the receipt path (R3 contract).
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-delivery-receipt-only.db");
        long now = 1_700_001_700_000L;
        String rowId = "b271-op-row-receipt-only";
        FuguCookingPlugin.BoundedReceiptStore receipts = new FuguCookingPlugin.BoundedReceiptStore(256);
        List<String> sideEffects = new ArrayList<>();
        List<String> notifications = new ArrayList<>();
        String operationId = FuguCookingPlugin.deliveryOperationId(rowId);
        receipts.recordReceipt(rowId, 0); // pre-written receipt, no handover has happened

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, now, 0));
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                    row -> Optional.of(List.of("itemA"));

            var failingProgress = new ProgressFailOnceStore(
                    FuguCookingPlugin.DeliveryStore.wrapping(db));
            int run1 = FuguCookingPlugin.processPendingDeliveries(
                    player, failingProgress, resolver, handover, receipts, message -> {},
                    row -> notifications.add(row.id()));
            assertEquals(0, run1, "a receipt alone never completes a delivery");
            assertTrue(sideEffects.isEmpty(), "receipt path never calls the handover");
            assertTrue(notifications.isEmpty(), "no success notification on receipt alone");
            assertFalse(db.durabilityJournal().readCompletedDeliveryKeys().contains(rowId),
                    "no completion is persisted while progress cannot be persisted");
            var unknown = db.operationJournal().readOperation(operationId).orElseThrow();
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    unknown.status());
            assertEquals("JOURNAL_PROGRESS_FAILED", unknown.reasonCode());
            assertEquals(1, db.listPendingDeliveries(player).size(), "row retained pending");

            int run2 = FuguCookingPlugin.processPendingDeliveries(
                    player, FuguCookingPlugin.DeliveryStore.wrapping(db), resolver, handover, receipts,
                    message -> {}, row -> notifications.add(row.id()));
            assertEquals(1, run2, "completion follows only from persisted + read-back progress/DONE");
            assertTrue(sideEffects.isEmpty(), "still no handover on the receipt path");
            assertEquals(List.of(rowId), notifications);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.CONFIRMED,
                    db.operationJournal().readOperation(operationId).orElseThrow().status());
        }
    }

    @Test
    void b271_deliveryGateClosesBeforeSecondHandover() throws Exception {
        // B-271 P2-5: the lifecycle is re-checked immediately before each item handover.
        // Closing the gate after the first item must retain the op UNKNOWN and hand over
        // nothing further (no completion, no notification, row kept).
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-delivery-gate.db");
        String rowId = "b271-gate-row";
        FuguCookingPlugin.BoundedReceiptStore receipts = new FuguCookingPlugin.BoundedReceiptStore(256);
        List<String> sideEffects = new ArrayList<>();
        List<String> notifications = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        var gateClosed = new java.util.concurrent.atomic.AtomicBoolean(false);
        String operationId = FuguCookingPlugin.deliveryOperationId(rowId);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, 1_700_002_000_000L, 0));
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                gateClosed.set(true); // lifecycle closes right after the first handover
                return true;
            };
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                    row -> Optional.of(List.of("itemA", "itemB"));
            var gated = new GateAndVerifyStore(
                    FuguCookingPlugin.DeliveryStore.wrapping(db), gateClosed, false);
            int run = FuguCookingPlugin.processPendingDeliveries(
                    player, gated, resolver, handover, receipts, warnings::add,
                    row -> notifications.add(row.id()));
            assertEquals(0, run, "a gate closing mid-row must not complete the row");
            assertEquals(List.of("itemA"), sideEffects,
                    "the second item must not be handed over once the lifecycle is blocked");
            assertTrue(db.operationJournal().isOperationUnknownRecorded(operationId),
                    "blocked handover retains the operation UNKNOWN");
            assertEquals(1, db.listPendingDeliveries(player).size(), "row kept pending");
            assertTrue(notifications.isEmpty(), "no success notification for a retained UNKNOWN");
            assertTrue(warnings.stream().anyMatch(w -> w.contains("reason=DELIVERY_BLOCKED")),
                    warnings.toString());
            for (String w : warnings) {
                assertFalse(w.contains(rowId), w);
                assertFalse(w.contains(player.toString()), w);
            }
        }
    }

    @Test
    void b271_deliveryProgressDiskReadbackMismatchRetainsUnknown() throws Exception {
        // B-271 P2-1: when the on-disk progress readback does not verify, the handed-over
        // item's row stays pending with the operation retained UNKNOWN — no next-item
        // handover, no completion, no notification.
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-delivery-readback.db");
        String rowId = "b271-readback-row";
        FuguCookingPlugin.BoundedReceiptStore receipts = new FuguCookingPlugin.BoundedReceiptStore(256);
        List<String> sideEffects = new ArrayList<>();
        List<String> notifications = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String operationId = FuguCookingPlugin.deliveryOperationId(rowId);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "thing", 1, 0L, 1_700_002_100_000L, 0));
            FuguCookingPlugin.ItemHandover<String> handover = (deliveryId, itemIndex, item) -> {
                sideEffects.add(item);
                receipts.recordReceipt(deliveryId, itemIndex);
                return true;
            };
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<String>>> resolver =
                    row -> Optional.of(List.of("itemA", "itemB"));
            var failingVerify = new GateAndVerifyStore(
                    FuguCookingPlugin.DeliveryStore.wrapping(db),
                    new java.util.concurrent.atomic.AtomicBoolean(false), true);
            int run = FuguCookingPlugin.processPendingDeliveries(
                    player, failingVerify, resolver, handover, receipts, warnings::add,
                    row -> notifications.add(row.id()));
            assertEquals(0, run, "a progress readback mismatch must not complete the row");
            assertEquals(List.of("itemA"), sideEffects,
                    "the next item must not be handed over on a readback mismatch");
            assertTrue(db.operationJournal().isOperationUnknownRecorded(operationId),
                    "readback mismatch retains the operation UNKNOWN");
            assertEquals("JOURNAL_PROGRESS_FAILED",
                    db.operationJournal().readOperation(operationId).orElseThrow().reasonCode());
            assertEquals(1, db.listPendingDeliveries(player).size(), "row kept pending");
            assertTrue(notifications.isEmpty(), "no success notification on a readback mismatch");
            assertTrue(warnings.stream().anyMatch(w -> w.contains("reason=PROGRESS_READBACK_FAILED")),
                    warnings.toString());
            for (String w : warnings) {
                assertFalse(w.contains(rowId), w);
                assertFalse(w.contains(player.toString()), w);
            }
        }
    }

    @Test
    void b271_onlineHandoverThrowRecordsUnknownChildAndParent() throws Exception {
        // B-271 P2-5: a throwing online give/drop records UNKNOWN on the DELIVERY child
        // and the charge parent (never bare PROCESSING, never success) and logs only the
        // fixed reason code + exception type name.
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-online-handover.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            var journal = db.operationJournal();
            String parentOpId = UUID.randomUUID().toString();
            assertTrue(journal.beginOperation(parentOpId, "ONLINE_PURCHASE",
                    "cook-sink-custom_thing-" + nonce, "-",
                    player.toString(), "custom_thing", 100L, 1_700_002_200_000L));
            assertTrue(journal.markOperationProcessing(parentOpId));
            String childOpId = dev.fugu.cooking.db.CookingOperationJournal.stageOpId(parentOpId, "DELIVERY");
            assertTrue(journal.beginOperation(childOpId, parentOpId, "DELIVERY", "DELIVERY", "-", "-",
                    "cook-deliver-" + nonce, player.toString(), "custom_thing", 100L, 1_700_002_200_000L));
            assertTrue(journal.markOperationProcessing(childOpId));

            java.util.logging.Logger logger =
                    java.util.logging.Logger.getLogger("b271-online-handover-test");
            List<String> messages = new ArrayList<>();
            java.util.logging.Handler handler = new java.util.logging.Handler() {
                @Override
                public void publish(java.util.logging.LogRecord record) {
                    messages.add(record.getMessage());
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            boolean useParent = logger.getUseParentHandlers();
            logger.setUseParentHandlers(false);
            logger.addHandler(handler);
            boolean handedOver;
            try {
                handedOver = FuguCookingPlugin.handoverOnlinePurchaseOrUnknown(
                        () -> {
                            throw new IllegalStateException("handover-secret-" + nonce);
                        },
                        journal, childOpId, parentOpId, logger);
            } finally {
                logger.removeHandler(handler);
                logger.setUseParentHandlers(useParent);
                handler.close();
            }
            assertFalse(handedOver, "a throwing handover must not report success");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    journal.readOperation(childOpId).orElseThrow().status(),
                    "DELIVERY child retained UNKNOWN, not bare PROCESSING");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    journal.readOperation(parentOpId).orElseThrow().status(),
                    "charge parent retained UNKNOWN, not bare PROCESSING");
            assertFalse(messages.isEmpty(), "handover failure must log a fixed reason code");
            for (String message : messages) {
                assertFalse(message.contains("handover-secret"), message);
                assertFalse(message.contains(nonce.toString()), message);
                assertFalse(message.contains(player.toString()), message);
            }

            // Success path: no UNKNOWN recorded, both ops stay PROCESSING.
            String parent2 = UUID.randomUUID().toString();
            String child2 = dev.fugu.cooking.db.CookingOperationJournal.stageOpId(parent2, "DELIVERY");
            assertTrue(journal.beginOperation(parent2, "ONLINE_PURCHASE",
                    "cook-sink-custom_thing-" + UUID.randomUUID(), "-",
                    player.toString(), "custom_thing", 100L, 1_700_002_200_001L));
            assertTrue(journal.markOperationProcessing(parent2));
            assertTrue(journal.beginOperation(child2, parent2, "DELIVERY", "DELIVERY", "-", "-",
                    "cook-deliver-" + UUID.randomUUID(), player.toString(), "custom_thing", 100L,
                    1_700_002_200_001L));
            assertTrue(journal.markOperationProcessing(child2));
            assertTrue(FuguCookingPlugin.handoverOnlinePurchaseOrUnknown(
                    () -> {
                    }, journal, child2, parent2, logger));
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.PROCESSING,
                    journal.readOperation(child2).orElseThrow().status());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.PROCESSING,
                    journal.readOperation(parent2).orElseThrow().status());
        }
    }

    @Test
    void b271_deliveryResolverFailureLogCarriesNoIdentifiers() throws Exception {
        // B-271 §8.1(9): engine warnings carry fixed reason codes + exception type names
        // only — no delivery id, player UUID, item id, or exception message.
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("b271-resolver-log.db");
        String rowId = "b271-resolver-secret-row";
        List<String> warnings = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    rowId, player.toString(), "custom", "secretItem", 1, 0L, 1_700_002_300_000L, 0));
            int run = FuguCookingPlugin.processPendingDeliveries(
                    player, FuguCookingPlugin.DeliveryStore.wrapping(db),
                    row -> {
                        throw new IllegalStateException("SECRET-RESOLVE-" + rowId + "-" + player);
                    },
                    (String item) -> {
                    }, warnings::add);
            assertEquals(0, run);
            assertFalse(warnings.isEmpty(), "resolver failure must warn with a fixed reason code");
            for (String w : warnings) {
                assertFalse(w.contains("SECRET"), w);
                assertFalse(w.contains(rowId), w);
                assertFalse(w.contains(player.toString()), w);
                assertFalse(w.contains("secretItem"), w);
            }
            assertTrue(warnings.stream().anyMatch(w -> w.contains("reason=RESOLVE_FAILED")),
                    warnings.toString());
            assertEquals(1, db.listPendingDeliveries(player).size(), "row kept for retry");
        }
    }

    @Test
    void b271_laneBSourcesCarryNoIdentifierLogs() throws Exception {
        // B-271 §8.1(9) source guard for the Lane-B files changed for P0 preservation:
        // no log/exception message may be built from keys, UUIDs, delivery ids,
        // exception messages, or journal paths. (Pre-existing untouched logs in other
        // files are out of scope for this guard, per the patrol assignment.)
        Path base = Path.of("src/main/java/dev/fugu/cooking");
        if (!Files.exists(base)) {
            base = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking");
        }
        assumeTrue(Files.exists(base), "cooking sources not on disk (test working dir differs)");
        List<String> files = List.of(
                "economy/CookingEconomy.java",
                "ai/AiRecipeService.java",
                "db/DurabilityJournal.java",
                "db/CookingDatabase.java",
                "db/CookingOperationJournal.java",
                "FuguCookingPlugin.java");
        List<String> forbidden = List.of(
                "getMessage()", "chargeKey=", "refundKey=", "idempotencyKey=", "playerUuid=", "delivery=");
        for (String rel : files) {
            String text = Files.readString(base.resolve(rel));
            for (String marker : forbidden) {
                assertFalse(text.contains(marker), rel + " must not contain log marker: " + marker);
            }
        }
        String journal = Files.readString(base.resolve("db/DurabilityJournal.java"));
        assertFalse(journal.contains("+ journalPath"),
                "DurabilityJournal logs must not carry the journal path");
        assertFalse(journal.contains("this.journalPath +"),
                "DurabilityJournal logs must not carry the journal path");
        String database = Files.readString(base.resolve("db/CookingDatabase.java"));
        assertFalse(database.contains("durabilityJournal.journalPath()"),
                "CookingDatabase logs must not carry the journal path");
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

    /**
     * B-271 delivery decorator: delegate everything (including the §8.3 operation methods)
     * but fail the FIRST {@code appendDeliveryProgress} with a genuine fsync-style exception,
     * modeling a journal write failure immediately after a successful handover.
     */
    private static final class ProgressFailOnceStore implements FuguCookingPlugin.DeliveryStore {
        private final FuguCookingPlugin.DeliveryStore delegate;
        private boolean failNextProgress = true;

        ProgressFailOnceStore(FuguCookingPlugin.DeliveryStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<CookingDatabase.PendingDeliveryRow> listPendingDeliveries(UUID playerUuid)
                throws SQLException {
            return delegate.listPendingDeliveries(playerUuid);
        }

        @Override
        public boolean deletePendingDelivery(String deliveryId) throws SQLException {
            return delegate.deletePendingDelivery(deliveryId);
        }

        @Override
        public boolean updatePendingDeliveryProgress(String deliveryId, int deliveredCount)
                throws SQLException {
            return delegate.updatePendingDeliveryProgress(deliveryId, deliveredCount);
        }

        @Override
        public void appendDeliveryProgress(String deliveryId, int deliveredCount) {
            if (failNextProgress) {
                failNextProgress = false;
                throw new IllegalStateException(
                        "durability journal appendDeliveryProgress disk fsync failed delivery=" + deliveryId);
            }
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

        @Override
        public boolean isDurabilityJournalIncomplete() {
            return delegate.isDurabilityJournalIncomplete();
        }

        @Override
        public String beginDeliveryOperation(CookingDatabase.PendingDeliveryRow row) {
            return delegate.beginDeliveryOperation(row);
        }

        @Override
        public boolean markDeliveryProcessing(String operationId) {
            return delegate.markDeliveryProcessing(operationId);
        }

        @Override
        public boolean markDeliveryConfirmed(String operationId) {
            return delegate.markDeliveryConfirmed(operationId);
        }

        @Override
        public boolean markDeliveryUnknown(String operationId, String reasonCode) {
            return delegate.markDeliveryUnknown(operationId, reasonCode);
        }

        @Override
        public boolean isDeliveryOperationUnknown(String operationId) {
            return delegate.isDeliveryOperationUnknown(operationId);
        }
    }

    /**
     * B-271 P2-1/P2-5 delivery decorator: delegates everything to the real store, but the
     * lifecycle gate can be closed externally (simulating generation/shutdown/ops
     * degradation mid-run) and the on-disk progress verification can be forced to fail
     * (simulating a readback mismatch) while all other operations hit the real journals.
     */
    private static final class GateAndVerifyStore implements FuguCookingPlugin.DeliveryStore {
        private final FuguCookingPlugin.DeliveryStore delegate;
        private final java.util.concurrent.atomic.AtomicBoolean gateClosed;
        private final boolean failProgressVerify;

        GateAndVerifyStore(FuguCookingPlugin.DeliveryStore delegate,
                java.util.concurrent.atomic.AtomicBoolean gateClosed, boolean failProgressVerify) {
            this.delegate = delegate;
            this.gateClosed = gateClosed;
            this.failProgressVerify = failProgressVerify;
        }

        @Override
        public List<CookingDatabase.PendingDeliveryRow> listPendingDeliveries(UUID playerUuid)
                throws SQLException {
            return delegate.listPendingDeliveries(playerUuid);
        }

        @Override
        public boolean deletePendingDelivery(String deliveryId) throws SQLException {
            return delegate.deletePendingDelivery(deliveryId);
        }

        @Override
        public boolean updatePendingDeliveryProgress(String deliveryId, int deliveredCount)
                throws SQLException {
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

        @Override
        public boolean isDurabilityJournalIncomplete() {
            return (gateClosed != null && gateClosed.get()) || delegate.isDurabilityJournalIncomplete();
        }

        @Override
        public String beginDeliveryOperation(CookingDatabase.PendingDeliveryRow row) {
            return delegate.beginDeliveryOperation(row);
        }

        @Override
        public boolean markDeliveryProcessing(String operationId) {
            return delegate.markDeliveryProcessing(operationId);
        }

        @Override
        public boolean markDeliveryConfirmed(String operationId) {
            return delegate.markDeliveryConfirmed(operationId);
        }

        @Override
        public boolean markDeliveryUnknown(String operationId, String reasonCode) {
            return delegate.markDeliveryUnknown(operationId, reasonCode);
        }

        @Override
        public boolean isDeliveryOperationUnknown(String operationId) {
            return delegate.isDeliveryOperationUnknown(operationId);
        }

        @Override
        public boolean verifyDeliveryProgressOnDisk(String deliveryId, int deliveredCount) {
            return !failProgressVerify && delegate.verifyDeliveryProgressOnDisk(deliveryId, deliveredCount);
        }

        @Override
        public boolean verifyDeliveryCompletedOnDisk(String deliveryId) {
            return delegate.verifyDeliveryCompletedOnDisk(deliveryId);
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

    // ---- B-271 Dot監査 e0986325: dependent-operation-only startup gate ----

    @Test
    void b271_startupGateHoldsDependentOperationsButStillPublishesNormalCooking() throws Exception {
        // Healthy generation: dependent operations run, startup retry fires.
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-gate-healthy.db"))) {
            assertFalse(db.isOperationLifecycleBlocked());
            assertFalse(FuguCookingPlugin.isStartupPublicationBlocked(db));
            assertFalse(FuguCookingPlugin.isDependentOperationBlocked(db));
            assertTrue(FuguCookingPlugin.shouldPublishNormalCooking(db));
            assertTrue(FuguCookingPlugin.shouldRetryPendingRefundsOnEnable(db),
                    "healthy startup fires the retained-first pending-refund retry");
        }
        // Blocked generation (Dot監査 e0986325 user judgement): journal-dependent
        // operations are held and the startup retry is skipped, but normal cooking
        // publication is NOT stopped — onEnable must not early-return, so commands,
        // listeners, services and managers still publish.
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-gate-blocked.db"))) {
            db.operationJournal().degradeWithReason("test-lifecycle-blocked");
            assertTrue(db.operationJournal().isDegraded());
            assertTrue(db.isOperationLifecycleBlocked());
            assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db),
                    "compat helper keeps the blocked verdict");
            assertTrue(FuguCookingPlugin.isDependentOperationBlocked(db),
                    "journal-dependent operations are held while blocked");
            assertTrue(FuguCookingPlugin.shouldPublishNormalCooking(db),
                    "normal cooking features still publish while blocked (no whole-plugin stop)");
            assertFalse(FuguCookingPlugin.shouldRetryPendingRefundsOnEnable(db),
                    "startup pending-refund retry must not fire while blocked");
        }
        // Null database: dependent operations fail closed; retry never fires.
        assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(null));
        assertTrue(FuguCookingPlugin.isDependentOperationBlocked(null));
        assertFalse(FuguCookingPlugin.shouldRetryPendingRefundsOnEnable(null));
        assertFalse(FuguCookingPlugin.shouldPublishNormalCooking(null),
                "no database means enable already aborted in the constructor path");
    }

    @Test
    void b271_onEnableDoesNotEarlyReturnWhenLifecycleBlocked() throws Exception {
        // Source pin (headless onEnable cannot run without Bukkit): between the fixed
        // STARTUP_LIFECYCLE_BLOCKED log and the first normal-cooking publication
        // (resource pack service) there must be no return, and the startup retry must
        // be guarded by shouldRetryPendingRefundsOnEnable. Root cause note
        // (Dot監査 e0986325): the old gate returned from onEnable, stopping commands,
        // listeners, services and delivery publication along with dependent ops.
        Path pluginSource = Path.of("src/main/java/dev/fugu/cooking/FuguCookingPlugin.java");
        if (!Files.exists(pluginSource)) {
            pluginSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/FuguCookingPlugin.java");
        }
        assumeTrue(Files.exists(pluginSource),
                "FuguCookingPlugin source not on disk (test working dir differs)");
        String source = Files.readString(pluginSource, StandardCharsets.UTF_8);
        int gateLog = source.indexOf("reason=STARTUP_LIFECYCLE_BLOCKED");
        int publication = source.indexOf("resourcePackService = new CookingResourcePackService");
        assertTrue(gateLog >= 0 && publication > gateLog, "blocked log precedes normal publication");
        String between = source.substring(gateLog, publication);
        assertFalse(between.contains("return;"),
                "blocked startup must fall through to normal publication, never early-return");
        assertFalse(source.contains("no retry, delivery, periodic or user operation started"),
                "old whole-publication-stop log must stay removed");
        assertTrue(source.contains("if (economy != null && shouldRetryPendingRefundsOnEnable(database))"),
                "startup refund retry is suppressed while dependent operations are blocked");
        assertTrue(source.contains("dependent operations held; normal cooking published"));
    }

    // ---- B-271 Dot監査 c2181385: feast maintenance held while lifecycle blocked ----

    @Test
    void b271_feastMaintenanceBlockedMatchesLifecycleGate() throws Exception {
        // Headless pin for FeastDisplayManager.isMaintenanceBlocked: healthy DB passes,
        // degraded (blocked) DB is held, and a null database fails closed.
        assertTrue(FeastDisplayManager.isMaintenanceBlocked(null),
                "null database must fail closed");
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-healthy.db"))) {
            assertFalse(db.isOperationLifecycleBlocked());
            assertFalse(FeastDisplayManager.isMaintenanceBlocked(db),
                    "healthy generation must not block feast maintenance");
        }
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-blocked.db"))) {
            db.operationJournal().degradeWithReason("test-blocked");
            assertTrue(db.isOperationLifecycleBlocked());
            assertTrue(FeastDisplayManager.isMaintenanceBlocked(db),
                    "blocked generation must hold feast maintenance");
        }
    }

    @Test
    void b271_feastManagerGuardsPrecedeWorldAndDbSideEffects() throws Exception {
        // Source pin (headless Bukkit execution is impractical): in every change path of
        // FeastDisplayManager the isLifecycleBlocked() guard must precede the world/DB
        // side effect it protects — startup uses the fixed FEAST_MAINTENANCE_BLOCKED log
        // and skips cleanup/delete/sync/periodic entirely, tick re-checks per row, and
        // CookingDatabase.deleteFeast refuses before preparing its DELETE.
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        assertTrue(source.contains("public static boolean isMaintenanceBlocked(CookingDatabase database)"));
        assertTrue(source.contains("return database == null || database.isOperationLifecycleBlocked();"));
        assertTrue(source.contains(
                "b271-feast reason=FEAST_MAINTENANCE_BLOCKED startup cleanup/sync/periodic skipped"));
        // B-271 (受付244d64ef): feast mutations are staged over the operation journal
        // (parent + DB child + HANDOFF child) and unresolved FEAST_* ops hold their feast.
        assertTrue(source.contains("public static FeastStageOutcome executeStagedOperation("));
        assertTrue(source.contains("public static Set<String> collectHeldFeastIds("));
        assertTrue(source.contains("b271-feast reason=FEAST_HELD"));
        assertTrue(source.contains("b271-feast reason=FEAST_PARTIAL_UNKNOWN"));
        assertTrue(source.contains("synchronized (ops)"));
        // B-271 P2/P3: held collection reports failure (fail closed, never an
        // empty set), onEntitiesLoad skips held feast entities, and no handoff
        // executed under synchronized(ops) may call the database.
        assertTrue(source.contains("private boolean refreshHeldFeasts()"));
        assertTrue(source.contains(
                "b271-feast reason=FEAST_HELD_COLLECT_FAILED startup cleanup/sync/periodic skipped"));
        assertTrue(source.contains("isFeastHeld(optId.get())"));
        int applyEatHandoff = source.indexOf("private void applyEatHandoff(");
        int reclaimMethod = source.indexOf("public boolean reclaimFeast(Player player");
        assertTrue(applyEatHandoff >= 0 && reclaimMethod > applyEatHandoff,
                "applyEatHandoff/reclaimFeast source segments must exist");
        String eatHandoffBody = source.substring(applyEatHandoff, reclaimMethod);
        assertFalse(eatHandoffBody.contains("database."),
                "eat handoff under synchronized(ops) must not call the database");
        assertFalse(eatHandoffBody.contains("recordFeastHospitality"),
                "hospitality DB write must move out of the eat handoff");
        assertFalse(eatHandoffBody.contains("reconstructDishMeta"),
                "dish meta must be pre-resolved before the eat handoff");
        int eatMethod = source.indexOf("public boolean eatServing(Player player");
        int eatStaged = source.indexOf("executeStagedOperation(", eatMethod);
        int eatMetaResolve = source.indexOf("reconstructDishMeta(row)", eatMethod);
        int eatHospitality = source.indexOf("recordFeastHospitality(row", eatMethod);
        assertTrue(eatMethod >= 0 && eatMetaResolve >= 0 && eatMetaResolve < eatStaged,
                "eat dish meta must be resolved before the staged operation");
        assertTrue(eatHospitality > eatStaged,
                "hospitality record must run after the staged operation confirms");
        int reclaimStaged = source.indexOf("executeStagedOperation(", reclaimMethod);
        int reclaimResolve = source.indexOf("reconstructDishItem(row)", reclaimMethod);
        assertTrue(reclaimResolve >= 0 && reclaimResolve < reclaimStaged,
                "reclaimed dish item must be rebuilt before the staged operation");

        assertFeastLifecycleGuardBefore(source, "public void start()", "cleanupOrphanEntitiesInLoadedWorlds();");
        assertFeastLifecycleGuardBefore(source, "public void start()", "database.deleteFeast(row.id())");
        assertFeastLifecycleGuardBefore(source, "public void start()", "syncLoadedFeast(world, row)");
        assertFeastLifecycleGuardBefore(source, "public void start()", "runTaskTimer");
        assertFeastLifecycleGuardBefore(source, "public void stop()", "removeEntityByUuid(visuals.itemDisplayUuid)");
        assertFeastLifecycleGuardBefore(source, "public void stop()", "cleanupOrphanEntitiesInLoadedWorlds();");
        assertFeastLifecycleGuardBefore(source, "public boolean placeFeast(Player player", "database.tryInsertFeast(row)");
        assertFeastLifecycleGuardBefore(source, "public boolean placeFeast(Player player", "spawnVisuals(world, row)");
        assertFeastLifecycleGuardBefore(source, "public boolean eatServing(Player player", "database.tryUpdateFeastServings");
        assertFeastLifecycleGuardBefore(source, "public boolean eatServing(Player player", "database.deleteFeast(feastId)");
        assertFeastLifecycleGuardBefore(source, "public boolean reclaimFeast(Player player", "database.deleteFeast(feastId)");
        assertFeastLifecycleGuardBefore(source, "public int clearAllFeasts()", "database.deleteFeast(row.id())");
        assertFeastLifecycleGuardBefore(source, "public int clearAllFeasts()", "cleanupOrphanEntitiesInLoadedWorlds();");
        assertFeastLifecycleGuardBefore(source, "public void onEntitiesLoad(EntitiesLoadEvent event)", "entity.remove()");
        assertFeastLifecycleGuardBefore(source, "public void onEntitiesLoad(EntitiesLoadEvent event)", "syncLoadedFeast(world, row)");
        assertFeastLifecycleGuardBefore(source, "private void tickAmbientEffects()", "spawnParticle");
        assertFeastLifecycleGuardBefore(source, "public int clearVisualIdOnPlacedFeasts(String visualKey)", "database.updatePlacedFeastVisualId");

        Path dbSource = Path.of("src/main/java/dev/fugu/cooking/db/CookingDatabase.java");
        if (!Files.exists(dbSource)) {
            dbSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/db/CookingDatabase.java");
        }
        assumeTrue(Files.exists(dbSource), "CookingDatabase source not on disk (test working dir differs)");
        String dbText = Files.readString(dbSource, StandardCharsets.UTF_8);
        int deleteFeast = dbText.indexOf("public synchronized boolean deleteFeast(String id)");
        int guard = dbText.indexOf("isOperationLifecycleBlocked()", deleteFeast);
        int delete = dbText.indexOf("DELETE FROM placed_feasts", deleteFeast);
        assertTrue(deleteFeast >= 0 && guard > deleteFeast && delete > guard,
                "deleteFeast lifecycle guard must precede the DELETE statement");
        assertTrue(dbText.contains("b271-cooking-db reason=FEAST_DELETE_REFUSED_BLOCKED"));
        // B-271 (受付244d64ef): tryUpdateFeastServings refuses before its UPDATE while blocked.
        int tryUpdate = dbText.indexOf("public synchronized boolean tryUpdateFeastServings");
        int updGuard = dbText.indexOf("isOperationLifecycleBlocked()", tryUpdate);
        int updSql = dbText.indexOf("UPDATE placed_feasts SET servings_left", tryUpdate);
        assertTrue(tryUpdate >= 0 && updGuard > tryUpdate && updSql > updGuard,
                "tryUpdateFeastServings lifecycle guard must precede the UPDATE statement");
        assertTrue(dbText.contains("b271-cooking-db reason=FEAST_UPDATE_REFUSED_BLOCKED"));
    }

    // ---- B-271 受付244d64ef: feast operations staged over the operation journal ----

    private static CookingDatabase.PlacedFeastRow feastRow(
            String id, UUID owner, int servingsLeft, int maxServings, long now) {
        return new CookingDatabase.PlacedFeastRow(
                id, "world", 10, 65, -20, 90.0f, owner.toString(), "Chef",
                "fugu_nabe_party", "ふぐ鍋パーティー", 3, servingsLeft, maxServings,
                "feast_fugu_nabe_party_full", "", "OVERWORLD",
                "", List.of(), now, List.of(), false, false, "");
    }

    private static CookingDatabase.PlacedFeastRow copyFeastRow(
            CookingDatabase.PlacedFeastRow row, String id, int servingsLeft, List<String> eaters) {
        return new CookingDatabase.PlacedFeastRow(
                id, row.world(), row.x(), row.y(), row.z(), row.yaw(),
                row.ownerUuid(), row.ownerName(), row.dishId(), row.displayName(),
                row.stars(), servingsLeft, row.maxServings(), row.vesselKey(),
                row.fishCredit(), row.fishHabitat(), row.aiComboHash(), eaters,
                row.placedAtMs(), row.buffs(), row.satiety(), row.bizarre(),
                row.aiComment(), row.visualId());
    }

    private static List<CookingOperationJournal.OperationRecord> opsByKind(
            CookingDatabase db, String kind, String feastId) {
        return db.operationJournal().readOperations().stream()
                .filter(r -> kind.equals(r.kind()) && feastId.equals(r.fixedKey()))
                .toList();
    }

    @Test
    void b271_feastStagedEatConfirmsParentDbAndHandoffInBothBranches() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_004_000_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-staged.db"))) {
            // Remaining-servings branch: durable update, then handoff.
            db.insertFeast(feastRow("feast-eat-rest", owner, 3, 6, now));
            AtomicInteger handoffs = new AtomicInteger();
            FeastDisplayManager.FeastStageOutcome rest = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-eat-rest", eater.toString(), "serving", now,
                    () -> true,
                    () -> db.tryUpdateFeastServings("feast-eat-rest", 2, List.of(eater.toString())),
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.CONFIRMED, rest);
            assertEquals(1, handoffs.get(), "handoff runs exactly once after the durable stage");
            assertEquals(2, db.findFeast("feast-eat-rest").orElseThrow().servingsLeft());
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "a fully confirmed eat never holds the feast");
            List<CookingOperationJournal.OperationRecord> restOps = opsByKind(db, "FEAST_EAT", "feast-eat-rest");
            assertEquals(3, restOps.size(), "parent + DB child + HANDOFF child");
            assertTrue(restOps.stream().allMatch(r ->
                    r.status() == CookingOperationJournal.OperationStatus.CONFIRMED));

            // Last-serving branch: durable delete, then handoff.
            db.insertFeast(feastRow("feast-eat-last", owner, 1, 6, now));
            FeastDisplayManager.FeastStageOutcome last = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-eat-last", eater.toString(), "serving", now,
                    () -> true,
                    () -> db.deleteFeast("feast-eat-last"),
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.CONFIRMED, last);
            assertEquals(2, handoffs.get());
            assertTrue(db.findFeast("feast-eat-last").isEmpty(), "last serving deletes the durable row");
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty());
        }
    }

    @Test
    void b271_feastStagedDbFailureDeniesWithoutHandoff() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_004_100_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-db-fail.db"))) {
            db.insertFeast(feastRow("feast-deny", owner, 3, 6, now));
            AtomicInteger handoffs = new AtomicInteger();

            // DB answers false (missing row): DENIED, no handoff, nothing held.
            FeastDisplayManager.FeastStageOutcome missing = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-absent", eater.toString(), "serving", now,
                    () -> true,
                    () -> db.tryUpdateFeastServings("feast-absent", 2, List.of()),
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, missing);
            assertEquals(0, handoffs.get(), "a refused durable stage must never hand off");

            // 受付2e7a8185 P1: a DB stage that throws SQLException after the DB was
            // called is NOT a proven non-application, so it is UNKNOWN/held (see
            // b271_feastStagedDbSqlExceptionStaysUnknownHeldAcrossRestart), never
            // DENIED. Only the explicit applied == false above is DENIED.
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "DENIED-only feasts are not held");

            // Lifecycle already blocked at entry: DENIED before any journal line.
            int opCount = db.operationJournal().readOperations().size();
            FeastDisplayManager.FeastStageOutcome blocked = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-deny", eater.toString(), "serving", now,
                    () -> false,
                    () -> db.tryUpdateFeastServings("feast-deny", 2, List.of()),
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, blocked);
            assertEquals(opCount, db.operationJournal().readOperations().size(),
                    "entry refusal persists no operation lines");
            assertEquals(0, handoffs.get());
        }
    }

    @Test
    void b271_feastStagedDbSqlExceptionStaysUnknownHeldAcrossRestart() throws Exception {
        // 受付2e7a8185 P1: an SQLException from the DB stage does not prove the
        // write was not applied, so child/parent must stay UNKNOWN (held) with
        // zero handoffs — unlike the explicit applied == false DENIED case.
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_004_150_000L;
        Path dbPath = temp.resolve("b271-feast-sql-unknown.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow("feast-sql-throw", owner, 3, 6, now));
            db.insertFeast(feastRow("feast-sql-applied", owner, 3, 6, now));
            AtomicInteger handoffs = new AtomicInteger();

            // DB stage throws before writing: UNKNOWN, no handoff.
            FeastDisplayManager.FeastStageOutcome thrown = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-sql-throw", eater.toString(), "serving", now,
                    () -> true,
                    () -> { throw new SQLException("injected db failure"); },
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, thrown,
                    "SQLException after calling the DB must never be DENIED (non-application is unproven)");
            assertEquals(0, handoffs.get(), "DB-stage exception must never hand off");
            assertEquals(3, db.findFeast("feast-sql-throw").orElseThrow().servingsLeft());

            // DB stage writes, then throws: still UNKNOWN — the applied write is
            // one-sided evidence and is never auto-rolled-back or re-granted.
            FeastDisplayManager.FeastStageOutcome appliedThenThrown = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-sql-applied", eater.toString(), "serving", now,
                    () -> true,
                    () -> {
                        db.tryUpdateFeastServings("feast-sql-applied", 2, List.of(eater.toString()));
                        throw new SQLException("injected post-write failure");
                    },
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, appliedThenThrown);
            assertEquals(0, handoffs.get());
            assertEquals(2, db.findFeast("feast-sql-applied").orElseThrow().servingsLeft(),
                    "the one-sided durable write stays applied, never rolled back");

            for (String feastId : List.of("feast-sql-throw", "feast-sql-applied")) {
                List<CookingOperationJournal.OperationRecord> ops = opsByKind(db, "FEAST_EAT", feastId);
                assertEquals(2, ops.size(), feastId + ": parent + DB child only (no handoff child)");
                for (CookingOperationJournal.OperationRecord op : ops) {
                    assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, op.status(), feastId);
                    assertEquals("DB".equals(op.stage()) ? "FEAST_DB_UNKNOWN" : "FEAST_PARTIAL_DB_ONLY",
                            op.reasonCode(), feastId + " stage=" + op.stage());
                }
            }
            assertEquals(Set.of("feast-sql-throw", "feast-sql-applied"),
                    FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()),
                    "both SQLException feasts are held in-session");
        }
        // Restart: both stay UNKNOWN-held; nothing is re-executed, repaired or re-granted.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertEquals(Set.of("feast-sql-throw", "feast-sql-applied"),
                    FeastDisplayManager.collectHeldFeastIds(reopened.operationJournal().readOperations()),
                    "unresolved FEAST_* operations hold their feasts across restart");
            assertEquals(3, reopened.findFeast("feast-sql-throw").orElseThrow().servingsLeft());
            assertEquals(2, reopened.findFeast("feast-sql-applied").orElseThrow().servingsLeft(),
                    "no automatic repair rewrites the one-sided durable stage");
        }
    }

    @Test
    void b271_feastStagedPartialDbOnlyStaysUnknownHeldAndSurvivesRestart() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_004_200_000L;
        Path dbPath = temp.resolve("b271-feast-partial.db");
        // Case A: lifecycle blocks after the durable stage landed, before handoff.
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow("feast-partial-block", owner, 3, 6, now));
            db.insertFeast(feastRow("feast-partial-throw", owner, 3, 6, now));
            AtomicBoolean current = new AtomicBoolean(true);
            AtomicInteger handoffs = new AtomicInteger();
            FeastDisplayManager.FeastStageOutcome blockedAfterDb = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-partial-block", eater.toString(), "serving", now,
                    current::get,
                    () -> {
                        boolean applied = db.tryUpdateFeastServings(
                                "feast-partial-block", 2, List.of(eater.toString()));
                        current.set(false); // lifecycle expires after the durable write
                        return applied;
                    },
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, blockedAfterDb);
            assertEquals(0, handoffs.get(), "expired lifecycle must suppress the handoff entirely");
            assertEquals(2, db.findFeast("feast-partial-block").orElseThrow().servingsLeft(),
                    "the durable stage stays applied (one-sided), never rolled back");

            // Case B: handoff itself fails after the durable stage landed.
            FeastDisplayManager.FeastStageOutcome handoffFailed = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-partial-throw", eater.toString(), "serving", now,
                    () -> true,
                    () -> db.deleteFeast("feast-partial-throw"),
                    () -> { throw new IllegalStateException("injected handoff failure"); });
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, handoffFailed);
            assertTrue(db.findFeast("feast-partial-throw").isEmpty(),
                    "durable delete stays applied; nothing is auto re-granted");
            Set<String> held = FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations());
            assertEquals(Set.of("feast-partial-block", "feast-partial-throw"), held,
                    "both one-sided feasts are held in-session");
        }
        // Restart: a fresh journal load still holds both feasts; nothing is re-executed.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            Set<String> held = FeastDisplayManager.collectHeldFeastIds(reopened.operationJournal().readOperations());
            assertEquals(Set.of("feast-partial-block", "feast-partial-throw"), held,
                    "unresolved FEAST_* operations hold their feasts across restart");
            assertEquals(2, reopened.findFeast("feast-partial-block").orElseThrow().servingsLeft(),
                    "no automatic repair rewrites the one-sided durable stage");
        }
    }

    @Test
    void b271_feastStagedRuntimeDbAndChildConfirmFailuresStayUnknownHeldAcrossRestart() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_004_250_000L;
        Path dbPath = temp.resolve("b271-feast-unknown-variants.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow("feast-db-runtime", owner, 3, 6, now));
            db.insertFeast(feastRow("feast-child-confirm", owner, 3, 6, now));
            AtomicInteger handoffs = new AtomicInteger();

            // DB stage throws RuntimeException: UNKNOWN, no handoff, row untouched.
            FeastDisplayManager.FeastStageOutcome runtime = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-db-runtime", eater.toString(), "serving", now,
                    () -> true,
                    () -> { throw new IllegalStateException("injected db runtime failure"); },
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, runtime);
            assertEquals(0, handoffs.get(), "runtime DB failure must never hand off");
            assertEquals(3, db.findFeast("feast-db-runtime").orElseThrow().servingsLeft(),
                    "a runtime failure before the write applies nothing");

            // DB-child confirm failure: the durable write landed, then the journal
            // degrades before the child confirm, so the parent stays UNKNOWN and
            // nothing hands off (the one-sided write is never rolled back).
            FeastDisplayManager.FeastStageOutcome childConfirm = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-child-confirm", eater.toString(), "serving", now,
                    () -> true,
                    () -> {
                        boolean applied = db.tryUpdateFeastServings(
                                "feast-child-confirm", 2, List.of(eater.toString()));
                        db.operationJournal().degradeWithReason("test-child-confirm-failed");
                        return applied;
                    },
                    () -> handoffs.incrementAndGet());
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, childConfirm);
            assertEquals(0, handoffs.get(), "child-confirm failure must suppress the handoff");
            assertEquals(2, db.findFeast("feast-child-confirm").orElseThrow().servingsLeft(),
                    "the one-sided durable write stays applied, never rolled back");

            Set<String> held = FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations());
            assertEquals(Set.of("feast-db-runtime", "feast-child-confirm"), held,
                    "both unresolved feasts are held in-session");
        }
        // Restart: both feasts stay UNKNOWN-held; nothing is re-executed or repaired.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            Set<String> held = FeastDisplayManager.collectHeldFeastIds(reopened.operationJournal().readOperations());
            assertEquals(Set.of("feast-db-runtime", "feast-child-confirm"), held,
                    "unresolved FEAST_* operations hold their feasts across restart");
            assertEquals(3, reopened.findFeast("feast-db-runtime").orElseThrow().servingsLeft());
            assertEquals(2, reopened.findFeast("feast-child-confirm").orElseThrow().servingsLeft(),
                    "no automatic repair rewrites the one-sided durable stage");
        }
    }

    @Test
    void b271_feastHeldFeastsRefusedByManagerAndKeptAtStartup() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_004_300_000L;
        Path dbPath = temp.resolve("b271-feast-held-startup.db");
        String heldExpired = UUID.randomUUID().toString();
        String heldLive = UUID.randomUUID().toString();
        String freeExpired = UUID.randomUUID().toString();
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow(heldExpired, owner, 0, 6, now));
            db.insertFeast(feastRow(heldLive, owner, 2, 6, now));
            db.insertFeast(feastRow(freeExpired, owner, 0, 6, now));
            // Simulate crashed FEAST_EAT operations (durable PROCESSING, never resolved).
            CookingOperationJournal ops = db.operationJournal();
            for (String feastId : List.of(heldExpired, heldLive)) {
                String opId = UUID.randomUUID().toString();
                assertTrue(ops.beginOperation(opId, "-", "FEAST_EAT", "FEAST_EAT", "-", "-", feastId,
                        eater.toString(), "serving", 0L, now));
                assertTrue(ops.markOperationProcessing(opId));
            }
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            // Headless: never initialize CookingBuffManager (PotionEffectType clinit
            // needs a registry); the production 4-arg ctor still requires it.
            FeastDisplayManager manager = FeastDisplayManager.withoutBuffManagerForHeadlessTest(
                    stubPlugin(), CookingConfig.defaults(), reopened);
            manager.start();
            assertTrue(reopened.findFeast(heldExpired).isPresent(),
                    "startup must not expired-delete a held feast");
            assertTrue(reopened.findFeast(heldLive).isPresent());
            assertTrue(reopened.findFeast(freeExpired).isEmpty(),
                    "non-held expired rows keep the existing startup cleanup");
            assertTrue(manager.findFeast(heldLive).isPresent(), "held row loads for position ownership");
            Player player = stubPlayer(eater, false, false);
            assertFalse(manager.eatServing(player, heldLive), "held feast refuses eat");
            assertFalse(manager.reclaimFeast(player, heldLive), "held feast refuses reclaim");
            assertEquals(2, reopened.findFeast(heldLive).orElseThrow().servingsLeft(),
                    "refused held operations never touch the durable row");
            assertEquals(0, manager.clearAllFeasts(),
                    "clearAll skips held feasts (the expired free row was already cleaned at startup)");
            assertTrue(reopened.findFeast(heldLive).isPresent(), "clearAll leaves held rows untouched");
        }
    }

    // ---- B-271 P2-3: feast recovery snapshot before destructive deletes ----

    @Test
    void p2_3_feastRecoverySnapshotEncodeDecodeRowAndItemBytesHeadless() {
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        CookingDatabase.PlacedFeastRow row = new CookingDatabase.PlacedFeastRow(
                "feast-p23-snap", "world", 10, 65, -20, 90.5f,
                owner.toString(), "Chef\tName\nX",
                "fugu_nabe_party", "ふぐ鍋\tパーティー\n最高", 3, 1, 6,
                "feast_fugu_nabe_party_full", "big-catch", "OVERWORLD",
                "ai:hash123", List.of(eater.toString()), 1_700_005_000_000L,
                List.of(new BuffSpec("SPEED", 1, 240, true), BuffSpec.satietyOnly(180)),
                true, false, "comment\twith\nnewline", "visual:abc");
        String itemB64 = Base64.getEncoder().encodeToString("dish-item-bytes".getBytes(StandardCharsets.UTF_8));
        // 受付2e7a8185 P1: the snapshot carries the expected post-image row too
        // (here the decremented row of a remaining-servings eat).
        CookingDatabase.PlacedFeastRow expectedAfter =
                copyFeastRow(row, row.id(), 0, List.of(eater.toString(), owner.toString()));
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                UUID.randomUUID().toString(), "FEAST_EAT", row.id(), eater.toString(),
                "serving", row, itemB64, null, expectedAfter, false);

        String encoded = FeastDisplayManager.encodeFeastRecoverySnapshot(snap);
        assertFalse(encoded.contains("\n"), "encoded snapshot must carry no raw newline in any field");
        assertFalse(encoded.contains("\r"), "encoded snapshot must carry no raw CR in any field");
        FeastDisplayManager.FeastRecoverySnapshot decoded =
                FeastDisplayManager.decodeFeastRecoverySnapshot(encoded).orElseThrow();
        assertEquals(snap, decoded, "full row + item bytes must round-trip exactly");
        assertEquals("Chef\tName\nX", decoded.row().ownerName(),
                "tab/newline inside values survive via Base64 fields");
        assertEquals(2, decoded.row().buffs().size());
        assertEquals("SPEED", decoded.row().buffs().get(0).effectType());
        assertTrue(decoded.row().buffs().get(0).satiety());
        assertEquals("", decoded.row().buffs().get(1).effectType());
        assertEquals(List.of(eater.toString()), decoded.row().eaters());
        assertEquals(expectedAfter, decoded.expectedRow(),
                "expected post-image row must round-trip (servings/eaters changed, rest verbatim)");
        assertFalse(decoded.expectedDeleted());
        assertEquals(itemB64, decoded.itemBase64());
        assertEquals(snap, FeastDisplayManager.decodeFeastRecoverySnapshot(
                FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap)).orElseThrow());

        // Headless row-only form: no item bytes, fixed unavailable reason.
        FeastDisplayManager.FeastRecoverySnapshot headless = FeastDisplayManager.snapshotOf(
                snap.parentOpId(), "FEAST_EAT", row.id(), eater.toString(), "serving", row, null);
        assertNull(headless.itemBase64());
        assertEquals("ITEM_UNAVAILABLE", headless.itemUnavailableReason());
        assertEquals(headless, FeastDisplayManager.decodeFeastRecoverySnapshot(
                FeastDisplayManager.encodeFeastRecoverySnapshot(headless)).orElseThrow(),
                "headless row-only snapshot must round-trip with its reason");

        // DELETED expected form (last-serving / reclaim / clear deletes).
        FeastDisplayManager.FeastRecoverySnapshot deleted = new FeastDisplayManager.FeastRecoverySnapshot(
                snap.parentOpId(), "FEAST_RECLAIM", row.id(), owner.toString(),
                "feast-item", row, itemB64, null, null, true);
        FeastDisplayManager.FeastRecoverySnapshot decodedDeleted =
                FeastDisplayManager.decodeFeastRecoverySnapshot(
                        FeastDisplayManager.encodeFeastRecoverySnapshot(deleted)).orElseThrow();
        assertEquals(deleted, decodedDeleted);
        assertTrue(decodedDeleted.expectedDeleted());
        assertNull(decodedDeleted.expectedRow());

        // Legacy 32-field lines (no expected-image suffix) still decode.
        assertEquals(32, FeastDisplayManager.encodeFeastRecoverySnapshot(headless).split("\t", -1).length);
        assertNull(headless.expectedRow());
        assertFalse(headless.expectedDeleted());

        // 受付2e7a8185 P3: a Base64 field holding invalid UTF-8 bytes is corruption
        // (strict REPORT decoding), so the whole snapshot reads as empty.
        String[] parts = encoded.split("\t", -1);
        parts[13] = Base64.getEncoder().encodeToString(new byte[] {(byte) 0xFF, (byte) 0xFE});
        assertTrue(FeastDisplayManager.decodeFeastRecoverySnapshot(String.join("\t", parts)).isEmpty(),
                "invalid UTF-8 inside a field must read as empty, never replacement characters");

        // Corruption reads as empty, never as a partial snapshot.
        assertTrue(FeastDisplayManager.decodeFeastRecoverySnapshot("garbage").isEmpty());
        assertTrue(FeastDisplayManager.decodeFeastRecoverySnapshot((String) null).isEmpty());
        assertTrue(FeastDisplayManager.decodeFeastRecoverySnapshot(new byte[0]).isEmpty());
        assertTrue(FeastDisplayManager.decodeFeastRecoverySnapshot(encoded + "\n").isEmpty(),
                "an embedded newline is corruption for the single-line form");
        assertTrue(FeastDisplayManager.decodeFeastRecoverySnapshot(
                encoded.substring(0, encoded.length() / 2)).isEmpty());
    }

    @Test
    void p2_3_feastSnapshotSavedBeforeLastEatAndReclaimDeletesAndSurvivesRestart() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long now = 1_700_005_100_000L;
        Path dbPath = temp.resolve("b271-feast-p23-snapshot.db");
        List<String> parentIds = new ArrayList<>();
        List<FeastDisplayManager.FeastRecoverySnapshot> expectedSnaps = new ArrayList<>();
        String[][] cases = {
                {"FEAST_EAT", "feast-p23-eat", "serving"},
                {"FEAST_RECLAIM", "feast-p23-reclaim", "feast-item"},
        };
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow("feast-p23-eat", owner, 1, 6, now));
            db.insertFeast(feastRow("feast-p23-reclaim", owner, 6, 6, now + 1));
            for (String[] c : cases) {
                String kind = c[0];
                String feastId = c[1];
                String itemKey = c[2];
                CookingDatabase.PlacedFeastRow rowBefore = db.findFeast(feastId).orElseThrow();
                String expectedItemB64 = Base64.getEncoder().encodeToString(
                        ("item-" + feastId).getBytes(StandardCharsets.UTF_8));
                java.util.concurrent.atomic.AtomicReference<String> parentRef =
                        new java.util.concurrent.atomic.AtomicReference<>();
                java.util.concurrent.atomic.AtomicBoolean existedAtDelete = new java.util.concurrent.atomic.AtomicBoolean();
                java.util.concurrent.atomic.AtomicReference<FeastDisplayManager.FeastRecoverySnapshot>
                        decodedAtDelete = new java.util.concurrent.atomic.AtomicReference<>();
                AtomicInteger handoffs = new AtomicInteger();
                FeastDisplayManager.FeastStageOutcome outcome = FeastDisplayManager.executeStagedOperation(
                        db.operationJournal(), kind, feastId, player.toString(), itemKey, now,
                        () -> true,
                        () -> {
                            Path snapPath = FeastDisplayManager.feastRecoverySnapshotPath(
                                    db.operationJournal(), parentRef.get());
                            existedAtDelete.set(snapPath != null && Files.exists(snapPath));
                            decodedAtDelete.set(snapPath == null ? null
                                    : FeastDisplayManager.readFeastRecoverySnapshot(snapPath).orElse(null));
                            return db.deleteFeast(feastId);
                        },
                        () -> handoffs.incrementAndGet(),
                        parentId -> {
                            parentRef.set(parentId);
                            return new FeastDisplayManager.FeastRecoverySnapshot(parentId, kind, feastId,
                                    player.toString(), itemKey, rowBefore, expectedItemB64, null, null, true);
                        },
                        FeastDisplayManager.DEFAULT_FEAST_SNAPSHOT_STORE);
                String parentId = parentRef.get();
                assertNotNull(parentId);
                FeastDisplayManager.FeastRecoverySnapshot expected =
                        new FeastDisplayManager.FeastRecoverySnapshot(parentId, kind, feastId,
                                player.toString(), itemKey, rowBefore, expectedItemB64, null, null, true);
                assertEquals(FeastDisplayManager.FeastStageOutcome.CONFIRMED, outcome, kind);
                assertEquals(1, handoffs.get(), kind + " handoff runs once after the delete");
                assertTrue(existedAtDelete.get(),
                        kind + ": snapshot file must exist before the destructive delete runs");
                assertEquals(expected, decodedAtDelete.get(),
                        kind + ": snapshot readable inside the DB stage must match the pre-delete row");
                assertTrue(db.findFeast(feastId).isEmpty(), kind + " row deleted after snapshot");
                CookingOperationJournal.OperationRecord parent = db.operationJournal().readOperations().stream()
                        .filter(r -> parentId.equals(r.opId()))
                        .findFirst().orElseThrow();
                assertEquals(itemKey + "+snapshot:" + parentId, parent.itemKey(),
                        "parent op carries the snapshot reference for manual reconciliation");
                assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED, parent.status());
                parentIds.add(parentId);
                expectedSnaps.add(expected);
            }
        }
        // Restart: snapshots are still readable and carry the full recovery data.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            for (int i = 0; i < cases.length; i++) {
                Path snapPath = FeastDisplayManager.feastRecoverySnapshotPath(
                        reopened.operationJournal(), parentIds.get(i));
                FeastDisplayManager.FeastRecoverySnapshot restored =
                        FeastDisplayManager.readFeastRecoverySnapshot(snapPath).orElseThrow();
                assertEquals(expectedSnaps.get(i), restored, "snapshot survives restart: " + cases[i][0]);
                assertEquals(cases[i][1], restored.row().id());
                assertTrue(restored.expectedDeleted(), "delete snapshots carry DELETED as expected post-image");
                assertNull(restored.expectedRow());
                assertEquals(owner.toString(), restored.row().ownerUuid());
                assertEquals("fugu_nabe_party", restored.row().dishId());
                assertNotNull(restored.itemBase64());
            }
        }
    }

    @Test
    void p2_3_feastSnapshotSaveFailureBlocksDeleteAndHandoffDenied() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long now = 1_700_005_200_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-p23-fail.db"))) {
            db.insertFeast(feastRow("feast-p23-false", owner, 1, 6, now));
            db.insertFeast(feastRow("feast-p23-throw", owner, 6, 6, now + 1));
            db.insertFeast(feastRow("feast-p23-provider", owner, 6, 6, now + 2));
            AtomicInteger handoffs = new AtomicInteger();

            // Store seam refuses: no delete, no handoff, parent DENIED.
            CookingDatabase.PlacedFeastRow falseRow = db.findFeast("feast-p23-false").orElseThrow();
            java.util.concurrent.atomic.AtomicReference<String> falseParent =
                    new java.util.concurrent.atomic.AtomicReference<>();
            FeastDisplayManager.FeastStageOutcome falseOutcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-p23-false", player.toString(), "serving", now,
                    () -> true,
                    () -> db.deleteFeast("feast-p23-false"),
                    () -> handoffs.incrementAndGet(),
                    parentId -> {
                        falseParent.set(parentId);
                        return new FeastDisplayManager.FeastRecoverySnapshot(parentId, "FEAST_EAT",
                                "feast-p23-false", player.toString(), "serving", falseRow, null, "ITEM_UNAVAILABLE", null, true);
                    },
                    (target, content) -> false);
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, falseOutcome);
            assertEquals(0, handoffs.get(), "snapshot failure must never hand off");
            assertEquals(1, db.findFeast("feast-p23-false").orElseThrow().servingsLeft(),
                    "snapshot failure must never delete the row");
            assertSnapshotDenied(db, falseParent.get(), "feast-p23-false");
            assertFalse(Files.exists(FeastDisplayManager.feastRecoverySnapshotPath(
                    db.operationJournal(), falseParent.get())));

            // Store seam throws: same fail-closed outcome.
            CookingDatabase.PlacedFeastRow throwRow = db.findFeast("feast-p23-throw").orElseThrow();
            java.util.concurrent.atomic.AtomicReference<String> throwParent =
                    new java.util.concurrent.atomic.AtomicReference<>();
            FeastDisplayManager.FeastStageOutcome throwOutcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_RECLAIM", "feast-p23-throw", player.toString(), "feast-item", now,
                    () -> true,
                    () -> db.deleteFeast("feast-p23-throw"),
                    () -> handoffs.incrementAndGet(),
                    parentId -> {
                        throwParent.set(parentId);
                        return new FeastDisplayManager.FeastRecoverySnapshot(parentId, "FEAST_RECLAIM",
                                "feast-p23-throw", player.toString(), "feast-item", throwRow, null, "ITEM_UNAVAILABLE", null, true);
                    },
                    (target, content) -> { throw new IllegalStateException("injected snapshot store failure"); });
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, throwOutcome);
            assertEquals(0, handoffs.get());
            assertTrue(db.findFeast("feast-p23-throw").isPresent(),
                    "throwing snapshot store must never delete the row");
            assertSnapshotDenied(db, throwParent.get(), "feast-p23-throw");

            // Provider itself throws: DENIED before any DB child/handoff.
            FeastDisplayManager.FeastStageOutcome providerOutcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_RECLAIM", "feast-p23-provider", player.toString(), "feast-item", now,
                    () -> true,
                    () -> db.deleteFeast("feast-p23-provider"),
                    () -> handoffs.incrementAndGet(),
                    parentId -> { throw new IllegalStateException("injected snapshot provider failure"); },
                    FeastDisplayManager.DEFAULT_FEAST_SNAPSHOT_STORE);
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, providerOutcome);
            assertEquals(0, handoffs.get());
            assertTrue(db.findFeast("feast-p23-provider").isPresent());
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "snapshot-DENIED feasts are not held (nothing was applied)");
        }
    }

    @Test
    void p1_feastRemainingEatSnapshotPreAndExpectedPostSurviveRestartAndFailureDenies() throws Exception {
        // 受付2e7a8185 P1-2: the remaining-servings decrement (tryUpdateFeastServings)
        // is preceded by the same durable snapshot as the deletes, carrying the
        // pre-image row and the expected post-image row (servings-1, updated eaters).
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_005_400_000L;
        Path dbPath = temp.resolve("b271-feast-p1-remaining-snapshot.db");
        AtomicInteger handoffs = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> parentRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean existedAtUpdate = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<FeastDisplayManager.FeastRecoverySnapshot>
                decodedAtUpdate = new java.util.concurrent.atomic.AtomicReference<>();
        String itemB64 = Base64.getEncoder().encodeToString("remaining-item".getBytes(StandardCharsets.UTF_8));
        CookingDatabase.PlacedFeastRow rowBefore = null;
        CookingDatabase.PlacedFeastRow expectedAfter = null;
        String parentId = null;
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow("feast-p1-rest", owner, 3, 6, now));
            rowBefore = db.findFeast("feast-p1-rest").orElseThrow();
            expectedAfter = copyFeastRow(rowBefore, rowBefore.id(), 2, List.of(eater.toString()));
            final CookingDatabase.PlacedFeastRow capturedRowBefore = rowBefore;
            final CookingDatabase.PlacedFeastRow capturedExpectedAfter = expectedAfter;
            FeastDisplayManager.FeastStageOutcome outcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-p1-rest", eater.toString(), "serving", now,
                    () -> true,
                    () -> {
                        Path snapPath = FeastDisplayManager.feastRecoverySnapshotPath(
                                db.operationJournal(), parentRef.get());
                        existedAtUpdate.set(snapPath != null && Files.exists(snapPath));
                        decodedAtUpdate.set(snapPath == null ? null
                                : FeastDisplayManager.readFeastRecoverySnapshot(snapPath).orElse(null));
                        return db.tryUpdateFeastServings(
                                "feast-p1-rest", 2, List.of(eater.toString()));
                    },
                    () -> handoffs.incrementAndGet(),
                    pid -> {
                        parentRef.set(pid);
                        return new FeastDisplayManager.FeastRecoverySnapshot(pid, "FEAST_EAT",
                                "feast-p1-rest", eater.toString(), "serving", capturedRowBefore, itemB64, null,
                                capturedExpectedAfter, false);
                    },
                    FeastDisplayManager.DEFAULT_FEAST_SNAPSHOT_STORE);
            parentId = parentRef.get();
            assertEquals(FeastDisplayManager.FeastStageOutcome.CONFIRMED, outcome);
            assertEquals(1, handoffs.get(), "handoff runs once after the decrement");
            assertTrue(existedAtUpdate.get(),
                    "snapshot file must exist before tryUpdateFeastServings runs");
            FeastDisplayManager.FeastRecoverySnapshot atUpdate = decodedAtUpdate.get();
            assertNotNull(atUpdate, "snapshot must decode inside the DB stage");
            assertEquals(rowBefore, atUpdate.row(), "snapshot pre-image is the row before the decrement");
            assertEquals(expectedAfter, atUpdate.expectedRow(),
                    "snapshot expected post-image is the decremented row");
            assertFalse(atUpdate.expectedDeleted());
            assertEquals(2, db.findFeast("feast-p1-rest").orElseThrow().servingsLeft());
            assertEquals(List.of(eater.toString()),
                    db.findFeast("feast-p1-rest").orElseThrow().eaters());
            final String parentIdForFilter = parentId;
            CookingOperationJournal.OperationRecord parent = db.operationJournal().readOperations().stream()
                    .filter(r -> parentIdForFilter.equals(r.opId()))
                    .findFirst().orElseThrow();
            assertEquals("serving+snapshot:" + parentId, parent.itemKey());
            assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED, parent.status());

            // Snapshot-save refusal on the remaining branch: no decrement, no handoff.
            db.insertFeast(feastRow("feast-p1-rest-fail", owner, 3, 6, now + 1));
            CookingDatabase.PlacedFeastRow failRow = db.findFeast("feast-p1-rest-fail").orElseThrow();
            CookingDatabase.PlacedFeastRow failExpected =
                    copyFeastRow(failRow, failRow.id(), 2, List.of(eater.toString()));
            java.util.concurrent.atomic.AtomicReference<String> failParent =
                    new java.util.concurrent.atomic.AtomicReference<>();
            FeastDisplayManager.FeastStageOutcome failOutcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-p1-rest-fail", eater.toString(), "serving", now,
                    () -> true,
                    () -> db.tryUpdateFeastServings("feast-p1-rest-fail", 2, List.of(eater.toString())),
                    () -> handoffs.incrementAndGet(),
                    pid -> {
                        failParent.set(pid);
                        return new FeastDisplayManager.FeastRecoverySnapshot(pid, "FEAST_EAT",
                                "feast-p1-rest-fail", eater.toString(), "serving", failRow, itemB64, null,
                                failExpected, false);
                    },
                    (target, content) -> false);
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, failOutcome,
                    "snapshot failure must deny before the decrement");
            assertEquals(1, handoffs.get(), "snapshot failure must never hand off");
            assertEquals(3, db.findFeast("feast-p1-rest-fail").orElseThrow().servingsLeft(),
                    "snapshot failure must never decrement servings");
            assertSnapshotDenied(db, failParent.get(), "feast-p1-rest-fail");
        }
        // Restart: the decrement snapshot is still readable with pre/post images intact.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            Path snapPath = FeastDisplayManager.feastRecoverySnapshotPath(
                    reopened.operationJournal(), parentId);
            FeastDisplayManager.FeastRecoverySnapshot restored =
                    FeastDisplayManager.readFeastRecoverySnapshot(snapPath).orElseThrow();
            assertEquals(parentId, restored.parentOpId());
            assertEquals("FEAST_EAT", restored.kind());
            assertEquals("feast-p1-rest", restored.feastId());
            assertEquals(eater.toString(), restored.playerUuid());
            assertEquals("serving", restored.itemKey());
            assertEquals(rowBefore, restored.row());
            assertEquals(expectedAfter, restored.expectedRow());
            assertFalse(restored.expectedDeleted());
            assertEquals(itemB64, restored.itemBase64());
            assertTrue(FeastDisplayManager.collectHeldFeastIds(reopened.operationJournal().readOperations()).isEmpty(),
                    "confirmed/denied-only feasts are not held after restart");
        }
    }

    @Test
    void p1_feastRemainingEatSnapshotSurvivesRestartWhenDbThrowsUnknown() throws Exception {
        // 受付2e7a8185 P1-1+P1-2 combined: decrement lands, then the DB stage
        // throws SQLException. The outcome is UNKNOWN/held (never DENIED, no
        // handoff, no repair) and the pre-decrement snapshot — pre-image plus
        // expected post-image — is still readable after restart.
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_005_450_000L;
        Path dbPath = temp.resolve("b271-feast-p1-remaining-unknown.db");
        java.util.concurrent.atomic.AtomicReference<String> parentRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        AtomicInteger handoffs = new AtomicInteger();
        CookingDatabase.PlacedFeastRow rowBefore = null;
        CookingDatabase.PlacedFeastRow expectedAfter = null;
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertFeast(feastRow("feast-p1-rest-unknown", owner, 3, 6, now));
            rowBefore = db.findFeast("feast-p1-rest-unknown").orElseThrow();
            expectedAfter = copyFeastRow(rowBefore, rowBefore.id(), 2, List.of(eater.toString()));
            final CookingDatabase.PlacedFeastRow capturedRowBefore = rowBefore;
            final CookingDatabase.PlacedFeastRow capturedExpectedAfter = expectedAfter;
            String itemB64 = Base64.getEncoder().encodeToString("remaining-unknown-item".getBytes(StandardCharsets.UTF_8));
            FeastDisplayManager.FeastStageOutcome outcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-p1-rest-unknown", eater.toString(), "serving", now,
                    () -> true,
                    () -> {
                        db.tryUpdateFeastServings("feast-p1-rest-unknown", 2, List.of(eater.toString()));
                        throw new SQLException("injected post-decrement failure");
                    },
                    () -> handoffs.incrementAndGet(),
                    pid -> {
                        parentRef.set(pid);
                        return new FeastDisplayManager.FeastRecoverySnapshot(pid, "FEAST_EAT",
                                "feast-p1-rest-unknown", eater.toString(), "serving", capturedRowBefore,
                                itemB64, null, capturedExpectedAfter, false);
                    },
                    FeastDisplayManager.DEFAULT_FEAST_SNAPSHOT_STORE);
            assertEquals(FeastDisplayManager.FeastStageOutcome.UNKNOWN, outcome);
            assertEquals(0, handoffs.get(), "UNKNOWN decrement must never hand off");
            assertEquals(2, db.findFeast("feast-p1-rest-unknown").orElseThrow().servingsLeft(),
                    "the one-sided decrement stays applied, never rolled back");
            assertEquals(Set.of("feast-p1-rest-unknown"),
                    FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()));
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertEquals(Set.of("feast-p1-rest-unknown"),
                    FeastDisplayManager.collectHeldFeastIds(reopened.operationJournal().readOperations()),
                    "UNKNOWN decrement stays held across restart");
            assertEquals(2, reopened.findFeast("feast-p1-rest-unknown").orElseThrow().servingsLeft(),
                    "no automatic repair rewrites the one-sided decrement");
            FeastDisplayManager.FeastRecoverySnapshot restored =
                    FeastDisplayManager.readFeastRecoverySnapshot(
                            FeastDisplayManager.feastRecoverySnapshotPath(
                                    reopened.operationJournal(), parentRef.get())).orElseThrow();
            assertEquals(rowBefore, restored.row(), "pre-decrement snapshot survives restart");
            assertEquals(expectedAfter, restored.expectedRow(),
                    "expected post-decrement snapshot survives restart");
            assertFalse(restored.expectedDeleted());
        }
    }

    @Test
    void p1_feastSnapshotMismatchPlayerItemKeyRowIdOrMissingExpectedDeniesWithoutDbOrHandoff() throws Exception {
        // 受付2e7a8185 P3: snapshot binding covers row.id/player/itemKey (plus the
        // expected post-image); any mismatch DENIES before DB child/write/handoff.
        UUID owner = UUID.randomUUID();
        UUID eater = UUID.randomUUID();
        long now = 1_700_005_500_000L;
        String[][] cases = {
                {"feast-p1-mismatch-player", "player"},
                {"feast-p1-mismatch-item", "item"},
                {"feast-p1-mismatch-row", "row"},
                {"feast-p1-mismatch-none", "none"},
        };
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-p1-mismatch.db"))) {
            AtomicInteger handoffs = new AtomicInteger();
            for (String[] c : cases) {
                String feastId = c[0];
                String mode = c[1];
                db.insertFeast(feastRow(feastId, owner, 3, 6, now));
                CookingDatabase.PlacedFeastRow rowBefore = db.findFeast(feastId).orElseThrow();
                CookingDatabase.PlacedFeastRow snapRow = "row".equals(mode)
                        ? copyFeastRow(rowBefore, "feast-other", 3, List.of())
                        : rowBefore;
                String snapPlayer = "player".equals(mode) ? UUID.randomUUID().toString() : eater.toString();
                String snapItem = "item".equals(mode) ? "serving-wrong" : "serving";
                CookingDatabase.PlacedFeastRow snapExpected = "none".equals(mode) ? null
                        : copyFeastRow(rowBefore, feastId, 2, List.of(eater.toString()));
                java.util.concurrent.atomic.AtomicReference<String> parentRef =
                        new java.util.concurrent.atomic.AtomicReference<>();
                FeastDisplayManager.FeastStageOutcome outcome = FeastDisplayManager.executeStagedOperation(
                        db.operationJournal(), "FEAST_EAT", feastId, eater.toString(), "serving", now,
                        () -> true,
                        () -> db.tryUpdateFeastServings(feastId, 2, List.of(eater.toString())),
                        () -> handoffs.incrementAndGet(),
                        pid -> {
                            parentRef.set(pid);
                            return new FeastDisplayManager.FeastRecoverySnapshot(pid, "FEAST_EAT", feastId,
                                    snapPlayer, snapItem, snapRow, null, "ITEM_UNAVAILABLE",
                                    snapExpected, false);
                        },
                        FeastDisplayManager.DEFAULT_FEAST_SNAPSHOT_STORE);
                assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, outcome, mode);
                assertEquals(3, db.findFeast(feastId).orElseThrow().servingsLeft(),
                        mode + ": mismatched snapshot must never decrement");
                assertSnapshotDenied(db, parentRef.get(), feastId);
                assertFalse(Files.exists(FeastDisplayManager.feastRecoverySnapshotPath(
                        db.operationJournal(), parentRef.get())),
                        mode + ": mismatched snapshot must never be saved");
            }
            assertEquals(0, handoffs.get(), "mismatched snapshots must never hand off");
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "snapshot-DENIED feasts are not held (nothing was applied)");
        }
    }

    private static void assertSnapshotDenied(CookingDatabase db, String parentId, String feastId) {
        CookingOperationJournal.OperationRecord parent = db.operationJournal().readOperations().stream()
                .filter(r -> parentId != null && parentId.equals(r.opId()))
                .findFirst().orElseThrow();
        assertEquals(feastId, parent.fixedKey());
        assertEquals(CookingOperationJournal.OperationStatus.DENIED, parent.status());
        assertEquals("FEAST_SNAPSHOT_FAILED", parent.reasonCode());
    }

    @Test
    void p2_3_feastSnapshotStoreCreateNewReuseConflictOwnerOnlyAndSourcePin() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_005_300_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-p23-store", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path target = temp.resolve("snapshots").resolve(
                "cooking-feast-recovery-" + parentId + ".snapshot");

        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "first durable save (CREATE_NEW + force + read-back) must succeed");
        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals(snap, FeastDisplayManager.readFeastRecoverySnapshot(target).orElseThrow());

        // Identical content: reused without rewriting.
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "identical existing snapshot must be reusable");
        assertArrayEquals(content, Files.readAllBytes(target));

        // Conflicting content: refused, original evidence untouched.
        FeastDisplayManager.FeastRecoverySnapshot conflicting =
                new FeastDisplayManager.FeastRecoverySnapshot(parentId, "FEAST_RECLAIM", row.id(),
                        owner.toString(), "feast-item",
                        feastRow("feast-p23-other", owner, 5, 6, now), snap.itemBase64(), null, null, true);
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(target,
                FeastDisplayManager.encodeFeastRecoverySnapshotBytes(conflicting)),
                "conflicting snapshot content must be refused");
        assertArrayEquals(content, Files.readAllBytes(target),
                "conflict must never overwrite the preserved snapshot");

        // Owner-only restriction applies without throwing (strict ACL content is
        // platform-specific; POSIX mode is asserted exactly where available).
        assertDoesNotThrow(() -> FeastDisplayManager.restrictFeastSnapshotAccessBestEffort(target));
        java.nio.file.attribute.PosixFileAttributeView posixView = Files.getFileAttributeView(
                target, java.nio.file.attribute.PosixFileAttributeView.class);
        if (posixView != null) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(
                    posixView.readAttributes().permissions()));
        }

        // Source pin: CREATE_NEW + force(true) + read-back, owner-only ACL/POSIX
        // restriction, and the snapshot stage preceding the DB stage.
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        assertTrue(source.contains("StandardOpenOption.CREATE_NEW"));
        assertTrue(source.contains("createdChannel.force(true)"));
        int reuseEnforce = source.indexOf("enforceOwnerOnly(effectivePermissions, target, log)");
        int reuseRead = source.indexOf("byte[] existing = readFeastSnapshotBytesNoFollow(target)");
        assertTrue(reuseEnforce >= 0 && reuseRead > reuseEnforce,
                "identical-content reuse must re-tighten before reading existing bytes "
                        + "(a widened Windows ACL can deny the read channel while still allowing ACL replacement)");
        assertTrue(source.contains("AclFileAttributeView"));
        assertTrue(source.contains("rw-------"));
        assertTrue(source.contains("cooking-feast-recovery-"));
        assertTrue(source.contains("FEAST_SNAPSHOT_FAILED"));
        assertTrue(source.contains("+snapshot:"));
        int snapshotStage = source.indexOf("snapshotProvider.snapshotFor(parentId)");
        int dbStage = source.indexOf("dbStage.apply()");
        assertTrue(snapshotStage >= 0 && dbStage > snapshotStage,
                "snapshot must be taken before the destructive DB stage applies");
        assertTrue(source.contains("buildFeastRecoverySnapshot(parentId, KIND_FEAST_EAT"));
        assertTrue(source.contains("KIND_FEAST_RECLAIM, feastId"));
        assertTrue(source.contains("KIND_FEAST_CLEAR, row.id()"));
        // 受付2e7a8185 P1/P3 pins: SQLException is UNKNOWN (never DENIED), the
        // remaining-servings eat also snapshots (with its expected row), and
        // snapshot matching binds row.id/player/itemKey plus the expected image.
        assertTrue(source.contains("ops.markOperationUnknown(dbChildId, \"FEAST_DB_UNKNOWN\")"));
        assertFalse(source.contains("FEAST_DB_FAILED"), "the old DB-failed DENIED branch must stay removed");
        assertFalse(source.contains("nextServings > 0 ? null"),
                "remaining-servings eat must snapshot too, not skip the snapshot stage");
        assertTrue(source.contains("feastRowAfterServing(row, nextServings, gathering.updatedEaters())"));
        assertTrue(source.contains("feastSnapshotMatches("));
        assertTrue(source.contains("expectedRow"));
        assertTrue(source.contains("\"DELETED\""));
        assertTrue(source.contains("CodingErrorAction.REPORT"));
        int eatMethod = source.indexOf("public boolean eatServing(Player player");
        int eatSnapshot = source.indexOf("buildFeastRecoverySnapshot(parentId, KIND_FEAST_EAT", eatMethod);
        int eatUpdate = source.indexOf("database.tryUpdateFeastServings", eatMethod);
        assertTrue(eatMethod >= 0 && eatSnapshot > eatMethod && eatUpdate > eatSnapshot,
                "eat snapshot (pre-image + expected post-image) must precede the servings decrement");
        // No snapshot path/content may be logged.
        assertFalse(source.contains("FEAST_SNAPSHOT_FAILED ex=\" + snapshotTarget"),
                "snapshot logs must never carry the snapshot path");
    }

    /** Asserts measured owner-only effective access (exact POSIX mode, or owner-only ALLOW ACL). */
    private static void assertOwnerOnlyEffective(Path target) throws Exception {
        java.nio.file.attribute.PosixFileAttributeView posixView = Files.getFileAttributeView(
                target, java.nio.file.attribute.PosixFileAttributeView.class);
        if (posixView != null) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(
                    posixView.readAttributes().permissions()),
                    "POSIX effective permissions must be owner read/write only");
            return;
        }
        java.nio.file.attribute.AclFileAttributeView aclView = Files.getFileAttributeView(
                target, java.nio.file.attribute.AclFileAttributeView.class);
        assertNotNull(aclView, "snapshot file must expose a POSIX or ACL view");
        java.nio.file.attribute.UserPrincipal owner = aclView.getOwner();
        assertNotNull(owner, "snapshot file owner must be known");
        java.util.List<java.nio.file.attribute.AclEntry> acl = aclView.getAcl();
        assertFalse(acl.isEmpty(), "snapshot ACL must grant the owner");
        boolean ownerRead = false;
        for (java.nio.file.attribute.AclEntry entry : acl) {
            assertEquals(java.nio.file.attribute.AclEntryType.ALLOW, entry.type(),
                    "owner-only ACL must contain ALLOW entries only");
            assertNotNull(entry.principal());
            assertTrue(owner.getName().equalsIgnoreCase(entry.principal().getName()),
                    "every ACL entry must belong to the owner principal alone");
            if (entry.permissions().contains(java.nio.file.attribute.AclEntryPermission.READ_DATA)) {
                ownerRead = true;
            }
        }
        assertTrue(ownerRead, "owner READ_DATA must be granted by the ACL");
    }

    @Test
    void p2_3_feastSnapshotStrictOwnerOnlyNewReuseAndPermissionFailureHasNoSideEffects() throws Exception {
        // Dot 受付65da006d (feast): owner-only effective permission is a save success
        // condition. New files prove permissions BEFORE any content byte is written;
        // identical-content reuse proves them too (content match alone never succeeds);
        // an unverifiable permission store refuses with no content/file success claim.
        UUID owner = UUID.randomUUID();
        long now = 1_700_005_700_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-perm-store", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path target = temp.resolve("snapshots-perm").resolve(
                "cooking-feast-recovery-" + parentId + ".snapshot");

        // Normal new save: succeeds only with proven owner-only effective access.
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "new durable save with proven owner-only permissions must succeed");
        assertArrayEquals(content, Files.readAllBytes(target));
        assertOwnerOnlyEffective(target);
        assertTrue(FeastDisplayManager.restrictFeastSnapshotAccessStrict(target),
                "strict owner-only proof must hold on the saved snapshot");

        // Identical-content reuse with proven permissions: succeeds without rewriting.
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "identical reuse with proven owner-only permissions must succeed");
        assertArrayEquals(content, Files.readAllBytes(target));

        // Identical content but unverifiable permissions: refused, evidence untouched.
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(target, content, p -> false),
                "content match alone must never succeed without owner-only proof");
        assertArrayEquals(content, Files.readAllBytes(target),
                "permission-refused reuse must leave the preserved snapshot untouched");

        // New file with pre-write permission failure: no content, no file left behind.
        Path freshTarget = temp.resolve("snapshots-perm").resolve(
                "cooking-feast-recovery-fresh-" + UUID.randomUUID() + ".snapshot");
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(freshTarget, content, p -> false),
                "unverifiable permissions must refuse a new save before writing content");
        assertFalse(Files.exists(freshTarget),
                "pre-write permission failure must leave no snapshot file behind");
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(freshTarget, content,
                p -> { throw new IllegalStateException("injected permission failure"); }),
                "throwing permission store must refuse a new save before writing content");
        assertFalse(Files.exists(freshTarget),
                "throwing permission store must leave no snapshot file behind");

        // Non-regular target (directory): refused, untouched.
        Path dirTarget = temp.resolve("snapshots-perm").resolve("snapshot-as-directory");
        Files.createDirectories(dirTarget);
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(dirTarget, content),
                "a non-regular snapshot target must be refused");
        assertTrue(Files.isDirectory(dirTarget));

        // Symlink target: refused, link victim untouched (creation may be unavailable
        // on unprivileged Windows accounts -- then this sub-case simply does not run).
        Path victim = temp.resolve("snapshots-perm").resolve("victim.txt");
        Files.createDirectories(victim.getParent());
        Files.write(victim, content);
        Path linkTarget = temp.resolve("snapshots-perm").resolve("link.snapshot");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(linkTarget, victim);
            symlinkCreated = true;
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            symlinkCreated = false;
        }
        if (symlinkCreated) {
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(linkTarget, content),
                    "a symlinked snapshot target must be refused even on content match");
            assertArrayEquals(content, Files.readAllBytes(victim),
                    "symlink refusal must never modify the link victim");
        }

        // Source pin (受付f9492460): creation-time proof gates the durable save —
        // proven parent BEFORE CREATE_NEW, read-only created-file verification
        // before the held-channel write; strict post-creation enforcement remains
        // reuse-only (its call site sits after the new-file write path).
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        assertTrue(source.contains("restrictFeastSnapshotAccessStrict"));
        assertTrue(source.contains("FEAST_SNAPSHOT_PERMISSION_FAILED"));
        assertTrue(source.contains("deleteCreatedSnapshotIfSameEntity(target, trustedFileKey)"),
                "failed new-file saves must clean up only by the held trusted fileKey "
                        + "(any size, non-null trusted match only; 受付e1916442)");
        assertTrue(source.contains("Object trustedFileKey = feastSnapshotTrustedFileKey(target)"),
                "creation must capture the trusted fileKey that alone may authorize cleanup");
        int core = source.indexOf("FeastSnapshotCreationPermissionStore creationPermissionStore) {");
        assertTrue(core >= 0, "creation-aware durable save core not found");
        int ensureParent = source.indexOf(
                "ensureCreationParentOwnerOnly(effectiveCreationPermissions, parent, log)", core);
        int createNew = source.indexOf("StandardOpenOption.CREATE_NEW", core);
        int verifyCreated = source.indexOf("verifyCreationFileOwnerOnly(", core);
        int contentWrite = source.indexOf("ByteBuffer.wrap(content)", verifyCreated);
        int reuseEnforce = source.indexOf("enforceOwnerOnly(effectivePermissions, target, log)", core);
        int reuseGuard = source.indexOf("if (!created) {", core);
        int newBranch = source.indexOf("// New file: the CREATE_NEW channel stays open", core);
        assertTrue(ensureParent > core && createNew > ensureParent && verifyCreated > createNew
                && contentWrite > verifyCreated,
                "new snapshot: parent proof before CREATE_NEW, read-only created-file "
                        + "verification before content write; enforceOwnerOnly stays reuse-only");
        assertTrue(reuseGuard >= 0 && reuseGuard < reuseEnforce && reuseEnforce < newBranch
                && newBranch >= 0 && newBranch < verifyCreated,
                "strict enforcement must sit inside the !created reuse block, before/outside "
                        + "the new-file branch (never between creation and write)");
        assertFalse(source.substring(newBranch, contentWrite).contains(
                "enforceOwnerOnly(effectivePermissions, target, log)"),
                "the new-file branch must never post-tighten via enforceOwnerOnly");
        assertTrue(source.contains("feastSnapshotCreationFileAttributes()"));
        assertTrue(source.contains("verifyFeastSnapshotCreatedOwnerOnly"));
        assertTrue(source.contains("ensureFeastSnapshotParentOwnerOnly"));
    }

    private static AclEntry feastAclEntry(AclEntryType type, UserPrincipal principal,
            AclEntryPermission... permissions) {
        return AclEntry.newBuilder().setType(type).setPrincipal(principal)
                .setPermissions(permissions).build();
    }

    /** After a strict-proven save, every present view must measure owner-only effective access. */
    private static void assertFeastSnapshotStrictInvariant(Path target) throws Exception {
        PosixFileAttributeView posixView = Files.getFileAttributeView(
                target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posixView != null) {
            assertEquals("rw-------", PosixFilePermissions.toString(
                    posixView.readAttributes().permissions()),
                    "POSIX effective permissions must be owner read/write only");
        }
        AclFileAttributeView aclView = Files.getFileAttributeView(
                target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (aclView != null) {
            try {
                UserPrincipal owner = aclView.getOwner();
                assertNotNull(owner, "snapshot file owner must be known");
                assertTrue(FeastDisplayManager.isOwnerOnlyAclEffective(owner, aclView.getAcl()),
                        "ACL effective access must be owner-only (no other principal read/write)");
            } catch (IOException | RuntimeException ignored) {
                // ACL view present but inoperative on this filesystem (no ACL
                // support): the POSIX invariant above is the operative proof there.
            }
        }
    }

    /** Asserts the snapshot destination directory measures owner-only effective (POSIX rwx------ / owner-only ACL). */
    private static void assertFeastSnapshotParentOwnerOnly(Path directory) throws Exception {
        PosixFileAttributeView posixView = Files.getFileAttributeView(
                directory, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posixView != null) {
            assertEquals("rwx------", PosixFilePermissions.toString(
                    posixView.readAttributes().permissions()),
                    "snapshot destination directory must be owner-only (rwx------)");
        }
        AclFileAttributeView aclView = Files.getFileAttributeView(
                directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (aclView != null) {
            try {
                UserPrincipal owner = aclView.getOwner();
                assertNotNull(owner, "snapshot directory owner must be known");
                assertTrue(FeastDisplayManager.isOwnerOnlyAclEffective(owner, aclView.getAcl()),
                        "snapshot destination directory ACL must be owner-only effective");
            } catch (IOException | RuntimeException ignored) {
                // ACL view present but inoperative on this filesystem (no ACL
                // support): the POSIX invariant above is the operative proof there.
            }
        }
    }

    @Test
    void p2_feastSnapshotAclEffectiveOwnerOnlyPureCheck() {
        // Patrol P2 core, platform-independent: an ACL that still grants another
        // principal READ_DATA must never read as owner-only effective access --
        // including on dual POSIX+ACL systems where POSIX rw------- measures fine.
        UserPrincipal owner = () -> "owner-principal";
        UserPrincipal other = () -> "other-principal";
        AclEntry ownerReadWrite = feastAclEntry(AclEntryType.ALLOW, owner,
                AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA);

        assertTrue(FeastDisplayManager.isOwnerOnlyAclEffective(owner, List.of(ownerReadWrite)),
                "single owner ALLOW with READ_DATA is owner-only effective");
        // Inert POSIX-ACL group/other entries (granting neither read nor write,
        // as a Linux ACL view always reports) must not break the proof.
        assertTrue(FeastDisplayManager.isOwnerOnlyAclEffective(owner, List.of(
                ownerReadWrite,
                feastAclEntry(AclEntryType.ALLOW, () -> "group-principal"),
                feastAclEntry(AclEntryType.ALLOW, () -> "other-principal"))),
                "inert group/other entries without read/write bits are not a leak");

        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(ownerReadWrite,
                        feastAclEntry(AclEntryType.ALLOW, other, AclEntryPermission.READ_DATA))),
                "another principal's READ_DATA must fail even when POSIX bits are owner-only");
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(ownerReadWrite,
                        feastAclEntry(AclEntryType.ALLOW, other, AclEntryPermission.WRITE_DATA))));
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(ownerReadWrite,
                        feastAclEntry(AclEntryType.ALLOW, other, AclEntryPermission.READ_ACL))));
        // Control permissions for another principal are a leak even with no
        // content read/write bit: they can rewrite the ACL, alter metadata, or
        // delete the snapshot file (patrol P2).
        for (AclEntryPermission control : List.of(
                AclEntryPermission.WRITE_ACL,
                AclEntryPermission.WRITE_ATTRIBUTES,
                AclEntryPermission.WRITE_NAMED_ATTRS,
                AclEntryPermission.READ_ATTRIBUTES,
                AclEntryPermission.READ_NAMED_ATTRS,
                AclEntryPermission.DELETE,
                AclEntryPermission.DELETE_CHILD,
                AclEntryPermission.EXECUTE)) {
            assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                    List.of(ownerReadWrite,
                            feastAclEntry(AclEntryType.ALLOW, other, control))),
                    "another principal's control permission must fail: " + control);
        }
        // A lone SYNCHRONIZE bit grants nothing by itself and stays inert.
        assertTrue(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(ownerReadWrite,
                        feastAclEntry(AclEntryType.ALLOW, other, AclEntryPermission.SYNCHRONIZE))),
                "a non-owner SYNCHRONIZE-only entry grants no access or control");
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(feastAclEntry(AclEntryType.ALLOW, owner, AclEntryPermission.WRITE_DATA))),
                "owner without READ_DATA is not proven");
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(ownerReadWrite,
                        feastAclEntry(AclEntryType.DENY, other, AclEntryPermission.READ_DATA))),
                "a DENY touching read is never proven owner-only");
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner,
                List.of(ownerReadWrite,
                        feastAclEntry(AclEntryType.AUDIT, other, AclEntryPermission.READ_DATA))));
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(null, List.of(ownerReadWrite)));
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner, null));
        assertFalse(FeastDisplayManager.isOwnerOnlyAclEffective(owner, List.of()));
    }

    @Test
    void p2_feastSnapshotStrictProvenViewsAndReuseTightening() throws Exception {
        // POSIX/ACL coexistence + reuse regression: a pre-existing identical
        // snapshot is reused only after re-tightening and proving every present
        // view owner-only; widening either view afterwards must be tightened
        // back by the next identical-content reuse, never silently trusted.
        // 受付e1916442: re-tightening requires a non-null trusted fileKey; without
        // one an unproven/widened file is refused untouched (already-proven
        // read-only owner-only files may still reuse).
        UUID owner = UUID.randomUUID();
        long now = 1_700_005_900_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-dual-view", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path target = temp.resolve("snapshots-dual").resolve(
                "cooking-feast-recovery-" + parentId + ".snapshot");
        Files.createDirectories(target.getParent());

        // Pre-existing identical file (default permissions/ACL): capture a
        // non-owner principal from its default ACL where one is exposed.
        Files.write(target, content);
        AclFileAttributeView aclViewBefore = Files.getFileAttributeView(
                target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        UserPrincipal otherPrincipal = null;
        if (aclViewBefore != null) {
            UserPrincipal fileOwner = aclViewBefore.getOwner();
            for (AclEntry entry : aclViewBefore.getAcl()) {
                if (entry.principal() != null && fileOwner != null
                        && !fileOwner.getName().equalsIgnoreCase(entry.principal().getName())) {
                    otherPrincipal = entry.principal();
                    break;
                }
            }
        }

        boolean fileKeyAvailable = probeFeastSnapshotFileKeyAvailableForTest();
        boolean alreadyOwnerOnly = isFeastSnapshotOwnerOnlyEffectiveForTest(target);
        boolean firstReused = FeastDisplayManager.saveFeastSnapshotDurably(target, content);
        if (fileKeyAvailable || alreadyOwnerOnly) {
            assertTrue(firstReused,
                    "identical reuse must re-tighten (trusted fileKey) or rely on an "
                            + "already-proven read-only owner-only measurement");
            assertFeastSnapshotStrictInvariant(target);
        } else {
            // 受付e1916442: without a trusted fileKey an unproven pre-existing file
            // is refused and never permission-changed (no creationTime substitute).
            assertFalse(firstReused,
                    "without a trusted fileKey an unproven pre-existing file must be refused");
            assertArrayEquals(content, Files.readAllBytes(target));
            assertFalse(isFeastSnapshotOwnerOnlyEffectiveForTest(target),
                    "no-key refusal must leave the pre-existing file untouched");
            // Test-side setup only: normalize to strict so the widening sub-case
            // below stays deterministic; production cleanup is not involved.
            restoreFeastSnapshotStrictOnlyForTest(target);
            assertFeastSnapshotStrictInvariant(target);
        }

        // Widen one present view (POSIX 644, else another principal's ACL read),
        // then identical reuse must tighten it back rather than trust content.
        boolean widened = false;
        PosixFileAttributeView posixView = Files.getFileAttributeView(
                target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posixView != null) {
            try {
                posixView.setPermissions(PosixFilePermissions.fromString("rw-r--r--"));
                widened = true;
            } catch (IOException | RuntimeException ignored) {
                widened = false;
            }
        }
        if (!widened && aclViewBefore != null && otherPrincipal != null) {
            try {
                UserPrincipal fileOwner = aclViewBefore.getOwner();
                aclViewBefore.setAcl(List.of(
                        feastAclEntry(AclEntryType.ALLOW, fileOwner,
                                AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA),
                        feastAclEntry(AclEntryType.ALLOW, otherPrincipal,
                                AclEntryPermission.READ_DATA)));
                widened = true;
            } catch (IOException | RuntimeException ignored) {
                widened = false;
            }
        }
        if (widened) {
            try {
                boolean widenReused = FeastDisplayManager.saveFeastSnapshotDurably(target, content);
                if (fileKeyAvailable) {
                    assertTrue(widenReused,
                            "identical reuse after widening must re-tighten every present view");
                    assertFeastSnapshotStrictInvariant(target);
                } else {
                    // 受付e1916442: widened + no trusted fileKey = refuse, file untouched.
                    assertFalse(widenReused,
                            "without a trusted fileKey a widened file must be refused without tightening");
                    assertFalse(isFeastSnapshotOwnerOnlyEffectiveForTest(target),
                            "widened file must stay widened (untouched) without a trusted fileKey");
                    // Test-side normalization only, for the dual-view sub-case below.
                    // The content check must run after this restore: the widened
                    // Windows ACL (owner READ/WRITE_DATA without SYNCHRONIZE)
                    // denies even the owner's read (AccessDeniedException), so
                    // reading while widened would fail before the restore.
                    restoreFeastSnapshotStrictOnlyForTest(target);
                    assertFeastSnapshotStrictInvariant(target);
                    assertArrayEquals(content, Files.readAllBytes(target));
                }
            } finally {
                // Test-side cleanup guarantee: never leave the file widened
                // (owner without DELETE/SYNCHRONIZE) for @TempDir deletion.
                if (!fileKeyAvailable) {
                    restoreFeastSnapshotStrictOnlyForTest(target);
                }
            }
        }

        // Dual-view core (runs only where both views exist, e.g. Linux/macOS):
        // POSIX rw------- plus another principal's ACL READ_DATA must never let
        // the strict proof succeed while that ACL read remains.
        PosixFileAttributeView posixNow = Files.getFileAttributeView(
                target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        AclFileAttributeView aclNow = Files.getFileAttributeView(
                target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        UserPrincipal dualOther = otherPrincipal;
        if (dualOther == null && posixNow != null && aclNow != null) {
            try {
                dualOther = java.nio.file.FileSystems.getDefault()
                        .getUserPrincipalLookupService().lookupPrincipalByName("nobody");
            } catch (IOException | RuntimeException ignored) {
                dualOther = null;
            }
        }
        boolean dualManipulated = false;
        UserPrincipal dualOwner = null;
        if (posixNow != null && aclNow != null && dualOther != null) {
            try {
                posixNow.setPermissions(PosixFilePermissions.fromString("rw-------"));
                dualOwner = aclNow.getOwner();
                aclNow.setAcl(List.of(
                        feastAclEntry(AclEntryType.ALLOW, dualOwner,
                                AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA),
                        feastAclEntry(AclEntryType.ALLOW, dualOther,
                                AclEntryPermission.READ_DATA)));
                dualManipulated = true;
            } catch (IOException | RuntimeException ignored) {
                dualManipulated = false;
            }
        }
        if (dualManipulated) {
            boolean strict = FeastDisplayManager.restrictFeastSnapshotAccessStrict(target);
            boolean aclSafe = FeastDisplayManager.isOwnerOnlyAclEffective(
                    dualOwner, aclNow.getAcl());
            assertFalse(strict && !aclSafe,
                    "strict success must never coexist with another principal's ACL read "
                            + "(POSIX rw------- alone is not sufficient on dual-view systems)");
            if (strict) {
                assertEquals("rw-------", PosixFilePermissions.toString(
                        posixNow.readAttributes().permissions()),
                        "a successful dual-view proof must leave POSIX owner-only too");
            }
        }

        // Test-side cleanup: leave the snapshot strict owner-only so
        // @TempDir deletion cannot fail secondarily (best effort).
        restoreFeastSnapshotStrictOnlyForTest(target);
    }

    @Test
    void p2_feastSnapshotSaveNoFollowSymlinkVictimUntouched() throws Exception {
        // Symlink TOCTOU regression: a symlinked snapshot target (live or
        // dangling) is refused via NOFOLLOW handling and its victim is never
        // written, permission-changed through the link, or read back as a snapshot.
        UUID owner = UUID.randomUUID();
        long now = 1_700_006_000_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-nofollow", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path dir = temp.resolve("snapshots-nofollow");
        Files.createDirectories(dir);

        byte[] victimBytes = "VICTIM-DO-NOT-OVERWRITE".getBytes(StandardCharsets.UTF_8);
        Path victim = dir.resolve("victim.txt");
        Files.write(victim, victimBytes);
        Path linkTarget = dir.resolve("link.snapshot");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(linkTarget, victim);
            symlinkCreated = true;
        } catch (IOException | RuntimeException ignored) {
            symlinkCreated = false;
        }
        if (symlinkCreated) {
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(linkTarget, content),
                    "a symlinked snapshot target must be refused");
            assertArrayEquals(victimBytes, Files.readAllBytes(victim),
                    "symlink refusal must never write snapshot content into the victim");
            assertFalse(FeastDisplayManager.restrictFeastSnapshotAccessStrict(linkTarget),
                    "strict proof must refuse a symlinked target");
            assertTrue(FeastDisplayManager.readFeastRecoverySnapshot(linkTarget).isEmpty(),
                    "a symlinked snapshot must never be read back through the link");
            assertTrue(Files.isSymbolicLink(linkTarget), "the link itself must be left in place");
        }

        Path danglingVictim = dir.resolve("dangling-victim.snapshot");
        Path danglingLink = dir.resolve("dangling.snapshot");
        boolean danglingCreated = false;
        try {
            Files.createSymbolicLink(danglingLink, danglingVictim);
            danglingCreated = true;
        } catch (IOException | RuntimeException ignored) {
            danglingCreated = false;
        }
        if (danglingCreated) {
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(danglingLink, content),
                    "a dangling symlinked snapshot target must be refused");
            assertFalse(Files.exists(danglingVictim),
                    "the dangling link victim must not be created through the link");
            assertTrue(Files.isSymbolicLink(danglingLink), "the dangling link must be left in place");
        }

        // Source pin: NOFOLLOW attributes/opens, NOFOLLOW identity re-checks, and
        // content written only through the held CREATE_NEW channel (never a
        // by-path re-open that a swapped-in symlink could redirect).
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        assertTrue(source.contains("LinkOption.NOFOLLOW_LINKS"));
        assertTrue(source.contains("StandardOpenOption.CREATE_NEW"));
        assertTrue(source.contains("feastSnapshotStrictIdentity"));
        assertTrue(source.contains("feastSnapshotFileIdentity"));
        assertTrue(source.contains("readFeastSnapshotBytesNoFollow"));
        assertTrue(source.contains("isOwnerOnlyAclEffective"));
        assertTrue(source.contains("createdChannel.write(buffer)"),
                "snapshot content must be written through the held CREATE_NEW channel");
        assertFalse(source.contains("FileChannel.open(target, StandardOpenOption.WRITE)"),
                "snapshot content must never be written via a by-path re-open");
        assertFalse(source.contains("!Files.isRegularFile(target)"),
                "snapshot paths must use NOFOLLOW attributes, not link-following isRegularFile");
        assertFalse(source.contains("Files.readAllBytes(target)"),
                "snapshot read-back must go through NOFOLLOW channels");
        int core = source.indexOf("FeastSnapshotCreationPermissionStore creationPermissionStore) {");
        assertTrue(core >= 0, "creation-aware durable save core not found");
        int ensureParent = source.indexOf(
                "ensureCreationParentOwnerOnly(effectiveCreationPermissions, parent, log)", core);
        int createNew = source.indexOf("StandardOpenOption.CREATE_NEW", core);
        int verifyCreated = source.indexOf("verifyCreationFileOwnerOnly(", core);
        int heldWrite = source.indexOf("createdChannel.write(buffer)", verifyCreated);
        assertTrue(ensureParent > core && createNew > ensureParent && verifyCreated > createNew
                && heldWrite > verifyCreated,
                "proven parent must precede CREATE_NEW, whose held channel must precede "
                        + "read-only created-file verification, which must precede the content write");
    }

    @Test
    void p1_feastSnapshotPermissionFailureBeforeWriteDeniesWithoutDbOrHandoff() throws Exception {
        // Dot 受付65da006d (feast): when owner-only proof fails before content is
        // written, the staged operation DENIES with no DB change, no handoff and no
        // snapshot file -- exactly like every other pre-DB snapshot failure.
        UUID owner = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long now = 1_700_005_800_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-perm-fail.db"))) {
            db.insertFeast(feastRow("feast-perm-fail", owner, 1, 6, now));
            CookingDatabase.PlacedFeastRow rowBefore = db.findFeast("feast-perm-fail").orElseThrow();
            AtomicInteger handoffs = new AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<String> parentRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            FeastDisplayManager.FeastSnapshotStore permissionFailingStore = (target, content) ->
                    FeastDisplayManager.saveFeastSnapshotDurably(target, content, p -> false);
            FeastDisplayManager.FeastStageOutcome outcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-perm-fail", player.toString(), "serving", now,
                    () -> true,
                    () -> db.deleteFeast("feast-perm-fail"),
                    () -> handoffs.incrementAndGet(),
                    parentId -> {
                        parentRef.set(parentId);
                        return new FeastDisplayManager.FeastRecoverySnapshot(parentId, "FEAST_EAT",
                                "feast-perm-fail", player.toString(), "serving", rowBefore, null,
                                "ITEM_UNAVAILABLE", null, true);
                    },
                    permissionFailingStore);
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, outcome);
            assertEquals(0, handoffs.get(), "permission failure must never hand off");
            assertEquals(1, db.findFeast("feast-perm-fail").orElseThrow().servingsLeft(),
                    "permission failure must never delete the row");
            assertSnapshotDenied(db, parentRef.get(), "feast-perm-fail");
            assertFalse(Files.exists(FeastDisplayManager.feastRecoverySnapshotPath(
                    db.operationJournal(), parentRef.get())),
                    "pre-write permission failure must leave no snapshot file");
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "permission-DENIED feasts are not held (nothing was applied)");
        }
    }

    @Test
    void p1_feastSnapshotCreationTimeProofParentCreatedFileAndIdentityBeforeWrite() throws Exception {
        // Dot 受付f9492460 (feast): a new snapshot must be owner-only from the
        // first instant — (a) destination parent proven owner-only BEFORE
        // CREATE_NEW, (b) the created file itself owner-only from creation
        // (POSIX creation attributes / parent-inherited ACL) measured read-only,
        // (c) verified parent/file identity is the entity written through the
        // held CREATE_NEW channel. Post-creation tightening of a new file is
        // never relied on. Every creation-proof failure (injected parent
        // failure, injected created-file mismatch, throwing stores, symlink /
        // non-directory parent) refuses with no content and — staged — no DB
        // change or handoff; identical reuse keeps the strict re-proof.
        UUID owner = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long now = 1_700_006_100_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-creation-proof", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path dir = temp.resolve("snapshots-creation-proof");
        Path target = dir.resolve("cooking-feast-recovery-" + parentId + ".snapshot");
        boolean fileKeyAvailable = probeFeastSnapshotFileKeyAvailableForTest();

        // Success: parent prepared and proven before creation; file owner-only from creation.
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "new durable save with creation-time owner-only proof must succeed");
        assertArrayEquals(content, Files.readAllBytes(target));
        assertFeastSnapshotParentOwnerOnly(dir);
        assertFeastSnapshotStrictInvariant(target);
        assertEquals(snap, FeastDisplayManager.readFeastRecoverySnapshot(target).orElseThrow(),
                "created snapshot must read back exactly");
        // Identical reuse: strict re-verification/re-tightening (reuse path) still succeeds.
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "identical reuse with proven owner-only permissions must succeed");

        // Parent-proof injection failure: refused before CREATE_NEW, no file at all.
        Path parentFailTarget = dir.resolve("cooking-feast-recovery-parent-fail.snapshot");
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(parentFailTarget, content,
                null, parent -> false),
                "parent-proof failure must refuse a new save before creation");
        assertFalse(Files.exists(parentFailTarget),
                "parent-proof failure must leave no snapshot file behind");
        Path parentThrowTarget = dir.resolve("cooking-feast-recovery-parent-throw.snapshot");
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(parentThrowTarget, content,
                null, parent -> { throw new IllegalStateException("injected parent proof failure"); }),
                "throwing parent-proof store must refuse a new save before creation");
        assertFalse(Files.exists(parentThrowTarget));

        // Created-file verification mismatch: no content written; the empty created
        // file is removed only on a trusted fileKey match, else retained (e1916442).
        FeastDisplayManager.FeastSnapshotCreationPermissionStore mismatchStore =
                new FeastDisplayManager.FeastSnapshotCreationPermissionStore() {
                    @Override
                    public boolean ensureAndVerifyParentOwnerOnly(Path parent) {
                        return FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(parent);
                    }

                    @Override
                    public boolean verifyCreatedFileOwnerOnly(Path parent, Path created) {
                        return false;
                    }
                };
        Path mismatchTarget = dir.resolve("cooking-feast-recovery-created-mismatch.snapshot");
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(
                mismatchTarget, content, null, mismatchStore),
                "created-file owner-only mismatch must refuse before any content byte");
        assertFeastRefusedCreatedFileOutcome(mismatchTarget, fileKeyAvailable,
                "unverified created file");
        cleanupRetainedFeastSnapshotForTest(mismatchTarget);

        // Throwing created-file verification: same fail-closed cleanup.
        FeastDisplayManager.FeastSnapshotCreationPermissionStore verifyThrowStore =
                new FeastDisplayManager.FeastSnapshotCreationPermissionStore() {
                    @Override
                    public boolean ensureAndVerifyParentOwnerOnly(Path parent) {
                        return FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(parent);
                    }

                    @Override
                    public boolean verifyCreatedFileOwnerOnly(Path parent, Path created) {
                        throw new IllegalStateException("injected created-file verification failure");
                    }
                };
        Path verifyThrowTarget = dir.resolve("cooking-feast-recovery-verify-throw.snapshot");
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(
                verifyThrowTarget, content, null, verifyThrowStore),
                "throwing created-file verification must refuse before any content byte");
        assertFeastRefusedCreatedFileOutcome(verifyThrowTarget, fileKeyAvailable,
                "throwing created-file verification");
        cleanupRetainedFeastSnapshotForTest(verifyThrowTarget);

        // Unprotectable parents: symlinked destination directory, regular-file destination.
        Path realDir = temp.resolve("snapshots-creation-proof-real");
        Files.createDirectories(realDir);
        Path linkParent = temp.resolve("snapshots-creation-proof-parent-link");
        boolean linkCreated = false;
        try {
            Files.createSymbolicLink(linkParent, realDir);
            linkCreated = true;
        } catch (IOException | RuntimeException ignored) {
            linkCreated = false;
        }
        if (linkCreated) {
            Path underLink = linkParent.resolve("cooking-feast-recovery-under-link.snapshot");
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(underLink, content),
                    "a symlinked destination parent must be refused");
            assertFalse(Files.exists(realDir.resolve("cooking-feast-recovery-under-link.snapshot")),
                    "no snapshot file may be created through a symlinked parent");
        }
        Path fileParent = temp.resolve("snapshots-creation-proof-file-parent");
        Files.write(fileParent, new byte[] {1});
        assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(
                fileParent.resolve("child.snapshot"), content),
                "a non-directory destination parent must be refused");
        assertFalse(Files.exists(fileParent.resolve("child.snapshot")));

        // Staged: created-file proof failure DENIES with no DB change, no handoff;
        // the refused file is removed only on a trusted fileKey match (e1916442).
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-creation-proof.db"))) {
            db.insertFeast(feastRow("feast-creation-proof-db", owner, 1, 6, now));
            CookingDatabase.PlacedFeastRow rowBefore = db.findFeast("feast-creation-proof-db").orElseThrow();
            AtomicInteger handoffs = new AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<String> parentRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            FeastDisplayManager.FeastSnapshotStore creationFailingStore = (t, c) ->
                    FeastDisplayManager.saveFeastSnapshotDurably(t, c, null, mismatchStore);
            FeastDisplayManager.FeastStageOutcome outcome = FeastDisplayManager.executeStagedOperation(
                    db.operationJournal(), "FEAST_EAT", "feast-creation-proof-db", player.toString(), "serving", now,
                    () -> true,
                    () -> db.deleteFeast("feast-creation-proof-db"),
                    () -> handoffs.incrementAndGet(),
                    pid -> {
                        parentRef.set(pid);
                        return new FeastDisplayManager.FeastRecoverySnapshot(pid, "FEAST_EAT",
                                "feast-creation-proof-db", player.toString(), "serving", rowBefore, null,
                                "ITEM_UNAVAILABLE", null, true);
                    },
                    creationFailingStore);
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, outcome,
                    "created-file proof failure must deny the staged operation");
            assertEquals(0, handoffs.get(), "created-file proof failure must never hand off");
            assertEquals(1, db.findFeast("feast-creation-proof-db").orElseThrow().servingsLeft(),
                    "created-file proof failure must never delete the row");
            assertSnapshotDenied(db, parentRef.get(), "feast-creation-proof-db");
            Path stagedSnapshot = FeastDisplayManager.feastRecoverySnapshotPath(
                    db.operationJournal(), parentRef.get());
            assertFeastRefusedCreatedFileOutcome(stagedSnapshot, fileKeyAvailable,
                    "staged created-file proof failure");
            cleanupRetainedFeastSnapshotForTest(stagedSnapshot);
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "creation-proof-DENIED feasts are not held (nothing was applied)");
        }

        // Source pins: parent proof before CREATE_NEW; read-only created-file
        // verification (no permission mutation) before the held-channel write;
        // creation attributes + dedicated directory; enforcement stays reuse-only.
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        int core = source.indexOf("FeastSnapshotCreationPermissionStore creationPermissionStore) {");
        assertTrue(core >= 0, "creation-aware durable save core not found");
        int ensureParent = source.indexOf(
                "ensureCreationParentOwnerOnly(effectiveCreationPermissions, parent, log)", core);
        int createNew = source.indexOf("StandardOpenOption.CREATE_NEW", core);
        int verifyCreated = source.indexOf("verifyCreationFileOwnerOnly(", core);
        int heldWrite = source.indexOf("createdChannel.write(buffer)", verifyCreated);
        assertTrue(ensureParent > core && createNew > ensureParent && verifyCreated > createNew
                && heldWrite > verifyCreated,
                "new snapshot: proven parent before CREATE_NEW, read-only created-file "
                        + "verification before the held-channel write");
        int reuseEnforce = source.indexOf("enforceOwnerOnly(effectivePermissions, target, log)", core);
        int reuseGuard = source.indexOf("if (!created) {", core);
        int newBranch = source.indexOf("// New file: the CREATE_NEW channel stays open", core);
        assertTrue(reuseGuard >= 0 && reuseGuard < reuseEnforce && reuseEnforce < newBranch
                && newBranch >= 0 && newBranch < verifyCreated,
                "post-creation enforcement must remain reuse-only (inside the !created "
                        + "block, outside the new-file creation/write branch)");
        assertFalse(source.substring(newBranch, heldWrite).contains(
                "enforceOwnerOnly(effectivePermissions, target, log)"),
                "the new-file branch must never post-tighten via enforceOwnerOnly");
        assertTrue(source.contains("feastSnapshotCreationFileAttributes()"));
        assertTrue(source.contains("PosixFilePermissions.asFileAttribute"));
        assertTrue(source.contains("feastSnapshotDirectoryIdentity(parent)"));
        assertTrue(source.contains("\"feast-recovery-snapshots\""),
                "snapshots live in the dedicated protected directory below the journal directory");
        int verifyDef = source.indexOf("public static boolean verifyFeastSnapshotCreatedOwnerOnly");
        int ensureDef = source.indexOf("public static boolean ensureFeastSnapshotParentOwnerOnly", verifyDef);
        assertTrue(verifyDef >= 0 && ensureDef > verifyDef, "creation verification definition not found");
        String verifyBody = source.substring(verifyDef, ensureDef);
        assertFalse(verifyBody.contains(".setAcl("),
                "created-file verification must be read-only (never tightens after creation)");
        assertFalse(verifyBody.contains(".setPermissions("),
                "created-file verification must be read-only (never tightens after creation)");
    }

    @Test
    void p2_feastSnapshotAlwaysTrueCreationStoreStillRequiresMeasuredOwnerOnlyProof() throws Exception {
        // Patrol P2: a custom FeastSnapshotCreationPermissionStore is only an
        // additional gate. Even a store that always returns true must fail when
        // the production read-only owner-only measurement of the parent or the
        // created file is unproven; the failing direction (false/throwing
        // store) stays unchanged, and true passes only when actually measured.
        UUID owner = UUID.randomUUID();
        long now = 1_700_006_200_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-always-true-store", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        UserPrincipal discoveredOther = probeOtherPrincipalForTest(temp);
        boolean fileKeyAvailable = probeFeastSnapshotFileKeyAvailableForTest();

        FeastDisplayManager.FeastSnapshotCreationPermissionStore alwaysTrueStore =
                new FeastDisplayManager.FeastSnapshotCreationPermissionStore() {
                    @Override
                    public boolean ensureAndVerifyParentOwnerOnly(Path parent) {
                        return true;
                    }

                    @Override
                    public boolean verifyCreatedFileOwnerOnly(Path parent, Path created) {
                        return true;
                    }
                };

        // (a) Unproven parent: the always-true store must not create the file.
        Path unprovenDir = temp.resolve("snapshots-always-true-parent");
        Files.createDirectories(unprovenDir);
        boolean parentWidened = widenFeastSnapshotPathForTest(unprovenDir, discoveredOther);
        Path unprovenTarget = unprovenDir.resolve("cooking-feast-recovery-always-true-parent.snapshot");
        try {
            boolean unprovenSaved = FeastDisplayManager.saveFeastSnapshotDurably(
                    unprovenTarget, content, null, alwaysTrueStore);
            if (parentWidened) {
                assertFalse(unprovenSaved,
                        "always-true creation store must fail against an unproven parent");
                assertFalse(Files.exists(unprovenTarget),
                        "unproven parent: no snapshot file may be created");
            } else if (unprovenSaved) {
                assertFeastSnapshotStrictInvariant(unprovenTarget);
            }
        } finally {
            // Test cleanup only (after the assertions above): widening replaced
            // the directory ACL with owner READ/WRITE only (no DELETE), which
            // blocks JUnit @TempDir deletion of snapshots-always-true-parent.
            // Restore strict owner-only access (owner DELETE included) so the
            // temp directory is deletable; a leftover file from a failed
            // assertion is restored and removed best-effort first.
            if (parentWidened) {
                restoreWidenedFeastSnapshotFileForTest(unprovenTarget);
            }
            FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(unprovenDir);
        }

        // (b) Tampered created file: verification widens the just-created file
        // and then lies true -- the production read-only measurement must still
        // refuse; the created file is removed only on a trusted fileKey match
        // and otherwise retained widened/untouched (受付e1916442).
        Path tamperDir = temp.resolve("snapshots-always-true-created");
        Files.createDirectories(tamperDir);
        assertTrue(FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(tamperDir));
        boolean[] tampered = {false};
        FeastDisplayManager.FeastSnapshotCreationPermissionStore tamperStore =
                new FeastDisplayManager.FeastSnapshotCreationPermissionStore() {
                    @Override
                    public boolean ensureAndVerifyParentOwnerOnly(Path parent) {
                        return FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(parent);
                    }

                    @Override
                    public boolean verifyCreatedFileOwnerOnly(Path parent, Path created) {
                        tampered[0] = widenFeastSnapshotPathForTest(created, discoveredOther);
                        return true;
                    }
                };
        Path tamperTarget = tamperDir.resolve("cooking-feast-recovery-always-true-created.snapshot");
        try {
            boolean tamperSaved = FeastDisplayManager.saveFeastSnapshotDurably(
                    tamperTarget, content, null, tamperStore);
            if (tampered[0]) {
                assertFalse(tamperSaved,
                        "always-true created-file verification must not pass an actually widened file");
                if (fileKeyAvailable) {
                    assertFalse(Files.exists(tamperTarget),
                            "refused created file must be removed (trusted fileKey cleanup)");
                } else {
                    assertTrue(Files.exists(tamperTarget),
                            "without a trusted fileKey the refused file must be retained");
                    assertFalse(isFeastSnapshotOwnerOnlyEffectiveForTest(tamperTarget),
                            "without a trusted fileKey cleanup must not strict-restore "
                                    + "(file stays widened/untouched)");
                }
            } else if (tamperSaved) {
                assertFeastSnapshotStrictInvariant(tamperTarget);
            }
        } finally {
            // Normally the production same-entity cleanup already deleted the
            // refused file. This failure-path guard only runs when a widened
            // leftover (owner without DELETE) remains, so @TempDir deletion
            // cannot fail secondarily and mask the assertion above.
            if (tampered[0]) {
                restoreWidenedFeastSnapshotFileForTest(tamperTarget);
            }
        }

        // (c) Positive control: the same always-true store succeeds only because
        // the parent and created file genuinely measure owner-only.
        Path okDir = temp.resolve("snapshots-always-true-ok");
        Files.createDirectories(okDir);
        assertTrue(FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(okDir));
        Path okTarget = okDir.resolve("cooking-feast-recovery-always-true-ok.snapshot");
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(okTarget, content, null, alwaysTrueStore),
                "custom true plus measured owner-only proof must succeed");
        assertArrayEquals(content, Files.readAllBytes(okTarget));
        assertFeastSnapshotStrictInvariant(okTarget);

        // Source pins: both creation gates AND the production read-only proof.
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        int ensureWrapper = source.indexOf("private static boolean ensureCreationParentOwnerOnly(");
        int verifyWrapper = source.indexOf("private static boolean verifyCreationFileOwnerOnly(", ensureWrapper);
        assertTrue(ensureWrapper >= 0 && verifyWrapper > ensureWrapper,
                "creation parent/verify wrappers not found");
        assertTrue(source.substring(ensureWrapper, verifyWrapper)
                        .contains("isFeastSnapshotParentOwnerOnlyReadOnly(parent)"),
                "custom parent gate must be ANDed with the production read-only parent measurement");
        int verifyWrapperEnd = source.indexOf("\n    /**", verifyWrapper);
        assertTrue(source.substring(verifyWrapper, verifyWrapperEnd)
                        .contains("verifyFeastSnapshotCreatedOwnerOnly(parent, target)"),
                "custom created-file gate must be ANDed with the production read-only verification");
    }

    @Test
    void p2_feastSnapshotAlwaysTrueReuseStoreStillRequiresProductionStrictProof() throws Exception {
        // Patrol P2 (additional): the identical-content reuse path must not
        // trust a custom FeastSnapshotPermissionStore returning true on its
        // own. The custom store is only an additional gate; the production
        // strict owner-only re-tightening + read-back
        // (restrictFeastSnapshotAccessStrict) must always run ANDed. A
        // pre-existing file with correct content but an ACL widened to
        // another principal's READ must therefore either be re-tightened by
        // that production proof before acceptance, or refused when the
        // production proof cannot verify -- never accepted unverified.
        // 受付e1916442: re-tightening additionally requires a non-null trusted
        // fileKey; without one the widened file is refused untouched.
        // 追加P2: without a trusted fileKey a non-production custom store is
        // refused without being called at all (its contract may change
        // permissions), even when the file is already owner-only -- only the
        // production store may reuse there, on the read-only measurement.
        UUID owner = UUID.randomUUID();
        long now = 1_700_006_500_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-reuse-always-true", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path dir = temp.resolve("snapshots-reuse-always-true");
        Files.createDirectories(dir);
        Path target = dir.resolve("cooking-feast-recovery-" + parentId + ".snapshot");

        // Existing correct-content file, strictly owner-only proven.
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                "initial durable save must succeed with proven owner-only permissions");
        assertArrayEquals(content, Files.readAllBytes(target));
        assertFeastSnapshotStrictInvariant(target);

        // Widen its effective access (POSIX other-read, else another
        // principal's ACL READ_DATA), then try identical-content reuse
        // through a store that unconditionally returns true.
        UserPrincipal discoveredOther = probeOtherPrincipalForTest(temp);
        boolean fileKeyAvailable = probeFeastSnapshotFileKeyAvailableForTest();
        boolean widened = widenFeastSnapshotPathForTest(target, discoveredOther);
        try {
            AtomicBoolean alwaysTrueCalled = new AtomicBoolean();
            boolean reused = FeastDisplayManager.saveFeastSnapshotDurably(target, content, p -> {
                alwaysTrueCalled.set(true);
                return true;
            });
            if (fileKeyAvailable) {
                assertTrue(alwaysTrueCalled.get(),
                        "with a trusted fileKey the custom store runs as the additional gate");
                assertTrue(reused,
                        "always-true reuse store must succeed only after production strict"
                                + " re-tightening re-proves owner-only access");
                assertArrayEquals(content, Files.readAllBytes(target));
                assertFeastSnapshotStrictInvariant(target);
            } else {
                // 追加P2: no trusted fileKey = the non-production custom store is
                // never called and never authorizes reuse (its contract may
                // change permissions) -- widened or already owner-only alike.
                assertFalse(alwaysTrueCalled.get(),
                        "without a trusted fileKey a non-production custom store must never be called");
                assertFalse(reused,
                        "without a trusted fileKey a non-production custom store must be refused "
                                + "without any permission change");
                if (widened) {
                    assertFalse(isFeastSnapshotOwnerOnlyEffectiveForTest(target),
                            "widened file must remain untouched (still widened) without a trusted fileKey");
                    // Test-side strict restore before the content check: the
                    // widened Windows ACL (owner READ/WRITE_DATA without
                    // SYNCHRONIZE) denies even the owner's read
                    // (AccessDeniedException). The finally below then removes
                    // the restored file, keeping @TempDir cleanup reliable.
                    restoreFeastSnapshotStrictOnlyForTest(target);
                }
                assertFeastSnapshotStrictInvariant(target);
                assertArrayEquals(content, Files.readAllBytes(target));
            }
            // Failure direction maintained: false/throwing custom stores refuse.
            AtomicBoolean falseCalled = new AtomicBoolean();
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(target, content, p -> {
                falseCalled.set(true);
                return false;
            }), "false-returning reuse store must refuse identical-content reuse");
            AtomicBoolean throwingCalled = new AtomicBoolean();
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(target, content, p -> {
                throwingCalled.set(true);
                throw new IllegalStateException("injected reuse permission failure");
            }), "throwing reuse store must refuse identical-content reuse");
            if (fileKeyAvailable) {
                assertTrue(falseCalled.get() && throwingCalled.get(),
                        "with a trusted fileKey false/throwing stores are consulted and refuse");
            } else {
                assertFalse(falseCalled.get(),
                        "without a trusted fileKey a false custom store must never be called");
                assertFalse(throwingCalled.get(),
                        "without a trusted fileKey a throwing custom store must never be called");
            }
            assertFeastSnapshotStrictInvariant(target);
            assertArrayEquals(content, Files.readAllBytes(target));
            // Production positive control: the DEFAULT store reuses the strict
            // file in both environments (trusted strict re-proof, or the
            // read-only measurement without a trusted fileKey).
            assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                    "production DEFAULT reuse must succeed on the proven strict file");
            assertFeastSnapshotStrictInvariant(target);
            assertArrayEquals(content, Files.readAllBytes(target));
        } finally {
            // Test cleanup only (after the assertions above): if production
            // tightening left the widened ACL in place, restore strict
            // owner-only access so @TempDir deletion cannot fail secondarily
            // and mask the result; on the success path this simply removes
            // the strict temp snapshot.
            if (widened) {
                restoreWidenedFeastSnapshotFileForTest(target);
            }
        }

        // Source pin: the reuse wrapper ANDs the custom store gate with the
        // production strict restriction + read-back (custom first, so the
        // failing direction still short-circuits to refusal). That ANDing
        // applies only in the trusted-fileKey branch (追加P2 pins below).
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        int reuseWrapper = source.indexOf(
                "private static boolean enforceOwnerOnly(FeastSnapshotPermissionStore store, Path target, Logger log)");
        assertTrue(reuseWrapper >= 0, "reuse permission wrapper not found");
        int reuseWrapperEnd = source.indexOf("\n    /**", reuseWrapper);
        assertTrue(reuseWrapperEnd > reuseWrapper, "reuse permission wrapper end not found");
        String reuseBody = source.substring(reuseWrapper, reuseWrapperEnd).replace("\r\n", "\n");
        int customGate = reuseBody.indexOf("store.enforceOwnerOnly(target)");
        int productionGate = reuseBody.indexOf("restrictFeastSnapshotAccessStrict(target)");
        assertTrue(customGate >= 0 && productionGate > customGate,
                "reuse must AND the custom store gate with production strict"
                        + " owner-only re-tightening + read-back");
        // 受付e1916442 pins: trusted fileKey confirmation precedes every reuse
        // permission change; without one only the read-only measurement may
        // authorize reuse, and the trusted key is re-confirmed afterwards.
        int trustedGate = reuseBody.indexOf("feastSnapshotTrustedFileKey(target)");
        int readOnlyGate = reuseBody.indexOf(
                "isFeastSnapshotOwnerOnlyEffective(\n                    target, FEAST_SNAPSHOT_FILE_POSIX_PERMISSIONS)");
        assertTrue(trustedGate >= 0 && trustedGate < customGate,
                "reuse must confirm the trusted fileKey before any permission change");
        assertTrue(readOnlyGate > trustedGate && readOnlyGate < customGate,
                "without a trusted fileKey only the read-only owner-only measurement may authorize reuse");
        // 追加P2 pin: in the no-fileKey branch a non-production custom store is
        // refused before any call (never invoked, never re-measured); the only
        // custom call left in the wrapper is the trusted-fileKey branch.
        String noKeyBranch = reuseBody.substring(trustedGate, customGate);
        assertTrue(noKeyBranch.contains("store != DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE"),
                "without a trusted fileKey a non-production custom store must be refused");
        assertFalse(noKeyBranch.contains("store.enforceOwnerOnly(target)"),
                "without a trusted fileKey the custom store must never be called");
        int trustedRecheck = reuseBody.indexOf(
                "hasSameTrustedFeastSnapshotFileKey(target, trustedFileKey)", productionGate);
        assertTrue(trustedRecheck > productionGate,
                "the trusted fileKey must be re-confirmed after production re-tightening");
    }

    @Test
    void p1_feastSnapshotWriteForceFailureRemovesPartialFileAndDeniesWithoutDbChange() throws Exception {
        // Patrol P1: a failure mid-write or in force(true) must not leave a
        // partial/complete snapshot file behind -- under a trusted identity
        // only (受付e1916442). The created file is removed regardless of size
        // only while the non-null trusted fileKey captured at creation still
        // matches; a replaced path is never deleted, and where no trusted
        // fileKey exists (Windows) creationTime never substitutes, so the
        // refused file is retained creation-time owner-only for manual
        // reconciliation (test-side cleanup then removes it). The staged
        // operation must DENY with no DB change and no handoff either way.
        UUID owner = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long now = 1_700_006_300_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-write-fail", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        Path dir = temp.resolve("snapshots-write-fail");
        Files.createDirectories(dir);
        boolean fileKeyAvailable = probeFeastSnapshotFileKeyAvailableForTest();
        byte[] partial = "PARTIAL".getBytes(StandardCharsets.UTF_8);

        // Write-loop IOException after a partial write.
        Path writeIoTarget = dir.resolve("cooking-feast-recovery-write-io.snapshot");
        assertFeastSaveFailsWithHook(writeIoTarget, content,
                new FeastDisplayManager.FeastSnapshotChannelHook() {
                    @Override
                    public void beforeWrite(Path target, FileChannel channel) throws IOException {
                        channel.write(ByteBuffer.wrap(partial));
                        throw new IOException("injected write failure");
                    }
                });
        assertFeastRefusedCreatedFileOutcome(writeIoTarget, fileKeyAvailable,
                "partial file from a failed write");
        cleanupRetainedFeastSnapshotForTest(writeIoTarget);

        // Write-loop RuntimeException after a partial write.
        Path writeRuntimeTarget = dir.resolve("cooking-feast-recovery-write-runtime.snapshot");
        assertFeastSaveFailsWithHook(writeRuntimeTarget, content,
                new FeastDisplayManager.FeastSnapshotChannelHook() {
                    @Override
                    public void beforeWrite(Path target, FileChannel channel) throws IOException {
                        channel.write(ByteBuffer.wrap(partial));
                        throw new IllegalStateException("injected write runtime failure");
                    }
                });
        assertFeastRefusedCreatedFileOutcome(writeRuntimeTarget, fileKeyAvailable,
                "partial file from a throwing write hook");
        cleanupRetainedFeastSnapshotForTest(writeRuntimeTarget);

        // force(true) IOException after the complete content was written.
        Path forceIoTarget = dir.resolve("cooking-feast-recovery-force-io.snapshot");
        assertFeastSaveFailsWithHook(forceIoTarget, content,
                new FeastDisplayManager.FeastSnapshotChannelHook() {
                    @Override
                    public void beforeWrite(Path target, FileChannel channel) {
                    }

                    @Override
                    public void beforeForce(Path target, FileChannel channel) throws IOException {
                        throw new IOException("injected force failure");
                    }
                });
        assertFeastRefusedCreatedFileOutcome(forceIoTarget, fileKeyAvailable,
                "complete file from a failed force");
        cleanupRetainedFeastSnapshotForTest(forceIoTarget);

        // force LinkageError after the complete content was written.
        Path forceLinkTarget = dir.resolve("cooking-feast-recovery-force-linkage.snapshot");
        assertFeastSaveFailsWithHook(forceLinkTarget, content,
                new FeastDisplayManager.FeastSnapshotChannelHook() {
                    @Override
                    public void beforeWrite(Path target, FileChannel channel) {
                    }

                    @Override
                    public void beforeForce(Path target, FileChannel channel) {
                        throw new LinkageError("injected force linkage failure");
                    }
                });
        assertFeastRefusedCreatedFileOutcome(forceLinkTarget, fileKeyAvailable,
                "complete file from a LinkageError at force");
        cleanupRetainedFeastSnapshotForTest(forceLinkTarget);

        // Replaced path: cleanup must never delete a different entity -- the
        // trusted fileKey mismatch (where replacement is possible) preserves
        // it. (On Windows the open held-channel file cannot be unlinked, so
        // the replacement simply does not happen there; with no trusted
        // fileKey the original is then retained untouched instead of removed.)
        Path replacedTarget = dir.resolve("cooking-feast-recovery-replaced.snapshot");
        byte[] replacementBytes = "REPLACEMENT-DO-NOT-DELETE".getBytes(StandardCharsets.UTF_8);
        boolean[] replaced = {false};
        assertFeastSaveFailsWithHook(replacedTarget, content,
                new FeastDisplayManager.FeastSnapshotChannelHook() {
                    @Override
                    public void beforeWrite(Path target, FileChannel channel) throws IOException {
                        channel.write(ByteBuffer.wrap(partial));
                        try {
                            Files.delete(target);
                            Files.write(target, replacementBytes);
                            replaced[0] = true;
                        } catch (IOException | RuntimeException ignored) {
                            // Replacement unavailable on this platform (e.g. the
                            // open file cannot be unlinked on Windows).
                        }
                        throw new IOException("injected write failure after replacement attempt");
                    }
                });
        if (replaced[0]) {
            assertArrayEquals(replacementBytes, Files.readAllBytes(replacedTarget),
                    "cleanup must never delete a replaced different entity "
                            + "(trusted fileKey mismatch leaves it untouched)");
        } else if (fileKeyAvailable) {
            assertFalse(Files.exists(replacedTarget),
                    "same-entity partial file must be removed when replacement was impossible");
        } else {
            assertFeastRefusedCreatedFileOutcome(replacedTarget, fileKeyAvailable,
                    "same-entity partial file when replacement was impossible");
            cleanupRetainedFeastSnapshotForTest(replacedTarget);
        }

        // Staged: force failure DENIES with no DB change, no handoff; the refused
        // file is removed only on a trusted fileKey match, else retained (e1916442).
        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-feast-write-fail.db"))) {
            db.insertFeast(feastRow("feast-write-fail-db", owner, 1, 6, now));
            CookingDatabase.PlacedFeastRow rowBefore = db.findFeast("feast-write-fail-db").orElseThrow();
            AtomicInteger handoffs = new AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<String> parentRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            FeastDisplayManager.FeastSnapshotStore writeFailingStore =
                    (t, c) -> FeastDisplayManager.saveFeastSnapshotDurably(t, c);
            FeastDisplayManager.setFeastSnapshotChannelHookForTest(
                    new FeastDisplayManager.FeastSnapshotChannelHook() {
                        @Override
                        public void beforeWrite(Path target, FileChannel channel) {
                        }

                        @Override
                        public void beforeForce(Path target, FileChannel channel) throws IOException {
                            throw new IOException("injected staged force failure");
                        }
                    });
            FeastDisplayManager.FeastStageOutcome outcome;
            try {
                outcome = FeastDisplayManager.executeStagedOperation(
                        db.operationJournal(), "FEAST_EAT", "feast-write-fail-db", player.toString(),
                        "serving", now,
                        () -> true,
                        () -> db.deleteFeast("feast-write-fail-db"),
                        () -> handoffs.incrementAndGet(),
                        pid -> {
                            parentRef.set(pid);
                            return new FeastDisplayManager.FeastRecoverySnapshot(pid, "FEAST_EAT",
                                    "feast-write-fail-db", player.toString(), "serving", rowBefore, null,
                                    "ITEM_UNAVAILABLE", null, true);
                        },
                        writeFailingStore);
            } finally {
                FeastDisplayManager.setFeastSnapshotChannelHookForTest(null);
            }
            assertEquals(FeastDisplayManager.FeastStageOutcome.DENIED, outcome,
                    "write/force failure must deny the staged operation");
            assertEquals(0, handoffs.get(), "write/force failure must never hand off");
            assertEquals(1, db.findFeast("feast-write-fail-db").orElseThrow().servingsLeft(),
                    "write/force failure must never delete the row");
            assertSnapshotDenied(db, parentRef.get(), "feast-write-fail-db");
            Path stagedSnapshot = FeastDisplayManager.feastRecoverySnapshotPath(
                    db.operationJournal(), parentRef.get());
            assertFeastRefusedCreatedFileOutcome(stagedSnapshot, fileKeyAvailable,
                    "staged write/force failure");
            cleanupRetainedFeastSnapshotForTest(stagedSnapshot);
            assertTrue(FeastDisplayManager.collectHeldFeastIds(db.operationJournal().readOperations()).isEmpty(),
                    "write-failure-DENIED feasts are not held (nothing was applied)");
        }

        // Hook cleared: a normal durable save succeeds again.
        Path okTarget = dir.resolve("cooking-feast-recovery-write-fail-ok.snapshot");
        assertTrue(FeastDisplayManager.saveFeastSnapshotDurably(okTarget, content),
                "durable save must succeed again once the failure hook is cleared");
        assertArrayEquals(content, Files.readAllBytes(okTarget));

        // Source pins: trusted-fileKey any-size cleanup + inner catch coverage.
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        int deleteStart = source.indexOf("private static void deleteCreatedSnapshotIfSameEntity(");
        int deleteEnd = source.indexOf("private static Object feastSnapshotFileIdentity(", deleteStart);
        assertTrue(deleteStart >= 0 && deleteEnd > deleteStart, "same-entity cleanup method not found");
        String deleteBody = source.substring(deleteStart, deleteEnd);
        assertFalse(deleteBody.contains("attrs.size()"),
                "cleanup must not be limited to empty files");
        assertTrue(deleteBody.contains(
                        "hasSameTrustedFeastSnapshotFileKey(target, expectedTrustedFileKey)"),
                "cleanup must require the held non-null trusted fileKey (NOFOLLOW)");
        assertFalse(deleteBody.contains("feastSnapshotFileIdentity"),
                "cleanup must never authorize via the creationTime-fallback identity token");
        assertFalse(deleteBody.contains("creationTime"),
                "cleanup must never authorize via creationTime (受付e1916442)");
        assertTrue(source.contains("Object trustedFileKey = feastSnapshotTrustedFileKey(target)"),
                "the trusted fileKey must be captured at creation for cleanup authorization");
        int writeStart = source.indexOf("createdChannel.write(buffer)");
        int cleanupCall = source.indexOf("deleteCreatedSnapshotIfSameEntity(target, trustedFileKey)", writeStart);
        assertTrue(writeStart >= 0 && cleanupCall > writeStart, "write-to-cleanup region not found");
        assertTrue(source.substring(writeStart, cleanupCall)
                        .contains("catch (IOException | RuntimeException | LinkageError ex)"),
                "inner write/force catch must cover RuntimeException/LinkageError and reach the same cleanup");
    }

    @Test
    void p2_feastSnapshotCleanupRestoresStrictOwnerOnlyAndDeletesAclWidenedRefusedFile() throws Exception {
        // Cleanup regression: when the just-created file's ACL/Permissions were
        // widened after creation (owner lost DELETE on ACL platforms), the
        // first same-entity delete fails with AccessDenied and the refused
        // empty/partial file used to survive (also breaking JUnit temp
        // cleanup). Cleanup must re-prove the held trusted fileKey, restore
        // strict owner-only access for cleanup only, re-prove the trusted
        // fileKey, and retry the delete -- the save still refuses. A symlinked,
        // non-regular or replaced path fails every trusted re-check and is
        // never touched (no restrict, no delete). 受付e1916442: where no trusted
        // fileKey exists (Windows) none of that runs -- the refused file is
        // retained untouched (still widened if the hook widened it) and only
        // the test-side cleanup below restores/removes it. This scenario
        // reaches the same cleanup through a force failure; the
        // verification-refusal path is covered by
        // p2_feastSnapshotAlwaysTrueCreationStore... (b).
        UUID owner = UUID.randomUUID();
        long now = 1_700_006_400_000L;
        CookingDatabase.PlacedFeastRow row = feastRow("feast-cleanup-acl", owner, 2, 6, now);
        String parentId = UUID.randomUUID().toString();
        FeastDisplayManager.FeastRecoverySnapshot snap = new FeastDisplayManager.FeastRecoverySnapshot(
                parentId, "FEAST_RECLAIM", row.id(), owner.toString(), "feast-item", row,
                Base64.getEncoder().encodeToString("stored-item".getBytes(StandardCharsets.UTF_8)), null, null, true);
        byte[] content = FeastDisplayManager.encodeFeastRecoverySnapshotBytes(snap);
        UserPrincipal discoveredOther = probeOtherPrincipalForTest(temp);
        boolean fileKeyAvailable = probeFeastSnapshotFileKeyAvailableForTest();
        Path dir = temp.resolve("snapshots-cleanup-acl");
        Files.createDirectories(dir);
        assertTrue(FeastDisplayManager.ensureFeastSnapshotParentOwnerOnly(dir));
        Path target = dir.resolve("cooking-feast-recovery-cleanup-acl.snapshot");
        boolean[] widened = {false};
        try {
            assertFeastSaveFailsWithHook(target, content,
                    new FeastDisplayManager.FeastSnapshotChannelHook() {
                        @Override
                        public void beforeWrite(Path hookTarget, FileChannel channel) {
                        }

                        @Override
                        public void beforeForce(Path hookTarget, FileChannel channel) throws IOException {
                            widened[0] = widenFeastSnapshotPathForTest(hookTarget, discoveredOther);
                            throw new IOException("injected force failure after widening");
                        }
                    });
            // With a trusted fileKey the file must be gone whether or not
            // widening was available here: on POSIX the widened mode still
            // deletes directly, on ACL platforms the cleanup-only strict
            // restore + retry is what removes it. Without a trusted fileKey
            // (受付e1916442) production cleanup must not delete and must not
            // strict-restore: the file is retained exactly as left.
            if (fileKeyAvailable) {
                assertFalse(Files.exists(target),
                        "refused created file must be removed even after its ACL was widened"
                                + " (widened=" + widened[0] + ")");
            } else {
                assertTrue(Files.exists(target),
                        "without a trusted fileKey cleanup must retain the refused file untouched");
                if (widened[0]) {
                    assertFalse(isFeastSnapshotOwnerOnlyEffectiveForTest(target),
                            "without a trusted fileKey cleanup must not strict-restore "
                                    + "(file stays widened/untouched)");
                } else {
                    assertTrue(isFeastSnapshotOwnerOnlyEffectiveForTest(target),
                            "retained file must stay creation-time owner-only");
                }
            }
        } finally {
            // Normally the production cleanup already deleted the refused
            // file (trusted fileKey environments). Test-side cleanup only:
            // any retained/widened leftover (owner without DELETE) is
            // restored and removed here so @TempDir deletion cannot fail
            // secondarily and mask the assertion above.
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                restoreWidenedFeastSnapshotFileForTest(target);
            }
        }

        // Source pins: inside trusted cleanup only, order must be
        // delete attempt -> trusted re-proof -> strict restore -> trusted
        // re-proof -> delete retry (受付e1916442).
        Path feastSource = Path.of("src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        if (!Files.exists(feastSource)) {
            feastSource = Path.of("fugu-cooking/src/main/java/dev/fugu/cooking/feast/FeastDisplayManager.java");
        }
        assumeTrue(Files.exists(feastSource), "FeastDisplayManager source not on disk (test working dir differs)");
        String source = Files.readString(feastSource, StandardCharsets.UTF_8);
        int deleteStart = source.indexOf("private static void deleteCreatedSnapshotIfSameEntity(");
        int deleteEnd = source.indexOf("private static Object feastSnapshotFileIdentity(", deleteStart);
        assertTrue(deleteStart >= 0 && deleteEnd > deleteStart, "same-entity cleanup method not found");
        String deleteBody = source.substring(deleteStart, deleteEnd);
        int firstDelete = deleteBody.indexOf("Files.deleteIfExists(target)");
        int restrictCleanup = deleteBody.indexOf("restrictFeastSnapshotAccessStrict(target)");
        int recheckBeforeRestrict = deleteBody.lastIndexOf(
                "hasSameTrustedFeastSnapshotFileKey(target, expectedTrustedFileKey)", restrictCleanup);
        int recheckAfterRestrict = deleteBody.indexOf(
                "hasSameTrustedFeastSnapshotFileKey(target, expectedTrustedFileKey)", restrictCleanup);
        int retryDelete = deleteBody.indexOf("Files.deleteIfExists(target)", restrictCleanup);
        assertTrue(firstDelete >= 0 && recheckBeforeRestrict > firstDelete
                        && restrictCleanup > recheckBeforeRestrict
                        && recheckAfterRestrict > restrictCleanup
                        && retryDelete > recheckAfterRestrict,
                "cleanup must re-prove the trusted fileKey, restore strict owner-only "
                        + "(cleanup only), re-prove it, then retry the delete");
        assertFalse(deleteBody.contains("feastSnapshotFileIdentity"),
                "cleanup must never authorize via the creationTime-fallback identity token");
        assertFalse(deleteBody.contains("creationTime"),
                "cleanup must never authorize via creationTime (受付e1916442)");
        // Trusted-key helper pin: only a non-null provider fileKey, never a fallback.
        int trustedDef = source.indexOf("private static Object feastSnapshotTrustedFileKey(");
        int trustedEnd = source.indexOf("private static boolean hasSameTrustedFeastSnapshotFileKey(",
                trustedDef);
        assertTrue(trustedDef >= 0 && trustedEnd > trustedDef, "trusted fileKey helper not found");
        String trustedBody = source.substring(trustedDef, trustedEnd);
        assertTrue(trustedBody.contains("return attrs.fileKey()"),
                "trusted identity must be the provider fileKey only");
        assertFalse(trustedBody.contains("creationTime"),
                "trusted identity must never fall back to creationTime");
    }

    private static void assertFeastSaveFailsWithHook(
            Path target, byte[] content, FeastDisplayManager.FeastSnapshotChannelHook hook) {
        try {
            FeastDisplayManager.setFeastSnapshotChannelHookForTest(hook);
            assertFalse(FeastDisplayManager.saveFeastSnapshotDurably(target, content),
                    "injected write/force failure must refuse the save");
        } finally {
            FeastDisplayManager.setFeastSnapshotChannelHookForTest(null);
        }
    }

    /**
     * 受付e1916442 environment probe: {@code true} only when this filesystem's
     * provider exposes a non-null {@code fileKey()} for a regular file
     * (Windows JDK 25 measured {@code null}). Cleanup/reuse permission-change
     * expectations branch on this; creation-time proof and held-channel
     * writes must work in both environments.
     */
    private boolean probeFeastSnapshotFileKeyAvailableForTest() {
        try {
            Path probe = temp.resolve("filekey-probe-" + UUID.randomUUID() + ".txt");
            Files.write(probe, new byte[] {1});
            boolean available = Files.readAttributes(
                    probe, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey() != null;
            Files.deleteIfExists(probe);
            return available;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    /** Read-only strict owner-only measurement for tests (every present view must prove). */
    private static boolean isFeastSnapshotOwnerOnlyEffectiveForTest(Path target) throws Exception {
        boolean proven = false;
        PosixFileAttributeView posixView = Files.getFileAttributeView(
                target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posixView != null) {
            try {
                if (!"rw-------".equals(PosixFilePermissions.toString(
                        posixView.readAttributes().permissions()))) {
                    return false;
                }
                proven = true;
            } catch (IOException | RuntimeException ignored) {
                return false;
            }
        }
        AclFileAttributeView aclView = Files.getFileAttributeView(
                target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (aclView != null) {
            try {
                UserPrincipal owner = aclView.getOwner();
                if (owner == null || !FeastDisplayManager.isOwnerOnlyAclEffective(
                        owner, aclView.getAcl())) {
                    return false;
                }
                proven = true;
            } catch (IOException | RuntimeException ignored) {
                return false;
            }
        }
        return proven;
    }

    /**
     * Failed-save cleanup outcome (受付e1916442): with a trusted fileKey the
     * refused created file is removed on match; without one it is retained
     * untouched and still creation-time owner-only. Caller runs the test-side
     * cleanup helper after asserting.
     */
    private static void assertFeastRefusedCreatedFileOutcome(
            Path target, boolean fileKeyAvailable, String label) throws Exception {
        if (fileKeyAvailable) {
            assertFalse(Files.exists(target, LinkOption.NOFOLLOW_LINKS),
                    label + ": trusted fileKey match must remove the refused created file");
        } else {
            assertTrue(Files.exists(target, LinkOption.NOFOLLOW_LINKS),
                    label + ": without a trusted fileKey the refused file must be retained untouched");
            assertTrue(isFeastSnapshotOwnerOnlyEffectiveForTest(target),
                    label + ": retained file must stay creation-time owner-only");
        }
    }

    /** Test-only cleanup: removes a production-retained refused file so @TempDir can be cleaned. */
    private static void cleanupRetainedFeastSnapshotForTest(Path target) {
        try {
            if (target != null && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target);
            }
        } catch (IOException | RuntimeException ignored) {
            restoreWidenedFeastSnapshotFileForTest(target);
        }
    }

    /** Test-only setup/cleanup: strict-restores a file without deleting it (mid-test normalization). */
    private static void restoreFeastSnapshotStrictOnlyForTest(Path target) {
        try {
            if (target != null && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                FeastDisplayManager.restrictFeastSnapshotAccessStrict(target);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Best effort only; the following invariant assertion decides.
        }
    }

    /** Discovers a real non-owner principal from a default-ACL probe file, where one is exposed. */
    private static UserPrincipal probeOtherPrincipalForTest(Path probeDirectory) {
        try {
            Path probe = probeDirectory.resolve("acl-probe-" + UUID.randomUUID() + ".txt");
            Files.write(probe, new byte[] {1});
            AclFileAttributeView aclView = Files.getFileAttributeView(
                    probe, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (aclView == null) {
                return null;
            }
            UserPrincipal probeOwner = aclView.getOwner();
            for (AclEntry entry : aclView.getAcl()) {
                if (entry.principal() != null && probeOwner != null
                        && !probeOwner.getName().equalsIgnoreCase(entry.principal().getName())) {
                    return entry.principal();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // No discoverable other principal on this platform.
        }
        return null;
    }

    /** Widens a path for tests (POSIX other-read, else an ACL READ_DATA grant to a non-owner). */
    private static boolean widenFeastSnapshotPathForTest(Path path, UserPrincipal otherPrincipal) {
        try {
            PosixFileAttributeView posixView = Files.getFileAttributeView(
                    path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (posixView != null) {
                posixView.setPermissions(PosixFilePermissions.fromString("rw-r--r--"));
                return true;
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through to the ACL widening below.
        }
        try {
            AclFileAttributeView aclView = Files.getFileAttributeView(
                    path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (aclView != null && otherPrincipal != null) {
                UserPrincipal fileOwner = aclView.getOwner();
                if (fileOwner != null) {
                    aclView.setAcl(List.of(
                            feastAclEntry(AclEntryType.ALLOW, fileOwner,
                                    AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA),
                            feastAclEntry(AclEntryType.ALLOW, otherPrincipal,
                                    AclEntryPermission.READ_DATA)));
                    return true;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Widening unavailable on this platform.
        }
        return false;
    }

    /**
     * Test cleanup only: a path widened by {@link #widenFeastSnapshotPathForTest}
     * lost the owner's DELETE permission, so JUnit {@code @TempDir} cannot
     * delete it. Restores strict owner-only access (owner DELETE included) and
     * removes the file best-effort. Never throws, so it cannot mask the test's
     * own result. Call only after the test's assertions have run.
     */
    private static void restoreWidenedFeastSnapshotFileForTest(Path path) {
        try {
            if (path != null && Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                FeastDisplayManager.restrictFeastSnapshotAccessStrict(path);
                try {
                    Files.deleteIfExists(path);
                } catch (IOException | RuntimeException ignored) {
                    // Best effort: @TempDir cleanup reports any remainder.
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Best effort only; never mask the test's own result.
        }
    }

    private static void assertFeastLifecycleGuardBefore(String source, String methodSignature, String tokenAfterGuard) {
        int method = source.indexOf(methodSignature);
        assertTrue(method >= 0, "method not found: " + methodSignature);
        int guard = source.indexOf("isLifecycleBlocked()", method);
        int token = source.indexOf(tokenAfterGuard, method);
        assertTrue(guard >= 0, "isLifecycleBlocked() guard not found in " + methodSignature);
        assertTrue(token >= 0, "token not found after " + methodSignature + ": " + tokenAfterGuard);
        assertTrue(guard < token,
                "guard must precede " + tokenAfterGuard + " in " + methodSignature);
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
