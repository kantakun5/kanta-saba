package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W2-G / P-015 fugu-villager-bridge fixes (BUG-041, BUG-042, BUG-090, BUG-091). */
final class VillagerWave2SafetyTest {
    private static final Function<ItemStack, String> STUB_ENCODER =
            s -> s.getType().name() + ":" + s.getAmount() + ":" + ((TrackedStack) s).durabilityMarker();
    private static final Function<String, ItemStack> STUB_DECODER =
            row -> {
                String[] parts = row.split(":");
                return new TrackedStack(
                        Material.valueOf(parts[0]),
                        Integer.parseInt(parts[1]),
                        Integer.parseInt(parts[2]));
            };

    private static final class TrackedStack extends ItemStack {
        private final Material type;
        private int amount;
        private final int durabilityMarker;

        TrackedStack(Material type, int amount, int durabilityMarker) {
            this.type = type;
            this.amount = amount;
            this.durabilityMarker = durabilityMarker;
        }

        int durabilityMarker() {
            return durabilityMarker;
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
        public ItemMeta getItemMeta() {
            return null;
        }

        @Override
        public ItemStack clone() {
            return new TrackedStack(type, amount, durabilityMarker);
        }
    }

    private static final class FakePlayerHarness {
        final UUID id;
        final Map<NamespacedKey, Object> diskPdc = new LinkedHashMap<>();
        final Map<Material, Integer> diskInventory = new LinkedHashMap<>();
        Map<NamespacedKey, Object> livePdc = new LinkedHashMap<>();
        Map<Material, Integer> liveInventory = new LinkedHashMap<>();
        final AtomicInteger addItemCalls = new AtomicInteger();
        int capacityPerMaterial = Integer.MAX_VALUE;
        boolean online = true;
        boolean throwOnSaveData;

        FakePlayerHarness(UUID id) {
            this.id = id;
        }

        void simulateCrashRestart() {
            this.livePdc = new LinkedHashMap<>(diskPdc);
            this.liveInventory = new LinkedHashMap<>(diskInventory);
        }

        int totalInDiskInventory(Material m) {
            return diskInventory.getOrDefault(m, 0);
        }

        Player player() {
            PersistentDataContainer pdc =
                    (PersistentDataContainer)
                            Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "get" -> livePdc.get((NamespacedKey) args[0]);
                                                case "set" -> {
                                                    livePdc.put((NamespacedKey) args[0], args[2]);
                                                    yield null;
                                                }
                                                case "has" -> livePdc.containsKey((NamespacedKey) args[0]);
                                                case "remove" -> {
                                                    livePdc.remove((NamespacedKey) args[0]);
                                                    yield null;
                                                }
                                                case "getKeys" -> livePdc.keySet();
                                                case "isEmpty" -> livePdc.isEmpty();
                                                default -> defaultValue(method.getReturnType());
                                            });
            PlayerInventory inv =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    PlayerInventory.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (proxy, method, args) -> {
                                        if (!"addItem".equals(method.getName())) {
                                            return defaultValue(method.getReturnType());
                                        }
                                        addItemCalls.incrementAndGet();
                                        HashMap<Integer, ItemStack> leftover = new HashMap<>();
                                        ItemStack[] stacks = (ItemStack[]) args[0];
                                        for (int i = 0; i < stacks.length; i++) {
                                            ItemStack st = stacks[i];
                                            int current = liveInventory.getOrDefault(st.getType(), 0);
                                            int room = Math.max(0, capacityPerMaterial - current);
                                            int add = Math.min(room, st.getAmount());
                                            if (add > 0) {
                                                liveInventory.put(st.getType(), current + add);
                                            }
                                            int rem = st.getAmount() - add;
                                            if (rem > 0) {
                                                int marker = st instanceof TrackedStack ts ? ts.durabilityMarker() : 0;
                                                leftover.put(i, new TrackedStack(st.getType(), rem, marker));
                                            }
                                        }
                                        return leftover;
                                    });
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(),
                            new Class<?>[] {Player.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> id;
                                        case "isOnline" -> online;
                                        case "getInventory" -> inv;
                                        case "getPersistentDataContainer" -> pdc;
                                        case "saveData" -> {
                                            if (throwOnSaveData) {
                                                throw new IllegalStateException("simulated saveData crash");
                                            }
                                            diskPdc.clear();
                                            diskPdc.putAll(livePdc);
                                            diskInventory.clear();
                                            diskInventory.putAll(liveInventory);
                                            yield null;
                                        }
                                        default -> defaultValue(method.getReturnType());
                                    });
        }
    }

    @Test
    void bug041RecipeLockSerializesConcurrentBuyersOnLastStock() {
        RecipeLockTable table = new RecipeLockTable();
        UUID villager = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        assertEquals(
                RecipeLockTable.AcquireResult.ACQUIRED,
                table.tryAcquire(villager, 0, alice, 11, 12));
        assertEquals(
                RecipeLockTable.AcquireResult.BUSY,
                table.tryAcquire(villager, 0, bob, 11, 12));
        assertEquals(
                RecipeLockTable.AcquireResult.ACQUIRED,
                table.tryAcquire(villager, 1, bob, 0, 12));

        table.release(villager, 0, bob);
        assertTrue(table.isLocked(villager, 0));

        table.release(villager, 0, alice);
        assertFalse(table.isLocked(villager, 0));
        assertEquals(
                RecipeLockTable.AcquireResult.SOLD_OUT,
                table.tryAcquire(villager, 0, bob, 12, 12));
    }

    @Test
    void bug090RemovePlainStacksPreservesExactClonesAndDurabilityMarker() {
        TrackedStack damaged1 = new TrackedStack(Material.DIAMOND_PICKAXE, 1, 777);
        TrackedStack damaged2 = new TrackedStack(Material.DIAMOND_PICKAXE, 1, 888);
        ItemStack[] slots = new ItemStack[] {damaged1, damaged2, null};
        PlayerInventory inv = proxyInventory(slots, false);

        List<ItemStack> removed = TraderSellService.removePlainStacks(inv, Material.DIAMOND_PICKAXE, 2);
        assertEquals(2, removed.size());
        assertEquals(777, ((TrackedStack) removed.get(0)).durabilityMarker());
        assertEquals(888, ((TrackedStack) removed.get(1)).durabilityMarker());
        assertEquals(null, slots[0]);
        assertEquals(null, slots[1]);
    }

    @Test
    void bug091ReturnStorePersistsOfflineAndDeliversOnRejoinWithoutGroundDrop(@TempDir Path dir) {
        Logger logger = Logger.getLogger("villager-test");
        VillagerReturnStore store =
                new VillagerReturnStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        UUID playerId = UUID.randomUUID();
        TrackedStack item = new TrackedStack(Material.EMERALD, 16, 42);
        FakePlayerHarness offline = new FakePlayerHarness(playerId);
        offline.online = false;

        assertTrue(store.returnOrStore(offline.player(), List.of(item)));
        assertEquals(1, store.pendingCount(playerId));

        VillagerReturnStore reloaded =
                new VillagerReturnStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        assertEquals(1, reloaded.pendingCount(playerId));

        FakePlayerHarness full = new FakePlayerHarness(playerId);
        full.capacityPerMaterial = 0;
        assertEquals(0, reloaded.deliver(full.player()));
        assertEquals(1, reloaded.pendingCount(playerId));

        FakePlayerHarness space = new FakePlayerHarness(playerId);
        assertEquals(1, reloaded.deliver(space.player()));
        assertEquals(0, reloaded.pendingCount(playerId));
        assertEquals(16, space.totalInDiskInventory(Material.EMERALD));
    }

    @Test
    void bug091CrashBeforeSaveDataAndAfterSaveDataBeforeYamlSave(@TempDir Path dir) {
        Logger logger = Logger.getLogger("villager-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        VillagerReturnStore store =
                new VillagerReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueueAll(playerId, List.of(new TrackedStack(Material.DIAMOND, 9, 1))));

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        // (a) Crash before saveData -> YAML kept and re-deliverable
        harness.throwOnSaveData = true;
        assertEquals(0, store.deliver(harness.player()));
        assertEquals(1, store.pendingCount(playerId));
        assertEquals(0, harness.totalInDiskInventory(Material.DIAMOND));

        harness.simulateCrashRestart();
        harness.throwOnSaveData = false;

        // (b) Crash after saveData and before YAML save -> PDC prevents duplicate on restart
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(9, harness.totalInDiskInventory(Material.DIAMOND));
        assertEquals(1, store.pendingCount(playerId));

        harness.simulateCrashRestart();
        allowYamlSave.set(true);
        VillagerReturnStore reloaded =
                new VillagerReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        int callsBefore = harness.addItemCalls.get();
        assertEquals(0, reloaded.deliver(harness.player()));
        assertEquals(callsBefore, harness.addItemCalls.get(), "addItem must NOT run twice on PDC hit");
        assertEquals(9, harness.totalInDiskInventory(Material.DIAMOND));
        assertEquals(0, reloaded.pendingCount(playerId));
    }

    @Test
    void bug091PartialFitAndEncodeOrSaveFailureNotSilenced(@TempDir Path dir) {
        Logger logger = Logger.getLogger("villager-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        VillagerReturnStore store =
                new VillagerReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueueAll(playerId, List.of(new TrackedStack(Material.EMERALD, 10, 7))));

        // Partial fit: 6 delivered, 4 kept in YAML; crash before YAML save still reconciles to 10 total
        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        harness.capacityPerMaterial = 6;
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(6, harness.totalInDiskInventory(Material.EMERALD));

        harness.simulateCrashRestart();
        harness.capacityPerMaterial = 20;
        allowYamlSave.set(true);
        VillagerReturnStore reloaded =
                new VillagerReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(10, harness.totalInDiskInventory(Material.EMERALD));
        assertEquals(0, reloaded.pendingCount(playerId));

        // Enqueue save failure must return false and buffer fallback
        allowYamlSave.set(false);
        FakePlayerHarness offline = new FakePlayerHarness(playerId);
        offline.online = false;
        assertFalse(reloaded.returnOrStore(offline.player(), List.of(new TrackedStack(Material.GOLD_INGOT, 3, 2))));
        assertEquals(0, reloaded.pendingCount(playerId));
        assertEquals(1, reloaded.fallbackCount(playerId));

        // Once save recovers, deliver flushes fallback and delivers to player
        allowYamlSave.set(true);
        offline.online = true;
        assertEquals(1, reloaded.deliver(offline.player()));
        assertEquals(3, offline.totalInDiskInventory(Material.GOLD_INGOT));
        assertEquals(0, reloaded.fallbackCount(playerId));

        // Encode failure must return false and not silently drop items
        VillagerReturnStore badEncoder =
                new VillagerReturnStore(
                        dir.toFile(),
                        logger,
                        s -> {
                            throw new IllegalStateException("encode boom");
                        },
                        STUB_DECODER,
                        () -> true);
        assertFalse(badEncoder.enqueueAll(playerId, List.of(new TrackedStack(Material.IRON_INGOT, 4, 3))));
        assertEquals(0, badEncoder.pendingCount(playerId));
    }

    private static PlayerInventory proxyInventory(ItemStack[] storage, boolean fullOnAdd) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (p, m, args) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> storage;
                                    case "setStorageContents" -> {
                                        ItemStack[] next = (ItemStack[]) args[0];
                                        System.arraycopy(next, 0, storage, 0, Math.min(next.length, storage.length));
                                        yield null;
                                    }
                                    case "addItem" -> {
                                        ItemStack[] added = (ItemStack[]) args[0];
                                        java.util.HashMap<Integer, ItemStack> out = new java.util.HashMap<>();
                                        if (fullOnAdd) {
                                            out.put(0, added[0]);
                                        }
                                        yield out;
                                    }
                                    default -> defaultValue(m.getReturnType());
                                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}
