package dev.fugu.map.death;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.map.core.death.DeathRecordStateMachine;
import dev.fugu.map.db.MapDatabase;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeathTrackingServiceTest {

    @BeforeAll
    static void bootstrapPaper() {
        dev.fugu.map.mesh.HeadlessPaperTestSupport.ensureInitialized();
    }

    private DeathTrackingService service;

    @BeforeEach
    void setUp() {
        service = new DeathTrackingService(null, null);
        service.start();
    }

    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", n));
    }

    private static DeathLifecycleSpi.DeathItemSummary summary(String material) {
        return new DeathLifecycleSpi.DeathItemSummary(material, material, 1, List.of(), false);
    }

    private static DeathLifecycleSpi.DeathEscrowCreatedEvent created(UUID escrowId, UUID player,
            int stacks, int items) {
        return new DeathLifecycleSpi.DeathEscrowCreatedEvent(escrowId, player, "world",
                1.5, 64.0, -2.5, "entity_attack", 1_700_000_000_000L, 1_700_000_600_000L,
                stacks, items, List.of(summary("minecraft:diamond_sword")));
    }

    private static Player fakePlayer(UUID uuid, String worldName, double x, double y, double z) {
        World world = (World) Proxy.newProxyInstance(DeathTrackingServiceTest.class.getClassLoader(),
                new Class<?>[] {World.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> worldName;
                    case "getEnvironment" -> World.Environment.NORMAL;
                    case "toString" -> "FakeWorld(" + worldName + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
        Location loc = new Location(world, x, y, z);
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> uuid;
            case "getLocation" -> loc;
            case "getWorld" -> world;
            case "getName" -> "Steve";
            case "getLastDamageCause" -> null;
            case "toString" -> "FakePlayer(" + uuid + ")";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> defaultValue(method.getReturnType());
        };
        return (Player) Proxy.newProxyInstance(DeathTrackingServiceTest.class.getClassLoader(),
                new Class<?>[] {Player.class}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type.isPrimitive()) {
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0d;
            }
            if (type == float.class) {
                return 0f;
            }
            return 0;
        }
        return null;
    }

    private PlayerDeathEvent deathEvent(UUID player, List<ItemStack> drops) {
        try {
            return new PlayerDeathEvent(fakePlayer(player, "world", 1.5, 64.0, -2.5),
                    null, drops, 0, Component.text("Steve died"), false);
        } catch (RuntimeException | LinkageError e) {
            // DamageSource null を拒否する Paper 版ではイベント越し検証を中止する。
            assumeTrue(false, "PlayerDeathEvent construction unavailable: " + e);
            throw new AssertionError(e);
        }
    }

    private MapDatabase.DeathRecordRow onlyRow(UUID player) {
        var rows = service.listDeaths(player);
        assertEquals(1, rows.size(), "expected exactly one death row");
        return rows.get(0);
    }

    @Test
    void escrowCreatedThenSameDeathEventDoesNotCreateEmptyDeath() {
        UUID player = uuid(1);
        UUID escrow = uuid(101);
        service.onDeathEscrowCreated(created(escrow, player, 2, 5));
        service.onPlayerDeath(deathEvent(player, new ArrayList<>()));

        MapDatabase.DeathRecordRow row = onlyRow(player);
        assertEquals("ESCROW_HELD", row.state());
        assertEquals(escrow, row.escrowId());
        assertEquals(2, row.totalStacks());
        assertEquals(5, row.remainingItems());
        assertTrue(row.keyItemsJson().contains("minecraft:diamond_sword"));
    }

    @Test
    void emptyDeathRecordedWhenNoEscrow() {
        UUID player = uuid(2);
        service.onPlayerDeath(deathEvent(player, new ArrayList<>()));
        MapDatabase.DeathRecordRow row = onlyRow(player);
        assertEquals("EMPTY_DEATH", row.state());
        assertEquals(0, row.totalStacks());
    }

    @Test
    void directDropOwnerPickupRecoversAndOtherPickupLoses() {
        UUID owner = uuid(3);
        service.onPlayerDeath(deathEvent(owner, new ArrayList<>(List.of(new ItemStack(Material.STONE)))));
        MapDatabase.DeathRecordRow pending = onlyRow(owner);
        assertEquals("DROPPED_ON_GROUND", pending.state());
        UUID entity = uuid(300);
        service.handleItemSpawned(pending.deathId(), entity);
        service.handleEntityPickup(pending.deathId(), entity, owner, 1, 0);
        MapDatabase.DeathRecordRow recovered = service.findRow(pending.deathId()).orElseThrow();
        assertEquals("RECOVERED", recovered.state());
        assertEquals(1, recovered.recoveredStacks());
        assertEquals(0, recovered.remainingStacks());
        assertTrue(service.trackedEntityIdsOf(pending.deathId()).isEmpty());

        UUID otherOwner = uuid(4);
        service.onPlayerDeath(deathEvent(otherOwner,
                new ArrayList<>(List.of(new ItemStack(Material.STONE, 5)))));
        UUID deathId = onlyRow(otherOwner).deathId();
        UUID entity2 = uuid(301);
        service.handleItemSpawned(deathId, entity2);
        // 部分拾得（他者）: 個数のみ減算し追跡継続。
        service.handleEntityPickup(deathId, entity2, uuid(99), 2, 3);
        MapDatabase.DeathRecordRow partial = service.findRow(deathId).orElseThrow();
        assertEquals("DROPPED_ON_GROUND", partial.state());
        assertEquals(3, partial.remainingItems());
        assertEquals(1, partial.remainingStacks());
        // 全拾得（他者）: 喪失。
        service.handleEntityPickup(deathId, entity2, uuid(99), 3, 0);
        MapDatabase.DeathRecordRow lost = service.findRow(deathId).orElseThrow();
        assertEquals("LOST", lost.state());
        assertEquals(1, lost.lostStacks());
        assertEquals(0, lost.recoveredStacks());
    }

    @Test
    void escrowDroppedTransitionsToGroundAndUrgentPrefersDropped() {
        UUID player = uuid(5);
        UUID escrow = uuid(105);
        service.onDeathEscrowCreated(created(escrow, player, 3, 10));
        assertEquals("ESCROW_HELD", service.findMostUrgentActiveDeath(player).orElseThrow().state());

        UUID e1 = uuid(310);
        UUID e2 = uuid(311);
        service.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrow, player, "world", 1.5, 64.0, -2.5, 2, 7,
                List.of(summary("minecraft:shulker_box")), List.of(e1, e2), 1_700_000_100_000L));
        MapDatabase.DeathRecordRow dropped = onlyRow(player);
        assertEquals("DROPPED_ON_GROUND", dropped.state());
        assertEquals(2, dropped.remainingStacks());
        assertEquals(7, dropped.remainingItems());
        assertEquals(1, dropped.recoveredStacks());
        assertEquals("DROPPED_ON_GROUND", service.findMostUrgentActiveDeath(player).orElseThrow().state());
        assertEquals(java.util.Set.of(e1, e2), service.trackedEntityIdsOf(dropped.deathId()));

        service.handleEntityPickup(dropped.deathId(), e1, player, 3, 0);
        service.handleEntityPickup(dropped.deathId(), e2, player, 4, 0);
        assertEquals("RECOVERED", service.findRow(dropped.deathId()).orElseThrow().state());
        assertTrue(service.findMostUrgentActiveDeath(player).isEmpty());
    }

    @Test
    void entityRemovedExcludesUnloadMergePickup() {
        UUID player = uuid(6);
        UUID escrow = uuid(106);
        service.onDeathEscrowCreated(created(escrow, player, 1, 4));
        UUID e1 = uuid(320);
        service.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrow, player, "world", 1.5, 64.0, -2.5, 1, 4,
                List.of(), List.of(e1), 1_700_000_100_000L));
        UUID deathId = onlyRow(player).deathId();

        service.handleEntityRemoved(deathId, e1, DeathRecordStateMachine.RemoveCause.UNLOAD);
        assertEquals("DROPPED_ON_GROUND", service.findRow(deathId).orElseThrow().state());
        service.handleEntityRemoved(deathId, e1, DeathRecordStateMachine.RemoveCause.MERGE);
        service.handleEntityRemoved(deathId, e1, DeathRecordStateMachine.RemoveCause.PICKUP);
        assertEquals("DROPPED_ON_GROUND", service.findRow(deathId).orElseThrow().state());

        service.handleEntityRemoved(deathId, e1, DeathRecordStateMachine.RemoveCause.DESPAWN);
        MapDatabase.DeathRecordRow lost = service.findRow(deathId).orElseThrow();
        assertEquals("LOST", lost.state());
        assertEquals(1, lost.lostStacks());
        assertEquals(0, lost.remainingStacks());
    }

    @Test
    void mergeSameDeathKeepsItemsAndHopperPartialSuction() {
        UUID player = uuid(7);
        UUID escrow = uuid(107);
        service.onDeathEscrowCreated(created(escrow, player, 2, 10));
        UUID e1 = uuid(330);
        UUID e2 = uuid(331);
        service.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrow, player, "world", 1.5, 64.0, -2.5, 2, 10,
                List.of(), List.of(e1, e2), 1_700_000_100_000L));
        UUID deathId = onlyRow(player).deathId();

        assertTrue(DeathRecordStateMachine.canMergeItems(
                java.util.Optional.of(deathId), java.util.Optional.of(deathId)));
        assertFalse(DeathRecordStateMachine.canMergeItems(
                java.util.Optional.of(deathId), java.util.Optional.empty()));
        assertFalse(DeathRecordStateMachine.canMergeItems(
                java.util.Optional.of(deathId), java.util.Optional.of(uuid(999))));

        service.handleItemMerged(deathId, e1);
        MapDatabase.DeathRecordRow afterMerge = service.findRow(deathId).orElseThrow();
        assertEquals(1, afterMerge.remainingStacks());
        assertEquals(10, afterMerge.remainingItems());

        // ホッパー部分吸引: 5個中3個移動しても追跡継続。
        service.reconcileHopperPickup(deathId, e2, 5, 2);
        MapDatabase.DeathRecordRow partial = service.findRow(deathId).orElseThrow();
        assertEquals("DROPPED_ON_GROUND", partial.state());
        assertEquals(7, partial.remainingItems());
        assertEquals(1, partial.remainingStacks());
        // 残り完全吸引で喪失確定（個数は既に引かれた分を二重に引かない）。
        service.reconcileHopperPickup(deathId, e2, 2, 0);
        MapDatabase.DeathRecordRow lost = service.findRow(deathId).orElseThrow();
        assertEquals("LOST", lost.state());
        assertEquals(1, lost.lostStacks());
    }

    @Test
    void manualRecoveryAndDespawnReading() {
        UUID player = uuid(8);
        UUID escrow = uuid(108);
        service.onDeathEscrowCreated(created(escrow, player, 2, 3));
        UUID deathId = onlyRow(player).deathId();
        assertFalse(service.markManuallyRecovered(uuid(777), deathId));
        assertTrue(service.markManuallyRecovered(player, deathId));
        assertEquals("RECOVERED", service.findRow(deathId).orElseThrow().state());
        assertFalse(service.markManuallyRecovered(player, deathId));

        assertEquals(6000, DeathTrackingService.computeDespawnRemaining(0));
        assertEquals(4766, DeathTrackingService.computeDespawnRemaining(1234));
        assertEquals(0, DeathTrackingService.computeDespawnRemaining(6000));
        assertEquals(0, DeathTrackingService.computeDespawnRemaining(9000));
        service.applyDespawnReading(deathId, null);
        MapDatabase.DeathRecordRow unloaded = service.findRow(deathId).orElseThrow();
        assertFalse(unloaded.chunkLoaded());
        service.applyDespawnReading(deathId, 1234);
        MapDatabase.DeathRecordRow loaded = service.findRow(deathId).orElseThrow();
        assertTrue(loaded.chunkLoaded());
        assertEquals(4766, loaded.despawnRemainingTicks());
    }

    @Test
    void restoreFromRowsRebuildsEscrowAndDroppedCounts() {
        UUID player = uuid(9);
        UUID escrowDeath = uuid(900);
        UUID escrow = uuid(901);
        UUID droppedDeath = uuid(910);
        MapDatabase.DeathRecordRow escrowRow = new MapDatabase.DeathRecordRow(
                escrowDeath, player, "world", 10.0, 64.0, 20.0, "fall", "ESCROW_HELD", escrow,
                1_700_000_900_000L, 3, 3, 9, 0, 0, "[]", 4321, false, 1_700_000_000_000L, 1_700_000_000_000L);
        MapDatabase.DeathRecordRow droppedRow = new MapDatabase.DeathRecordRow(
                droppedDeath, player, "world", -5.0, 70.0, 3.0, "lava", "DROPPED_ON_GROUND", null,
                null, 4, 2, 6, 2, 0, "[]", 5000, true, 1_700_000_500_000L, 1_700_000_500_000L);
        service.restoreFromRows(List.of(escrowRow, droppedRow));

        assertEquals(2, service.listDeaths(player).size());
        MapDatabase.DeathRecordRow urgent = service.findMostUrgentActiveDeath(player).orElseThrow();
        assertEquals(droppedDeath, urgent.deathId());
        assertEquals(2, urgent.remainingStacks());
        assertEquals(2, urgent.recoveredStacks());

        // 復元エスクローのドロップで DROPPED_ON_GROUND へ遷移する。
        service.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrow, player, "world", 10.0, 64.0, 20.0, 1, 3,
                List.of(), List.of(uuid(920)), 1_700_001_000_000L));
        MapDatabase.DeathRecordRow afterDrop = service.findRow(escrowDeath).orElseThrow();
        assertEquals("DROPPED_ON_GROUND", afterDrop.state());
        assertEquals(1, afterDrop.remainingStacks());
        assertEquals(2, afterDrop.recoveredStacks());
    }

    // ---------------------------------------------------------------- patrol regression

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                DeathTrackingServiceTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> {
                        store.put((NamespacedKey) args[0], args[2]);
                        yield null;
                    }
                    case "get" -> store.get((NamespacedKey) args[0]);
                    case "has" -> store.containsKey((NamespacedKey) args[0]);
                    case "remove" -> store.remove((NamespacedKey) args[0]);
                    case "getKeys" -> java.util.Set.copyOf(store.keySet());
                    case "toString" -> "FakePdc" + store;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Item fakeItem(UUID entityId, UUID deathId) {
        Map<NamespacedKey, Object> store = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(store);
        if (deathId != null) {
            store.put(NamespacedKey.fromString("fugu:death_record_id"), deathId.toString());
        }
        return (Item) Proxy.newProxyInstance(DeathTrackingServiceTest.class.getClassLoader(),
                new Class<?>[] {Item.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> entityId;
                    case "getPersistentDataContainer" -> pdc;
                    case "getItemStack" -> null;
                    case "toString" -> "FakeItem(" + entityId + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    @Test
    void mergeGuardCancelsDifferentAndOneSidedButNotPlainOrSameDeath() {
        UUID deathA = uuid(410);
        UUID deathB = uuid(411);
        // 異 death_id 同士はキャンセル。
        var diff = new ItemMergeEvent(fakeItem(uuid(420), deathA), fakeItem(uuid(421), deathB));
        service.onItemMergeGuard(diff);
        assertTrue(diff.isCancelled());
        // 片側のみ追跡中もキャンセル。
        var oneSided = new ItemMergeEvent(fakeItem(uuid(422), deathA), fakeItem(uuid(423), null));
        service.onItemMergeGuard(oneSided);
        assertTrue(oneSided.isCancelled());
        // 通常アイテム同士はキャンセルしない。
        var plain = new ItemMergeEvent(fakeItem(uuid(424), null), fakeItem(uuid(425), null));
        service.onItemMergeGuard(plain);
        assertFalse(plain.isCancelled());
        // 同一 death_id 同士は許可。
        var same = new ItemMergeEvent(fakeItem(uuid(426), deathA), fakeItem(uuid(427), deathA));
        service.onItemMergeGuard(same);
        assertFalse(same.isCancelled());
    }

    @Test
    void mergeConfirmedCountsOnlySameDeath() {
        UUID player = uuid(430);
        UUID escrow = uuid(431);
        service.onDeathEscrowCreated(created(escrow, player, 2, 6));
        UUID e1 = uuid(432);
        UUID e2 = uuid(433);
        service.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrow, player, "world", 1.5, 64.0, -2.5, 2, 6,
                List.of(), List.of(e1, e2), 1_700_000_100_000L));
        UUID deathId = onlyRow(player).deathId();
        var event = new ItemMergeEvent(fakeItem(e1, deathId), fakeItem(e2, deathId));
        service.onItemMergeConfirmed(event);
        MapDatabase.DeathRecordRow row = service.findRow(deathId).orElseThrow();
        assertEquals(1, row.remainingStacks());
        assertEquals(6, row.remainingItems());
        assertEquals(java.util.Set.of(e2), service.trackedEntityIdsOf(deathId));
    }

    private static DeathLifecycleSpi.DeathEscrowCreatedEvent createdAt(UUID escrowId, UUID player,
            long diedAtMs) {
        return new DeathLifecycleSpi.DeathEscrowCreatedEvent(escrowId, player, "world",
                1.0, 64.0, 1.0, "fall", diedAtMs, diedAtMs + 600_000L, 1, 1, List.of());
    }

    @Test
    void evictionBeyondFiftyDeletesOldestFromMemoryAndDatabase(@TempDir Path tempDir) {
        MapDatabase db = new MapDatabase(tempDir.resolve("evict.db"));
        try {
            DeathTrackingService svc = new DeathTrackingService(null, db);
            svc.start();
            UUID player = uuid(440);
            for (int i = 0; i < 50; i++) {
                svc.onDeathEscrowCreated(createdAt(uuid(1000 + i), player, 1_000_000L + i * 1000L));
            }
            final UUID firstDeathId = svc.listDeaths(player).stream()
                    .min(java.util.Comparator.comparingLong(MapDatabase.DeathRecordRow::diedAtMs))
                    .orElseThrow().deathId();
            assertEquals(50, svc.listDeaths(player).size());
            // 51件目で最古が退避される。
            svc.onDeathEscrowCreated(createdAt(uuid(2000), player, 1_000_000L + 50 * 1000L));
            assertEquals(50, svc.listDeaths(player).size());
            assertTrue(svc.findRow(firstDeathId).isEmpty());
            assertTrue(db.loadAllDeathRecords().stream()
                    .noneMatch(r -> r.deathId().equals(firstDeathId)));
            assertEquals(50, db.loadAllDeathRecords().size());
        } finally {
            db.close();
        }
    }

    @Test
    void restoredFiftyActiveProtectsAgainstEmptyDeathAndRediscoveryIsIdempotent() {
        UUID player = uuid(450);
        List<MapDatabase.DeathRecordRow> rows = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            long diedAt = 2_000_000L + i * 1000L;
            rows.add(new MapDatabase.DeathRecordRow(uuid(3000 + i), player, "world",
                    0.0, 64.0, 0.0, "fall", "DROPPED_ON_GROUND", null, null,
                    1, 1, 2, 0, 0, "[]", 6000, true, diedAt, diedAt));
        }
        service.restoreFromRows(rows);
        assertEquals(50, service.listDeaths(player).size());

        UUID anyActive = rows.get(0).deathId();
        UUID entity = uuid(3500);
        service.handleItemSpawned(anyActive, entity);
        service.handleItemSpawned(anyActive, entity);
        assertEquals(java.util.Set.of(entity), service.trackedEntityIdsOf(anyActive));

        // 空ドロップ死亡は50件アクティブ保護によりスキップされる。
        service.onPlayerDeath(deathEvent(player, new ArrayList<>()));
        assertEquals(50, service.listDeaths(player).size());
        assertTrue(service.listDeaths(player).stream()
                .noneMatch(r -> r.state().equals("EMPTY_DEATH")));

        // 再発見実体の拾得は1回だけ計数される（重複イベントでも二重化しない）。
        service.handleEntityPickup(anyActive, entity, player, 2, 0);
        MapDatabase.DeathRecordRow recovered = service.findRow(anyActive).orElseThrow();
        assertEquals("RECOVERED", recovered.state());
        assertEquals(1, recovered.recoveredStacks());
        service.handleEntityPickup(anyActive, entity, player, 2, 0);
        assertEquals(1, service.findRow(anyActive).orElseThrow().recoveredStacks());
    }

    @Test
    void pickupThenRemoveOfSameEntityDoesNotDoubleDecrement() {
        UUID owner = uuid(470);
        UUID escrow = uuid(471);
        service.onDeathEscrowCreated(created(escrow, owner, 2, 4));
        UUID e1 = uuid(472);
        UUID e2 = uuid(473);
        service.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                escrow, owner, "world", 1.5, 64.0, -2.5, 2, 4,
                List.of(), List.of(e1, e2), 1_700_000_100_000L));
        UUID deathId = onlyRow(owner).deathId();

        // PDC刻印済み実体への全拾得（本人）。
        service.onEntityPickupItem(new org.bukkit.event.entity.EntityPickupItemEvent(
                fakePlayer(owner, "world", 0.0, 64.0, 0.0), fakeItem(e1, deathId), 0));
        MapDatabase.DeathRecordRow afterPickup = service.findRow(deathId).orElseThrow();
        assertEquals(1, afterPickup.remainingStacks());
        assertEquals(1, afterPickup.recoveredStacks());

        // 続く除去イベントでも二重減算されない。
        service.onEntityRemove(new org.bukkit.event.entity.EntityRemoveEvent(
                fakeItem(e1, deathId), org.bukkit.event.entity.EntityRemoveEvent.Cause.DISCARD));
        MapDatabase.DeathRecordRow afterRemove = service.findRow(deathId).orElseThrow();
        assertEquals(1, afterRemove.remainingStacks());
        assertEquals(1, afterRemove.recoveredStacks());
        assertEquals("DROPPED_ON_GROUND", afterRemove.state());
    }

    @Test
    void manualRecoveryIsTerminalAndFreesProtectionSlot() {
        UUID player = uuid(480);
        List<MapDatabase.DeathRecordRow> rows = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            long diedAt = 3_000_000L + i * 1000L;
            rows.add(new MapDatabase.DeathRecordRow(uuid(4000 + i), player, "world",
                    0.0, 64.0, 0.0, "fall", "DROPPED_ON_GROUND", null, null,
                    1, 1, 2, 0, 0, "[]", 6000, true, diedAt, diedAt));
        }
        service.restoreFromRows(rows);
        UUID recoveredId = rows.get(0).deathId();
        assertTrue(service.markManuallyRecovered(player, recoveredId));
        assertEquals("RECOVERED", service.findRow(recoveredId).orElseThrow().state());

        UUID lateEntity = uuid(4900);
        service.handleEntityRemoved(recoveredId, lateEntity,
                DeathRecordStateMachine.RemoveCause.DESPAWN);
        service.handleEntityPickup(recoveredId, lateEntity, player, 1, 0);
        service.handleItemSpawned(recoveredId, lateEntity);
        MapDatabase.DeathRecordRow stillRecovered = service.findRow(recoveredId).orElseThrow();
        assertEquals("RECOVERED", stillRecovered.state());
        assertEquals(1, stillRecovered.recoveredStacks());
        assertTrue(service.trackedEntityIdsOf(recoveredId).isEmpty());

        // 空きスロットへ新規 EMPTY_DEATH が保護枠を侵害せず処理される（49アクティブ保持）。
        service.onPlayerDeath(deathEvent(player, new ArrayList<>()));
        var after = service.listDeaths(player);
        assertEquals(50, after.size());
        assertEquals(1, after.stream().filter(r -> r.state().equals("EMPTY_DEATH")).count());
        assertTrue(after.stream().noneMatch(r -> r.deathId().equals(recoveredId)));
        for (int i = 1; i < 50; i++) {
            UUID keptId = rows.get(i).deathId();
            assertTrue(after.stream().anyMatch(r -> r.deathId().equals(keptId)),
                    "active record evicted: " + keptId);
        }
    }

    @Test
    void escrowResolvedFalseResolvesToLostInMemoryAndDb(@TempDir Path tempDir) {
        MapDatabase db = new MapDatabase(tempDir.resolve("resolved-false.db"));
        try {
            DeathTrackingService svc = new DeathTrackingService(null, db);
            svc.start();
            UUID player = uuid(500);
            UUID escrow = uuid(501);
            svc.onDeathEscrowCreated(createdAt(escrow, player, 500_000L));
            UUID deathId = svc.listDeaths(player).get(0).deathId();
            svc.onDeathEscrowResolved(new DeathLifecycleSpi.DeathEscrowResolvedEvent(
                    escrow, player, false, 501_000L));
            MapDatabase.DeathRecordRow memory = svc.findRow(deathId).orElseThrow();
            assertEquals("LOST", memory.state());
            assertEquals(1, memory.lostStacks());
            assertEquals(0, memory.remainingStacks());
            MapDatabase.DeathRecordRow persisted = db.loadAllDeathRecords().stream()
                    .filter(r -> r.deathId().equals(deathId)).findFirst().orElseThrow();
            assertEquals("LOST", persisted.state());
            assertEquals(1, persisted.lostStacks());
        } finally {
            db.close();
        }
    }

    @Test
    void despawnUsesShortestRemainingAndFlushesOnlyDirty(@TempDir Path tempDir) {
        assertEquals(4000, DeathTrackingService.maxTicksLived(List.of(1000, 4000, 2500)));
        assertEquals(2000, DeathTrackingService.computeDespawnRemaining(
                DeathTrackingService.maxTicksLived(List.of(1000, 4000))));
        assertEquals(null, DeathTrackingService.maxTicksLived(List.of()));

        MapDatabase db = new MapDatabase(tempDir.resolve("despawn.db"));
        try {
            DeathTrackingService svc = new DeathTrackingService(null, db);
            AtomicLong clock = new AtomicLong(100_000L);
            svc.setNowSupplier(clock::get);
            svc.start();
            UUID player = uuid(460);
            UUID escrow = uuid(461);
            svc.onDeathEscrowCreated(createdAt(escrow, player, 100_000L));
            svc.onDeathEscrowDropped(new DeathLifecycleSpi.DeathEscrowDroppedEvent(
                    escrow, player, "world", 1.0, 64.0, 1.0, 1, 3,
                    List.of(), List.of(uuid(462)), 100_000L));
            UUID deathId = svc.listDeaths(player).get(0).deathId();

            svc.applyDespawnReading(deathId, 1000);
            svc.flushDespawnBatch();
            MapDatabase.DeathRecordRow afterFirst = db.loadAllDeathRecords().stream()
                    .filter(r -> r.deathId().equals(deathId)).findFirst().orElseThrow();
            assertEquals(5000, afterFirst.despawnRemainingTicks());
            assertEquals(100_000L, afterFirst.updatedAtMs());

            // 変化なしのバッチは dirty が無いため DB を更新しない。
            clock.set(200_000L);
            svc.flushDespawnBatch();
            MapDatabase.DeathRecordRow afterSecond = db.loadAllDeathRecords().stream()
                    .filter(r -> r.deathId().equals(deathId)).findFirst().orElseThrow();
            assertEquals(100_000L, afterSecond.updatedAtMs());

            svc.applyDespawnReading(deathId, 4000);
            svc.flushDespawnBatch();
            MapDatabase.DeathRecordRow afterThird = db.loadAllDeathRecords().stream()
                    .filter(r -> r.deathId().equals(deathId)).findFirst().orElseThrow();
            assertEquals(2000, afterThird.despawnRemainingTicks());
            assertEquals(200_000L, afterThird.updatedAtMs());
        } finally {
            db.close();
        }
    }
}
