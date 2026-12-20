package dev.fugu.enchant.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.EquipmentProtectionPolicy;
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
 * B-304 §3.5 layer 5: trial-kit items ({@code fugu:trial_kit_item}) must be rejected from
 * forge input as both base gear and donor material, via the single protection chokepoint
 * {@link ForgeEligibility#isProtectedItem}. Untagged ordinary items pass as before.
 *
 * <p>Offline note: Paper 26.2 {@code Enchantment} is an abstract class whose {@code <clinit>}
 * needs a live registry, so no {@code Enchantment} instance is ever created here (empty
 * {@code Map.of()} does not initialize it). Material-path protection is instead proven by
 * short-circuit: a protected trial stack never reaches the enchant query, while an
 * untagged stack with the same exploding meta does.
 */
final class ForgeTrialKitProtectionTest {

    private static final NamespacedKey TRIAL_KEY = NamespacedKey.fromString("fugu:trial_kit_item");

    @Test
    void trialKitKeyIsCanonicalConstant() {
        assertEquals("fugu:trial_kit_item", EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);
    }

    @Test
    void trialKitWoodenToolsAndRodRejectedAsBaseAndMaterial() {
        for (Material type :
                List.of(Material.WOODEN_PICKAXE, Material.WOODEN_AXE, Material.FISHING_ROD)) {
            ItemStack trialByByte = stackWith(type, Map.of(TRIAL_KEY, (byte) 1));
            assertTrue(ForgeEligibility.hasTrialKitItem(trialByByte), type.name());
            assertTrue(ForgeEligibility.isProtectedItem(trialByByte), type.name());
            assertFalse(ForgeEligibility.isBaseEligible(trialByByte), type.name());
            assertFalse(ForgeEligibility.isMaterialEligible(trialByByte), type.name());

            // String-typed trial tags protect identically (type-independent presence).
            ItemStack trialByString = stackWith(type, Map.of(TRIAL_KEY, "trial"));
            assertTrue(ForgeEligibility.isProtectedItem(trialByString), type.name());
            assertFalse(ForgeEligibility.isBaseEligible(trialByString), type.name());
            assertFalse(ForgeEligibility.isMaterialEligible(trialByString), type.name());
        }
    }

    @Test
    void untaggedWoodenToolsAndRodPassAsBefore() {
        for (Material type :
                List.of(Material.WOODEN_PICKAXE, Material.WOODEN_AXE, Material.FISHING_ROD)) {
            ItemStack plain = stackWith(type, Map.of());
            assertFalse(ForgeEligibility.hasTrialKitItem(plain), type.name());
            assertFalse(ForgeEligibility.isProtectedItem(plain), type.name());
            assertTrue(ForgeEligibility.isBaseEligible(plain), type.name());
            // No enchants: not a donor material (existing rule, unchanged).
            assertFalse(ForgeEligibility.isMaterialEligible(plain), type.name());
        }
    }

    @Test
    void materialEligibilityShortCircuitsOnProtectionBeforeEnchantsQuery() {
        // Trial stack: isProtectedItem rejects before EnchantStatLore.enchantsOf is reached,
        // so the exploding getEnchants/hasEnchants must never fire.
        ItemStack trialStack = stackWithMeta(
                explodingEnchantsMeta(Map.of(TRIAL_KEY, (byte) 1)), Material.WOODEN_PICKAXE);
        assertFalse(ForgeEligibility.isMaterialEligible(trialStack));

        // Control: the untagged stack passes isProtectedItem and reaches the enchant query,
        // where the same exploding meta throws. This proves the meta really is armed and
        // the trial-stack result above comes from the protection short-circuit.
        ItemStack plainStack = stackWithMeta(
                explodingEnchantsMeta(Map.of()), Material.WOODEN_PICKAXE);
        AssertionError thrown = assertThrows(
                AssertionError.class,
                () -> ForgeEligibility.isMaterialEligible(plainStack));
        assertEquals("enchants must not be queried for protected trial item", thrown.getMessage());
    }

    @Test
    void nestedTrialKitRejectedAsProtected() {
        ItemStack inner = stackWith(Material.WOODEN_PICKAXE, Map.of(TRIAL_KEY, (byte) 1));

        ItemStack bundle = stackWithMeta(bundleMeta(List.of(inner), Map.of()), Material.BUNDLE);
        assertTrue(ForgeEligibility.hasTrialKitItem(bundle));
        assertTrue(ForgeEligibility.isProtectedItem(bundle));
        assertFalse(ForgeEligibility.isBaseEligible(bundle));
        assertFalse(ForgeEligibility.isMaterialEligible(bundle));

        ItemStack shulker = stackWithMeta(
                blockStateMetaWithContents(new ItemStack[] {inner}), Material.SHULKER_BOX);
        assertTrue(ForgeEligibility.hasTrialKitItem(shulker));
        assertTrue(ForgeEligibility.isProtectedItem(shulker));

        ItemStack plainInner = stackWith(Material.DIAMOND, Map.of());
        ItemStack plainBundle = stackWithMeta(
                bundleMeta(List.of(plainInner), Map.of()), Material.BUNDLE);
        assertFalse(ForgeEligibility.hasTrialKitItem(plainBundle));
    }

    @Test
    void nullAndAirAreNotProtected() {
        assertFalse(ForgeEligibility.isProtectedItem(null));
        assertFalse(ForgeEligibility.hasTrialKitItem(null));
        ItemStack air = stackWith(Material.AIR, Map.of(TRIAL_KEY, (byte) 1));
        assertFalse(ForgeEligibility.hasTrialKitItem(air));
        assertFalse(ForgeEligibility.isProtectedItem(air));
    }

    // ---------- fakes ----------

    /**
     * Meta whose enchant queries explode. Used to prove that {@code isMaterialEligible}
     * short-circuits on {@code isProtectedItem} before querying enchants for trial items,
     * while an untagged stack with the same meta reaches the query and throws.
     */
    private static ItemMeta explodingEnchantsMeta(Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = pdcOf(store);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getPersistentDataContainer".equals(name)) {
                                return pdc;
                            }
                            if ("getEnchants".equals(name) || "hasEnchants".equals(name)) {
                                throw new AssertionError(
                                        "enchants must not be queried for protected trial item");
                            }
                            if ("equals".equals(name)) {
                                return proxy == args[0];
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static PersistentDataContainer pdcOf(Map<NamespacedKey, Object> store) {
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

    private static ItemMeta metaWith(Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = pdcOf(store);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "getEnchants" -> Map.of();
                                    case "hasEnchants" -> false;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static BundleMeta bundleMeta(List<ItemStack> items, Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = pdcOf(store);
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
        PersistentDataContainer pdc = pdcOf(Map.of());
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

    private static ItemStack stackWith(Material type, Map<NamespacedKey, Object> store) {
        return stackWithMeta(metaWith(store), type);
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
