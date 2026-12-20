package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionsQolQueryBridge;
import dev.fugu.potions.PotionTuning;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-308 Lane 2: 呼出元副作用ゲート（2 正本独立縮退・設置/撤去遮断・素材消費/偽成功通知遮断）。
 * {@link AlchemyRegionGuardTest} と同様の軽量 JDK Proxy モックで検証する（skip 0 件）。
 */
class PotionsB308CallerGatesTest {
    @AfterEach
    void resetBossGate() {
        AlchemyRecipeCatalog.setBossPotionsEnabled(false);
    }

    // ---- 1. 2正本の独立性 -------------------------------------------------

    @Test
    void progressDegradedKeepsCauldronProtectionAndViceVersa(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("a"));
        try {
            UUID owner = UUID.randomUUID();
            AlchemyCauldronStore.FurnaceRecord rec = fx.putFurnace(owner);
            AlchemyFurnaceGeometry.BlockPos origin = rec.origin().toBlockPos();
            Block footprint = fx.world.world().getBlockAt(
                    AlchemyFurnaceGeometry.footprint(origin, rec.facing()).get(0).x(),
                    AlchemyFurnaceGeometry.footprint(origin, rec.facing()).get(0).y(),
                    AlchemyFurnaceGeometry.footprint(origin, rec.facing()).get(0).z());
            Block protectedBlock = fx.world.world().getBlockAt(
                    AlchemyFurnaceGeometry.requiredAir(origin, rec.facing()).get(0).x(),
                    AlchemyFurnaceGeometry.requiredAir(origin, rec.facing()).get(0).y(),
                    AlchemyFurnaceGeometry.requiredAir(origin, rec.facing()).get(0).z());

            fx.progress.markDegraded("test-progress-degraded");
            assertFalse(fx.manager.isProgressLoadedSuccessfully());
            assertTrue(fx.manager.isLoadedSuccessfully(), "cauldron store stays healthy independently");
            assertTrue(fx.manager.isFootprintBlock(footprint));
            assertTrue(fx.manager.isProtectedBlock(protectedBlock));
        } finally {
            fx.close();
        }

        Fixture fx2 = newFixture(dir.resolve("b"));
        try {
            fx2.cauldron.markDegraded("test-cauldron-degraded");
            assertFalse(fx2.manager.isLoadedSuccessfully());
            assertTrue(fx2.manager.isProgressLoadedSuccessfully(), "progress store stays healthy independently");
        } finally {
            fx2.close();
        }
    }

    // ---- 2. cauldronStore 劣化時の設置/撤去/エンティティ遮断 -------------

    @Test
    void degradedCauldronBlocksPlacementWithoutBarriersOrConsumption(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("place"));
        try {
            fx.cauldron.markDegraded("test-degraded");
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.CAULDRON, 1));
            Block clicked = fx.world.world().getBlockAt(0, 64, 0);

            assertTrue(fx.manager.tryPlaceFurnace(player.player, clicked, BlockFace.UP, EquipmentSlot.HAND));
            assertEquals(List.of(), fx.world.setTypeLog(), "BARRIER must not be written while degraded");
            assertEquals(0, fx.cauldron.countByOwner(player.uuid));
            assertEquals(0, player.mainHandSets.get(), "held furnace item must not be consumed");
            assertTrue(player.actionBars.contains(
                    "錬金炉データの読み込み異常により保護中のため設置できません"), player.actionBars.toString());
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedCauldronBlocksDoubleShiftLeftClickRemovalWithoutDuplication(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("remove"));
        try {
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            AlchemyCauldronStore.FurnaceRecord rec = fx.putFurnace(player.uuid);
            fx.cauldron.markDegraded("test-degraded");
            player.sneaking = true;

            AlchemyFurnaceGeometry.BlockPos cell =
                    AlchemyFurnaceGeometry.footprint(rec.origin().toBlockPos(), rec.facing()).get(0);
            Block footprint = fx.world.world().getBlockAt(cell.x(), cell.y(), cell.z());

            assertTrue(fx.manager.handleBlockLeftClick(player.player, footprint));
            assertTrue(fx.manager.handleBlockLeftClick(player.player, footprint));

            assertNotNull(fx.cauldron.findById(rec.id()), "furnace record must survive blocked removal");
            assertEquals(1, fx.cauldron.countByOwner(player.uuid));
            assertEquals(0, fx.hostFx.createCauldronCalls.get(), "no furnace item may be returned/duplicated");
            assertEquals(0, player.addItemCalls.get());
            assertEquals(List.of(), fx.world.setTypeLog(), "BARRIER blocks must not be removed");
            assertTrue(player.actionBars.contains(
                    "錬金炉データの読み込み異常により保護中のため撤去できません"), player.actionBars.toString());
            assertFalse(player.actionBars.stream().anyMatch(s -> s.contains("撤去しました")));
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedCauldronDoesNotRemoveFurnaceEntitiesOnClickOrLoad(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("entities"));
        try {
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            AlchemyCauldronStore.FurnaceRecord rec = fx.putFurnace(player.uuid);
            fx.cauldron.markDegraded("test-degraded");

            AtomicInteger removed = new AtomicInteger();
            ItemDisplay entity = makeFurnaceEntity(rec.id(), fx.world.world(), removed);

            assertTrue(fx.manager.handleEntityRightClick(player.player, entity, stack(Material.STONE, 1), EquipmentSlot.HAND));
            assertEquals(0, removed.get(), "right click must not remove furnace entity while degraded");
            assertTrue(player.actionBars.contains(
                    "錬金炉データの読み込み異常により保護中のため操作できません"), player.actionBars.toString());

            player.actionBars.clear();
            assertTrue(fx.manager.handleEntityLeftClick(player.player, entity));
            assertEquals(0, removed.get(), "left click must not remove furnace entity while degraded");
            assertTrue(player.actionBars.contains(
                    "錬金炉データの読み込み異常により保護中のため操作できません"), player.actionBars.toString());

            Chunk chunk = makeChunk(fx.world.world());
            fx.manager.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(entity)));
            assertEquals(0, removed.get(), "entities load must not remove furnace entity while degraded");
        } finally {
            fx.close();
        }
    }

    // ---- 2b. cauldronStore 劣化中の shutdown() 孤児表示削除ゲート (Patrol D P3-1)

    @Test
    void shutdownWhileCauldronDegradedKeepsExistingFurnaceDisplays(@TempDir Path dir) throws Exception {
        ShutdownScenario fx = newShutdownScenario(dir.resolve("shutdown-degraded"));
        try {
            AlchemyCauldronStore.FurnaceRecord rec = fx.cauldron().put(
                    "world", 0, 64, 0, AlchemyFurnaceGeometry.Facing.NORTH, UUID.randomUUID());
            assertNotNull(rec);
            ItemDisplay entity = makeFurnaceEntity(rec.id(), fx.world(), fx.removed());
            fx.entities().add(entity);

            fx.cauldron().markDegraded("test-shutdown-degraded");
            assertFalse(fx.cauldron().isLoadedSuccessfully());

            fx.manager().shutdown();

            assertEquals(0, fx.removed().get(),
                    "degraded shutdown must not remove existing furnace displays as orphans");
        } finally {
            fx.close();
        }
    }

    @Test
    void shutdownWhileCauldronHealthyRemovesOrphanDisplays(@TempDir Path dir) throws Exception {
        ShutdownScenario fx = newShutdownScenario(dir.resolve("shutdown-healthy"));
        try {
            // 台帳に存在しない孤児表示（put していない炉 ID のタグ付き表示）
            ItemDisplay entity = makeFurnaceEntity(
                    UUID.randomUUID().toString(), fx.world(), fx.removed());
            fx.entities().add(entity);
            assertTrue(fx.cauldron().isLoadedSuccessfully());

            fx.manager().shutdown();

            assertEquals(1, fx.removed().get(), "healthy shutdown must remove orphan furnace displays");
        } finally {
            fx.close();
        }
    }

    // ---- 3. progressStore 劣化時の素材消費・偽成功通知遮断 ---------------

    @Test
    void degradedProgressBlocksHeldItemInsertion(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("insert"));
        try {
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.REDSTONE_BLOCK, 3));
            AlchemyCauldronStore.FurnaceRecord rec = fx.putFurnace(player.uuid);
            fx.progress.markDegraded("test-degraded");

            ItemStack held = player.mainHand;
            Object result = invokePrivate(
                    fx.manager,
                    "tryInsertHeldItem",
                    new Class<?>[] {Player.class, World.class, AlchemyCauldronStore.FurnaceRecord.class, ItemStack.class, EquipmentSlot.class},
                    player.player, fx.world.world(), rec, held, EquipmentSlot.HAND);

            assertEquals(Boolean.TRUE, result);
            assertEquals(3, held.getAmount(), "held ingredient must not be consumed");
            assertEquals(0, player.mainHandSets.get());
            assertTrue(player.actionBars.contains(
                    "錬金データの読み込み異常により保護中のため素材を投入できません"), player.actionBars.toString());
            assertFalse(potsOf(fx.manager).containsKey(rec.id()));
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedProgressBlocksDropTrackingAndAbsorption(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("drop"));
        try {
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            AlchemyCauldronStore.FurnaceRecord rec = fx.putFurnace(player.uuid);
            fx.progress.markDegraded("test-degraded");

            AtomicInteger removed = new AtomicInteger();
            ItemStack dropStack = stack(Material.NETHER_WART, 1);
            Item itemEntity = makeDroppedItem(dropStack, fx.world.world(), removed);

            PlayerDropItemEvent event = new PlayerDropItemEvent(player.player, itemEntity);
            fx.manager.onDropItem(event);
            assertTrue(trackedDropsOf(fx.manager).isEmpty(), "drop must not be tracked while degraded");

            Object result = invokePrivate(
                    fx.manager,
                    "tryAbsorbDroppedItem",
                    new Class<?>[] {Item.class, UUID.class, AlchemyCauldronStore.FurnaceRecord.class, long.class},
                    itemEntity, player.uuid, rec, System.currentTimeMillis());
            assertEquals(Boolean.FALSE, result);
            assertEquals(0, removed.get(), "ground drop must remain on the ground");
            assertEquals(1, dropStack.getAmount());
            assertFalse(potsOf(fx.manager).containsKey(rec.id()));
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedProgressBlocksStirNearbyFromUi(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("stir"));
        try {
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            AlchemyCauldronStore.FurnaceRecord rec = fx.putFurnace(player.uuid);
            AlchemyPotState pot = new AlchemyPotState();
            pot.setOwnerUuid(player.uuid);
            pot.addIngredient("nether_wart", stack(Material.NETHER_WART, 1), UUID.randomUUID());
            pot.addIngredient("sugar", stack(Material.SUGAR, 1), UUID.randomUUID());
            potsOf(fx.manager).put(rec.id(), pot);

            fx.progress.markDegraded("test-degraded");
            AlchemyCauldronManager.UiActionResult res = fx.manager.stirNearbyFromUi(player.player);

            assertFalse(res.success());
            assertEquals("錬金データの読み込み異常により保護中のため攪拌できません", res.notice());
            assertFalse(pot.isStirring(), "stirring must not start while degraded");
            assertEquals(2, pot.ingredientCount(), "ingredients stay in the furnace (refundable)");
            assertEquals(0, fx.hostFx.grantCalls.get());
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedProgressBlocksBrewDiscoveryMessagesAndCompletionRetry(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("discovery"));
        try {
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            for (PotionKind kind : PotionKind.values()) {
                fx.progress.recordFuguBrew(player.uuid, kind, false, false);
            }
            assertTrue(fx.progress.snapshot(player.uuid).masterTitleUnlocked());

            int xpBefore = fx.progress.snapshot(player.uuid).xp();
            int totalBefore = fx.progress.snapshot(player.uuid).totalBrews();
            fx.progress.markDegraded("test-degraded");
            player.messages.clear();
            player.actionBars.clear();

            fx.manager.recordBrewDiscovery(player.player, PotionKind.MAGNET, false, false);
            fx.manager.tryRetryCompletionReward(player.player, true);

            assertEquals(List.of(), player.messages, "no fake +XP / new-discovery / completion messages");
            assertEquals(List.of(), player.actionBars);
            assertEquals(0, fx.hostFx.grantCalls.get(), "economy reward must not be attempted while degraded");
            assertEquals(xpBefore, fx.progress.snapshot(player.uuid).xp(), "degraded record must not change XP");
            assertEquals(totalBefore, fx.progress.snapshot(player.uuid).totalBrews());
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedProgressCommandToggleAndSummariesShowProtection(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("command"));
        try {
            AlchemyCompanionBridge bridge = new AlchemyCompanionBridge(fx.hostFx.host, fx.progress, fx.manager);
            AlchemyCommand command = new AlchemyCommand(fx.hostFx.host, fx.progress, fx.manager, bridge);
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            fx.progress.markDegraded("test-degraded");

            command.onCommand(player.player, (Command) null, "alchemy", new String[] {"toggle"});
            assertTrue(player.messages.contains("錬金進捗データの保護中のため設定を変更できません"), player.messages.toString());
            assertFalse(player.messages.stream().anyMatch(s -> s.contains("ON にしました")), player.messages.toString());
            assertFalse(player.messages.stream().anyMatch(s -> s.contains("OFF（自動攪拌）にしました")), player.messages.toString());

            player.messages.clear();
            command.onCommand(player.player, null, "alchemy", new String[] {});
            assertTrue(player.messages.contains(
                    "※現在、錬金進捗データの読み込み異常により保護モード中です（調合・記録は一時停止中）"),
                    player.messages.toString());

            player.messages.clear();
            command.onCommand(player.player, null, "alchemy", new String[] {"dex"});
            assertTrue(player.messages.contains(
                    "※現在、錬金進捗データの読み込み異常により保護モード中です（調合・記録は一時停止中）"),
                    player.messages.toString());
            assertEquals(0, fx.hostFx.grantCalls.get());
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedCauldronCommandGuideShowsProtection(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("command-cauldron"));
        try {
            AlchemyCompanionBridge bridge = new AlchemyCompanionBridge(fx.hostFx.host, fx.progress, fx.manager);
            AlchemyCommand command = new AlchemyCommand(fx.hostFx.host, fx.progress, fx.manager, bridge);
            PlayerFixture player = new PlayerFixture(fx.world.world(), stack(Material.STONE, 1));
            fx.cauldron.markDegraded("test-degraded");

            command.onCommand(player.player, null, "alchemy", new String[] {"cauldron"});
            assertTrue(player.messages.contains(
                    "※現在、錬金炉データの読み込み異常により保護モード中です（新規設置・撤去は一時停止中）"),
                    player.messages.toString());
        } finally {
            fx.close();
        }
    }

    @Test
    void degradedProgressCompanionBrewToggleAndSnapshotShowProtection(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir.resolve("bridge"));
        try {
            fx.progress.markDegraded("test-degraded");

            // BREW_FUGU (magnet: redstone_block + iron_ingot + glass bottle)
            PlayerFixture fuguPlayer = new PlayerFixture(
                    fx.world.world(),
                    new ItemStack[] {
                        stack(Material.REDSTONE_BLOCK, 1), stack(Material.IRON_INGOT, 1), stack(Material.GLASS_BOTTLE, 1)});
            AlchemyWireCodec.AlchemySnapshot fuguSnap =
                    sendAndDecode(fx, fuguPlayer, "BREW_FUGU", "DEX", "magnet", "NONE");
            assertEquals("錬金進捗データの保護中のため調合できません", fuguSnap.notice());
            assertEquals(0, fuguPlayer.storageSets.get(), "no material/bottle consumption while degraded");
            for (ItemStack item : fuguPlayer.storage) {
                assertEquals(1, item.getAmount());
            }
            assertEquals(0, fx.hostFx.createFuguCalls.get());

            // BREW_VANILLA (swiftness: nether_wart + sugar + glass bottle)
            PlayerFixture vanillaPlayer = new PlayerFixture(
                    fx.world.world(),
                    new ItemStack[] {
                        stack(Material.NETHER_WART, 1), stack(Material.SUGAR, 1), stack(Material.GLASS_BOTTLE, 1)});
            AlchemyWireCodec.AlchemySnapshot vanillaSnap =
                    sendAndDecode(fx, vanillaPlayer, "BREW_VANILLA", "VANILLA", "swiftness", "NONE");
            assertEquals("錬金進捗データの保護中のため醸造できません", vanillaSnap.notice());
            assertEquals(0, vanillaPlayer.storageSets.get(), "no material/bottle consumption while degraded");
            for (ItemStack item : vanillaPlayer.storage) {
                assertEquals(1, item.getAmount());
            }

            // TOGGLE_MINIGAME
            PlayerFixture togglePlayer = new PlayerFixture(fx.world.world(), new ItemStack[0]);
            AlchemyWireCodec.AlchemySnapshot toggleSnap =
                    sendAndDecode(fx, togglePlayer, "TOGGLE_MINIGAME", "DEX", "", "NONE");
            assertEquals("錬金進捗データの保護中のため設定を変更できません", toggleSnap.notice());
            assertTrue(toggleSnap.minigameEnabled(), "degraded toggle must roll back (no fake ON/OFF)");

            // OPEN with empty notice -> snapshot protection injection
            PlayerFixture openPlayer = new PlayerFixture(fx.world.world(), new ItemStack[0]);
            AlchemyWireCodec.AlchemySnapshot openSnap = sendAndDecode(fx, openPlayer, "OPEN", "DEX", "", "NONE");
            assertEquals("錬金進捗データ保護中（調合・記録停止）", openSnap.notice());
            assertEquals(0, fx.hostFx.grantCalls.get());
        } finally {
            fx.close();
        }

        Fixture fx2 = newFixture(dir.resolve("bridge-cauldron"));
        try {
            fx2.cauldron.markDegraded("test-degraded");
            PlayerFixture player = new PlayerFixture(fx2.world.world(), new ItemStack[0]);
            AlchemyWireCodec.AlchemySnapshot snap = sendAndDecode(fx2, player, "OPEN", "CAULDRON", "", "NONE");
            assertEquals("錬金炉データ保護中（設置・撤去停止）", snap.notice());
        } finally {
            fx2.close();
        }
    }

    // ---- 4. QoL Bridge の isReady 遷移 (Patrol B P3-2) -------------------

    @Test
    void qolBridgeReadyTransitionsFailClosedWithoutLazyLoad(@TempDir Path dir) throws Exception {
        Logger logger = Logger.getLogger("PotionsB308CallerGatesTest");
        AlchemyProgressStore progress = new AlchemyProgressStore(dir.resolve("qol-progress.yml"), logger);
        AlchemyCauldronStore cauldron = new AlchemyCauldronStore(dir.resolve("qol-cauldrons.yml"), logger);
        try {
            AlchemyCauldronManager manager =
                    new AlchemyCauldronManager(new HostFixture().host, progress, cauldron);
            PotionsQolQueryBridge bridge = new PotionsQolQueryBridge(null, manager);

            // ① 未 load(): 遅延読込せず not-ready（劣化でもない）
            assertFalse(bridge.isReady(), "not loaded yet must not be ready");
            assertFalse(bridge.isReady());
            assertFalse(cauldron.isDegraded(), "no load attempted yet, so not degraded");
            assertFalse(cauldron.isLoadedSuccessfully());
            assertEquals(0L, cauldron.loadGeneration(), "isReady must not trigger a lazy load");
            assertEquals(0L, bridge.loadGeneration());

            // ② 正常 load() 後は ready
            cauldron.load();
            assertTrue(cauldron.isLoadedSuccessfully());
            assertTrue(bridge.isReady());
            assertEquals(1L, bridge.loadGeneration());

            // ③ 稼働中の markDegraded 直後に即 fail-closed
            cauldron.markDegraded("test-qol-degraded");
            assertTrue(cauldron.isDegraded());
            assertFalse(bridge.isReady(), "degraded must fail closed immediately");
            assertEquals(0L, bridge.loadGeneration());
        } finally {
            cauldron.shutdown();
            progress.shutdown();
        }
    }

    // ---- fixtures -------------------------------------------------------

    private static AlchemyWireCodec.AlchemySnapshot sendAndDecode(
            Fixture fx, PlayerFixture player, String action, String tab, String targetId, String modifier) {
        AlchemyCompanionBridge bridge = new AlchemyCompanionBridge(fx.hostFx.host, fx.progress, fx.manager);
        int before = player.pluginMessages.size();
        bridge.onPluginMessageReceived(
                AlchemyWireCodec.C2S_CHANNEL,
                player.player,
                AlchemyWireCodec.encodeAction(new AlchemyWireCodec.AlchemyAction(action, tab, targetId, modifier)));
        assertEquals(before + 1, player.pluginMessages.size(), "bridge must return a snapshot");
        return AlchemyWireCodec.decodeSnapshot(player.pluginMessages.get(player.pluginMessages.size() - 1));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, AlchemyPotState> potsOf(AlchemyCauldronManager manager) throws Exception {
        Field field = AlchemyCauldronManager.class.getDeclaredField("pots");
        field.setAccessible(true);
        return (Map<String, AlchemyPotState>) field.get(manager);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, ?> trackedDropsOf(AlchemyCauldronManager manager) throws Exception {
        Field field = AlchemyCauldronManager.class.getDeclaredField("trackedDrops");
        field.setAccessible(true);
        return (Map<UUID, ?>) field.get(manager);
    }

    private static Object invokePrivate(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw new AssertionError("private method " + name + " threw", ex.getCause());
        }
    }

    private static final class HostFixture {
        final JavaPlugin plugin;
        final AlchemyHost host;
        final AtomicInteger createFuguCalls = new AtomicInteger();
        final AtomicInteger createCauldronCalls = new AtomicInteger();
        final AtomicInteger grantCalls = new AtomicInteger();

        HostFixture() {
            this(null);
        }

        HostFixture(JavaPlugin plugin) {
            this.plugin = plugin;
            this.host = proxy(AlchemyHost.class, (p, method, args) -> {
                switch (method.getName()) {
                    case "plugin":
                        return plugin;
                    case "tuning":
                        return PotionTuning.defaults();
                    case "chatComponent":
                        return Component.text((String) args[0]);
                    case "maxFurnacesPerPlayer":
                        return 8;
                    case "isAlchemyCauldronItem":
                        return args != null && args[0] instanceof ItemStack item && item.getType() == Material.CAULDRON;
                    case "kindOf":
                        return null;
                    case "isKindEnabled":
                        return true;
                    case "shopPrice":
                        return 0L;
                    case "createFuguPotion":
                        createFuguCalls.incrementAndGet();
                        return stack(Material.POTION, args != null && args.length > 1 && args[1] instanceof Integer c ? c : 1);
                    case "createCauldronItem":
                        createCauldronCalls.incrementAndGet();
                        return stack(Material.CAULDRON, args != null && args[0] instanceof Integer c ? c : 1);
                    case "activeRemainingMillis":
                        return Map.of();
                    case "discardAll":
                        return List.of();
                    case "clearKind":
                        return false;
                    case "grantCompletionReward":
                        grantCalls.incrementAndGet();
                        return true;
                    case "toString":
                        return "AlchemyHostProxy";
                    case "hashCode":
                        return System.identityHashCode(p);
                    case "equals":
                        return p == args[0];
                    default:
                        return defaultReturn(method.getReturnType());
                }
            });
        }
    }

    private record WorldFixture(World world, List<String> setTypeLog) {}

    private static final class PlayerFixture {
        final UUID uuid = UUID.randomUUID();
        final World world;
        final List<String> messages = new ArrayList<>();
        final List<String> actionBars = new ArrayList<>();
        final List<byte[]> pluginMessages = new ArrayList<>();
        final AtomicInteger mainHandSets = new AtomicInteger();
        final AtomicInteger storageSets = new AtomicInteger();
        final AtomicInteger addItemCalls = new AtomicInteger();
        ItemStack mainHand;
        ItemStack[] storage;
        boolean sneaking;
        final PlayerInventory inventory;
        final Player player;

        PlayerFixture(World world, ItemStack mainHand) {
            this(world, mainHand, new ItemStack[0]);
        }

        PlayerFixture(World world, ItemStack[] storage) {
            this(world, storage == null || storage.length == 0 ? stack(Material.STONE, 1) : storage[0], storage);
        }

        private PlayerFixture(World world, ItemStack mainHand, ItemStack[] storage) {
            this.world = world;
            this.mainHand = mainHand;
            this.storage = storage == null ? new ItemStack[0] : storage;
            this.inventory = proxy(PlayerInventory.class, (p, method, args) -> {
                switch (method.getName()) {
                    case "getItemInMainHand":
                        return mainHand;
                    case "getItemInOffHand":
                        return null;
                    case "setItemInMainHand":
                        mainHandSets.incrementAndGet();
                        this.mainHand = args != null && args[0] instanceof ItemStack s ? s : null;
                        return null;
                    case "setItemInOffHand":
                        return null;
                    case "getStorageContents":
                        return this.storage;
                    case "setStorageContents":
                        storageSets.incrementAndGet();
                        if (args != null && args[0] instanceof ItemStack[] contents) {
                            this.storage = contents;
                        }
                        return null;
                    case "getContents": {
                        List<ItemStack> all = new ArrayList<>();
                        for (ItemStack item : this.storage) {
                            if (item != null) {
                                all.add(item);
                            }
                        }
                        if (this.mainHand != null) {
                            all.add(this.mainHand);
                        }
                        return all;
                    }
                    case "addItem":
                        addItemCalls.incrementAndGet();
                        return new HashMap<>();
                    case "firstEmpty": {
                        for (int i = 0; i < this.storage.length; i++) {
                            if (this.storage[i] == null) {
                                return i;
                            }
                        }
                        return -1;
                    }
                    default:
                        return defaultReturn(method.getReturnType());
                }
            });
            this.player = proxy(Player.class, (p, method, args) -> {
                switch (method.getName()) {
                    case "getUniqueId":
                        return uuid;
                    case "getName":
                        return "Tester";
                    case "getWorld":
                        return world;
                    case "getLocation":
                        return new Location(world, 0.5d, 66d, 0.5d);
                    case "getInventory":
                        return inventory;
                    case "getGameMode":
                        return GameMode.SURVIVAL;
                    case "isOnline":
                        return true;
                    case "isDead":
                        return false;
                    case "isSneaking":
                        return sneaking;
                    case "hasPermission":
                        return args != null && args.length > 0 && "fugu.potions.use".equals(args[0]);
                    case "sendMessage":
                        if (args != null && args.length > 0) {
                            if (args[0] instanceof Component c) {
                                messages.add(PlainTextComponentSerializer.plainText().serialize(c));
                            } else if (args[0] instanceof String s) {
                                messages.add(s);
                            }
                        }
                        return null;
                    case "sendActionBar":
                        if (args != null && args.length > 0 && args[0] instanceof Component c) {
                            actionBars.add(PlainTextComponentSerializer.plainText().serialize(c));
                        }
                        return null;
                    case "sendPluginMessage":
                        if (args != null && args.length > 2 && args[2] instanceof byte[] bytes) {
                            pluginMessages.add(bytes.clone());
                        }
                        return null;
                    case "getListeningPluginChannels":
                        return List.of();
                    case "toString":
                        return "PlayerProxy[Tester]";
                    case "hashCode":
                        return System.identityHashCode(p);
                    case "equals":
                        return p == args[0];
                    default:
                        return defaultReturn(method.getReturnType());
                }
            });
        }
    }

    private record Fixture(
            AlchemyProgressStore progress,
            AlchemyCauldronStore cauldron,
            AlchemyCauldronManager manager,
            HostFixture hostFx,
            WorldFixture world) {
        AlchemyCauldronStore.FurnaceRecord putFurnace(UUID owner) {
            AlchemyCauldronStore.FurnaceRecord rec = cauldron.put(
                    "world", 0, 64, 0, AlchemyFurnaceGeometry.Facing.NORTH, owner);
            assertNotNull(rec, "healthy cauldron store put must succeed synchronously");
            return rec;
        }

        void close() {
            cauldron.shutdown();
            progress.shutdown();
        }
    }

    private static Fixture newFixture(Path dir) throws Exception {
        Files.createDirectories(dir);
        Logger logger = Logger.getLogger("PotionsB308CallerGatesTest");
        AlchemyProgressStore progress = new AlchemyProgressStore(dir.resolve("alchemy-progress.yml"), logger);
        progress.load();
        AlchemyCauldronStore cauldron = new AlchemyCauldronStore(dir.resolve("alchemy-cauldrons.yml"), logger);
        cauldron.load();
        HostFixture hostFx = new HostFixture();
        AlchemyCauldronManager manager = new AlchemyCauldronManager(hostFx.host, progress, cauldron);
        return new Fixture(progress, cauldron, manager, hostFx, makeWorld("world"));
    }

    private record ShutdownScenario(
            AlchemyProgressStore progress,
            AlchemyCauldronStore cauldron,
            AlchemyCauldronManager manager,
            World world,
            List<Entity> entities,
            AtomicInteger removed) {
        void close() {
            cauldron.shutdown();
            progress.shutdown();
        }
    }

    private static ShutdownScenario newShutdownScenario(Path dir) throws Exception {
        Files.createDirectories(dir);
        Logger logger = Logger.getLogger("PotionsB308CallerGatesTest");
        AlchemyProgressStore progress = new AlchemyProgressStore(dir.resolve("alchemy-progress.yml"), logger);
        progress.load();
        AlchemyCauldronStore cauldron = new AlchemyCauldronStore(dir.resolve("alchemy-cauldrons.yml"), logger);
        cauldron.load();
        AtomicInteger removed = new AtomicInteger();
        List<Entity> entities = new ArrayList<>();
        World world = makeWorld("world", entities).world();
        Server server = proxy(Server.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getWorlds":
                    return List.of(world);
                case "toString":
                    return "ServerProxy[shutdown-test]";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
        HostFixture hostFx = new HostFixture(stubPlugin(server));
        AlchemyCauldronManager manager = new AlchemyCauldronManager(hostFx.host, progress, cauldron);
        return new ShutdownScenario(progress, cauldron, manager, world, entities, removed);
    }

    private static final class StubJavaPluginForShutdown extends JavaPlugin {}

    /** {@code JavaPlugin()} / {@code getServer()} は実行環境依存のため、Unsafe 確保後に {@code server} フィールドを設定する。 */
    private static JavaPlugin stubPlugin(Server server) throws Exception {
        JavaPlugin plugin;
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            plugin = (JavaPlugin) allocate.invoke(unsafe, StubJavaPluginForShutdown.class);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to allocate stub JavaPlugin", ex);
        }
        setPluginField(plugin, "server", server);
        return plugin;
    }

    private static void setPluginField(Object target, String name, Object value) {
        Class<?> clazz = target.getClass();
        while (clazz != null) {
            try {
                Field field = clazz.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("failed to set plugin field: " + name, e);
            }
        }
        throw new IllegalStateException("plugin field not found: " + name);
    }

    private static WorldFixture makeWorld(String name) {
        return makeWorld(name, List.of());
    }

    private static WorldFixture makeWorld(String name, List<Entity> entities) {
        List<String> setTypeLog = new ArrayList<>();
        World[] self = new World[1];
        World world = proxy(World.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return name;
                case "getMinHeight":
                    return -64;
                case "getMaxHeight":
                    return 320;
                case "getBlockAt": {
                    int x = 0;
                    int y = 0;
                    int z = 0;
                    if (args[0] instanceof Integer xi) {
                        x = xi;
                        y = (Integer) args[1];
                        z = (Integer) args[2];
                    } else if (args[0] instanceof Location loc) {
                        x = loc.getBlockX();
                        y = loc.getBlockY();
                        z = loc.getBlockZ();
                    }
                    return makeBlock(self[0], x, y, z, setTypeLog);
                }
                case "getNearbyEntities":
                    return List.of();
                case "getEntitiesByClasses":
                    return entities;
                case "isChunkLoaded":
                    return true;
                case "getChunkAt":
                    return makeChunk(self[0]);
                case "toString":
                    return "WorldProxy[" + name + "]";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
        self[0] = world;
        return new WorldFixture(world, setTypeLog);
    }

    private static Chunk makeChunk(World world) {
        return proxy(Chunk.class, (p, method, args) -> switch (method.getName()) {
            case "getWorld" -> world;
            case "getX" -> 0;
            case "getZ" -> 0;
            case "toString" -> "ChunkProxy";
            case "hashCode" -> System.identityHashCode(p);
            case "equals" -> p == args[0];
            default -> defaultReturn(method.getReturnType());
        });
    }

    private static Block makeBlock(World world, int x, int y, int z, List<String> setTypeLog) {
        Material type = y <= 64 ? Material.STONE : Material.AIR;
        return proxy(Block.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getWorld":
                    return world;
                case "getX":
                    return x;
                case "getY":
                    return y;
                case "getZ":
                    return z;
                case "getType":
                    return type;
                case "getState":
                    return proxy(BlockState.class, (sp, sm, sa) -> defaultReturn(sm.getReturnType()));
                case "isPassable":
                case "isEmpty":
                case "isReplaceable":
                    return type == Material.AIR;
                case "isLiquid":
                    return false;
                case "setType":
                    if (args != null && args.length > 0 && args[0] instanceof Material mat) {
                        setTypeLog.add(mat.name() + "@" + x + "," + y + "," + z);
                    }
                    return true;
                case "toString":
                    return "BlockProxy[" + x + "," + y + "," + z + "]";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
    }

    private static ItemDisplay makeFurnaceEntity(String furnaceId, World world, AtomicInteger removed) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (p, method, args) -> {
            switch (method.getName()) {
                case "get":
                    if (args != null && args.length > 1 && args[1] == PersistentDataType.BYTE) {
                        return (byte) 1;
                    }
                    if (args != null && args.length > 1 && args[1] == PersistentDataType.STRING) {
                        return furnaceId;
                    }
                    return null;
                case "has":
                    return true;
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
        return proxy(ItemDisplay.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getPersistentDataContainer":
                    return pdc;
                case "remove":
                    removed.incrementAndGet();
                    return null;
                case "getUniqueId":
                    return id;
                case "isValid":
                    return true;
                case "getWorld":
                    return world;
                case "getLocation":
                    return new Location(world, 0.5d, 65d, 0.5d);
                case "toString":
                    return "FurnaceEntityProxy";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
    }

    private static Item makeDroppedItem(ItemStack stack, World world, AtomicInteger removed) {
        UUID id = UUID.randomUUID();
        return proxy(Item.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getItemStack":
                    return stack;
                case "setItemStack":
                    return null;
                case "getWorld":
                    return world;
                case "getLocation":
                    return new Location(world, 0.5d, 65.5d, 0.5d);
                case "getUniqueId":
                    return id;
                case "remove":
                    removed.incrementAndGet();
                    return null;
                case "isValid":
                    return true;
                case "isDead":
                    return false;
                case "toString":
                    return "DroppedItemProxy";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
    }

    /**
     * Real {@code ItemStack(Material)} needs RegistryAccess headlessly; fake the type/amount
     * like AlchemyRegionGuardTest. {@code clone()}/{@code getItemMeta()} are overridden because
     * the anonymous subclass has no craft delegate / meta factory in this environment.
     */
    private static ItemStack stack(Material type, int amount) {
        AtomicInteger amt = new AtomicInteger(amount);
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return amt.get();
            }

            @Override
            public void setAmount(int amount) {
                amt.set(amount);
            }

            @Override
            public boolean hasItemMeta() {
                return false;
            }

            @Override
            public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
                return null;
            }

            @Override
            public ItemStack clone() {
                return stack(type, amt.get());
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> iface, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, handler);
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
