package dev.fugu.trade;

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
 * B-304 §3.5 layer 2: trial-kit items ({@code fugu:trial_kit_item}, type-independent presence,
 * direct or nested) must be rejected from player trades via {@link BagSoftDep#rejectReason}
 * (the delegate {@code TradeService.tryPlace} uses) and {@link TradeItemRules}.
 */
class TradeTrialKitProtectionTest {

    private static final String TRIAL_REJECT = "練習キット品はトレードできません";
    private static final NamespacedKey TRIAL_KEY = NamespacedKey.fromString("fugu:trial_kit_item");

    @Test
    void trialKitKeyIsCanonicalConstant() {
        assertEquals("fugu:trial_kit_item", EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);
        assertEquals(TRIAL_KEY, TradeItemRules.TRIAL_KIT_KEY);
    }

    @Test
    void trialKitPdcJudgementIsTypeIndependent() {
        assertFalse(TradeItemRules.hasTrialKitItem((PersistentDataContainerView) null));
        assertFalse(TradeItemRules.hasTrialKitItem(pdcView(Map.of())));
        assertFalse(TradeItemRules.hasTrialKitItem(
                pdcView(Map.of(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1))));
        assertFalse(TradeItemRules.hasTrialKitItem(
                pdcView(Map.of(NamespacedKey.fromString("other:trial_kit_item"), (byte) 1))));
        assertFalse(TradeItemRules.hasTrialKitItem(
                pdcView(Map.of(NamespacedKey.fromString("fugu:trial_kit_item_extra"), (byte) 1))));

        // Canonical BYTE 1, plus STRING / INTEGER values: presence alone protects.
        assertTrue(TradeItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, (byte) 1))));
        assertTrue(TradeItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, "yes"))));
        assertTrue(TradeItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, 7))));
        assertTrue(TradeItemRules.hasTrialKitItem(pdcView(Map.of(TRIAL_KEY, (byte) 0))));
    }

    @Test
    void trialKitRejectReasonOverloadAndLegacyCompatibility() {
        assertTrue(TradeItemRules.rejectOffer(false, false, false, false, false, true));
        assertEquals(TRIAL_REJECT, TradeItemRules.rejectReason(false, false, false, false, false, true));
        assertEquals(TRIAL_REJECT, TradeItemRules.rejectReason(true, true, true, true, false, true));

        // Legacy overloads delegate with trialKitItem=false: plain items stay allowed.
        assertFalse(TradeItemRules.rejectOffer(false, false, false, false, false));
        assertFalse(TradeItemRules.rejectOffer(false, false, false, false));
        assertNull(TradeItemRules.rejectReason(false, false, false, false, false));
        assertNull(TradeItemRules.rejectReason(false, false, false, false));
        assertNull(TradeItemRules.rejectReason(true, false, true, false, false, false));
        // Boss precedence is unchanged.
        assertEquals("ボス残滓は取引できません", TradeItemRules.rejectReason(false, false, false, false, true));
        assertEquals(
                "内容入りバッグは取引できません（空なら可）",
                TradeItemRules.rejectReason(true, true, true, false));
    }

    @Test
    void bagSoftDepRejectsDirectTrialKitStacksOfAnyValueType() {
        ItemStack byteStack = stackWithPdc(Material.WOODEN_PICKAXE, Map.of(TRIAL_KEY, (byte) 1));
        assertTrue(BagSoftDep.hasTrialKitItem(byteStack));
        assertEquals(TRIAL_REJECT, BagSoftDep.rejectReason(byteStack));

        ItemStack stringStack = stackWithPdc(Material.FISHING_ROD, Map.of(TRIAL_KEY, "trial"));
        assertTrue(BagSoftDep.hasTrialKitItem(stringStack));
        assertEquals(TRIAL_REJECT, BagSoftDep.rejectReason(stringStack));

        ItemStack plain = stackWithPdc(Material.WOODEN_PICKAXE, Map.of());
        assertFalse(BagSoftDep.hasTrialKitItem(plain));
        assertNull(BagSoftDep.rejectReason(plain));

        assertFalse(BagSoftDep.hasTrialKitItem(null));
        assertNull(BagSoftDep.rejectReason(null));
        ItemStack air = stackWithPdc(Material.AIR, Map.of(TRIAL_KEY, (byte) 1));
        assertFalse(BagSoftDep.hasTrialKitItem(air));
        assertNull(BagSoftDep.rejectReason(air));
    }

    @Test
    void bagSoftDepRejectsTrialKitNestedInBundleAndShulker() {
        ItemStack inner = stackWithPdc(Material.WOODEN_AXE, Map.of(TRIAL_KEY, (byte) 1));

        ItemStack bundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        assertTrue(BagSoftDep.hasTrialKitItem(bundle));
        assertEquals(TRIAL_REJECT, BagSoftDep.rejectReason(bundle));

        ItemStack shulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {inner}), Material.SHULKER_BOX);
        assertTrue(BagSoftDep.hasTrialKitItem(shulker));
        assertEquals(TRIAL_REJECT, BagSoftDep.rejectReason(shulker));

        // Two levels deep: bundle inside a shulker.
        ItemStack deepBundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        ItemStack deepShulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {deepBundle}), Material.SHULKER_BOX);
        assertTrue(BagSoftDep.hasTrialKitItem(deepShulker));
        assertEquals(TRIAL_REJECT, BagSoftDep.rejectReason(deepShulker));

        // Nested plain items carry no trial tag.
        ItemStack plainInner = stackWithPdc(Material.DIAMOND, Map.of());
        ItemStack plainBundle = stackWithMeta(bundleMeta(List.of(plainInner), Map.of()), Material.BUNDLE);
        assertFalse(BagSoftDep.hasTrialKitItem(plainBundle));
    }

    // ---------- fakes ----------

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView) pdcProxy(store, PersistentDataContainerView.class);
    }

    private static PersistentDataContainer pdcContainer(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer) pdcProxy(store, PersistentDataContainer.class);
    }

    private static Object pdcProxy(Map<NamespacedKey, Object> store, Class<?> iface) {
        Map<NamespacedKey, Object> safe = store == null ? Map.of() : store;
        return Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] {iface},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("has".equals(name) && args != null && args.length >= 1) {
                        Object val = safe.get((NamespacedKey) args[0]);
                        if (val == null) {
                            return false;
                        }
                        if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
                            return type.getComplexType().isInstance(val);
                        }
                        return true;
                    }
                    if ("get".equals(name) && args != null && args.length >= 1) {
                        return safe.get(args[0]);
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

    private static ItemMeta metaWithPdc(Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = pdcContainer(store);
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
        PersistentDataContainer pdc = pdcContainer(store);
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
        PersistentDataContainer pdc = pdcContainer(Map.of());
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
        return stackWithMeta(metaWithPdc(store), type);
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
