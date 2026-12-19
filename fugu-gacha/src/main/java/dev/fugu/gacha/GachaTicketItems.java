package dev.fugu.gacha;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Builds ticket ItemStacks (keys must match FuguCore GachaTicketItems). */
public final class GachaTicketItems {
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacySection();

    public static final NamespacedKey RARITY_KEY =
            NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    public static final NamespacedKey IDENTITY_KEY =
            NamespacedKey.fromString("fugu:gacha_ticket_id");

    public enum Rarity {
        COMMON("§7", "§7コモン", 10001, true),
        UNCOMMON("§a", "§aアンコモン", 10002, true),
        RARE("§b", "§bレア", 10003, true),
        EPIC("§d", "§dエピック", 10004, true),
        LEGENDARY("§6", "§6レジェンダリー", 10005, true),
        ULTIMATE("§5", "§5アルティメット", 10006, true),
        GODLIKE("§3", "§3ゴッド", 10007, true),
        DIRT("§8", "§8ダート", 10008, true),
        MORIMORI("§2", "§2かんたもりもり", 10009, true),
        POTETO("§e", "§eポテト", 10010, true),
        /** Real-world prize ticket (not enchant gacha). Craft: 9× MORIMORI. */
        GOKUJO("§c", "§c§l極上", 10011, false);

        private final String color;
        private final String rarityLabel;
        private final int customModelData;
        private final boolean chestLoot;

        Rarity(String color, String rarityLabel, int customModelData, boolean chestLoot) {
            this.color = color;
            this.rarityLabel = rarityLabel;
            this.customModelData = customModelData;
            this.chestLoot = chestLoot;
        }

        public String itemId() {
            return "fugu:gacha_ticket_" + name().toLowerCase(Locale.ROOT);
        }

        public String displayName() {
            return color + "ガチャチケット §8[§r" + rarityLabel + "§8]";
        }

        public String rarityLabel() {
            return rarityLabel;
        }

        public int customModelData() {
            return customModelData;
        }

        public boolean chestLoot() {
            return chestLoot;
        }

        public static Optional<Rarity> parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            try {
                return Optional.of(valueOf(raw.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                return Optional.empty();
            }
        }
    }

    private GachaTicketItems() {}

    public static ItemStack create(Rarity rarity, int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1");
        }
        ItemStack stack = new ItemStack(Material.PAPER, count);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(LEGACY.deserialize(rarity.displayName()));
        meta.setCustomModelData(rarity.customModelData());
        meta.lore(loreLines(rarity).stream().map(LEGACY::deserialize).toList());
        meta.getPersistentDataContainer()
                .set(RARITY_KEY, PersistentDataType.STRING, rarity.name());
        meta.getPersistentDataContainer()
                .set(IDENTITY_KEY, PersistentDataType.STRING, rarity.itemId());
        stack.setItemMeta(meta);
        return stack;
    }

    /**
     * B-279 A-8 (EC83) / D-2 (EC85): lore matches the real craft processing
     * ({@code GachaTicketUpgrade}: 9 same → 1 rank up; 1 → 9 of one rank down). GOKUJO carries
     * no fixed win percentage — the gate is server-config driven ({@code /gacha odds}).
     */
    static List<String> loreLines(Rarity rarity) {
        if (rarity == Rarity.GOKUJO) {
            return List.of(
                    "§7レアリティ: §r" + rarity.rarityLabel(),
                    "§6実物リターン抽選§7（エンチャント景品ではない）",
                    "§7メインハンド右クリックで1回抽選",
                    "§7当たり確率はサーバー設定に準拠（/gacha odds参照）→ 景品抽選 / それ以外ハズレ",
                    "§7作業台: かんたもりもり9枚→極上 / 極上1枚→かんたもりもり9枚",
                    "§8" + rarity.itemId());
        }
        return List.of(
                "§7レアリティ: §r" + rarity.rarityLabel(),
                "§7メインハンド右クリックでガチャ1回",
                "§7作業台: 同レア9枚→1ランク上 / 1枚→1ランク下×9枚",
                "§8" + rarity.itemId());
    }
}
