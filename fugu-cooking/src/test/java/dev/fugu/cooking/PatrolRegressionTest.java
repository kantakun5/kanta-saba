package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.buff.BuffProtectionLogic;
import dev.fugu.cooking.buff.BuffProtectionLogic.ActiveEffect;
import dev.fugu.cooking.buff.BuffProtectionLogic.PersistedBuffState;
import dev.fugu.cooking.buff.BuffProtectionLogic.RemovalPlan;
import dev.fugu.cooking.buff.BuffProtectionLogic.TrackedEffect;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedSkilletRow;
import dev.fugu.cooking.db.CookingDatabase.PlantedCropRow;
import dev.fugu.cooking.farming.CropManager;
import dev.fugu.cooking.farming.IngredientDropListener;
import dev.fugu.cooking.farming.IngredientDropListener.DropEligibility;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import dev.fugu.cooking.station.CauldronCookingManager;
import dev.fugu.cooking.station.CookCompletionCallback;
import dev.fugu.cooking.station.DropAbsorptionLogic;
import dev.fugu.cooking.station.SkilletCookingManager;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
