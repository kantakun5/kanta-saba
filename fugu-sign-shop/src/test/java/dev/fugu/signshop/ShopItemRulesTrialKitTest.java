package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentProtectionPolicy;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/**
 * B-304 §3.5 layer 4: trial-kit items ({@code fugu:trial_kit_item}, direct or nested) must be
 * rejected on every sign-shop route (create / restock / GUI / Companion / buy-shop sell),
 * which all funnel through {@link ShopItemRules#rejectReason(ItemStack)} and
 * {@link ShopPurchaseService#rejectForMode(ItemStack, boolean)} (offline fallback included).
 */
class ShopItemRulesTrialKitTest {

    private static final String TRIAL_REJECT = "練習キット品は看板店で扱えません";
    private static final String CONTAINER_REJECT =
            "中身のあるコンテナ（シュルカー/バンドル等）は看板店で扱えません";
    private static final NamespacedKey TRIAL_KEY = NamespacedKey.fromString("fugu:trial_kit_item");

    @Test
    void trialKitKeyIsCanonicalConstant() {
        assertEquals("fugu:trial_kit_item", EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);
        assertEquals(TRIAL_KEY, ShopItemRules.TRIAL_KIT_KEY);
    }

    @Test
    void trialKitPdcJudgementIsTypeIndependent() {
        assertFalse(ShopItemRules.hasTrialKitItem((PersistentDataContainerView) null));
        assertFalse(ShopItemRules.hasTrialKitItem(pdcView(Map.of())));
        assertFalse(ShopItemRules.hasTrialKitItem(pdcView(
                Map.of(NamespacedKey.fromString("other:trial_kit_item"), (byte) 1))));
        assertFalse(ShopItemRules.hasTrialKitItem(pdcView(
                Map.of(NamespacedKey.fromString("fugu:trial_kit_item_extra"), (byte) 1))));
        assertFalse(ShopItemRules.hasTrialKitItem(pdcView(
                Map.of(NamespacedKey.fromString("fugu:bag_instance"), (byte) 1))));

        assertTrue(ShopItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, (byte) 1))));
        assertTrue(ShopItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, "yes"))));
        assertTrue(ShopItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, 7))));
        assertTrue(ShopItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, (byte) 0))));
    }

    @Test
    void directTrialKitRejectedOnItemAndBothTradeModes() {
        for (Object value : new Object[] {(byte) 1, "trial", 7}) {
            ItemStack stack = stackWithPdc(Material.WOODEN_PICKAXE, Map.of(TRIAL_KEY, value));
            assertTrue(ShopItemRules.hasTrialKitItem(stack), String.valueOf(value));
            assertEquals(TRIAL_REJECT, ShopItemRules.rejectReason(stack), String.valueOf(value));
            // Sell-shop and buy-shop (買取看板売却) both reject, via the offline fallback too.
            assertEquals(TRIAL_REJECT, ShopPurchaseService.rejectForMode(stack, true));
            assertEquals(TRIAL_REJECT, ShopPurchaseService.rejectForMode(stack, false));
        }
    }

    @Test
    void nestedTrialKitRejectedInBundleAndShulker() {
        ItemStack inner = stackWithPdc(Material.FISHING_ROD, Map.of(TRIAL_KEY, (byte) 1));

        ItemStack bundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        assertTrue(ShopItemRules.hasTrialKitItem(bundle));
        assertEquals(TRIAL_REJECT, ShopItemRules.rejectReason(bundle));
        assertEquals(TRIAL_REJECT, ShopPurchaseService.rejectForMode(bundle, false));

        ItemStack shulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {inner}), Material.SHULKER_BOX);
        assertTrue(ShopItemRules.hasTrialKitItem(shulker));
        assertEquals(TRIAL_REJECT, ShopItemRules.rejectReason(shulker));

        // Two levels deep: bundle nested in a shulker.
        ItemStack deepBundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        ItemStack deepShulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {deepBundle}), Material.SHULKER_BOX);
        assertTrue(ShopItemRules.hasTrialKitItem(deepShulker));
        assertEquals(TRIAL_REJECT, ShopItemRules.rejectReason(deepShulker));
    }

    @Test
    void pureOverloadsKeepLegacyCompatibility() {
        assertTrue(ShopItemRules.isProhibited(false, false, false, true));
        assertFalse(ShopItemRules.isProhibited(false, false, false));
        assertFalse(ShopItemRules.isProhibited(false, false));
        assertEquals(TRIAL_REJECT, ShopItemRules.rejectReason(false, false, false, true));
        assertEquals(TRIAL_REJECT, ShopItemRules.rejectReason(false, true, false, true));
        assertNull(ShopItemRules.rejectReason(false, false, false));
        assertNull(ShopItemRules.rejectReason(false, false));
        // Existing reasons are unchanged.
        assertEquals("バッグは看板店で扱えません", ShopItemRules.rejectReason(true, false));
        assertEquals("ボス残滓・加工品は看板店で扱えません", ShopItemRules.rejectReason(false, false, true));
        assertEquals(CONTAINER_REJECT, ShopItemRules.rejectReason(false, true));
    }

    @Test
    void plainAndEmptyContainersRemainAllowed() {
        ItemStack plain = stackWithPdc(Material.WOODEN_AXE, Map.of());
        assertFalse(ShopItemRules.hasTrialKitItem(plain));
        assertNull(ShopItemRules.rejectReason(plain));
        assertNull(ShopPurchaseService.rejectForMode(plain, true));
        assertNull(ShopPurchaseService.rejectForMode(plain, false));

        ItemStack emptyBundle = stackWithMeta(bundleMeta(List.of(), Map.of()), Material.BUNDLE);
        assertFalse(ShopItemRules.hasTrialKitItem(emptyBundle));
        assertNull(ShopItemRules.rejectReason(emptyBundle));

        ItemStack plainInner = stackWithPdc(Material.DIAMOND, Map.of());
        ItemStack plainBundle = stackWithMeta(bundleMeta(List.of(plainInner), Map.of()), Material.BUNDLE);
        assertFalse(ShopItemRules.hasTrialKitItem(plainBundle));
        assertEquals(CONTAINER_REJECT, ShopItemRules.rejectReason(plainBundle));

        assertFalse(ShopItemRules.hasTrialKitItem((ItemStack) null));
        assertNull(ShopItemRules.rejectReason((ItemStack) null));
        ItemStack air = stackWithMeta(metaWithPdc(pdcView(Map.of(TRIAL_KEY, (byte) 1))), Material.AIR);
        assertFalse(ShopItemRules.hasTrialKitItem(air));
        assertNull(ShopItemRules.rejectReason(air));
    }

    // ---------- fakes ----------

    private static PersistentDataContainer pdcView(Map<NamespacedKey, Object> store) {
        Map<NamespacedKey, Object> safe = store == null ? Map.of() : store;
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = safe.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 1) {
                                Object val = safe.get(args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(safe.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return safe.isEmpty();
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static ItemMeta metaWithPdc(PersistentDataContainerView pdc) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getEnchants" -> Map.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static BundleMeta bundleMeta(List<ItemStack> items, Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = pdcView(store);
        List<ItemStack> safeItems = items == null ? List.of() : items;
        return (BundleMeta)
                Proxy.newProxyInstance(
                        BundleMeta.class.getClassLoader(),
                        new Class<?>[] {BundleMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getItems" -> safeItems;
                                    case "hasItems" -> !safeItems.isEmpty();
                                    case "getEnchants" -> Map.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static BlockStateMeta blockStateMetaWithContents(ItemStack[] contents) {
        Inventory inventory =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getContents" -> contents;
                                            case "isEmpty" -> contents.length == 0;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        Container container =
                (Container)
                        Proxy.newProxyInstance(
                                Container.class.getClassLoader(),
                                new Class<?>[] {Container.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getInventory" -> inventory;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            default -> defaultReturn(method.getReturnType());
                                        });
        PersistentDataContainer pdc = pdcView(Map.of());
        return (BlockStateMeta)
                Proxy.newProxyInstance(
                        BlockStateMeta.class.getClassLoader(),
                        new Class<?>[] {BlockStateMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "hasBlockState" -> true;
                                    case "getBlockState" -> container;
                                    case "getEnchants" -> Map.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static ItemStack stackWithPdc(Material type, Map<NamespacedKey, Object> store) {
        return stackWithMeta(metaWithPdc(pdcView(store)), type);
    }

    private static ItemStack stackWithMeta(ItemMeta meta, Material type) {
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
            public void setAmount(int amount) {}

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
