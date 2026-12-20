package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaPotionSeeder;
import dev.fugu.potions.alchemy.AlchemyCauldronManager.BottleConsumption;
import dev.fugu.potions.alchemy.AlchemyCauldronStore.FurnaceRecord;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-304 Lane B2（fugu-potions）: 練習用空き瓶の識別（平文／正規練習／不正他PDC／練習素材）、
 * FUGU／バニラ両完成ポーションへの trial スタンプ、B-308 不健全ストア時の
 * シーダ Fail-Closed、{@code findByFootprint} 冪等性の検証。
 */
class PlazaPotionSeederAndTrialBottleTest {

    @TempDir
    Path dir;

    private static final UUID WORLD_UID = UUID.fromString("22222222-3333-4444-5555-666666666666");
    private static final PlazaPotionSeeder.FurnaceSpec SPEC = new PlazaPotionSeeder.FurnaceSpec(
            "fugu_hub", WORLD_UID, AdventurePlazaConstants.BLUEPRINT_GENERATION, 0, 64, 0, "NORTH");

    // ---- 瓶の識別 ----

    @Test
    void plainTrialAndInvalidBottlesAreClassifiedStrictly() {
        FakeStack plain = plainBottle(1);
        assertTrue(AlchemyCauldronManager.isPlainGlassBottle(plain));
        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(plain));
        assertTrue(AlchemyCauldronManager.isAcceptedEmptyGlassBottle(plain));

        FakeStack trial = trialBottle(1, true);
        assertFalse(AlchemyCauldronManager.isPlainGlassBottle(trial));
        assertTrue(AlchemyCauldronManager.isTrialGlassBottle(trial));
        assertTrue(AlchemyCauldronManager.isAcceptedEmptyGlassBottle(trial));

        FakeStack trialNoLore = trialBottle(1, false);
        assertTrue(AlchemyCauldronManager.isTrialGlassBottle(trialNoLore),
                "Lore 無しの正規練習瓶も受付する");

        FakeStack otherPdc = trialBottle(1, true);
        otherPdc.metaState.pdc.set(
                new NamespacedKey("fugu", "other_key"), PersistentDataType.BYTE, (byte) 1);
        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(otherPdc),
                "trial キー以外の PDC がある瓶は練習瓶として扱わない");
        assertFalse(AlchemyCauldronManager.isAcceptedEmptyGlassBottle(otherPdc));

        FakeStack enchanted = trialBottle(1, true);
        enchanted.metaState.enchants = true;
        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(enchanted));

        FakeStack named = trialBottle(1, true);
        named.metaState.customName = true;
        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(named));

        FakeStack badLore = trialBottle(1, false);
        badLore.metaState.lore = new ArrayList<>(List.of(Component.text("hello")));
        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(badLore),
                "練習キット行以外の Lore がある瓶は練習瓶として扱わない");

        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(null));
        assertFalse(AlchemyCauldronManager.isAcceptedEmptyGlassBottle(null));
    }

    @Test
    void practiceMaterialsAreNeverWidenedIntoAlchemyIngredients() {
        FakeStack practicePufferfish = new FakeStack(Material.PUFFERFISH, 1);
        practicePufferfish.metaState.pdc.set(
                AlchemyCauldronManager.KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE, (byte) 1);
        assertTrue(AlchemyCauldronManager.hasTrialKitTag(practicePufferfish));
        assertFalse(AlchemyCauldronManager.isPlainAlchemyIngredient(practicePufferfish),
                "練習素材は素材投入拒否のまま維持する");
        assertFalse(AlchemyCauldronManager.isTrialGlassBottle(practicePufferfish));
        assertFalse(AlchemyCauldronManager.isAcceptedEmptyGlassBottle(practicePufferfish));

        FakeStack trialBottle = trialBottle(1, true);
        assertFalse(AlchemyCauldronManager.isPlainAlchemyIngredient(trialBottle),
                "容器受付を広げても素材側は広げない");
    }

    // ---- 完成品スタンプと消費捕捉 ----

    @Test
    void bothFuguAndVanillaOutputsReceiveTrialStampOnlyWhenTrialBottleConsumed() {
        FakeStack fuguPotion = new FakeStack(Material.POTION, 1);
        FakeStack vanillaPotion = new FakeStack(Material.SPLASH_POTION, 1);
        AlchemyCauldronManager.stampTrialKitIfNeeded(fuguPotion, true);
        AlchemyCauldronManager.stampTrialKitIfNeeded(vanillaPotion, true);
        assertTrue(AlchemyCauldronManager.hasTrialKitTag(fuguPotion));
        assertTrue(AlchemyCauldronManager.hasTrialKitTag(vanillaPotion));
        assertEquals((byte) 1,
                fuguPotion.metaState.pdc.get(AlchemyCauldronManager.KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE));
        // 二重スタンプでも Lore は1行だけ。
        AlchemyCauldronManager.stampTrialKitIfNeeded(fuguPotion, true);
        assertEquals(1, fuguPotion.metaState.lore.size());

        FakeStack plainFugu = new FakeStack(Material.POTION, 1);
        AlchemyCauldronManager.stampTrialKitIfNeeded(plainFugu, false);
        assertFalse(AlchemyCauldronManager.hasTrialKitTag(plainFugu));
    }

    @Test
    void managerBottleConsumptionCapturesTrialBottles() {
        FakePlayer player = new FakePlayer(new ItemStack[] {
            trialBottle(1, true),
            plainBottle(2),
            new FakeStack(Material.REDSTONE_BLOCK, 1),
        });
        assertEquals(3, AlchemyCauldronManager.countAcceptedBottles(player.player));

        BottleConsumption result = AlchemyCauldronManager.consumeAcceptedBottlesUpTo(player.player, 2);
        assertEquals(2, result.consumed());
        assertTrue(result.consumedTrialBottle(), "練習瓶を1本でも消費したことを捕捉する");
        assertEquals(null, player.storage[0]);

        FakePlayer plainOnly = new FakePlayer(new ItemStack[] {plainBottle(2)});
        BottleConsumption plainResult = AlchemyCauldronManager.consumeAcceptedBottlesUpTo(plainOnly.player, 1);
        assertEquals(1, plainResult.consumed());
        assertFalse(plainResult.consumedTrialBottle());
        assertEquals(1, plainOnly.storage[0].getAmount());
    }

    @Test
    void bridgeAtomicConsumptionCapturesTrialFlagAndStaysAtomicOnFailure() {
        FakePlayer player = new FakePlayer(new ItemStack[] {
            trialBottle(1, true),
            new FakeStack(Material.REDSTONE_BLOCK, 1),
        });
        AlchemyCompanionBridge.ConsumeOutcome ok =
                AlchemyCompanionBridge.consumeMaterialsAtomicallyWithTrialFlag(
                        player.player,
                        Map.of(Material.GLASS_BOTTLE, 1, Material.REDSTONE_BLOCK, 1),
                        List.of());
        assertTrue(ok.success());
        assertTrue(ok.consumedTrialBottle());
        assertEquals(null, player.storage[0]);
        assertEquals(null, player.storage[1]);

        FakeStack bad = trialBottle(1, true);
        bad.metaState.pdc.set(new NamespacedKey("fugu", "other_key"), PersistentDataType.BYTE, (byte) 1);
        FakePlayer badPlayer = new FakePlayer(new ItemStack[] {
            bad,
            new FakeStack(Material.REDSTONE_BLOCK, 1),
        });
        AlchemyCompanionBridge.ConsumeOutcome failed =
                AlchemyCompanionBridge.consumeMaterialsAtomicallyWithTrialFlag(
                        badPlayer.player,
                        Map.of(Material.GLASS_BOTTLE, 1, Material.REDSTONE_BLOCK, 1),
                        List.of());
        assertFalse(failed.success());
        assertEquals(0, badPlayer.storageSets.get(), "原子消費は失敗時にインベントリを変更しない");
        assertEquals(1, badPlayer.storage[0].getAmount());
        assertEquals(1, badPlayer.storage[1].getAmount());

        FakePlayer plainPlayer = new FakePlayer(new ItemStack[] {
            plainBottle(1),
            new FakeStack(Material.REDSTONE_BLOCK, 1),
        });
        AlchemyCompanionBridge.ConsumeOutcome plainOk =
                AlchemyCompanionBridge.consumeMaterialsAtomicallyWithTrialFlag(
                        plainPlayer.player,
                        Map.of(Material.GLASS_BOTTLE, 1, Material.REDSTONE_BLOCK, 1),
                        List.of());
        assertTrue(plainOk.success());
        assertFalse(plainOk.consumedTrialBottle());
    }

    // ---- シーダ ----

    @Test
    void seederFailsClosedWhenStoreDegraded() throws Exception {
        Files.createDirectories(dir);
        AlchemyCauldronStore store = newStore(dir.resolve("degraded"));
        FakeWorld world = new FakeWorld();
        preparePlacementSpace(world);
        AtomicInteger syncCalls = new AtomicInteger();
        PlazaPotionSeederImpl seeder = new PlazaPotionSeederImpl(
                store,
                uid -> world.world(),
                (w, rec) -> {
                    syncCalls.incrementAndGet();
                    return true;
                });
        try {
            store.markDegraded("test-degraded");
            assertFalse(store.isHealthy());
            assertFalse(seeder.ensurePublicAlchemyFurnace(SPEC));
            assertTrue(store.all().isEmpty(), "劣化時はレコードを書かない");
            assertEquals(List.of(), world.setTypeLog(), "劣化時は BARRIER も書かない");
            assertEquals(0, syncCalls.get(), "劣化時はビジュアルも配置しない");
        } finally {
            store.shutdown();
        }
    }

    @Test
    void seederPlacesPlazaFurnaceIdempotentlyViaFootprint() throws Exception {
        Files.createDirectories(dir);
        AlchemyCauldronStore store = newStore(dir.resolve("healthy"));
        FakeWorld world = new FakeWorld();
        preparePlacementSpace(world);
        List<FurnaceRecord> synced = new ArrayList<>();
        PlazaPotionSeederImpl seeder = new PlazaPotionSeederImpl(
                store,
                uid -> WORLD_UID.equals(uid) ? world.world() : null,
                (w, rec) -> {
                    synced.add(rec);
                    return true;
                });
        try {
            assertTrue(store.isHealthy());
            assertTrue(seeder.ensurePublicAlchemyFurnace(SPEC));
            assertEquals(1, store.all().size());
            FurnaceRecord rec = store.all().get(0);
            assertEquals(AdventurePlazaConstants.PLAZA_SYSTEM_OWNER, rec.ownerUuid());
            assertEquals(1, synced.size());
            assertEquals(rec.id(), synced.get(0).id());

            BlockPos origin = new BlockPos(SPEC.originX(), SPEC.originY(), SPEC.originZ());
            for (BlockPos bp : AlchemyFurnaceGeometry.footprint(origin, Facing.NORTH)) {
                FurnaceRecord found = store.findByFootprint("fugu_hub", bp.x(), bp.y(), bp.z());
                assertNotNull(found);
                assertEquals(rec.id(), found.id(), "2×2 全セルが同一炉を指す");
                assertEquals(Material.BARRIER, world.typeAt(bp.x(), bp.y(), bp.z()));
            }

            // 冪等再実行: 新規レコードは作らず、同期だけ行う。
            assertTrue(seeder.ensurePublicAlchemyFurnace(SPEC));
            assertEquals(1, store.all().size());
            assertEquals(rec.id(), store.all().get(0).id());
            assertEquals(2, synced.size());
            assertEquals(1, store.countByOwner(AdventurePlazaConstants.PLAZA_SYSTEM_OWNER));
        } finally {
            store.shutdown();
        }
    }

    @Test
    void seederRejectsForeignFurnaceAndWorldMismatch() throws Exception {
        Files.createDirectories(dir);
        AlchemyCauldronStore store = newStore(dir.resolve("foreign"));
        FakeWorld world = new FakeWorld();
        preparePlacementSpace(world);
        AtomicInteger syncCalls = new AtomicInteger();
        PlazaPotionSeederImpl seeder = new PlazaPotionSeederImpl(
                store,
                uid -> world.world(),
                (w, rec) -> {
                    syncCalls.incrementAndGet();
                    return true;
                });
        try {
            UUID foreignOwner = UUID.randomUUID();
            FurnaceRecord foreign = store.put("fugu_hub", 0, 64, 0, Facing.NORTH, foreignOwner);
            assertNotNull(foreign);

            assertFalse(seeder.ensurePublicAlchemyFurnace(SPEC), "別オーナーの炉は一切壊さない");
            assertEquals(foreign.id(), store.findByFootprint("fugu_hub", 0, 64, 0).id());
            assertEquals(List.of(), world.setTypeLog());
            assertEquals(0, syncCalls.get());

            PlazaPotionSeederImpl wrongWorldSeeder = new PlazaPotionSeederImpl(
                    store, uid -> null, (w, rec) -> true);
            assertFalse(wrongWorldSeeder.ensurePublicAlchemyFurnace(SPEC));
        } finally {
            store.shutdown();
        }
    }

    private static AlchemyCauldronStore newStore(Path dirPath) throws Exception {
        Files.createDirectories(dirPath);
        AlchemyCauldronStore store = new AlchemyCauldronStore(
                dirPath.resolve("alchemy-cauldrons.yml"),
                Logger.getLogger("PlazaPotionSeederAndTrialBottleTest"));
        store.load();
        return store;
    }

    private static void preparePlacementSpace(FakeWorld world) {
        BlockPos origin = new BlockPos(SPEC.originX(), SPEC.originY(), SPEC.originZ());
        for (BlockPos floor : AlchemyFurnaceGeometry.supportFloor(origin, Facing.NORTH)) {
            world.setType(floor.x(), floor.y(), floor.z(), Material.STONE);
        }
        // フットプリントと頭上は既定で AIR（クリア）。
    }

    // ---- fakes ----

    private static FakeStack plainBottle(int amount) {
        // hasItemMeta=false の平文瓶。
        FakeStack stack = new FakeStack(Material.GLASS_BOTTLE, amount);
        stack.metaState = null;
        return stack;
    }

    private static FakeStack trialBottle(int amount, boolean withLore) {
        FakeStack stack = new FakeStack(Material.GLASS_BOTTLE, amount);
        stack.metaState.pdc.set(
                AlchemyCauldronManager.KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE, (byte) 1);
        if (withLore) {
            stack.metaState.lore = new ArrayList<>(List.of(AlchemyCauldronManager.trialKitLoreComponent()));
        }
        return stack;
    }

    private static final class FakePdc implements PersistentDataContainer {
        final Map<NamespacedKey, Object> values = new HashMap<>();

        @Override
        @SuppressWarnings("unchecked")
        public <T, Z> Z get(NamespacedKey key, PersistentDataType<T, Z> type) {
            return (Z) values.get(key);
        }

        @Override
        public <T, Z> boolean has(NamespacedKey key, PersistentDataType<T, Z> type) {
            return values.containsKey(key);
        }

        @Override
        public <T, Z> void set(NamespacedKey key, PersistentDataType<T, Z> type, Z value) {
            values.put(key, value);
        }

        @Override
        public void remove(NamespacedKey key) {
            values.remove(key);
        }

        @Override
        public void readFromBytes(byte[] bytes, boolean clear) {
            throw new UnsupportedOperationException("fake PDC");
        }

        @Override
        public boolean isEmpty() {
            return values.isEmpty();
        }

        @Override
        public int getSize() {
            return values.size();
        }

        @Override
        public boolean has(NamespacedKey key) {
            return values.containsKey(key);
        }

        @Override
        public <T, Z> Z getOrDefault(NamespacedKey key, PersistentDataType<T, Z> type, Z fallback) {
            Z v = get(key, type);
            return v != null ? v : fallback;
        }

        @Override
        public void copyTo(PersistentDataContainer target, boolean clear) {
            throw new UnsupportedOperationException("fake PDC");
        }

        @Override
        public org.bukkit.persistence.PersistentDataAdapterContext getAdapterContext() {
            return null;
        }

        @Override
        public byte[] serializeToBytes() {
            throw new UnsupportedOperationException("fake PDC");
        }

        @Override
        public Set<NamespacedKey> getKeys() {
            return new HashSet<>(values.keySet());
        }
    }

    private static final class FakeMetaState {
        final FakePdc pdc = new FakePdc();
        List<Component> lore = new ArrayList<>();
        boolean enchants;
        boolean customName;
    }

    private static ItemMeta fakeMeta(FakeMetaState state) {
        return (ItemMeta) Proxy.newProxyInstance(
                ItemMeta.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getPersistentDataContainer":
                            return state.pdc;
                        case "lore":
                            if (args == null || args.length == 0) {
                                return state.lore;
                            }
                            @SuppressWarnings("unchecked")
                            List<Component> newLore = (List<Component>) args[0];
                            state.lore = newLore == null ? new ArrayList<>() : new ArrayList<>(newLore);
                            return null;
                        case "hasLore":
                            return state.lore != null && !state.lore.isEmpty();
                        case "hasEnchants":
                            return state.enchants;
                        case "hasCustomName":
                            return state.customName;
                        case "toString":
                            return "FakeMeta";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == (args != null && args.length > 0 ? args[0] : null);
                        default:
                            return defaultReturn(method.getReturnType());
                    }
                });
    }

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private final AtomicInteger amount;
        FakeMetaState metaState;
        private ItemMeta meta;

        FakeStack(Material type, int amount) {
            this.type = type;
            this.amount = new AtomicInteger(amount);
            this.metaState = new FakeMetaState();
            this.meta = fakeMeta(metaState);
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount.get();
        }

        @Override
        public void setAmount(int amount) {
            this.amount.set(amount);
        }

        @Override
        public boolean hasItemMeta() {
            return metaState != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return metaState == null ? null : meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta meta) {
            this.meta = meta;
            return true;
        }

        @Override
        public ItemStack clone() {
            FakeStack copy = new FakeStack(type, amount.get());
            if (metaState != null) {
                copy.metaState.pdc.values.putAll(metaState.pdc.values);
                copy.metaState.lore = new ArrayList<>(metaState.lore);
                copy.metaState.enchants = metaState.enchants;
                copy.metaState.customName = metaState.customName;
            } else {
                copy.metaState = null;
            }
            return copy;
        }
    }

    private static final class FakePlayer {
        final UUID uuid = UUID.randomUUID();
        ItemStack[] storage;
        final AtomicInteger storageSets = new AtomicInteger();
        final Player player;

        FakePlayer(ItemStack[] storage) {
            this.storage = storage;
            PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(
                    PlayerInventory.class.getClassLoader(),
                    new Class<?>[] {PlayerInventory.class},
                    (p, method, args) -> {
                        switch (method.getName()) {
                            case "getStorageContents":
                                return this.storage;
                            case "setStorageContents":
                                storageSets.incrementAndGet();
                                this.storage = (ItemStack[]) args[0];
                                return null;
                            case "getContents":
                                return this.storage;
                            default:
                                return defaultReturn(method.getReturnType());
                        }
                    });
            this.player = (Player) Proxy.newProxyInstance(
                    Player.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (p, method, args) -> {
                        switch (method.getName()) {
                            case "getUniqueId":
                                return uuid;
                            case "getName":
                                return "Tester";
                            case "getInventory":
                                return inventory;
                            case "toString":
                                return "FakePlayer";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (args != null && args.length > 0 ? args[0] : null);
                            default:
                                return defaultReturn(method.getReturnType());
                        }
                    });
        }
    }

    private static final class FakeWorld {
        private final Map<String, Material> types = new HashMap<>();
        private final List<String> setTypeLog = new ArrayList<>();
        private World world;

        private static String key(int x, int y, int z) {
            return x + "," + y + "," + z;
        }

        void setType(int x, int y, int z, Material type) {
            types.put(key(x, y, z), type);
        }

        Material typeAt(int x, int y, int z) {
            return types.getOrDefault(key(x, y, z), Material.AIR);
        }

        List<String> setTypeLog() {
            return setTypeLog;
        }

        World world() {
            if (world != null) {
                return world;
            }
            World[] self = new World[1];
            World proxy = (World) Proxy.newProxyInstance(
                    World.class.getClassLoader(),
                    new Class<?>[] {World.class},
                    (p, method, args) -> {
                        switch (method.getName()) {
                            case "getName":
                                return "fugu_hub";
                            case "getUID":
                                return WORLD_UID;
                            case "isChunkLoaded":
                                return true;
                            case "getBlockAt": {
                                int x;
                                int y;
                                int z;
                                if (args[0] instanceof Integer xi) {
                                    x = xi;
                                    y = (Integer) args[1];
                                    z = (Integer) args[2];
                                } else {
                                    org.bukkit.Location loc = (org.bukkit.Location) args[0];
                                    x = loc.getBlockX();
                                    y = loc.getBlockY();
                                    z = loc.getBlockZ();
                                }
                                return block(self[0], x, y, z);
                            }
                            case "getNearbyEntities":
                                return List.of();
                            case "toString":
                                return "FakeWorld[fugu_hub]";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (args != null && args.length > 0 ? args[0] : null);
                            default:
                                return defaultReturn(method.getReturnType());
                        }
                    });
            self[0] = proxy;
            world = proxy;
            return proxy;
        }

        private Block block(World worldRef, int x, int y, int z) {
            String k = key(x, y, z);
            return (Block) Proxy.newProxyInstance(
                    Block.class.getClassLoader(),
                    new Class<?>[] {Block.class},
                    (p, method, args) -> {
                        Material type = typeAt(x, y, z);
                        switch (method.getName()) {
                            case "getWorld":
                                return worldRef;
                            case "getX":
                                return x;
                            case "getY":
                                return y;
                            case "getZ":
                                return z;
                            case "getType":
                                return type;
                            case "setType": {
                                Material mat = (Material) args[0];
                                types.put(k, mat);
                                setTypeLog.add(mat.name() + "@" + k);
                                return true;
                            }
                            case "isLiquid":
                                return false;
                            case "isEmpty":
                            case "isPassable":
                            case "isReplaceable":
                                return type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
                            case "toString":
                                return "FakeBlock[" + k + "]";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (args != null && args.length > 0 ? args[0] : null);
                            default:
                                return defaultReturn(method.getReturnType());
                        }
                    });
        }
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
