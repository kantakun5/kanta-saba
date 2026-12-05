package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

final class B150Lane1BAnvilRepairCurseTest {
    @Test
    void anvilMathMergesTrueLevelsAbove255AndRelaxesRepairCost() {
        assertEquals(2048, AnvilEnchantMath.mergeAnvilLevel(255, 2048, 0));
        assertEquals(2048, AnvilEnchantMath.mergeAnvilLevel(255, 500, 2048));
        assertEquals(6, AnvilEnchantMath.mergeAnvilLevel(6, 5, 5));
        assertEquals(0, AnvilEnchantMath.mergeAnvilLevel(-1, -2, -3));

        assertEquals(0, AnvilEnchantMath.relaxedRepairCost(0));
        assertEquals(1, AnvilEnchantMath.relaxedRepairCost(1));
        assertEquals(39, AnvilEnchantMath.relaxedRepairCost(39));
        assertEquals(39, AnvilEnchantMath.relaxedRepairCost(40));
        assertEquals(39, AnvilEnchantMath.relaxedRepairCost(500));

        assertEquals(4, AnvilEnchantMath.combineBindingRemaining(2, 4, 10));
        assertEquals(5, AnvilEnchantMath.combineBindingRemaining(8, 2, 5));
        assertEquals(25, AnvilEnchantMath.combineInfinityUsed(10, 25));
    }

    @Test
    void vanilla40LevelCapEnforcedOnlyForNormalItemsOutsideCreative() {
        assertTrue(AnvilEnchantMath.shouldEnforceVanillaCap(false, 40, GameMode.SURVIVAL));
        assertTrue(AnvilEnchantMath.shouldEnforceVanillaCap(false, 55, GameMode.ADVENTURE));
        assertFalse(AnvilEnchantMath.shouldEnforceVanillaCap(false, 39, GameMode.SURVIVAL));
        assertFalse(AnvilEnchantMath.shouldEnforceVanillaCap(false, 40, GameMode.CREATIVE));
        assertFalse(AnvilEnchantMath.shouldEnforceVanillaCap(true, 40, GameMode.SURVIVAL));
        assertFalse(AnvilEnchantMath.shouldEnforceVanillaCap(true, 120, GameMode.SURVIVAL));
    }

    @Test
    void infinityExpectedPostPlaceCountBlocksSameTickDupeAndMissingSingle() {
        // Stack of 1 -> expectedAfterPlace = 0: empty slot allowed, non-empty slot rejected
        assertTrue(InfinityItemListener.matchesPostPlaceCount(true, 0, 0));
        assertFalse(InfinityItemListener.matchesPostPlaceCount(false, 1, 0));

        // Stack of 64 -> expectedAfterPlace = 63: exact 63 allowed; empty or 62 or 64 rejected
        assertTrue(InfinityItemListener.matchesPostPlaceCount(false, 63, 63));
        assertFalse(InfinityItemListener.matchesPostPlaceCount(true, 0, 63));
        assertFalse(InfinityItemListener.matchesPostPlaceCount(false, 62, 63));
        assertFalse(InfinityItemListener.matchesPostPlaceCount(false, 64, 63));

        // Bucket refund mode (-1) skips count matching
        assertTrue(InfinityItemListener.matchesPostPlaceCount(true, 0, -1));
        assertTrue(InfinityItemListener.matchesPostPlaceCount(false, 1, -1));
    }

    @Test
    void bindingKeepInventoryHelperAndConstructorExist() throws Exception {
        assertTrue(BindingCurseListener.shouldUseKeepInventoryPath(true));
        assertFalse(BindingCurseListener.shouldUseKeepInventoryPath(false));
        BindingCurseListener.class.getDeclaredConstructor(
                EnchantBridgeConfig.class, JavaPlugin.class, EnchantLoreService.class);
    }

    @Test
    void unbreakingDamageAfterResizeNeverFullHealsWhenRemainingBelowBase() {
        int base = 1561;
        int target = 3_198_489;
        int oldDamage = target - 100;
        int newDamage = UnbreakingDurability.damageAfterResize(target, oldDamage, base, target);
        assertEquals(oldDamage, newDamage);
        assertEquals(100, target - newDamage);

        int halvedBack = UnbreakingDurability.damageAfterResize(17171, 8585, 1561, 1561);
        assertEquals(780, halvedBack);
    }

    @Test
    void resetToBaseMetaIgnoresNonBridgeCustomMaxDamageAndResetsExpandedBridgePools() {
        NamespacedKey baseKey = NamespacedKey.fromString("fugu:unbreaking_base_max");
        Map<NamespacedKey, Object> nonBridgeStore = new LinkedHashMap<>();
        FakeDamageableState customState = new FakeDamageableState(true, 5000, true, 1000);
        Damageable nonBridge = fakeDamageable(customState, nonBridgeStore);
        assertFalse(UnbreakingDurability.resetToBaseMeta(nonBridge, 1561, baseKey));
        assertEquals(5000, customState.maxDamage);
        assertEquals(1000, customState.damage);
        assertTrue(customState.hasMaxDamage);

        Map<NamespacedKey, Object> bridgeStore = new LinkedHashMap<>();
        bridgeStore.put(baseKey, 1561);
        FakeDamageableState expandedState = new FakeDamageableState(true, 17171, true, 8585);
        Damageable bridge = fakeDamageable(expandedState, bridgeStore);
        assertTrue(UnbreakingDurability.resetToBaseMeta(bridge, 1561, baseKey));
        assertFalse(expandedState.hasMaxDamage);
        assertNull(expandedState.maxDamage);
        assertEquals(780, expandedState.damage);
        assertFalse(bridgeStore.containsKey(baseKey));
    }

    @Test
    void markGachaPrizeHandlesMalformedNonBytePdcSafely() {
        Map<NamespacedKey, Object> malformedStore = new LinkedHashMap<>();
        malformedStore.put(EnchantTrueLevels.GACHA_PRIZE_KEY, "malformed-string");
        PersistentDataContainer pdc = fakePdc(malformedStore);

        assertTrue(EnchantTrueLevels.markGachaPrize(pdc));
        assertEquals((byte) 1, malformedStore.get(EnchantTrueLevels.GACHA_PRIZE_KEY));
        assertFalse(EnchantTrueLevels.markGachaPrize(pdc));
    }

    @Test
    void enchantTrueLevelsDetectsOverVanillaStoredBooksAndTruePdcOffline() {
        Map<String, Integer> maxLevels =
                Map.of("minecraft:sharpness", 5, "minecraft:efficiency", 5);

        Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
        pdcStore.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        PersistentDataContainer pdcOnly = fakePdc(pdcStore);
        assertTrue(
                EnchantTrueLevels.hasOverVanillaOrTruePdc(
                        pdcOnly, Map.of(), Map.of(), maxLevels));
        assertEquals(
                2048,
                EnchantTrueLevels.inputTrueLevel(
                        pdcOnly, Map.of(), Map.of(), "minecraft:sharpness"));

        PersistentDataContainer emptyPdc = fakePdc(new LinkedHashMap<>());
        assertTrue(
                EnchantTrueLevels.hasOverVanillaOrTruePdc(
                        emptyPdc, Map.of("minecraft:sharpness", 10), Map.of(), maxLevels));
        assertEquals(
                10,
                EnchantTrueLevels.inputTrueLevel(
                        emptyPdc, Map.of("minecraft:sharpness", 10), Map.of(), "minecraft:sharpness"));

        assertFalse(
                EnchantTrueLevels.hasOverVanillaOrTruePdc(
                        emptyPdc, Map.of("minecraft:sharpness", 5), Map.of(), maxLevels));
        assertEquals(
                5,
                EnchantTrueLevels.inputTrueLevel(
                        emptyPdc, Map.of("minecraft:sharpness", 5), Map.of(), "minecraft:sharpness"));

        Map<NamespacedKey, Object> legacyBookPdc = new LinkedHashMap<>();
        legacyBookPdc.put(EnchantTrueLevels.TRUE_KEY, "minecraft:efficiency");
        legacyBookPdc.put(EnchantTrueLevels.TRUE_LEVEL, 1200);
        PersistentDataContainer bookPdc = fakePdc(legacyBookPdc);
        assertTrue(
                EnchantTrueLevels.hasOverVanillaOrTruePdc(
                        bookPdc, Map.of(), Map.of("minecraft:efficiency", 255), maxLevels));
        assertEquals(
                1200,
                EnchantTrueLevels.inputTrueLevel(
                        bookPdc, Map.of(), Map.of("minecraft:efficiency", 255), "minecraft:efficiency"));
    }

    @Test
    void listenerEventPrioritiesMatchWave1Spec() throws Exception {
        EventHandler anvilOpen =
                AnvilEnchantListener.class
                        .getDeclaredMethod("onAnvilOpen", InventoryOpenEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, anvilOpen.priority());
        assertTrue(anvilOpen.ignoreCancelled());

        EventHandler anvil =
                AnvilEnchantListener.class
                        .getDeclaredMethod("onPrepareAnvil", PrepareAnvilEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, anvil.priority());
        assertTrue(anvil.ignoreCancelled());

        EventHandler smithing =
                AnvilEnchantListener.class
                        .getDeclaredMethod("onPrepareSmithing", PrepareSmithingEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, smithing.priority());
        assertTrue(smithing.ignoreCancelled());

        EventHandler pistonExt =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onPistonExtend", BlockPistonExtendEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, pistonExt.priority());
        assertTrue(pistonExt.ignoreCancelled());

        EventHandler pistonRet =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onPistonRetract", BlockPistonRetractEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, pistonRet.priority());
        assertTrue(pistonRet.ignoreCancelled());

        EventHandler blockExplode =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onExplode", BlockExplodeEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, blockExplode.priority());
        assertTrue(blockExplode.ignoreCancelled());

        EventHandler entityExplode =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onExplode", EntityExplodeEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, entityExplode.priority());
        assertTrue(entityExplode.ignoreCancelled());

        EventHandler bindingDeath =
                BindingCurseListener.class
                        .getDeclaredMethod("onDeath", PlayerDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.NORMAL, bindingDeath.priority());

        EventHandler vanishingDeath =
                VanishingCurseListener.class
                        .getDeclaredMethod("onDeath", PlayerDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, vanishingDeath.priority());

        EventHandler blockArmor =
                BlockArmorEquipListener.class
                        .getDeclaredMethod("onClick", InventoryClickEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, blockArmor.priority());
        assertFalse(blockArmor.ignoreCancelled());
    }

    private static final class FakeDamageableState {
        boolean hasMaxDamage;
        Integer maxDamage;
        boolean hasDamage;
        int damage;

        FakeDamageableState(
                boolean hasMaxDamage, Integer maxDamage, boolean hasDamage, int damage) {
            this.hasMaxDamage = hasMaxDamage;
            this.maxDamage = maxDamage;
            this.hasDamage = hasDamage;
            this.damage = damage;
        }
    }

    private static Damageable fakeDamageable(
            FakeDamageableState state, Map<NamespacedKey, Object> pdcStore) {
        PersistentDataContainer pdc = fakePdc(pdcStore);
        return (Damageable)
                Proxy.newProxyInstance(
                        Damageable.class.getClassLoader(),
                        new Class<?>[] {Damageable.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getPersistentDataContainer".equals(name)) {
                                return pdc;
                            }
                            if ("hasMaxDamage".equals(name)) {
                                return state.hasMaxDamage;
                            }
                            if ("getMaxDamage".equals(name)) {
                                return state.maxDamage == null ? 0 : state.maxDamage;
                            }
                            if ("setMaxDamage".equals(name) && args != null && args.length == 1) {
                                Integer val = (Integer) args[0];
                                state.hasMaxDamage = val != null;
                                state.maxDamage = val;
                                return null;
                            }
                            if ("hasDamage".equals(name)) {
                                return state.hasDamage;
                            }
                            if ("getDamage".equals(name)) {
                                return state.damage;
                            }
                            if ("setDamage".equals(name) && args != null && args.length == 1) {
                                state.hasDamage = true;
                                state.damage = (Integer) args[0];
                                return null;
                            }
                            return null;
                        });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val != null && args[1] instanceof PersistentDataType<?, ?> t) {
                                    if (!t.getPrimitiveType().isInstance(val)) {
                                        throw new IllegalArgumentException("Type mismatch");
                                    }
                                }
                                return val;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> t) {
                                    return t.getPrimitiveType().isInstance(val);
                                }
                                return true;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
