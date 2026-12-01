package dev.fugu.servershop;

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
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P-014 / BUG-016 crash-atomic SellReturnStore delivery and enqueue. */
final class SellReturnStoreTest {
    private static final Function<ItemStack, String> STUB_ENCODER =
            s -> s.getType().name() + ":" + s.getAmount();
    private static final Function<String, ItemStack> STUB_DECODER =
            raw -> {
                String[] p = raw.split(":");
                return new FakeStack(Material.valueOf(p[0]), Integer.parseInt(p[1]));
            };

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private int amount;

        FakeStack(Material type, int amount) {
            this.type = type;
            this.amount = amount;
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
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return stack instanceof FakeStack other && other.type == this.type;
        }

        @Override
        public ItemStack clone() {
            return new FakeStack(type, amount);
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
                                        if ("getItem".equals(method.getName())) {
                                            return new FakeStack(Material.BEDROCK, 64);
                                        }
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
                                                leftover.put(i, new FakeStack(st.getType(), rem));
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
                                                throw new IllegalStateException("simulated saveData failure");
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
    void crashBeforeSaveDataAndAfterSaveDataBeforeYamlSave(@TempDir Path dir) {
        Logger logger = Logger.getLogger("servershop-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        SellReturnStore store =
                new SellReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueue(playerId, new FakeStack(Material.DIAMOND, 12)));
        assertEquals(1, store.size(playerId));

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        // (a) Crash before saveData -> YAML preserved and re-deliverable
        harness.throwOnSaveData = true;
        assertEquals(0, store.deliver(harness.player()));
        assertEquals(1, store.size(playerId));
        assertEquals(0, harness.totalInDiskInventory(Material.DIAMOND));

        harness.simulateCrashRestart();
        harness.throwOnSaveData = false;

        // (b) Crash after saveData and before YAML save -> PDC check prevents duplicate on restart
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(12, harness.totalInDiskInventory(Material.DIAMOND));
        assertEquals(1, store.size(playerId), "Failed YAML save must keep entry on disk");

        harness.simulateCrashRestart();
        allowYamlSave.set(true);
        SellReturnStore reloaded =
                new SellReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        int callsBefore = harness.addItemCalls.get();
        assertEquals(0, reloaded.deliver(harness.player()));
        assertEquals(callsBefore, harness.addItemCalls.get(), "addItem must NOT run again on PDC hit");
        assertEquals(12, harness.totalInDiskInventory(Material.DIAMOND));
        assertEquals(0, reloaded.size(playerId));
    }

    @Test
    void partialFitRetainsRemainderAcrossCrashAndReconciles(@TempDir Path dir) {
        Logger logger = Logger.getLogger("servershop-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        SellReturnStore store =
                new SellReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueueAll(playerId, List.of(new FakeStack(Material.EMERALD, 10))));

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        harness.capacityPerMaterial = 6;
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(6, harness.totalInDiskInventory(Material.EMERALD));

        harness.simulateCrashRestart();
        harness.capacityPerMaterial = 20;
        allowYamlSave.set(true);
        SellReturnStore reloaded =
                new SellReturnStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(10, harness.totalInDiskInventory(Material.EMERALD));
        assertEquals(0, reloaded.size(playerId));
    }

    @Test
    void enqueueAllAtomicBatchAndFailurePropagation(@TempDir Path dir) {
        Logger logger = Logger.getLogger("servershop-test");
        AtomicInteger saveCalls = new AtomicInteger();
        AtomicBoolean allowSave = new AtomicBoolean(true);
        SellReturnStore store =
                new SellReturnStore(
                        dir.toFile(),
                        logger,
                        STUB_ENCODER,
                        STUB_DECODER,
                        () -> {
                            saveCalls.incrementAndGet();
                            return allowSave.get();
                        });
        UUID playerId = UUID.randomUUID();

        // Single atomic save for multiple stacks in enqueueAll
        assertTrue(
                store.enqueueAll(
                        playerId,
                        List.of(
                                new FakeStack(Material.DIAMOND, 2),
                                new FakeStack(Material.GOLD_INGOT, 5))));
        assertEquals(1, saveCalls.get());
        assertEquals(2, store.size(playerId));

        // Enqueue save failure returns false (offline restoreOrPersist also propagates false)
        allowSave.set(false);
        FakePlayerHarness offline = new FakePlayerHarness(playerId);
        offline.online = false;
        assertFalse(store.restoreOrPersist(offline.player(), 0, new FakeStack(Material.IRON_INGOT, 3)));
        assertFalse(store.enqueueAll(playerId, List.of(new FakeStack(Material.IRON_INGOT, 3))));
        assertEquals(2, store.size(playerId), "Failed save must not leave partial memory entries");

        // Encode failure in second stack of batch fails the whole batch without partial commit
        SellReturnStore partialBadEncoder =
                new SellReturnStore(
                        dir.toFile(),
                        logger,
                        s -> {
                            if (s.getType() == Material.GOLD_INGOT) {
                                throw new IllegalStateException("encode boom");
                            }
                            return STUB_ENCODER.apply(s);
                        },
                        STUB_DECODER,
                        () -> true);
        assertFalse(
                partialBadEncoder.enqueueAll(
                        playerId,
                        List.of(
                                new FakeStack(Material.DIAMOND, 1),
                                new FakeStack(Material.GOLD_INGOT, 1))));
        assertEquals(2, partialBadEncoder.size(playerId));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}
