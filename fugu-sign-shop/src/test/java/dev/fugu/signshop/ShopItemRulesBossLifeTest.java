package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/**
 * B-251 / F4 P2-2: boss residue & processed items ({@code fugu_bosslife} PDC namespace, any key,
 * any value type) must be rejected on every sign-shop route (create / sell-shop / buy-shop),
 * which all funnel through {@link ShopItemRules#rejectReason(ItemStack)} and
 * {@link ShopPurchaseService#rejectForMode(ItemStack, boolean)}.
 */
class ShopItemRulesBossLifeTest {

    private static final String BOSS_LIFE_REJECT = "ボス残滓・加工品は看板店で扱えません";
    private static final String BAG_REJECT = "バッグは看板店で扱えません";
    private static final String CONTAINER_REJECT =
            "中身のあるコンテナ（シュルカー/バンドル等）は看板店で扱えません";

    @Test
    void bossLifeNamespaceConstantIsSingleSourceFromCatalog() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        assertEquals(BossResidueCatalog.PDC_NAMESPACE, ShopItemRules.BOSS_LIFE_PDC_NAMESPACE);
    }

    @Test
    void rejectsEveryKnownBossLifeKeyOnItemAndBothTradeModes() {
        Map<String, Object> known = new LinkedHashMap<>();
        known.put(BossResidueCatalog.PDC_BOSS_ID, "nikillum");
        known.put(BossResidueCatalog.PDC_RESIDUE_ID, "nikillum_blade_residue");
        known.put(BossResidueCatalog.PDC_REFINED_ID, "nikillum_refined");
        known.put(BossResidueCatalog.PDC_TIER, 2);
        known.put(BossResidueCatalog.PDC_BOSS_ONLY, (byte) 1);
        for (Map.Entry<String, Object> entry : known.entrySet()) {
            Map<NamespacedKey, Object> store = Map.of(bossKey(entry.getKey()), entry.getValue());
            ItemStack stack = stackWithPdc(store);
            assertTrue(ShopItemRules.hasBossLifePdc(pdcView(store)), entry.getKey());
            assertEquals(BOSS_LIFE_REJECT, ShopItemRules.rejectReason(stack), entry.getKey());
            // Sell-shop (shop sells the item) and buy-shop (shop buys the item) both reject.
            assertEquals(
                    BOSS_LIFE_REJECT,
                    ShopPurchaseService.rejectForMode(stack, true),
                    entry.getKey());
            assertEquals(
                    BOSS_LIFE_REJECT,
                    ShopPurchaseService.rejectForMode(stack, false),
                    entry.getKey());
        }
    }

    @Test
    void rejectsFutureAndProcessedBossLifeKeys() {
        for (String bare : new String[] {
            "future_processed_id", "dish_id", "tool_id", "boss_prep_item", "death_owner",
            "xyz_unknown_999"
        }) {
            ItemStack stack = stackWithPdc(Map.of(bossKey(bare), "x"));
            assertEquals(BOSS_LIFE_REJECT, ShopItemRules.rejectReason(stack), bare);
            assertNotNull(ShopPurchaseService.rejectForMode(stack, true), bare);
            assertNotNull(ShopPurchaseService.rejectForMode(stack, false), bare);
        }
    }

    @Test
    void rejectsBossLifeKeysWithWrongValueTypes() {
        // Namespace-only judgement: the stored value type (or a 0/false-ish value) is irrelevant.
        Map<NamespacedKey, Object>[] cases = new Map[] {
            Map.of(bossKey("residue_id"), 42),
            Map.of(bossKey("refined_id"), 42L),
            Map.of(bossKey("residue_tier"), "tier-two"),
            Map.of(bossKey("boss_only"), "yes"),
            Map.of(bossKey("boss_only"), 0),
            Map.of(bossKey("boss_only"), (byte) 0),
            Map.of(bossKey("residue_boss"), 123),
        };
        for (Map<NamespacedKey, Object> store : cases) {
            ItemStack stack = stackWithPdc(store);
            assertEquals(BOSS_LIFE_REJECT, ShopItemRules.rejectReason(stack), String.valueOf(store));
        }
    }

    @Test
    void bossLifeMixedWithAllowedKeysStillRejected() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(NamespacedKey.fromString("other:tag"), "x");
        store.put(NamespacedKey.fromString("minecraft:custom"), 1);
        store.put(bossKey("residue_tier"), 3);
        assertEquals(BOSS_LIFE_REJECT, ShopItemRules.rejectReason(stackWithPdc(store)));
    }

    @Test
    void nearAndForeignNamespacesAreAllowed() {
        String ns = BossResidueCatalog.PDC_NAMESPACE;
        Map<NamespacedKey, Object>[] cases = new Map[] {
            Map.of(NamespacedKey.fromString(ns + "_extra:residue_id"), "x"),
            Map.of(NamespacedKey.fromString(ns + "_other:boss_only"), (byte) 1),
            Map.of(NamespacedKey.fromString("fugu:residue_id"), "x"),
            Map.of(NamespacedKey.fromString("minecraft:residue_id"), "x"),
            Map.of(NamespacedKey.fromString("other:tag"), "x"),
        };
        for (Map<NamespacedKey, Object> store : cases) {
            ItemStack stack = stackWithPdc(store);
            assertFalse(ShopItemRules.hasBossLifePdc(pdcView(store)), String.valueOf(store));
            assertNull(ShopItemRules.rejectReason(stack), String.valueOf(store));
            assertNull(ShopPurchaseService.rejectForMode(stack, true), String.valueOf(store));
            assertNull(ShopPurchaseService.rejectForMode(stack, false), String.valueOf(store));
        }
    }

    @Test
    void emptyMissingAndNullPdcAreAllowedWithoutNpe() {
        assertFalse(ShopItemRules.hasBossLifePdc(null));
        assertFalse(ShopItemRules.hasBossLifePdc(pdcView(Map.of())));
        assertNull(ShopItemRules.rejectReason(stackWithPdc(Map.of())));

        // Meta present but PDC is null.
        ItemStack nullPdcStack = stackWithMeta(metaWithPdc(null), Material.DIAMOND);
        assertNull(ShopItemRules.rejectReason(nullPdcStack));

        // No meta at all.
        ItemStack noMeta = stackWithMeta(null, Material.DIAMOND);
        assertNull(ShopItemRules.rejectReason(noMeta));
        assertNull(ShopPurchaseService.rejectForMode(noMeta, false));
    }

    @Test
    void nullAndAirStacksAreAllowedWithoutNpe() {
        assertNull(ShopItemRules.rejectReason((ItemStack) null));
        assertNull(ShopPurchaseService.rejectForMode(null, true));
        assertNull(ShopPurchaseService.rejectForMode(null, false));

        // Air is out of scope even if a (synthetic) boss-life PDC is attached.
        ItemStack air = stackWithMeta(metaWithPdc(pdcView(Map.of(bossKey("residue_id"), "x"))),
                Material.AIR);
        assertNull(ShopItemRules.rejectReason(air));

        ItemStack airNoMeta = stackWithMeta(null, Material.AIR);
        assertNull(ShopItemRules.rejectReason(airNoMeta));
    }

    @Test
    void getKeysReturningNullIsAllowedWithoutNpe() {
        PersistentDataContainerView nullKeysPdc =
                (PersistentDataContainerView)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getKeys" -> null;
                                            case "has" -> false;
                                            case "isEmpty" -> true;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        assertFalse(ShopItemRules.hasBossLifePdc(nullKeysPdc));
        assertNull(ShopItemRules.rejectReason(stackWithMeta(metaWithPdc(nullKeysPdc), Material.DIAMOND)));
    }

    @Test
    void existingBagAndContainerRejectionsDoNotRegress() {
        // Pure overloads (2-arg compatibility kept for existing callers/tests).
        assertTrue(ShopItemRules.isProhibited(true, false));
        assertTrue(ShopItemRules.isProhibited(false, true));
        assertFalse(ShopItemRules.isProhibited(false, false));
        assertTrue(ShopItemRules.isProhibited(false, false, true));
        assertFalse(ShopItemRules.isProhibited(false, false, false));
        assertEquals(BAG_REJECT, ShopItemRules.rejectReason(true, false));
        assertEquals(CONTAINER_REJECT, ShopItemRules.rejectReason(false, true));
        assertNull(ShopItemRules.rejectReason(false, false));
        assertEquals(BOSS_LIFE_REJECT, ShopItemRules.rejectReason(false, false, true));
        assertNull(ShopItemRules.rejectReason(false, false, false));

        // Bag via ItemStack.
        ItemStack bag = stackWithPdc(Map.of(
                NamespacedKey.fromString("fugu:bag_instance"), "bag-1"));
        assertTrue(ShopItemRules.hasBagPdc(pdcView(Map.of(
                NamespacedKey.fromString("fugu:bag_instance"), "bag-1"))));
        assertEquals(BAG_REJECT, ShopItemRules.rejectReason(bag));

        // Non-empty bundle via ItemStack; empty bundle is allowed.
        ItemStack fullBundle = stackWithMeta(bundleMeta(true, Map.of()), Material.BUNDLE);
        assertEquals(CONTAINER_REJECT, ShopItemRules.rejectReason(fullBundle));
        ItemStack emptyBundle = stackWithMeta(bundleMeta(false, Map.of()), Material.BUNDLE);
        assertNull(ShopItemRules.rejectReason(emptyBundle));
    }

    @Test
    void dataComponentProbeFailureFallsBackToLegacyBundleDetection() {
        // B-251 patrol follow-up: hasContainerContents now also probes Paper
        // DataComponents (CONTAINER / BUNDLE_CONTENTS), mirroring fugu-trade. Headless,
        // DataComponentTypes cannot initialise (no server RegistryAccess), so these
        // tests pin the mandated fallback: probe failure must not propagate and the
        // legacy BundleMeta result must be preserved on every sign-shop route.
        ItemStack fullBundle = stackWithThrowingData(bundleMeta(true, Map.of()), Material.BUNDLE);
        assertTrue(ShopItemRules.hasContainerContents(fullBundle));
        assertEquals(CONTAINER_REJECT, ShopItemRules.rejectReason(fullBundle));
        assertEquals(CONTAINER_REJECT, ShopPurchaseService.rejectForMode(fullBundle, true));
        assertEquals(CONTAINER_REJECT, ShopPurchaseService.rejectForMode(fullBundle, false));

        ItemStack emptyBundle = stackWithThrowingData(bundleMeta(false, Map.of()), Material.BUNDLE);
        assertFalse(ShopItemRules.hasContainerContents(emptyBundle));
        assertNull(ShopItemRules.rejectReason(emptyBundle));

        // Plain meta / no meta: probe failure falls back to allowed without propagating.
        assertFalse(ShopItemRules.hasContainerContents(
                stackWithThrowingData(metaWithPdc(pdcView(Map.of())), Material.DIAMOND)));
        assertFalse(ShopItemRules.hasContainerContents(stackWithThrowingData(null, Material.DIAMOND)));
        assertNull(ShopItemRules.rejectReason(stackWithThrowingData(null, Material.DIAMOND)));
        assertFalse(ShopItemRules.hasContainerContents(null));

        // Stacks without any hasData override behave the same way.
        assertFalse(ShopItemRules.hasContainerContents(
                stackWithMeta(metaWithPdc(pdcView(Map.of())), Material.DIAMOND)));
        assertNull(ShopItemRules.rejectReason(
                stackWithMeta(metaWithPdc(pdcView(Map.of())), Material.DIAMOND)));
    }

    // ---------- fakes ----------

    private static NamespacedKey bossKey(String bare) {
        NamespacedKey key =
                NamespacedKey.fromString(BossResidueCatalog.PDC_NAMESPACE + ":" + bare);
        assertNotNull(key, bare);
        return key;
    }

    private static PersistentDataContainer pdcView(Map<NamespacedKey, Object> store) {
        Map<NamespacedKey, Object> safe = store == null ? Map.of() : store;
        // ItemMeta#getPersistentDataContainer() is declared to return PersistentDataContainer,
        // so the proxy must implement that (sub)interface, not only the View.
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getKeys" -> {
                                    return Set.copyOf(safe.keySet());
                                }
                                case "has" -> {
                                    if (args != null && args.length >= 1
                                            && args[0] instanceof NamespacedKey nk) {
                                        return safe.containsKey(nk);
                                    }
                                    return false;
                                }
                                case "get" -> {
                                    if (args != null && args.length >= 1) {
                                        return safe.get(args[0]);
                                    }
                                    return null;
                                }
                                case "isEmpty" -> {
                                    return safe.isEmpty();
                                }
                                default -> {
                                    return defaultReturn(method.getReturnType());
                                }
                            }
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
                                    case "hasEnchants" -> false;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static BundleMeta bundleMeta(boolean hasItems, Map<NamespacedKey, Object> store) {
        PersistentDataContainer pdc = pdcView(store);
        return (BundleMeta)
                Proxy.newProxyInstance(
                        BundleMeta.class.getClassLoader(),
                        new Class<?>[] {BundleMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPersistentDataContainer" -> pdc;
                                    case "hasItems" -> hasItems;
                                    case "getEnchants" -> Map.of();
                                    case "hasEnchants" -> false;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static ItemStack stackWithPdc(Map<NamespacedKey, Object> store) {
        return stackWithMeta(metaWithPdc(pdcView(store)), Material.DIAMOND);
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

    private static ItemStack stackWithThrowingData(ItemMeta meta, Material type) {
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

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == char.class) return (char) 0;
        return null;
    }
}
