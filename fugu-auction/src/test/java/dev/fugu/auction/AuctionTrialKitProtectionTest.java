package dev.fugu.auction;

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
 * B-304 §3.5 layer 3: trial-kit items ({@code fugu:trial_kit_item}) must be rejected at the
 * auction listing chokepoint ({@link AuctionHouseItemInspector#rejectListing} /
 * {@code blockedPdcReason}), which the new GUI, legacy {@code /auction sell} and Companion
 * listing all funnel through.
 */
class AuctionTrialKitProtectionTest {

    private static final String TRIAL_REJECT = "練習キット品は出品できません";
    private static final NamespacedKey TRIAL_KEY = NamespacedKey.fromString("fugu:trial_kit_item");

    @Test
    void trialKitKeyIsCanonicalConstant() {
        assertEquals("fugu:trial_kit_item", EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);
    }

    @Test
    void blockedPdcReasonRejectsTrialKitOfAnyValueType() {
        assertNull(AuctionHouseItemInspector.blockedPdcReason(null));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(fakePdc(Map.of())));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(NamespacedKey.fromString("other:trial_kit_item"), (byte) 1))));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(NamespacedKey.fromString("fugu:trial_kit_item_extra"), (byte) 1))));

        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(TRIAL_KEY, (byte) 1))));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(TRIAL_KEY, "yes"))));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(TRIAL_KEY, 7))));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(TRIAL_KEY, (byte) 0))));
    }

    @Test
    void rejectListingPartsRejectsDirectTrialKitAndAllowsPlain() {
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListingParts(
                "WOODEN_PICKAXE", 1, false, false, false, Map.of(),
                fakePdc(Map.of(TRIAL_KEY, (byte) 1))));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListingParts(
                "FISHING_ROD", 1, false, false, false, Map.of(),
                fakePdc(Map.of(TRIAL_KEY, "trial"))));
        assertNull(AuctionHouseItemInspector.rejectListingParts(
                "WOODEN_PICKAXE", 1, false, false, false, Map.of(), fakePdc(Map.of())));
        assertNull(AuctionHouseItemInspector.rejectListingParts(
                "DIAMOND", 1, false, false, false, Map.of(), null));
    }

    @Test
    void rejectListingRejectsDirectAndNestedTrialKitStacks() {
        ItemStack direct = stackWithPdc(Material.WOODEN_AXE, Map.of(TRIAL_KEY, (byte) 1));
        assertTrue(AuctionHouseItemInspector.hasTrialKitItem(direct));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListing(direct));

        ItemStack directString = stackWithPdc(Material.FISHING_ROD, Map.of(TRIAL_KEY, "trial"));
        assertTrue(AuctionHouseItemInspector.hasTrialKitItem(directString));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListing(directString));

        ItemStack inner = stackWithPdc(Material.WOODEN_PICKAXE, Map.of(TRIAL_KEY, (byte) 1));
        ItemStack bundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        assertTrue(AuctionHouseItemInspector.hasTrialKitItem(bundle));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListing(bundle));

        ItemStack shulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {inner}), Material.SHULKER_BOX);
        assertTrue(AuctionHouseItemInspector.hasTrialKitItem(shulker));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListing(shulker));

        // Two levels deep: bundle nested in a shulker.
        ItemStack deepBundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        ItemStack deepShulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {deepBundle}), Material.SHULKER_BOX);
        assertTrue(AuctionHouseItemInspector.hasTrialKitItem(deepShulker));
        assertEquals(TRIAL_REJECT, AuctionHouseItemInspector.rejectListing(deepShulker));
    }

    @Test
    void plainStacksRemainListable() {
        ItemStack plain = stackWithPdc(Material.WOODEN_PICKAXE, Map.of());
        assertFalse(AuctionHouseItemInspector.hasTrialKitItem(plain));
        assertNull(AuctionHouseItemInspector.rejectListing(plain));

        ItemStack plainInner = stackWithPdc(Material.DIAMOND, Map.of());
        ItemStack plainBundle = stackWithMeta(bundleMeta(List.of(plainInner), Map.of()), Material.BUNDLE);
        assertFalse(AuctionHouseItemInspector.hasTrialKitItem(plainBundle));
        // A non-empty plain bundle is still rejected, but by the container rule, not trial-kit.
        assertEquals("中身のあるシュルカー/バンドルは出品できません",
                AuctionHouseItemInspector.rejectListing(plainBundle));

        assertFalse(AuctionHouseItemInspector.hasTrialKitItem(null));
        assertFalse(AuctionHouseItemInspector.hasTrialKitItem(
                stackWithPdc(Material.AIR, Map.of(TRIAL_KEY, (byte) 1))));
    }

    // ---------- fakes ----------

    private static PersistentDataContainerView fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView) pdcProxy(store, PersistentDataContainerView.class);
    }

    private static PersistentDataContainer fakePdcContainer(Map<NamespacedKey, Object> store) {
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
        PersistentDataContainer pdc = fakePdcContainer(store);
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
        PersistentDataContainer pdc = fakePdcContainer(store);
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
        PersistentDataContainer pdc = fakePdcContainer(Map.of());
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
