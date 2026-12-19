package dev.fugu.life.mastery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * B-283: pure PDC classification judgement plus the Bukkit adapter over fake
 * stacks (Paper {@code new ItemStack(Material)} needs a live server, so the
 * verification factory is exercised only where the environment allows it).
 */
class LifeBossProcessedItemsTest {

    private static Map<String, String> strings(String... keyValues) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Byte> prepByte(int value) {
        return Map.of(LifeBossProcessedItems.BOSS_PREP_ITEM_KEY, (byte) value);
    }

    @Test
    void pureClassifyToolIdsWinForAnyMaterial() {
        for (String toolId : LifeBossProcessedItems.TOOL_IDS) {
            assertEquals(2, LifeBossProcessedItems.classify("IRON_INGOT",
                    strings(LifeBossProcessedItems.TOOL_ID_KEY, toolId), Map.of()));
            assertEquals(2, LifeBossProcessedItems.classify("STONE",
                    strings(LifeBossProcessedItems.TOOL_ID_KEY, toolId), Map.of()));
        }
        assertEquals(-1, LifeBossProcessedItems.classify("IRON_INGOT",
                strings(LifeBossProcessedItems.TOOL_ID_KEY, "boss_hammer"), Map.of()));
        assertEquals(-1, LifeBossProcessedItems.classify("IRON_INGOT", Map.of(), Map.of()));
    }

    @Test
    void pureClassifyPotionRequiresMaterialPrepByteAndKnownKind() {
        for (String kind : LifeBossProcessedItems.POTION_KINDS) {
            assertEquals(0, LifeBossProcessedItems.classify("POTION",
                    strings(LifeBossProcessedItems.POTION_KIND_KEY, kind), prepByte(1)), kind);
        }
        // Wrong material, missing/wrong prep byte, unknown kind: all invalid.
        assertEquals(-1, LifeBossProcessedItems.classify("COOKED_BEEF",
                strings(LifeBossProcessedItems.POTION_KIND_KEY, "boss_slayer_guard"), prepByte(1)));
        assertEquals(-1, LifeBossProcessedItems.classify("POTION",
                strings(LifeBossProcessedItems.POTION_KIND_KEY, "boss_slayer_guard"), Map.of()));
        assertEquals(-1, LifeBossProcessedItems.classify("POTION",
                strings(LifeBossProcessedItems.POTION_KIND_KEY, "boss_slayer_guard"), prepByte(0)));
        assertEquals(-1, LifeBossProcessedItems.classify("POTION",
                strings(LifeBossProcessedItems.POTION_KIND_KEY, "healing"), prepByte(1)));
        assertEquals(-1, LifeBossProcessedItems.classify("POTION", Map.of(), prepByte(1)));
    }

    @Test
    void pureClassifyDishRequiresPrepByteAndKnownDishId() {
        for (String dishId : LifeBossProcessedItems.DISH_IDS) {
            assertEquals(1, LifeBossProcessedItems.classify("COOKED_BEEF",
                    strings(LifeBossProcessedItems.DISH_ID_KEY, dishId), prepByte(1)), dishId);
        }
        assertEquals(-1, LifeBossProcessedItems.classify("COOKED_BEEF",
                strings(LifeBossProcessedItems.DISH_ID_KEY, "boss_ignis_grill"), Map.of()));
        assertEquals(-1, LifeBossProcessedItems.classify("COOKED_BEEF",
                strings(LifeBossProcessedItems.DISH_ID_KEY, "boss_ignis_grill"), prepByte(2)));
        assertEquals(-1, LifeBossProcessedItems.classify("COOKED_BEEF",
                strings(LifeBossProcessedItems.DISH_ID_KEY, "steak"), prepByte(1)));
        assertEquals(-1, LifeBossProcessedItems.classify(null, null, null));
        assertEquals(-1, LifeBossProcessedItems.classify("AIR", Map.of(), Map.of()));
    }

    /** Fake stack in the sign-shop test style: no server-backed delegate needed. */
    private static final class FakeStack extends ItemStack {
        private final Material type;
        private final ItemMeta meta;
        private int amount;

        FakeStack(Material type, ItemMeta meta, int amount) {
            this.type = type;
            this.meta = meta;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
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
            return new FakeStack(type, meta, amount);
        }
    }

    private static ItemMeta metaWithPdc(Map<NamespacedKey, Object> values) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                LifeBossProcessedItemsTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> {
                    if ("get".equals(method.getName()) && args != null && args.length == 2
                            && args[0] instanceof NamespacedKey key) {
                        return values.get(key);
                    }
                    Class<?> type = method.getReturnType();
                    if (!type.isPrimitive()) {
                        return null;
                    }
                    if (type == boolean.class) {
                        return false;
                    }
                    return 0;
                });
        return (ItemMeta) Proxy.newProxyInstance(
                LifeBossProcessedItemsTest.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> {
                    if ("getPersistentDataContainer".equals(method.getName())) {
                        return pdc;
                    }
                    Class<?> type = method.getReturnType();
                    if (!type.isPrimitive()) {
                        return null;
                    }
                    if (type == boolean.class) {
                        return false;
                    }
                    return 0;
                });
    }

    private static ItemStack fakeStack(Material type, Map<NamespacedKey, Object> pdcValues,
                                       int amount) {
        return new FakeStack(type, metaWithPdc(pdcValues), amount);
    }

    @Test
    void bukkitAdapterClassifiesFakeStacksAndRejectsAirAndPlain() {
        assertEquals(-1, LifeBossProcessedItems.classify((ItemStack) null));
        assertEquals(-1, LifeBossProcessedItems.classify(
                fakeStack(Material.AIR, Map.of(), 1)));
        assertEquals(-1, LifeBossProcessedItems.classify(
                fakeStack(Material.IRON_INGOT, Map.of(), 1)));
        assertEquals(2, LifeBossProcessedItems.classify(fakeStack(Material.IRON_INGOT,
                Map.of(LifeBossProcessedItems.TOOL_ID, "boss_reinforce_kit"), 3)));
        assertEquals(0, LifeBossProcessedItems.classify(fakeStack(Material.POTION,
                Map.of(LifeBossProcessedItems.BOSS_PREP_ITEM, (byte) 1,
                        LifeBossProcessedItems.POTION_KIND, "abyss_elixir"), 1)));
        assertEquals(1, LifeBossProcessedItems.classify(fakeStack(Material.COOKED_BEEF,
                Map.of(LifeBossProcessedItems.BOSS_PREP_ITEM, (byte) 1,
                        LifeBossProcessedItems.DISH_ID, "boss_void_feast"), 2)));
    }

    @Test
    void verificationFactoryItemsClassifyConsistentlyWhenServerAvailable() {
        ItemStack tool;
        ItemStack potion;
        ItemStack dish;
        try {
            tool = LifeBossProcessedItems.createVerificationItem("tool", 2);
            potion = LifeBossProcessedItems.createVerificationItem("potion", 1);
            dish = LifeBossProcessedItems.createVerificationItem("dish", 1);
        } catch (RuntimeException | LinkageError e) {
            Assumptions.abort("ItemStack(Material) requires a live Bukkit server: " + e);
            return;
        }
        assertEquals(2, LifeBossProcessedItems.classify(tool));
        assertEquals(0, LifeBossProcessedItems.classify(potion));
        assertEquals(1, LifeBossProcessedItems.classify(dish));
        assertEquals("POTION", potion.getType().name());
        // The prepared PDC values mirror the pure maps exactly.
        assertEquals(2, LifeBossProcessedItems.classify("IRON_INGOT",
                strings(LifeBossProcessedItems.TOOL_ID_KEY,
                        LifeBossProcessedItems.TOOL_WHETSTONE), Map.of()));
        assertEquals(0, LifeBossProcessedItems.classify("POTION",
                strings(LifeBossProcessedItems.POTION_KIND_KEY, "boss_slayer_guard"), prepByte(1)));
        assertEquals(1, LifeBossProcessedItems.classify("COOKED_BEEF",
                strings(LifeBossProcessedItems.DISH_ID_KEY, "boss_ignis_grill"), prepByte(1)));
    }
}
