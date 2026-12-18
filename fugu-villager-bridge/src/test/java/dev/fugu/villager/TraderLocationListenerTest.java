package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderLocationListenerTest {
    private static final NamespacedKey TRADER_ID_KEY =
            NamespacedKey.fromString("fuguvillagerbridge:trader_id");
    private static final NamespacedKey RESTOCK_DAY_KEY =
            NamespacedKey.fromString("fuguvillagerbridge:trader_restock_day");

    @TempDir Path temp;

    @Test
    void keepsLocationOnUnloadAndRemovesMatchingUuidOnDeathOrPluginRemoval() {
        TraderKeys keys = new TraderKeys(TRADER_ID_KEY, RESTOCK_DAY_KEY);
        TraderLocationStore store = new TraderLocationStore(temp.resolve("trader-locations.yml"));
        TraderLocationListener listener = new TraderLocationListener(keys, store);

        UUID weaponsUuid = UUID.randomUUID();
        UUID armorUuid = UUID.randomUUID();
        store.upsert("weapons", "world", 10.0, 64.0, 20.0, weaponsUuid, 1_000L);
        store.upsert("armor", "world", 30.0, 65.0, 40.0, armorUuid, 1_000L);

        Villager weaponsVillager = fakeEntity(Villager.class, weaponsUuid, "weapons");
        Villager armorVillager = fakeEntity(Villager.class, armorUuid, "armor");

        // Unload must preserve cached location for offline chunk visibility
        listener.onEntityRemove(new EntityRemoveEvent(weaponsVillager, EntityRemoveEvent.Cause.UNLOAD));
        assertTrue(store.get("weapons").isPresent());
        assertTrue(store.get("armor").isPresent());

        // Death removes only the matching UUID entry
        listener.onEntityRemove(new EntityRemoveEvent(weaponsVillager, EntityRemoveEvent.Cause.DEATH));
        assertTrue(store.get("weapons").isEmpty());
        assertTrue(store.get("armor").isPresent());

        // Plugin removal removes only the matching UUID entry
        listener.onEntityRemove(new EntityRemoveEvent(armorVillager, EntityRemoveEvent.Cause.PLUGIN));
        assertTrue(store.get("armor").isEmpty());
    }

    @Test
    void ignoresOldDuplicateVillagerWhenStorePointsToNewUuidAndIgnoresNonTraders() {
        TraderKeys keys = new TraderKeys(TRADER_ID_KEY, RESTOCK_DAY_KEY);
        TraderLocationStore store = new TraderLocationStore(temp.resolve("trader-locations.yml"));
        TraderLocationListener listener = new TraderLocationListener(keys, store);

        UUID activeUuid = UUID.randomUUID();
        UUID oldDuplicateUuid = UUID.randomUUID();
        UUID nonTraderUuid = UUID.randomUUID();
        store.upsert("weapons", "world", 10.0, 64.0, 20.0, activeUuid, 2_000L);
        store.upsert("food", "world", 50.0, 64.0, 60.0, nonTraderUuid, 2_000L);

        // Old duplicate with same traderId tag but different UUID dies -> must NOT delete active entry
        Villager oldDuplicate = fakeEntity(Villager.class, oldDuplicateUuid, "weapons");
        listener.onEntityRemove(new EntityRemoveEvent(oldDuplicate, EntityRemoveEvent.Cause.DEATH));
        assertTrue(store.get("weapons").isPresent());
        assertEquals(activeUuid, store.get("weapons").orElseThrow().entityUuid());

        // Non-Villager entity or untagged Villager must be ignored even if UUID matches
        Zombie zombie = fakeEntity(Zombie.class, nonTraderUuid, "food");
        listener.onEntityRemove(new EntityRemoveEvent(zombie, EntityRemoveEvent.Cause.DEATH));
        Villager untagged = fakeEntity(Villager.class, nonTraderUuid, null);
        listener.onEntityRemove(new EntityRemoveEvent(untagged, EntityRemoveEvent.Cause.PLUGIN));
        assertTrue(store.get("food").isPresent());
    }

    @Test
    void removeLookedAtHelperMatchesUuidAndOnlyFallsBackWhenStoredUuidIsNull() {
        TraderLocationStore store = new TraderLocationStore(temp.resolve("trader-locations.yml"));
        UUID activeUuid = UUID.randomUUID();
        UUID oldDuplicateUuid = UUID.randomUUID();
        store.upsert("weapons", "world", 10.0, 64.0, 20.0, activeUuid, 1_000L);

        // Removing old duplicate must NOT delete active trader entry for same traderId
        TraderSpawnService.removeTraderLocationForRemovedEntity(store, "weapons", oldDuplicateUuid);
        assertTrue(store.get("weapons").isPresent());
        assertEquals(activeUuid, store.get("weapons").orElseThrow().entityUuid());

        // Removing the active trader deletes it by UUID
        TraderSpawnService.removeTraderLocationForRemovedEntity(store, "weapons", activeUuid);
        assertFalse(store.get("weapons").isPresent());

        // Legacy entry with entityUuid == null falls back to traderId removal
        store.upsert("armor", "world", 12.0, 64.0, 22.0, null, 1_500L);
        TraderSpawnService.removeTraderLocationForRemovedEntity(store, "armor", oldDuplicateUuid);
        assertFalse(store.get("armor").isPresent());
    }

    @Test
    void locationCacheGateFailsClosedWhenAuthorityStoreAbsent() {
        // Gate-3 P2 (design §5.1): authorityStore == null must never update the coordinate
        // cache through either recording path; only an active registry match qualifies.
        UUID npcUuid = UUID.randomUUID();
        assertFalse(TraderLocationListener.isAuthorityMatch(null, "weapons", npcUuid));
        assertFalse(TraderSpawnService.shouldRecordLocation(null, "weapons", npcUuid));

        try (EquipmentOrderStore store =
                new EquipmentOrderStore(temp.resolve("authority-gate.db"))) {
            long now = System.currentTimeMillis();
            store.upsertNpcRegistry(
                    new EquipmentOrderStore.NpcRegistryRow(
                            "weapons", npcUuid.toString(), "world", 1.0, 64.0, 2.0, 1L, true, "spawn", now));
            TraderAuthorityStore authority =
                    new TraderAuthorityStore(
                            store, () -> null, () -> null, java.util.logging.Logger.getLogger("test"));
            assertTrue(TraderLocationListener.isAuthorityMatch(authority, "weapons", npcUuid));
            assertTrue(TraderSpawnService.shouldRecordLocation(authority, "weapons", npcUuid));
            assertFalse(
                    TraderLocationListener.isAuthorityMatch(
                            authority, "weapons", UUID.randomUUID()));
            assertFalse(
                    TraderSpawnService.shouldRecordLocation(
                            authority, "armor", npcUuid));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Entity> T fakeEntity(
            Class<T> type, UUID uuid, String traderId) {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        if (traderId != null) {
            pdcMap.put(TRADER_ID_KEY, traderId);
        }
        PersistentDataContainer pdc = pdcProxy(pdcMap);
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "getUniqueId" -> uuid;
                                case "getPersistentDataContainer" -> pdc;
                                case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "toString" -> type.getSimpleName() + "[" + uuid + "]";
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        });
    }

    private static PersistentDataContainer pdcProxy(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("Type mismatch");
                                }
                                return val;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return switch (name) {
                                case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "toString" -> "FakePdc" + store;
                                default -> throw new UnsupportedOperationException(name);
                            };
                        });
    }
}
