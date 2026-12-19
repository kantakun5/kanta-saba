package dev.fugu.paper.ticket;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Builds / reads gacha ticket ItemStacks (D-026 item identity includes rarity). */
public final class GachaTicketItems {
    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacySection();

    public static final NamespacedKey RARITY_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu:gacha_ticket_rarity"));
    public static final NamespacedKey IDENTITY_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu:gacha_ticket_id"));

    private GachaTicketItems() {}

    public static ItemStack create(GachaTicketRarity rarity, int count) {
        Objects.requireNonNull(rarity, "rarity");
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
     * B-279 A-8 (EC83) / D-2 (EC85): lore matches the real craft processing (9 same → 1 rank up;
     * 1 → 9 of one rank down). GOKUJO carries no fixed win percentage (config-driven; this side
     * intentionally holds no probability value).
     */
    static List<String> loreLines(GachaTicketRarity rarity) {
        if (rarity == GachaTicketRarity.GOKUJO) {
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

    public static Optional<GachaTicketRarity> readRarity(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        String raw =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(RARITY_KEY, PersistentDataType.STRING);
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(GachaTicketRarity.valueOf(raw));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
