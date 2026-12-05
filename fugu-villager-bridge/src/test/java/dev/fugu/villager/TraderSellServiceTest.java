package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Map;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

class TraderSellServiceTest {
    @Test
    void isPlainMetaRejectsBundleMetaEvenWhenNonEmpty() {
        assertTrue(TraderSellService.isPlainMeta(null));
        assertTrue(TraderSellService.isPlainMeta(plainMeta()));
        assertFalse(TraderSellService.isPlainMeta(bundleMeta(true)));
        assertFalse(TraderSellService.isPlainMeta(bundleMeta(false)));
    }

    @Test
    void isPlainMetaRejectsChargedCrossbowOnly() {
        assertFalse(TraderSellService.isPlainMeta(crossbowMeta(true)));
        assertTrue(TraderSellService.isPlainMeta(crossbowMeta(false)));
    }

    private static ItemMeta plainMeta() {
        return metaProxy(ItemMeta.class, false, false);
    }

    private static BundleMeta bundleMeta(boolean hasItems) {
        return metaProxy(BundleMeta.class, hasItems, false);
    }

    private static CrossbowMeta crossbowMeta(boolean charged) {
        return metaProxy(CrossbowMeta.class, false, charged);
    }

    private static <T extends ItemMeta> T metaProxy(
            Class<T> iface, boolean bundleHasItems, boolean crossbowCharged) {
        PersistentDataContainer emptyPdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("isEmpty".equals(method.getName())) {
                                        return true;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        return iface.cast(
                Proxy.newProxyInstance(
                        iface.getClassLoader(),
                        new Class<?>[] {iface},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "hasDisplayName", "hasLore" -> false;
                                case "getEnchants" -> Map.of();
                                case "getPersistentDataContainer" -> emptyPdc;
                                case "hasItems" -> bundleHasItems;
                                case "hasChargedProjectiles" -> crossbowCharged;
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        }));
    }
}
