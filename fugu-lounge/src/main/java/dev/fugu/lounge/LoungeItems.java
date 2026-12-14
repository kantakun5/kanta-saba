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
 * Factory and PDC parser for placeable 3D lounge furniture items (Billiards, Darts, Card Table, Poker Table).
 */
public final class LoungeItems {
    public static final String NAMESPACE = "fugu_lounge";
    public static final NamespacedKey KEY_PLACE_ITEM = new NamespacedKey(NAMESPACE, "place_item");
    public static final NamespacedKey KEY_CLAIM_OP_ID = new NamespacedKey(NAMESPACE, "claim_op_id");

    private LoungeItems() {}

    public static String itemToken(LoungeType type) {
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case BILLIARDS -> "billiards";
            case DARTS -> "darts";
            case CARD_TABLE -> "card_table";
            case POKER_TABLE -> "poker_table";
            case ROULETTE_TABLE -> "roulette_table";
            case BLACKJACK_TABLE -> "blackjack_table";
            case LIFE_GAME_TABLE -> "life_game_table";
        };
    }

    public static String itemModelId(LoungeType type) {
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case BILLIARDS -> "billiard_item";
            case DARTS -> "dart_item";
            case CARD_TABLE -> "card_table_item";
            case POKER_TABLE -> "poker_table_item";
            case ROULETTE_TABLE -> "roulette_table_item";
            case BLACKJACK_TABLE -> "blackjack_table_item";
            case LIFE_GAME_TABLE -> "lifegame_table_item";
        };
    }

    public static Optional<LoungeType> parsePlaceToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "billiards" -> Optional.of(LoungeType.BILLIARDS);
            case "darts" -> Optional.of(LoungeType.DARTS);
            case "card_table", "card", "cards" -> Optional.of(LoungeType.CARD_TABLE);
            case "poker_table", "poker", "holdem" -> Optional.of(LoungeType.POKER_TABLE);
            case "roulette_table", "roulette", "rl" -> Optional.of(LoungeType.ROULETTE_TABLE);
            case "blackjack_table", "blackjack", "bj" -> Optional.of(LoungeType.BLACKJACK_TABLE);
            case "life_game_table", "life_game", "lifegame", "life", "fugulife" -> Optional.of(LoungeType.LIFE_GAME_TABLE);
            default -> Optional.empty();
        };
    }

    /** Base vanilla material for a lounge furniture item (POLISHED_BLACKSTONE_SLAB for Life Game). */
    public static Material baseMaterial(LoungeType type) {
        Objects.requireNonNull(type, "type");
        return switch (type) {
            case BILLIARDS -> Material.DARK_OAK_SLAB;
            case DARTS -> Material.TARGET;
            case CARD_TABLE -> Material.SPRUCE_SLAB;
            case POKER_TABLE -> Material.CRIMSON_SLAB;
            case ROULETTE_TABLE -> Material.MANGROVE_SLAB;
            case BLACKJACK_TABLE -> Material.WARPED_SLAB;
            case LIFE_GAME_TABLE -> Material.POLISHED_BLACKSTONE_SLAB;
        };
    }

    public static ItemStack createPlaceableItem(LoungeType type) {
        Objects.requireNonNull(type, "type");
        Material material = baseMaterial(type);
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setItemModel(new NamespacedKey(NAMESPACE, itemModelId(type)));
            meta.getPersistentDataContainer().set(KEY_PLACE_ITEM, PersistentDataType.STRING, itemToken(type));
            meta.displayName(LoungeTexts.itemNameBold(type.displayName(), NamedTextColor.GOLD));
            switch (type) {
                case BILLIARDS -> meta.lore(List.of(
                        LoungeTexts.lore("サイズ: 3×2 ブロック (高さ 2m)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックで対戦・設定メニュー", NamedTextColor.GREEN)));
                case DARTS -> meta.lore(List.of(
                        LoungeTexts.lore("サイズ: 壁掛け (左右扉込み幅 3m)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 平らな壁の側面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックでゲームメニュー", NamedTextColor.GREEN)));
                case CARD_TABLE -> meta.lore(List.of(
                        LoungeTexts.lore("2×2 八角マホガニー卓・UNO/大富豪/ババ抜き/7並べ/スピード", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックでカードゲームメニュー", NamedTextColor.GREEN)));
                case POKER_TABLE -> meta.lore(List.of(
                        LoungeTexts.lore("3×2 専用楕円ポーカーテーブル・テキサスホールデム", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックでポーカーメニュー", NamedTextColor.GREEN)));
                case ROULETTE_TABLE -> meta.lore(List.of(
                        LoungeTexts.lore("3×2 ヨーロピアンルーレット (0-36 / 全157スポット / 練習切替可)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 右クリックでルーレットテーブルを開く", NamedTextColor.GREEN)));
                case BLACKJACK_TABLE -> meta.lore(List.of(
                        LoungeTexts.lore("3×2 本格ブラックジャック (6デッキ / S17 / 最大5人 / 練習切替可)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック / 設定: Shift + 右クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: テーブル上の席・シュー・チップトレイを直接クリック", NamedTextColor.GREEN)));
                case LIFE_GAME_TABLE -> meta.lore(List.of(
                        LoungeTexts.lore("3×2 立体盤面ジオラマ卓 (ショート36/ロング68・2〜6人・AI可)", NamedTextColor.GRAY),
                        LoungeTexts.lore("設置: 水平な床の上面を右クリック", NamedTextColor.AQUA),
                        LoungeTexts.lore("回収: Shift + 左クリック / 設定: Shift + 右クリック", NamedTextColor.YELLOW),
                        LoungeTexts.lore("操作: 中央ルーレット直スピン・手前プレートで画面を開く", NamedTextColor.GREEN)));
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    /** Null/air-safe furniture-item check used by every protection handler. */
    public static boolean isLoungeItem(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        return parsePlaceableType(item).isPresent();
    }

    /**
     * Pure token check behind {@link #isLoungeItem(ItemStack)}: true when the PDC place token
     * names a furniture type. Kept ItemStack-free so the decision logic is unit-testable
     * without a running server (Paper 26.2 ItemStack construction requires one).
     */
    public static boolean isLoungeItemToken(String token) {
        return parsePlaceToken(token).isPresent();
    }

    /**
     * Stamps the claim operation id onto a furniture item's PDC (null-safe no-op for null/air).
     * The delivery layer uses this tag so a crash-redelivery can detect an already-granted item
     * by operation id instead of granting a duplicate.
     */
    public static ItemStack tagClaimOpId(ItemStack item, java.util.UUID opId) {
        if (item == null || item.getType().isAir() || opId == null || !item.hasItemMeta()) {
            return item;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        meta.getPersistentDataContainer().set(KEY_CLAIM_OP_ID, PersistentDataType.STRING, opId.toString());
        item.setItemMeta(meta);
        return item;
    }

    /** Reads the claim operation id stamped by {@link #tagClaimOpId}; empty for null/air/untagged items. */
    public static Optional<java.util.UUID> readClaimOpId(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        String raw = meta.getPersistentDataContainer().get(KEY_CLAIM_OP_ID, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(java.util.UUID.fromString(raw.trim()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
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
