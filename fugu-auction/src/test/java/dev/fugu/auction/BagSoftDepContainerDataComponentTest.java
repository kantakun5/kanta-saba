package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.datacomponent.DataComponentType;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/**
 * B-251 patrol follow-up: {@link BagSoftDep#containerHasContents} now also probes Paper
 * DataComponents ({@code CONTAINER} / {@code BUNDLE_CONTENTS}), mirroring fugu-trade.
 *
 * <p>Headless unit tests cannot initialise {@code DataComponentTypes} (its class init needs a
 * server {@code RegistryAccess}; there is no MockBukkit in this repo), so the positive
 * data-component path is pinned by code parity with fugu-trade and these tests pin the
 * required fallback instead: data access failure must degrade to the legacy
 * {@code BundleMeta} / {@code BlockStateMeta} result without propagating, and plain stacks
 * stay allowed. On a live server the registry exists and the probes run normally.
 */
class BagSoftDepContainerDataComponentTest {

    private static final String CONTAINER_REJECT = "中身のあるシュルカー/バンドルは出品できません";

    @Test
    void legacyBundleMetaDetectionSurvivesDataComponentFailure() {
        // BundleMeta with items is still a reject even though data probes fail headless.
        ItemStack fullBundle =
                stackWithThrowingData(Material.BUNDLE, bundleMeta(true));
        assertTrue(BagSoftDep.containerHasContents(fullBundle));
        assertEquals(CONTAINER_REJECT, BagSoftDep.rejectReason(fullBundle));

        // Empty legacy bundle stays allowed.
        ItemStack emptyBundle =
                stackWithThrowingData(Material.BUNDLE, bundleMeta(false));
        assertFalse(BagSoftDep.containerHasContents(emptyBundle));
        assertNull(BagSoftDep.rejectReason(emptyBundle));
    }

    @Test
    void dataAccessFailureOnPlainStacksFallsBackToAllowed() {
        // hasData/getData throwing must not propagate out of the probe.
        assertFalse(BagSoftDep.containerHasContents(
                stackWithThrowingData(Material.DIAMOND, plainMeta())));
        assertNull(BagSoftDep.rejectReason(
                stackWithThrowingData(Material.DIAMOND, plainMeta())));
        assertFalse(BagSoftDep.containerHasContents(
                stackWithThrowingData(Material.DIAMOND, null)));
        assertNull(BagSoftDep.rejectReason(
                stackWithThrowingData(Material.DIAMOND, null)));

        // Stacks without any hasData override (craft delegate absent) behave the same.
        assertFalse(BagSoftDep.containerHasContents(plainStack(Material.DIAMOND, plainMeta())));
        assertFalse(BagSoftDep.containerHasContents(plainStack(Material.DIAMOND, null)));
        assertNull(BagSoftDep.rejectReason(plainStack(Material.DIAMOND, plainMeta())));

        assertFalse(BagSoftDep.containerHasContents(null));
        assertNull(BagSoftDep.rejectReason(null));
        assertFalse(BagSoftDep.containerHasContents(
                stackWithThrowingData(Material.AIR, bundleMeta(true))));
    }

    // ---------- fakes ----------

    private static ItemMeta plainMeta() {
        return metaProxy(ItemMeta.class, false);
    }

    private static BundleMeta bundleMeta(boolean hasItems) {
        return metaProxy(BundleMeta.class, hasItems);
    }

    private static <T extends ItemMeta> T metaProxy(Class<T> iface, boolean bundleHasItems) {
        PersistentDataContainer emptyPdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "isEmpty" -> true;
                                            case "has" -> false;
                                            case "getKeys" -> Set.of();
                                            default -> throw new UnsupportedOperationException(method.getName());
                                        });
        return iface.cast(
                Proxy.newProxyInstance(
                        iface.getClassLoader(),
                        new Class<?>[] {iface},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> emptyPdc;
                                    case "getEnchants" -> Map.of();
                                    case "hasItems" -> bundleHasItems;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> throw new UnsupportedOperationException(method.getName());
                                }));
    }

    private static ItemStack plainStack(Material type, ItemMeta meta) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return 1;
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
        };
    }

    private static ItemStack stackWithThrowingData(Material type, ItemMeta meta) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return 1;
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
            public boolean hasData(DataComponentType componentType) {
                throw new RuntimeException("no craft delegate in test double");
            }

            @Override
            public <T> T getData(DataComponentType.Valued<T> componentType) {
                throw new RuntimeException("no craft delegate in test double");
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }
}
