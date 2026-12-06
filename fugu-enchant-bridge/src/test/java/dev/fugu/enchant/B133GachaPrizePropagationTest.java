package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/**
 * B-133 P1-01: crafting and place/break snapshots must not launder {@code fugu:gacha_prize}.
 *
 * <p>Bukkit event objects and real ItemStacks need a running server registry, so these tests drive
 * the exact gating/marking methods used by {@link CraftEnchantListener} and the snapshot listeners
 * with lightweight ItemStack/ItemMeta doubles.
 */
final class B133GachaPrizePropagationTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    @Test
    void canonicalByteTagIsDetected() {
        ItemStack item = tagged(Material.DIAMOND);
        assertTrue(GachaPrizeTag.hasTag(item));
        assertTrue(GachaPrizeTag.isGachaPrize(item));
    }

    @Test
    void legacyNameAndLoreMarkerIsDetected() {
        assertTrue(GachaPrizeTag.isLegacyGachaPrize("ガチャ ダイヤ", List.of("（相性不問）")));
        assertFalse(GachaPrizeTag.isLegacyGachaPrize("ダイヤ", List.of("（相性不問）")));
        assertFalse(GachaPrizeTag.isLegacyGachaPrize("ガチャ ダイヤ", List.of("普通の説明")));

        ItemStack legacy =
                new FakeItem(
                        Material.DIAMOND,
                        meta(
                                Component.text("ガチャ ダイヤ"),
                                List.of(Component.text("テスト"), Component.text("（相性不問）")),
                                new HashMap<>()));
        assertTrue(GachaPrizeTag.isLegacyGachaPrize(legacy));
        assertTrue(GachaPrizeTag.isGachaPrize(legacy));
    }

    @Test
    void craftMatrixDetectsTaggedAndLegacyIngredients() {
        assertTrue(
                CraftEnchantListener.matrixHasGachaPrize(
                        new ItemStack[] {plain(Material.DIAMOND), tagged(Material.DIAMOND)}));
        assertTrue(
                CraftEnchantListener.matrixHasGachaPrize(
                        new ItemStack[] {
                            legacy(Material.DIAMOND), plain(Material.DIAMOND)
                        }));
        assertFalse(
                CraftEnchantListener.matrixHasGachaPrize(
                        new ItemStack[] {plain(Material.DIAMOND), null}));
        assertFalse(CraftEnchantListener.matrixHasGachaPrize(null));
    }

    @Test
    void craftPropagationKeepsTagEvenWithNoMergedEnchants() {
        ItemStack result = plain(Material.DIAMOND_BLOCK);
        ItemStack[] matrix = {plain(Material.DIAMOND), tagged(Material.DIAMOND)};
        assertTrue(
                EnchantStatLore.enchantsOf(result).isEmpty(),
                "guard: this scenario has no enchants to merge");

        boolean gacha = CraftEnchantListener.matrixHasGachaPrize(matrix);
        assertTrue(gacha);
        // onPrepare marks via markAndRefresh, then runs the lore refresh; a destructive refresh
        // (one that replaces the whole item meta) must not drop the tag.
        CraftEnchantListener.markAndRefresh(result, gacha, () -> result.setItemMeta(plainMeta()));
        assertTrue(GachaPrizeTag.hasTag(result), "lore refresh must not drop the prize tag");
    }

    @Test
    void placedBlockGateAcceptsTaggedButUnenchantedBlock() {
        assertTrue(PlacedEnchantSnapshotListener.shouldSnapshot(tagged(Material.NETHERITE_BLOCK)));
        assertFalse(PlacedEnchantSnapshotListener.shouldSnapshot(plain(Material.NETHERITE_BLOCK)));
        assertFalse(
                PlacedEnchantSnapshotListener.shouldSnapshot(tagged(Material.AIR)),
                "air items are never snapshotted");
    }

    @Test
    void vehicleGateAcceptsTaggedButUnenchantedBoat() {
        assertTrue(PlacedVehicleSnapshotListener.shouldSnapshot(tagged(Material.OAK_BOAT)));
        assertFalse(PlacedVehicleSnapshotListener.shouldSnapshot(plain(Material.OAK_BOAT)));
        assertFalse(
                PlacedVehicleSnapshotListener.shouldSnapshot(tagged(Material.DIAMOND)),
                "non-vehicle items are not tracked");
    }

    @Test
    void snapshotOneCloneKeepsTag() {
        ItemStack tagged = tagged(Material.NETHERITE_BLOCK);
        ItemStack copy = PlacedEnchantSnapshotListener.one(tagged);
        assertTrue(GachaPrizeTag.hasTag(copy), "snapshot copy must carry the prize PDC");
        assertTrue(copy.getAmount() == 1);
    }

    @Test
    void snapshotRestoreKeepsTagAfterLoreRefresh() {
        ItemStack restored = tagged(Material.NETHERITE_BLOCK);
        GachaPrizeTag.keepThroughRefresh(restored, () -> restored.setItemMeta(plainMeta()));
        assertTrue(GachaPrizeTag.hasTag(restored));
        assertTrue(GachaPrizeTag.isGachaPrize(restored));
    }

    // ── lightweight item/meta doubles ─────────────────────────────────────

    private static ItemStack tagged(Material material) {
        ItemStack item = new FakeItem(material, meta(null, null, new HashMap<>()));
        GachaPrizeTag.mark(item);
        return item;
    }

    private static ItemStack legacy(Material material) {
        return new FakeItem(
                material,
                meta(
                        Component.text("ガチャ " + material.name()),
                        List.of(Component.text("（相性不問）")),
                        new HashMap<>()));
    }

    private static ItemStack plain(Material material) {
        return new FakeItem(material, plainMeta());
    }

    private static ItemMeta plainMeta() {
        return meta(null, null, new HashMap<>());
    }

    private static final class FakeItem extends ItemStack {
        private final Material material;
        private ItemMeta meta;
        private int amount = 1;

        FakeItem(Material material, ItemMeta meta) {
            this.material = material;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return material;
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
        public boolean setItemMeta(ItemMeta meta) {
            this.meta = meta;
            return true;
        }

        @Override
        public FakeItem clone() {
            FakeItem copy = new FakeItem(material, meta);
            copy.amount = amount;
            return copy;
        }
    }

    private static ItemMeta meta(
            Component displayName, List<Component> lore, Map<NamespacedKey, Object> data) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "displayName":
                            return displayName;
                        case "getDisplayName":
                            return displayName == null ? null : PLAIN.serialize(displayName);
                        case "lore":
                            return lore;
                        case "getLore":
                            return lore == null
                                    ? null
                                    : lore.stream().map(PLAIN::serialize).toList();
                        case "getEnchants":
                            return Map.of();
                        case "getPersistentDataContainer":
                            return pdc(data);
                        case "toString":
                            return "FakeMeta";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return defaultValue(method.getReturnType());
                    }
                };
        return (ItemMeta)
                Proxy.newProxyInstance(
                        B133GachaPrizePropagationTest.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        handler);
    }

    private static PersistentDataContainer pdc(Map<NamespacedKey, Object> data) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "get":
                            return data.get(args[0]);
                        case "has":
                            return data.containsKey(args[0]);
                        case "set":
                            data.put((NamespacedKey) args[0], args[2]);
                            return null;
                        case "remove":
                            data.remove(args[0]);
                            return null;
                        case "getOrDefault":
                            return data.getOrDefault(args[0], args[1]);
                        case "isEmpty":
                            return data.isEmpty();
                        case "toString":
                            return data.toString();
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return defaultValue(method.getReturnType());
                    }
                };
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        B133GachaPrizePropagationTest.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return (char) 0;
        }
        return null;
    }
}
