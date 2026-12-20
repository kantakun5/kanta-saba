package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillForgeRules;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CombatB305ItemAndForgePreservationTest {
    private static final String DEGRADED = SkillForgeService.STORE_DEGRADED_MESSAGE;

    @Test
    void degradedStoreRejectsAllForgeMutationsAndPreservesInventoryAndFile(@TempDir Path tempDir)
            throws Exception {
        Path file = tempDir.resolve("players.yml");
        Files.writeString(file, "players: [unclosed\n");
        byte[] before = Files.readAllBytes(file);

        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        assertFalse(store.ensureHealthy());
        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        ItemStack[] slots = new ItemStack[36];
        slots[0] = plainSkill(HunterSkills.RAPID, 1, "common");
        slots[1] = plainSkill(HunterSkills.TRAP, 1, "common");
        slots[2] = plainSkill(HunterSkills.BLAST, 5, "rare");
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);
        String uid = "00000000-0000-0000-0000-000000000001";

        SkillForgeService.Result toggle = forge.toggleLockByUid(player, uid);
        assertFalse(toggle.ok());
        assertEquals(DEGRADED, toggle.message());
        assertFalse(forge.dismantleByUid(player, uid).ok());
        assertEquals(DEGRADED, forge.dismantleByUid(player, uid).message());
        assertFalse(forge.upgradeByUid(player, uid).ok());
        assertFalse(forge.evolveByUid(player, uid).ok());

        SkillForgeService.BulkDismantleResult bulk = forge.bulkDismantle(player, Rarity.RARE);
        assertFalse(bulk.ok());
        assertEquals(0, bulk.count());
        assertEquals(0, bulk.proofsGained());
        assertEquals(DEGRADED, bulk.message());

        assertFalse(forge.rerollStatByUid(player, uid, 0, new Random(42L)).ok());
        assertEquals(DEGRADED, forge.rerollStatByUid(player, uid, 0, new Random(42L)).message());
        assertFalse(forge.rerollStatByUid(player, uid, 0).ok());
        assertFalse(forge.promoteRarityByUid(player, uid, new Random(1L)).ok());
        assertFalse(forge.promoteRarityByUid(player, uid).ok());
        assertFalse(forge.craftEpicUlt(player, new Random(7L)).ok());
        assertEquals(DEGRADED, forge.craftEpicUlt(player, new Random(7L)).message());
        assertFalse(forge.craftEpicUlt(player).ok());

        assertFalse(forge.dismantle(player, 0).ok());
        assertEquals(DEGRADED, forge.dismantle(player, 0).message());
        assertFalse(forge.upgrade(player, 1).ok());
        assertEquals(DEGRADED, forge.upgrade(player, 1).message());
        assertFalse(forge.evolve(player, 2).ok());
        assertEquals(DEGRADED, forge.evolve(player, 2).message());

        forge.setProofs(player, 999);

        assertNotNull(slots[0]);
        assertNotNull(slots[1]);
        assertNotNull(slots[2]);
        assertArrayEquals(before, Files.readAllBytes(file));
        assertFalse(store.isLoadedSuccessfully());
    }

    @Test
    void degradedStoreBlocksMigrateAndAutoEquipWithoutTouchingInventory(@TempDir Path tempDir)
            throws Exception {
        Path file = tempDir.resolve("players.yml");
        Files.writeString(file, "players: [unclosed\n");
        byte[] before = Files.readAllBytes(file);

        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        CombatStatsService statsService = new CombatStatsService(store, new SkillItemFactory(null));

        ItemStack[] slots = new ItemStack[36];
        ItemStack rapid = plainSkill(HunterSkills.RAPID, 1, "common");
        ItemStack net = plainSkill(HunterSkills.NET, 1, "common");
        slots[0] = rapid;
        slots[1] = net;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);

        assertEquals(0, statsService.migratePaperSkills(player));
        assertSame(rapid, slots[0]);
        assertSame(net, slots[1]);
        assertEquals(0, statsService.autoEquipBest(player));
        assertSame(rapid, slots[0]);
        assertSame(net, slots[1]);
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void migrateRollsBackWhenDurableSaveFails(@TempDir Path tempDir) throws Exception {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "block");
        Path storeDir = blocker.resolve("data");
        PlayerCombatStore store = new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy());

        CombatStatsService statsService = new CombatStatsService(store, new SkillItemFactory(null));
        ItemStack[] slots = new ItemStack[36];
        ItemStack rapid = plainSkill(HunterSkills.RAPID, 2, "rare");
        ItemStack net = plainSkill(HunterSkills.NET, 1, "common");
        slots[0] = rapid;
        slots[1] = net;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);

        CombatPlayer data = store.getOrCreate(player);
        data.setLoadoutBinding(0, HunterSkills.RAPID, "");

        assertEquals(0, statsService.migratePaperSkills(player));
        assertSame(rapid, slots[0]);
        assertSame(net, slots[1]);
        CombatPlayer after = store.getOrCreate(player);
        assertTrue(after.storage().isEmpty());
        assertEquals(HunterSkills.RAPID, after.loadout().get(0));
        assertEquals("", after.loadoutUid(0));
        assertFalse(Files.exists(storeDir.resolve("players.yml")));
    }

    @Test
    void slotDismantleRollsBackProofsWhenDurableSaveFails(@TempDir Path tempDir) throws Exception {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "block");
        Path storeDir = blocker.resolve("data");
        PlayerCombatStore store = new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy());

        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        ItemStack[] slots = new ItemStack[36];
        ItemStack mark = plainSkill(HunterSkills.MARK, 1, "common");
        slots[0] = mark;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);
        CombatPlayer data = store.getOrCreate(player);
        data.proofs(7);

        SkillForgeService.Result result = forge.dismantle(player, 0);
        assertFalse(result.ok());
        assertEquals(SkillForgeService.STORE_SAVE_FAILED_MESSAGE, result.message());
        assertSame(mark, slots[0]);
        assertEquals(7, data.proofs());
    }

    @Test
    void migrateAndForgeNormalPathsPersist(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        UUID id = UUID.randomUUID();
        ItemStack[] slots = new ItemStack[36];
        slots[0] = plainSkill(HunterSkills.RAPID, 1, "common");
        slots[1] = plainSkill(HunterSkills.NET, 1, "common");
        slots[2] = plainSkill(HunterSkills.MARK, 1, "common");
        Player player = fakePlayerWithInventory(id, slots);

        CombatPlayer data = store.getOrCreate(player);
        data.setLoadoutBinding(0, HunterSkills.RAPID, "");

        assertEquals(3, statsService.migratePaperSkills(player));
        assertNull(slots[0]);
        assertNull(slots[1]);
        assertNull(slots[2]);
        assertEquals(3, data.storage().size());
        assertEquals(data.bestSkill(HunterSkills.RAPID).uid(), data.loadoutUid(0));

        PlayerCombatStore reloadedAfterMigrate =
                new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        reloadedAfterMigrate.load();
        CombatPlayer migratedLoaded = reloadedAfterMigrate.get(id);
        assertNotNull(migratedLoaded);
        assertEquals(3, migratedLoaded.storage().size());

        data.proofs(100);
        var rapid = data.bestSkill(HunterSkills.RAPID);
        assertTrue(forge.upgradeByUid(player, rapid.uid()).ok());
        assertEquals(2, data.findSkill(rapid.uid()).item().level());
        assertEquals(100 - SkillForgeRules.upgradeCost(1), data.proofs());

        var blast =
                data.addSkill(
                        new SkillItem(
                                HunterSkills.BLAST, 5, Rarity.RARE, 1, Map.of(StatKey.DAMAGE, 3), false));
        assertTrue(forge.evolveByUid(player, blast.uid()).ok());
        assertTrue(data.findSkill(blast.uid()).item().evolved());

        var net = data.bestSkill(HunterSkills.NET);
        int proofsBeforeDismantle = data.proofs();
        assertTrue(forge.dismantleByUid(player, net.uid()).ok());
        assertNull(data.findSkill(net.uid()));
        assertEquals(
                proofsBeforeDismantle + SkillForgeRules.proofsFor(net.item().rarity()), data.proofs());

        assertTrue(forge.toggleLockByUid(player, rapid.uid()).ok());
        assertTrue(data.findSkill(rapid.uid()).locked());

        ItemStack trap = plainSkill(HunterSkills.TRAP, 1, "common");
        slots[5] = trap;
        int proofsBeforeSlotDismantle = data.proofs();
        assertTrue(forge.dismantle(player, 5).ok());
        assertNull(slots[5]);
        assertEquals(proofsBeforeSlotDismantle + SkillForgeRules.proofsFor(Rarity.COMMON), data.proofs());

        PlayerCombatStore reloaded = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        reloaded.load();
        CombatPlayer loaded = reloaded.get(id);
        assertNotNull(loaded);
        assertEquals(data.proofs(), loaded.proofs());
        assertNotNull(loaded.findSkill(blast.uid()));
        assertTrue(loaded.findSkill(blast.uid()).item().evolved());
        assertNotNull(loaded.findSkill(rapid.uid()));
        assertEquals(2, loaded.findSkill(rapid.uid()).item().level());
        assertTrue(loaded.findSkill(rapid.uid()).locked());
    }

    @Test
    void degradedCombatModeServiceBlocksSetModeToggleAndSkillCast(@TempDir Path tempDir)
            throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store =
                degradedStoreWithData(
                        tempDir,
                        id,
                        data -> {
                            data.job(CombatJob.HUNTER);
                            data.mode(CombatMode.LIFE);
                        });
        CombatPlayer data = store.get(id);
        assertNotNull(data);

        List<String> messages = new ArrayList<>();
        Player player = fakePlayerWithMessages(id, new ItemStack[36], messages);
        CombatModeService modeService = new CombatModeService(store, null, null, null, null);

        assertFalse(modeService.setMode(player, CombatMode.COMBAT));
        assertEquals(CombatMode.LIFE, data.mode());
        assertTrue(
                messages.stream()
                        .anyMatch(
                                m -> m.equals("§c現在戦闘データの保護モード中のためモードを変更できません")));
        assertFalse(messages.stream().anyMatch(m -> m.contains("§a")));
        messages.clear();

        assertFalse(modeService.toggleMode(player));
        assertEquals(CombatMode.LIFE, data.mode());
        assertTrue(messages.stream().anyMatch(m -> m.contains("保護モード中")));
        messages.clear();

        modeService.onSkillCast(player);
        assertEquals(CombatMode.LIFE, data.mode());
        assertFalse(store.get(id) == null);
        assertEquals(CombatMode.LIFE, store.get(id).mode());
    }

    @Test
    void degradedCombatGuiBlocksAllChangeActionsWithoutFakeSuccess(@TempDir Path tempDir)
            throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store =
                degradedStoreWithData(
                        tempDir,
                        id,
                        data -> {
                            data.job(CombatJob.HUNTER);
                            data.mode(CombatMode.LIFE);
                            data.setLoadoutBinding(0, HunterSkills.RAPID, "");
                            data.macro(List.of(1, 2));
                        });
        CombatPlayer data = store.get(id);
        assertNotNull(data);

        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        CombatModeService modeService = new CombatModeService(store, null, null, null, null);
        CombatGui gui =
                new CombatGui(
                        store,
                        factory,
                        statsService,
                        null,
                        null,
                        null,
                        null,
                        null,
                        modeService,
                        null,
                        new CombatConfig(new YamlConfiguration()));

        ItemStack[] slots = new ItemStack[36];
        ItemStack rapid = plainSkill(HunterSkills.RAPID, 1, "common");
        ItemStack net = plainSkill(HunterSkills.NET, 1, "common");
        slots[0] = rapid;
        slots[1] = net;
        List<String> messages = new ArrayList<>();
        Player player = fakePlayerWithMessages(id, slots, messages);

        List<String> actions =
                List.of(
                        "hub:mode",
                        "hub:migrate",
                        "hub:autoequip",
                        "loadout:autoequip",
                        "loadout:assign:" + HunterSkills.RAPID,
                        "loadout:assign-uid:some-uid",
                        "loadout:clear:0",
                        "macro:clear",
                        "macro:default",
                        "macro:add:0",
                        "macro:remove:0");
        for (String action : actions) {
            messages.clear();
            gui.handleClick(guiClickEvent(player, action));
            assertTrue(
                    messages.stream()
                            .anyMatch(
                                    m ->
                                            m.contains(
                                                    "現在戦闘データの保護モード中のため変更できません。管理者に連絡してください。")),
                    action + " must show the protection message: " + messages);
            assertFalse(
                    messages.stream()
                            .anyMatch(
                                    m ->
                                            m.contains("§a")
                                                    || m.contains("§e")
                                                    || m.contains("最適スキル")
                                                    || m.contains("にセット")
                                                    || m.contains("マクロ設定をクリア")
                                                    || m.contains("デフォルトマクロ")
                                                    || m.contains("取り込める紙スキルがありません")
                                                    || m.contains("仮想倉庫へ取り込み")),
                    action + " must not show fake success: " + messages);
        }

        messages.clear();
        assertFalse(gui.setLoadoutSlot(player, 1, HunterSkills.NET));
        assertTrue(messages.stream().anyMatch(m -> m.contains("保護モード中")));
        assertFalse(messages.stream().anyMatch(m -> m.contains("§a")));

        for (String[] call : new String[][] {{"appendMacroSlot", "0"}, {"removeMacroIndex", "0"}}) {
            messages.clear();
            invokeGuiPrivate(gui, call[0], player, call[1]);
            assertTrue(messages.stream().anyMatch(m -> m.contains("保護モード中")), call[0]);
            assertFalse(messages.stream().anyMatch(m -> m.contains("§a")), call[0]);
        }
        messages.clear();
        invokeGuiPrivate(gui, "assign", player, HunterSkills.NET);
        assertTrue(messages.stream().anyMatch(m -> m.contains("保護モード中")));
        assertFalse(messages.stream().anyMatch(m -> m.contains("にセット")));
        messages.clear();
        invokeGuiPrivate(gui, "assignUid", player, "some-uid");
        assertTrue(messages.stream().anyMatch(m -> m.contains("保護モード中")));
        messages.clear();
        invokeGuiPrivate(gui, "clearSlot", player, "0");
        assertTrue(messages.stream().anyMatch(m -> m.contains("保護モード中")));

        assertEquals(CombatMode.LIFE, data.mode());
        assertEquals(HunterSkills.RAPID, data.loadout().get(0));
        assertEquals("", data.loadout().get(1));
        assertEquals(List.of(1, 2), new ArrayList<>(data.macro()));
        assertTrue(data.storage().isEmpty());
        assertSame(rapid, slots[0]);
        assertSame(net, slots[1]);
    }

    @Test
    void degradedCompanionBridgeBlocksModeMigrateAndAutoEquip(@TempDir Path tempDir) throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store =
                degradedStoreWithData(
                        tempDir,
                        id,
                        data -> {
                            data.job(CombatJob.HUNTER);
                            data.mode(CombatMode.LIFE);
                            data.setLoadoutBinding(0, HunterSkills.RAPID, "");
                        });
        CombatPlayer data = store.get(id);
        assertNotNull(data);

        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        CombatModeService modeService = new CombatModeService(store, null, null, null, null);
        CombatCompanionBridge bridge =
                new CombatCompanionBridge(
                        null, null, store, statsService, null, null, null, null, modeService, null, null, null, null);

        ItemStack[] slots = new ItemStack[36];
        ItemStack rapid = plainSkill(HunterSkills.RAPID, 1, "common");
        slots[0] = rapid;
        List<String> messages = new ArrayList<>();
        Player player = fakePlayerWithMessages(id, slots, messages);
        String expected = "現在戦闘データの保護モード中のため変更できません";

        for (String action :
                List.of("MODE:TOGGLE", "MODE:COMBAT", "MODE:LIFE", "MIGRATE_PAPER", "AUTO_EQUIP")) {
            messages.clear();
            String result = invokeHandleAction(bridge, player, action);
            assertEquals(expected, result, action);
            assertTrue(messages.contains("§c" + expected), action + ": " + messages);
            assertFalse(messages.stream().anyMatch(m -> m.contains("§a")), action);
        }

        assertEquals(CombatMode.LIFE, data.mode());
        assertEquals(HunterSkills.RAPID, data.loadout().get(0));
        assertTrue(data.storage().isEmpty());
        assertSame(rapid, slots[0]);
    }

    @Test
    void slotUpgradeAndEvolveRollBackProofsAndKeepPhysicalItemWhenSaveFails(@TempDir Path tempDir)
            throws Exception {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "block");
        Path storeDir = blocker.resolve("data");
        PlayerCombatStore store = new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy());

        SkillItemFactory factory = fakeCreateFactory();
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        ItemStack[] slots = new ItemStack[36];
        ItemStack rapid = plainSkill(HunterSkills.RAPID, 1, "common");
        ItemStack blast = plainSkill(HunterSkills.BLAST, 5, "rare");
        slots[0] = rapid;
        slots[3] = blast;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);
        CombatPlayer data = store.getOrCreate(player);
        data.proofs(1_000);

        SkillForgeService.Result upgraded = forge.upgrade(player, 0);
        assertFalse(upgraded.ok());
        assertEquals(SkillForgeService.STORE_SAVE_FAILED_MESSAGE, upgraded.message());
        assertEquals(1_000, data.proofs());
        assertSame(rapid, slots[0]);
        assertEquals(1, factory.read(slots[0]).orElseThrow().level());
        assertFalse(factory.read(slots[0]).orElseThrow().evolved());

        SkillForgeService.Result evolved = forge.evolve(player, 3);
        assertFalse(evolved.ok());
        assertEquals(SkillForgeService.STORE_SAVE_FAILED_MESSAGE, evolved.message());
        assertEquals(1_000, data.proofs());
        assertSame(blast, slots[3]);
        assertEquals(5, factory.read(slots[3]).orElseThrow().level());
        assertFalse(factory.read(slots[3]).orElseThrow().evolved());
    }

    @Test
    void slotDismantleRollsBackLoadoutBindingWhenSaveFails(@TempDir Path tempDir) throws Exception {
        Path blocker = tempDir.resolve("blocker");
        Files.writeString(blocker, "block");
        Path storeDir = blocker.resolve("data");
        PlayerCombatStore store = new PlayerCombatStore(storeDir.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.ensureHealthy());

        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        ItemStack[] slots = new ItemStack[36];
        ItemStack mark = plainSkill(HunterSkills.MARK, 1, "common");
        slots[0] = mark;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);
        CombatPlayer data = store.getOrCreate(player);
        data.proofs(7);
        data.setLoadoutBinding(0, HunterSkills.MARK, "");

        SkillForgeService.Result result = forge.dismantle(player, 0);
        assertFalse(result.ok());
        assertEquals(SkillForgeService.STORE_SAVE_FAILED_MESSAGE, result.message());
        assertSame(mark, slots[0]);
        assertEquals(7, data.proofs());
        assertEquals(HunterSkills.MARK, data.loadout().get(0));
        assertEquals("", data.loadoutUid(0));
    }

    private static PlayerCombatStore degradedStoreWithData(
            Path dir, UUID id, Consumer<CombatPlayer> setup) throws Exception {
        PlayerCombatStore store = new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
        CombatPlayer data = store.getOrCreate(id);
        setup.accept(data);
        store.save(data);
        assertTrue(store.trySaveAll());
        Files.writeString(dir.resolve("players.yml"), "players: [broken\n");
        store.load();
        assertFalse(store.ensureHealthy());
        assertSame(data, store.get(id));
        return store;
    }

    private static String invokeHandleAction(CombatCompanionBridge bridge, Player player, String action)
            throws Exception {
        Method method =
                CombatCompanionBridge.class.getDeclaredMethod("handleAction", Player.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(bridge, player, action);
    }

    private static void invokeGuiPrivate(CombatGui gui, String name, Player player, String arg)
            throws Exception {
        Method method = CombatGui.class.getDeclaredMethod(name, Player.class, String.class);
        method.setAccessible(true);
        method.invoke(gui, player, arg);
    }

    private static SkillItemFactory fakeCreateFactory() {
        return new SkillItemFactory(
                null, mat -> new FakeItemStack(mat, 1, false, new LinkedHashMap<>()));
    }

    private static ItemStack guiActionItem(String action) {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(NamespacedKey.fromString("fugucombat:gui_action"), action);
        return new FakeItemStack(Material.PAPER, 1, false, pdc);
    }

    private static InventoryClickEvent guiClickEvent(Player player, String action) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.HUB);
        ItemStack current = guiActionItem(action);
        Inventory top =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getHolder" -> holder;
                                            case "getSize" -> 54;
                                            case "getItem" -> current;
                                            case "setItem" -> null;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        Inventory bottom =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getSize" -> 36;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        InventoryView view =
                (InventoryView)
                        Proxy.newProxyInstance(
                                InventoryView.class.getClassLoader(),
                                new Class<?>[] {InventoryView.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getTopInventory" -> top;
                                            case "getBottomInventory" -> bottom;
                                            case "getPlayer" -> player;
                                            case "getInventory" -> {
                                                int raw = ((Number) args[0]).intValue();
                                                yield raw < 54 ? top : bottom;
                                            }
                                            case "getItem" -> current;
                                            case "convertSlot" -> {
                                                int raw = ((Number) args[0]).intValue();
                                                yield raw < 54 ? raw : raw - 54;
                                            }
                                            case "countSlots" -> 90;
                                            case "getType" -> InventoryType.CHEST;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return new InventoryClickEvent(
                view,
                InventoryType.SlotType.CONTAINER,
                10,
                ClickType.LEFT,
                InventoryAction.PICKUP_ALL);
    }

    private static Player fakePlayerWithMessages(UUID id, ItemStack[] slots, List<String> messages) {
        PlayerInventory inv =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getSize" -> slots.length;
                                            case "getItem" -> {
                                                int idx = (int) args[0];
                                                yield (idx >= 0 && idx < slots.length) ? slots[idx] : null;
                                            }
                                            case "setItem" -> {
                                                int idx = (int) args[0];
                                                if (idx >= 0 && idx < slots.length) {
                                                    slots[idx] = (ItemStack) args[1];
                                                }
                                                yield null;
                                            }
                                            case "getContents" -> slots;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getInventory" -> inv;
                                    case "isOnline" -> true;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            if (args[0] instanceof String text) {
                                                messages.add(text);
                                            } else if (args[0] instanceof String[] texts) {
                                                messages.add(String.join("", texts));
                                            } else {
                                                messages.add(String.valueOf(args[0]));
                                            }
                                        }
                                        yield null;
                                    }
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubPlayer[" + id + "]";
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static ItemStack plainSkill(String skillId, int level, String rarityId) {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(NamespacedKey.fromString("fugucombat:skill_id"), skillId);
        pdc.put(NamespacedKey.fromString("fugucombat:skill_level"), level);
        pdc.put(NamespacedKey.fromString("fugucombat:rarity"), rarityId);
        pdc.put(NamespacedKey.fromString("fugu:stat_lore_sig"), "sig1");
        return new FakeItemStack(Material.PAPER, 1, false, pdc);
    }

    private static Player fakePlayerWithInventory(UUID id, ItemStack[] slots) {
        PlayerInventory inv =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getSize" -> slots.length;
                                            case "getItem" -> {
                                                int idx = (int) args[0];
                                                yield (idx >= 0 && idx < slots.length) ? slots[idx] : null;
                                            }
                                            case "setItem" -> {
                                                int idx = (int) args[0];
                                                if (idx >= 0 && idx < slots.length) {
                                                    slots[idx] = (ItemStack) args[1];
                                                }
                                                yield null;
                                            }
                                            case "getContents" -> slots;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getInventory" -> inv;
                                    case "isOnline" -> false;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubPlayer[" + id + "]";
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;
        private final FakeItemMeta state;
        private ItemMeta proxyMeta;

        FakeItemStack(Material type, int amount, boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this(type, amount, new FakeItemMeta(storageMeta, pdc));
        }

        FakeItemStack(Material type, int amount, FakeItemMeta state) {
            this.type = type;
            this.amount = amount;
            this.state = state;
            this.proxyMeta = state == null ? null : state.proxy();
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean hasItemMeta() {
            return proxyMeta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return proxyMeta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            this.proxyMeta = itemMeta;
            return true;
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, state == null ? null : state.copy());
        }
    }

    private static final class FakeItemMeta {
        private final boolean storageMeta;
        private final Map<NamespacedKey, Object> pdc;
        final Set<ItemFlag> flags = EnumSet.noneOf(ItemFlag.class);
        List<Component> lore = new ArrayList<>();
        Component displayName;
        int maxStackSize = 64;

        FakeItemMeta(boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this.storageMeta = storageMeta;
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
        }

        FakeItemMeta copy() {
            FakeItemMeta copy = new FakeItemMeta(storageMeta, pdc);
            copy.flags.addAll(flags);
            copy.lore = new ArrayList<>(lore);
            copy.displayName = displayName;
            copy.maxStackSize = maxStackSize;
            return copy;
        }

        ItemMeta proxy() {
            PersistentDataContainer pdcProxy = fakePdc(pdc);
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            new Class<?>[] {ItemMeta.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "lore" -> {
                                            if (args != null && args.length == 1) {
                                                @SuppressWarnings("unchecked")
                                                List<? extends Component> next =
                                                        (List<? extends Component>) args[0];
                                                lore =
                                                        next == null
                                                                ? new ArrayList<>()
                                                                : new ArrayList<>(next);
                                                yield null;
                                            }
                                            yield List.copyOf(lore);
                                        }
                                        case "hasLore" -> !lore.isEmpty();
                                        case "addItemFlags" -> {
                                            if (args != null && args.length == 1 && args[0] instanceof ItemFlag[] arr) {
                                                for (ItemFlag f : arr) {
                                                    if (f != null) {
                                                        flags.add(f);
                                                    }
                                                }
                                            }
                                            yield null;
                                        }
                                        case "hasItemFlag" ->
                                                args != null
                                                        && args.length == 1
                                                        && args[0] instanceof ItemFlag f
                                                        && flags.contains(f);
                                        case "getItemFlags" -> EnumSet.copyOf(flags);
                                        case "getEnchants", "getStoredEnchants" -> Map.of();
                                        case "hasEnchants", "hasStoredEnchants" -> false;
                                        case "getPersistentDataContainer" -> pdcProxy;
                                        case "displayName" -> {
                                            if (args != null && args.length == 1) {
                                                displayName =
                                                        args[0] instanceof Component component
                                                                ? component
                                                                : null;
                                                yield null;
                                            }
                                            yield displayName;
                                        }
                                        case "setMaxStackSize" -> {
                                            if (args != null
                                                    && args.length == 1
                                                    && args[0] instanceof Number number) {
                                                maxStackSize = number.intValue();
                                            }
                                            yield null;
                                        }
                                        case "getMaxStackSize" -> maxStackSize;
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getOrDefault".equals(name) && args != null && args.length >= 3) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return args[2];
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }
}
