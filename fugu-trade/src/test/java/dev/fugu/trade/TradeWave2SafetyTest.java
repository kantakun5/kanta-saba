package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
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

/** Regression tests for W2-C / P-003 fugu-trade fixes (BUG-006, BUG-014, BUG-072). */
final class TradeWave2SafetyTest {
    private static final Function<ItemStack, String> STUB_ENCODER =
            s -> ((StubStack) s).label() + ":" + s.getAmount();
    private static final Function<String, ItemStack> STUB_DECODER =
            raw -> {
                String[] p = raw.split(":");
                return new StubStack(p[0], Integer.parseInt(p[1]));
            };

    private static final class StubStack extends ItemStack {
        private final String label;
        private int amount;

        StubStack(String label, int amount) {
            this.label = label;
            this.amount = amount;
        }

        String label() {
            return label;
        }

        @Override
        public Material getType() {
            return null;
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
        public ItemStack clone() {
            return new StubStack(label, amount);
        }
    }

    private static final class FakePlayerHarness {
        final UUID id;
        final Map<NamespacedKey, Object> diskPdc = new LinkedHashMap<>();
        final Map<String, Integer> diskInventory = new LinkedHashMap<>();
        Map<NamespacedKey, Object> livePdc = new LinkedHashMap<>();
        Map<String, Integer> liveInventory = new LinkedHashMap<>();
        final AtomicInteger addItemCalls = new AtomicInteger();
        final AtomicInteger saveDataCalls = new AtomicInteger();
        int capacityPerMaterial = Integer.MAX_VALUE;
        boolean throwOnSaveData;
        boolean throwOnAddItem;

        FakePlayerHarness(UUID id) {
            this.id = id;
        }

        void simulateCrashRestart() {
            this.livePdc = new LinkedHashMap<>(diskPdc);
            this.liveInventory = new LinkedHashMap<>(diskInventory);
        }

        int totalInDiskInventory(String label) {
            return diskInventory.getOrDefault(label, 0);
        }

        int totalInLiveInventory(String label) {
            return liveInventory.getOrDefault(label, 0);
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
                                        if (throwOnAddItem) {
                                            throw new IllegalStateException("crash before/during addItem");
                                        }
                                        HashMap<Integer, ItemStack> leftover = new HashMap<>();
                                        ItemStack[] stacks = (ItemStack[]) args[0];
                                        for (int i = 0; i < stacks.length; i++) {
                                            StubStack st = (StubStack) stacks[i];
                                            int current = liveInventory.getOrDefault(st.label(), 0);
                                            int room = Math.max(0, capacityPerMaterial - current);
                                            int add = Math.min(room, st.getAmount());
                                            if (add > 0) {
                                                liveInventory.put(st.label(), current + add);
                                            }
                                            int rem = st.getAmount() - add;
                                            if (rem > 0) {
                                                leftover.put(i, new StubStack(st.label(), rem));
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
                                        case "isOnline" -> true;
                                        case "getInventory" -> inv;
                                        case "getPersistentDataContainer" -> pdc;
                                        case "saveData" -> {
                                            saveDataCalls.incrementAndGet();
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
    void bug006RestartDecisionNeverCancelsCommittedSettlingTrade() {
        assertEquals(
                TradeLogic.RestartAction.CANCEL,
                TradeLogic.decideRestart(TradeSession.Phase.OFFERING, false));
        assertEquals(
                TradeLogic.RestartAction.CANCEL,
                TradeLogic.decideRestart(TradeSession.Phase.SETTLING, false));
        assertEquals(
                TradeLogic.RestartAction.RESUME_SETTLE,
                TradeLogic.decideRestart(TradeSession.Phase.SETTLING, true));
        assertEquals(
                TradeLogic.RestartAction.DELIVER_CAPTURED,
                TradeLogic.decideRestart(TradeSession.Phase.CAPTURED, true));
        assertEquals(
                TradeLogic.RestartAction.DELIVER_CAPTURED,
                TradeLogic.decideRestart(TradeSession.Phase.CAPTURED, false));
    }

    @Test
    void bug006PersistenceRoundTripsCommitAndCaptureProgress(@TempDir Path dir) {
        Logger logger = Logger.getLogger("trade-test");
        TradePersistence persistence = new TradePersistence(dir.toFile(), logger);
        UUID sid = UUID.randomUUID();
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        TradeSession session = new TradeSession(sid, left, "Alice", right, "Bob");
        session.setCoins(left, 500L);
        session.setPhase(TradeSession.Phase.SETTLING);
        session.setLeftHoldOp("op-hold-1");
        session.markCommitStarted();
        session.setLeftTaxDone(true);
        session.setLeftCaptured(true);
        session.setTaxFallback("left", true);
        assertTrue(persistence.save(session));

        List<TradeSession> loaded = new TradePersistence(dir.toFile(), logger).loadAll();
        assertEquals(1, loaded.size());
        TradeSession restored = loaded.get(0);
        assertEquals(TradeSession.Phase.SETTLING, restored.phase());
        assertTrue(restored.commitStarted());
        assertTrue(restored.leftTaxDone());
        assertFalse(restored.rightTaxDone());
        assertTrue(restored.leftCaptured());
        assertFalse(restored.rightCaptured());
        assertTrue(restored.taxFallback("left"));
        assertEquals("op-hold-1", restored.leftHoldOp());
    }

    @Test
    void bug014PendingStoreEnqueueOncePreventsCrashReplayDuplication(@TempDir Path dir) {
        Logger logger = Logger.getLogger("trade-test");
        TradePendingStore store =
                new TradePendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        UUID playerId = UUID.randomUUID();
        String token = "trade-" + UUID.randomUUID() + "-left";
        List<ItemStack> items = List.of(new StubStack("DIAMOND", 3));

        assertTrue(store.enqueueOnce(token, playerId, items));
        assertEquals(1, store.size(playerId));

        TradePendingStore reloaded =
                new TradePendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        assertTrue(reloaded.enqueueOnce(token, playerId, items));
        assertEquals(1, reloaded.size(playerId), "Replay with same token must not duplicate item");

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(0, reloaded.size(playerId));
        assertEquals(3, harness.totalInDiskInventory("DIAMOND"));
    }

    @Test
    void bug014CrashBeforeSaveDataKeepsYamlAndAllowsRedelivery(@TempDir Path dir) {
        Logger logger = Logger.getLogger("trade-test");
        TradePendingStore store =
                new TradePendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueueOnce("trade-a", playerId, List.of(new StubStack("EMERALD", 5))));

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        harness.throwOnSaveData = true;
        assertEquals(0, store.deliver(harness.player()));
        assertEquals(1, store.size(playerId), "Pending YAML must remain if saveData fails");
        assertEquals(0, harness.totalInDiskInventory("EMERALD"));

        harness.simulateCrashRestart();
        harness.throwOnSaveData = false;
        TradePendingStore reloaded =
                new TradePendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(0, reloaded.size(playerId));
        assertEquals(5, harness.totalInDiskInventory("EMERALD"));
    }

    @Test
    void bug014CrashAfterSaveDataBeforeYamlSaveSkipsAddItemViaPdcAndCleansYaml(@TempDir Path dir) {
        Logger logger = Logger.getLogger("trade-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        TradePendingStore store =
                new TradePendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueueOnce("trade-b", playerId, List.of(new StubStack("GOLD_INGOT", 8))));

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(8, harness.totalInDiskInventory("GOLD_INGOT"));
        assertEquals(1, harness.addItemCalls.get());
        assertEquals(1, store.size(playerId), "Failed YAML save must retain entry on disk");

        // Restart after crash: playerdata has 8 gold + PDC token; YAML still has pending entry.
        harness.simulateCrashRestart();
        allowYamlSave.set(true);
        TradePendingStore reloaded =
                new TradePendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        assertEquals(1, reloaded.size(playerId));
        assertEquals(0, reloaded.deliver(harness.player()));
        assertEquals(1, harness.addItemCalls.get(), "addItem must NOT run again when PDC already has token");
        assertEquals(8, harness.totalInDiskInventory("GOLD_INGOT"));
        assertEquals(0, reloaded.size(playerId), "YAML entry must be cleaned up");
    }

    @Test
    void bug014PartialFitRetainsRemainderAndReconcilesAcrossCrash(@TempDir Path dir) {
        Logger logger = Logger.getLogger("trade-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        TradePendingStore store =
                new TradePendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID playerId = UUID.randomUUID();
        assertTrue(store.enqueueOnce("trade-c", playerId, List.of(new StubStack("DIAMOND", 10))));

        FakePlayerHarness harness = new FakePlayerHarness(playerId);
        harness.capacityPerMaterial = 6;
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(6, harness.totalInDiskInventory("DIAMOND"));

        // Crash before YAML save; restart with capacity now expanded to 10.
        harness.simulateCrashRestart();
        harness.capacityPerMaterial = 20;
        allowYamlSave.set(true);
        TradePendingStore reloaded =
                new TradePendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(10, harness.totalInDiskInventory("DIAMOND"), "Total delivered must equal 6 + 4 = 10");
        assertEquals(0, reloaded.size(playerId));
    }

    @Test
    void bug014EnqueueSaveFailureAndEncodeFailureReturnFalseWithoutCorruptingYaml(
            @TempDir Path dir) {
        Logger logger = Logger.getLogger("trade-test");
        AtomicBoolean allowSave = new AtomicBoolean(false);
        TradePendingStore store =
                new TradePendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowSave::get);
        UUID playerId = UUID.randomUUID();

        assertFalse(store.enqueueOnce("trade-fail", playerId, List.of(new StubStack("IRON", 2))));
        assertEquals(0, store.size(playerId));
        assertFalse(store.enqueueAll(playerId, List.of(new StubStack("IRON", 2))));
        assertEquals(0, store.size(playerId));

        // Encode failure must also return false and not silently drop items.
        TradePendingStore badEncoder =
                new TradePendingStore(
                        dir.toFile(),
                        logger,
                        s -> {
                            throw new IllegalStateException("encode boom");
                        },
                        STUB_DECODER,
                        () -> true);
        assertFalse(badEncoder.enqueueOnce("trade-enc", playerId, List.of(new StubStack("IRON", 2))));
        assertFalse(badEncoder.enqueueAll(playerId, List.of(new StubStack("IRON", 2))));
        assertEquals(0, badEncoder.size(playerId));
    }

    @Test
    void pdcTokenLedgerCapsAt256FifoEntries() {
        FakePlayerHarness harness = new FakePlayerHarness(UUID.randomUUID());
        PersistentDataContainer pdc = harness.player().getPersistentDataContainer();
        for (int i = 0; i < 260; i++) {
            TradePendingStore.recordDeliveredAmount(pdc, "tok-" + i, 1);
        }
        assertEquals(0, TradePendingStore.getDeliveredAmount(pdc, "tok-0"));
        assertEquals(0, TradePendingStore.getDeliveredAmount(pdc, "tok-3"));
        assertEquals(1, TradePendingStore.getDeliveredAmount(pdc, "tok-4"));
        assertEquals(1, TradePendingStore.getDeliveredAmount(pdc, "tok-259"));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}
