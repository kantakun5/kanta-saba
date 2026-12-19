package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/**
 * B-251 Lane G: boss residue ({@code fugu_bosslife:*}) must survive the Curse of Vanishing
 * wipe-all / strip handling in {@link VanishingCurseListener}, while every non-residue item
 * keeps the exact pre-existing vanishing behaviour (wipe chance, strip targets, cursed
 * judgement).
 *
 * <p>Offline unit tests have no Paper registry ({@code Enchantment} / {@code Material#isAir()}
 * initialisation fails with "No RegistryAccess implementation found"), so — following the
 * B-251 DeathKeep lane precedent — the production generic cores that {@code processDeath}'s
 * wipe branch and {@code stripItemList} actually delegate to are driven with fake drops, the
 * namespace scan is driven through a proxy {@code PersistentDataContainerView}, and
 * {@code isBossResidue(ItemStack)} itself is driven through anonymous-subclass fake stacks
 * (its air check is an offline-safe enum compare).
 */
final class B251VanishingBossResidueTest {

    @Test
    void bossResidueNamespaceIsFixedAndMatchesAnyKeyInNamespace() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        String ns = BossResidueCatalog.PDC_NAMESPACE + ":";
        assertTrue(VanishingCurseListener.isBossResidue(stackWithKey(ns + BossResidueCatalog.PDC_RESIDUE_ID)));
        assertTrue(VanishingCurseListener.isBossResidue(stackWithKey(ns + BossResidueCatalog.PDC_REFINED_ID)));
        assertTrue(VanishingCurseListener.isBossResidue(stackWithKey(ns + BossResidueCatalog.PDC_BOSS_ONLY)));
        assertTrue(VanishingCurseListener.isBossResidue(stackWithKey(ns + BossResidueCatalog.PDC_BOSS_ID)));
        assertTrue(VanishingCurseListener.isBossResidue(stackWithKey(ns + BossResidueCatalog.PDC_TIER)));
        // Namespace-wide check: even a future/unknown key in the namespace counts.
        assertTrue(VanishingCurseListener.isBossResidue(stackWithKey("fugu_bosslife:future_processed_id")));
        // Value type does not matter, and one bosslife key among others still matches.
        assertTrue(VanishingCurseListener.isBossResidue(stackWithEntry("fugu_bosslife:residue_id", 42)));
        Map<NamespacedKey, Object> mixed = new LinkedHashMap<>();
        mixed.put(key("fugu:enchant_true_sharpness"), 5);
        mixed.put(key("fugu_bosslife:boss_only"), (byte) 1);
        assertTrue(VanishingCurseListener.isBossResidue(fakeStack(Material.BONE, mixed)));
    }

    @Test
    void neighbourNamespacesNoPdcAirAndNullAreNotBossResidue() {
        assertFalse(VanishingCurseListener.isBossResidue(null));
        assertFalse(VanishingCurseListener.isBossResidue(fakeStack(Material.DIAMOND, null)));
        assertFalse(VanishingCurseListener.isBossResidue(fakeStack(Material.DIAMOND, Map.of())));
        assertFalse(VanishingCurseListener.isBossResidue(stackWithKey("fugu_bosslife_extra:residue_id")));
        assertFalse(VanishingCurseListener.isBossResidue(stackWithKey("fugu_bosslife_other:residue_id")));
        assertFalse(VanishingCurseListener.isBossResidue(stackWithKey("fugu:residue_id")));
        assertFalse(VanishingCurseListener.isBossResidue(stackWithKey("minecraft:residue_id")));
        // Air (all three air materials) is never residue, even with a bosslife PDC key.
        Map<NamespacedKey, Object> residuePdc =
                Map.of(key("fugu_bosslife:residue_id"), "nikillum_blade_residue");
        assertFalse(VanishingCurseListener.isBossResidue(fakeStack(Material.AIR, residuePdc)));
        assertFalse(VanishingCurseListener.isBossResidue(fakeStack(Material.CAVE_AIR, residuePdc)));
        assertFalse(VanishingCurseListener.isBossResidue(fakeStack(Material.VOID_AIR, residuePdc)));
    }

    @Test
    void hasBossResidueNamespaceScansGetKeysOnly() {
        assertTrue(
                VanishingCurseListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu_bosslife:refined_id"), "nikillum_refined"))));
        assertFalse(
                VanishingCurseListener.hasBossResidueNamespace(
                        pdcView(Map.of(key("fugu_bosslife_extra:residue_id"), "x"))));
        assertFalse(VanishingCurseListener.hasBossResidueNamespace(pdcView(Map.of())));
        assertFalse(VanishingCurseListener.hasBossResidueNamespace(null));
    }

    private record FakeDrop(String id, boolean vanishing, boolean residue) {}

    @Test
    void shouldVanishCompositionKeepsCursedResidueOnly() {
        FakeDrop cursedResidue = new FakeDrop("cursed_residue", true, true);
        FakeDrop residue = new FakeDrop("residue", false, true);
        FakeDrop cursedNormal = new FakeDrop("cursed_sword", true, false);
        FakeDrop cursedNeighbourNamespace = new FakeDrop("fugu_bosslife_extra", true, false);
        FakeDrop plain = new FakeDrop("diamond", false, false);

        assertFalse(
                VanishingCurseListener.shouldVanish(cursedResidue, FakeDrop::vanishing, FakeDrop::residue));
        assertFalse(
                VanishingCurseListener.shouldVanish(residue, FakeDrop::vanishing, FakeDrop::residue));
        assertTrue(
                VanishingCurseListener.shouldVanish(cursedNormal, FakeDrop::vanishing, FakeDrop::residue));
        assertTrue(
                VanishingCurseListener.shouldVanish(
                        cursedNeighbourNamespace, FakeDrop::vanishing, FakeDrop::residue));
        assertFalse(
                VanishingCurseListener.shouldVanish(plain, FakeDrop::vanishing, FakeDrop::residue));
        assertFalse(
                VanishingCurseListener.shouldVanish(null, FakeDrop::vanishing, FakeDrop::residue));
        // Null stack short-circuits the production ItemStack judgement without touching Bukkit.
        assertFalse(VanishingCurseListener.shouldVanish((ItemStack) null));
        assertEquals(0, VanishingCurseListener.vanishingLevel(null));
    }

    @Test
    void stripCoreKeepsCursedResidueAndRemovesCursedNormalItems() {
        FakeDrop cursedResidue = new FakeDrop("cursed_residue", true, true);
        FakeDrop cursedNormal = new FakeDrop("cursed_sword", true, false);
        FakeDrop plain = new FakeDrop("diamond", false, false);
        FakeDrop cursedNeighbourNamespace = new FakeDrop("fugu_bosslife_extra", true, false);
        FakeDrop residue = new FakeDrop("residue", false, true);

        List<FakeDrop> items =
                new ArrayList<>(List.of(cursedResidue, cursedNormal, plain, cursedNeighbourNamespace, residue));
        List<FakeDrop> onStripped = new ArrayList<>();
        List<FakeDrop> onSurvivor = new ArrayList<>();
        VanishingCurseListener.stripVanishingFromList(
                items,
                item -> VanishingCurseListener.shouldVanish(item, FakeDrop::vanishing, FakeDrop::residue),
                onStripped::add,
                onSurvivor::add);

        // Cursed residue survives (its curse is ignored); cursed normal and
        // neighbour-namespace items are removed exactly as before.
        assertEquals(List.of(cursedResidue, plain, residue), items);
        assertEquals(List.of(cursedNormal, cursedNeighbourNamespace), onStripped);
        assertEquals(List.of(cursedResidue, plain, residue), onSurvivor);
        // Null list is a no-op (processDeath passes nullable death lists).
        VanishingCurseListener.<FakeDrop>stripVanishingFromList(
                null, item -> true, onStripped::add, onSurvivor::add);
    }

    @Test
    void wipeCoreRemovesEverythingExceptResiduePreservingOrder() {
        FakeDrop normal = new FakeDrop("diamond", false, false);
        FakeDrop cursedNormal = new FakeDrop("cursed_sword", true, false);
        FakeDrop cursedResidue = new FakeDrop("cursed_residue", true, true);
        FakeDrop residue = new FakeDrop("residue", false, true);
        FakeDrop cursedNeighbourNamespace = new FakeDrop("fugu_bosslife_extra", true, false);

        // Wipe-all: normal items disappear (cursed or not), residue remains — the
        // production wipe branch restores residue into the same drops/itemsToKeep list,
        // in original order, ready for downstream death handling.
        List<FakeDrop> drops =
                new ArrayList<>(List.of(normal, cursedResidue, cursedNormal, residue, cursedNeighbourNamespace));
        VanishingCurseListener.wipePreservingResidue(drops, FakeDrop::residue);
        assertEquals(List.of(cursedResidue, residue), drops);

        List<FakeDrop> itemsToKeep = new ArrayList<>(List.of(cursedNormal, residue));
        VanishingCurseListener.wipePreservingResidue(itemsToKeep, FakeDrop::residue);
        assertEquals(List.of(residue), itemsToKeep);

        // Null list is a no-op.
        VanishingCurseListener.wipePreservingResidue(null, FakeDrop::residue);
    }

    @Test
    void wipeChanceAndSoftCapAreUnchanged() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.vanishing_curse", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        assertEquals(2048, cfg.softCapKey("vanishing_curse"));
        assertEquals(0.0, cfg.vanishingInventoryWipeChance(0), 1e-9);
        assertEquals(0.5, cfg.vanishingInventoryWipeChance(1024), 1e-9);
        assertEquals(1.0, cfg.vanishingInventoryWipeChance(2048), 1e-9);
    }

    // ---------- fakes ----------

    private static NamespacedKey key(String namespaced) {
        return NamespacedKey.fromString(namespaced);
    }

    private static ItemStack stackWithKey(String namespacedKey) {
        return stackWithEntry(namespacedKey, "x");
    }

    private static ItemStack stackWithEntry(String namespacedKey, Object value) {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(key(namespacedKey), value);
        return fakeStack(Material.BONE, store);
    }

    private static ItemStack fakeStack(Material type, Map<NamespacedKey, Object> pdcStore) {
        ItemMeta meta = pdcStore == null ? null : fakeMeta(pdcStore);
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public ItemStack clone() {
                return this;
            }

            @Override
            public String toString() {
                return "fake-" + type + "-pdc=" + pdcStore;
            }
        };
    }

    private static ItemMeta fakeMeta(Map<NamespacedKey, Object> pdcStore) {
        PersistentDataContainer pdc = fakePdc(pdcStore);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getPersistentDataContainer".equals(name)) {
                                return pdc;
                            }
                            if ("getEnchants".equals(name)) {
                                return Map.of();
                            }
                            if ("hasEnchants".equals(name)) {
                                return false;
                            }
                            if ("equals".equals(name)) {
                                return proxy == (args == null ? null : args[0]);
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            if ("toString".equals(name)) {
                                return "fakeMeta";
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("get".equals(name) && args != null && args.length >= 1) {
                                return store.get(args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey(args[0]);
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            if ("equals".equals(name)) {
                                return proxy == (args == null ? null : args[0]);
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            if ("toString".equals(name)) {
                                return "fakePdc";
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("get".equals(name) && args != null && args.length >= 1) {
                                return store.get(args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey(args[0]);
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static Object defaultValue(Class<?> type) {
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
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type.isArray()) {
            return Array.newInstance(type.getComponentType(), 0);
        }
        return null;
    }
}
