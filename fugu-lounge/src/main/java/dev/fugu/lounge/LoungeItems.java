package dev.fugu.lounge;

import dev.fugu.lounge.core.LoungeType;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Factory and PDC parser for placeable 3D billiard table and dartboard items.
 */
public final class LoungeItems {
    public static final String NAMESPACE = "fugu_lounge";
    public static final NamespacedKey KEY_PLACE_ITEM = new NamespacedKey(NAMESPACE, "place_item");

    private LoungeItems() {}

    public static String itemToken(LoungeType type) {
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case BILLIARDS -> "billiards";
            case DARTS -> "darts";
        };
    }

    public static String itemModelId(LoungeType type) {
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case BILLIARDS -> "billiard_item";
            case DARTS -> "dart_item";
        };
    }

    public static Optional<LoungeType> parsePlaceToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "billiards" -> Optional.of(LoungeType.BILLIARDS);
            case "darts" -> Optional.of(LoungeType.DARTS);
            default -> Optional.empty();
        };
    }

    public static ItemStack createPlaceableItem(LoungeType type) {
        Objects.requireNonNull(type, "type");
        Material material = type == LoungeType.BILLIARDS ? Material.DARK_OAK_SLAB : Material.TARGET;
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setItemModel(new NamespacedKey(NAMESPACE, itemModelId(type)));
            meta.getPersistentDataContainer().set(KEY_PLACE_ITEM, PersistentDataType.STRING, itemToken(type));
            meta.displayName(LoungeTexts.itemNameBold(type.displayName(), NamedTextColor.GOLD));
            if (type == LoungeType.BILLIARDS) {
                meta.lore(List.of(
                        LoungeTexts.lore("サイズ: 3×2 ブロック (高さ 2m)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックで対戦・設定メニュー", NamedTextColor.GREEN)));
            } else {
                meta.lore(List.of(
                        LoungeTexts.lore("サイズ: 壁掛け (左右扉込み幅 3m)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 平らな壁の側面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックでゲームメニュー", NamedTextColor.GREEN)));
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    public static Optional<LoungeType> parsePlaceableType(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        String token = meta.getPersistentDataContainer().get(KEY_PLACE_ITEM, PersistentDataType.STRING);
        return parsePlaceToken(token);
    }
}
