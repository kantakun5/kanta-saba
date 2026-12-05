package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

final class GachaPrizePoolTest {
    @Test
    void excludesCreativeOnlyBlocks() {
        assertFalse(GachaPrizePool.includeItem(Material.BARRIER));
        assertFalse(GachaPrizePool.includeItem(Material.COMMAND_BLOCK));
        assertFalse(GachaPrizePool.includeItem(Material.AIR));
    }

    @Test
    void includesSurvivalItems() {
        assertTrue(GachaPrizePool.includeItem(Material.COAL));
        assertTrue(GachaPrizePool.includeItem(Material.DIAMOND_SWORD));
        assertTrue(GachaPrizePool.includeItem(Material.BREAD));
        assertTrue(GachaPrizePool.includeItem(Material.OAK_LOG));
    }

    @Test
    void excludesSpawnEggs() {
        Material egg = Material.matchMaterial("ZOMBIE_SPAWN_EGG");
        if (egg != null) {
            assertFalse(GachaPrizePool.includeItem(egg));
        }
    }

    @Test
    void gachaPrizePdcKeyAndDetector() {
        assertNotNull(GachaPrizePool.GACHA_PRIZE_KEY);
        assertEquals("fugu:gacha_prize", GachaPrizePool.GACHA_PRIZE_KEY.asString());
        assertFalse(GachaPrizePool.isGachaPrize((ItemStack) null));
        assertFalse(GachaPrizePool.isGachaPrize((PersistentDataContainerView) null));
        assertFalse(GachaPrizePool.isGachaPrize(pdcWith("fugu:enchant_true_level")));
        assertTrue(GachaPrizePool.isGachaPrize(pdcWith("fugu:gacha_prize")));
    }

    @Test
    void perEnchantKeyNameNormalizesBareLowercaseKey() {
        assertEquals("enchant_true_sharpness", GachaPrizePool.perEnchantKeyName("minecraft:sharpness"));
        assertEquals(
                "enchant_true_luck_of_the_sea",
                GachaPrizePool.perEnchantKeyName("minecraft:luck_of_the_sea"));
        assertEquals("enchant_true_sharpness", GachaPrizePool.perEnchantKeyName("sharpness"));
        assertEquals("enchant_true_lunge", GachaPrizePool.perEnchantKeyName("minecraft:LUNGE"));
        assertEquals(
                "enchant_true_my_weird_key_",
                GachaPrizePool.perEnchantKeyName("custom:my/weird key!"));
        assertNull(GachaPrizePool.perEnchantKeyName(null));
        assertNull(GachaPrizePool.perEnchantKeyName(""));
        assertNull(GachaPrizePool.perEnchantKeyName("   "));
        assertNull(GachaPrizePool.perEnchantKeyName("minecraft:"));
    }

    @Test
    void writeTrueLevelPdcWritesPerEnchantAndLegacyOnlyAbove255() {
        Map<NamespacedKey, Object> overCap = new LinkedHashMap<>();
        GachaPrizePool.writeTrueLevelPdc(writablePdc(overCap), "minecraft:sharpness", 2048);
        assertEquals(2048, overCap.get(NamespacedKey.fromString("fugu:enchant_true_sharpness")));
        assertEquals(2048, overCap.get(GachaPrizePool.TRUE_LEVEL_KEY));
        assertEquals("minecraft:sharpness", overCap.get(GachaPrizePool.TRUE_ENCHANT_KEY));

        Map<NamespacedKey, Object> boundary256 = new LinkedHashMap<>();
        GachaPrizePool.writeTrueLevelPdc(writablePdc(boundary256), "minecraft:lunge", 256);
        assertEquals(256, boundary256.get(NamespacedKey.fromString("fugu:enchant_true_lunge")));
        assertEquals(256, boundary256.get(GachaPrizePool.TRUE_LEVEL_KEY));
        assertEquals("minecraft:lunge", boundary256.get(GachaPrizePool.TRUE_ENCHANT_KEY));

        Map<NamespacedKey, Object> atCap255 = new LinkedHashMap<>();
        GachaPrizePool.writeTrueLevelPdc(writablePdc(atCap255), "minecraft:sharpness", 255);
        assertTrue(atCap255.isEmpty());

        Map<NamespacedKey, Object> vanillaFive = new LinkedHashMap<>();
        GachaPrizePool.writeTrueLevelPdc(writablePdc(vanillaFive), "minecraft:sharpness", 5);
        assertTrue(vanillaFive.isEmpty());

        GachaPrizePool.writeTrueLevelPdc(null, "minecraft:sharpness", 2048);
        Map<NamespacedKey, Object> blankKey = new LinkedHashMap<>();
        GachaPrizePool.writeTrueLevelPdc(writablePdc(blankKey), "   ", 2048);
        assertTrue(blankKey.isEmpty());
    }

    @Test
    void applyEnchantToMetaBranchesOnEnchantmentStorageMeta() {
        List<String> bookCalls = new ArrayList<>();
        EnchantmentStorageMeta bookMeta = recordingMeta(EnchantmentStorageMeta.class, bookCalls);
        GachaPrizePool.applyEnchantToMeta(bookMeta, null, 255);
        assertEquals(List.of("addStoredEnchant:255:true"), bookCalls);

        List<String> itemCalls = new ArrayList<>();
        ItemMeta regularMeta = recordingMeta(ItemMeta.class, itemCalls);
        GachaPrizePool.applyEnchantToMeta(regularMeta, null, 120);
        assertEquals(List.of("addEnchant:120:true"), itemCalls);

        GachaPrizePool.applyEnchantToMeta(null, null, 10);
    }

    private static <T extends ItemMeta> T recordingMeta(Class<T> type, List<String> calls) {
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if (("addStoredEnchant".equals(name) || "addEnchant".equals(name))
                                    && args != null
                                    && args.length == 3) {
                                calls.add(name + ":" + args[1] + ":" + args[2]);
                                return true;
                            }
                            return null;
                        }));
    }

    private static PersistentDataContainer writablePdc(Map<NamespacedKey, Object> store) {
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
                                if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> t) {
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

    private static PersistentDataContainerView pdcWith(String... keys) {
        Set<String> keySet = Set.of(keys);
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            if ("has".equals(method.getName())
                                    && args != null
                                    && args.length >= 1
                                    && args[0] instanceof NamespacedKey nk) {
                                return keySet.contains(nk.asString());
                            }
                            if ("isEmpty".equals(method.getName())) {
                                return keySet.isEmpty();
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }
}
