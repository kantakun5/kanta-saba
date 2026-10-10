package dev.fugu.paper.ticket;

import java.util.Locale;
import java.util.Optional;

/** Gacha ticket rarities (D-026 + event tiers). Item id: {@code fugu:gacha_ticket_<rarity>}. */
public enum GachaTicketRarity {
    COMMON("§7", "§7コモン", 10001, true),
    UNCOMMON("§a", "§aアンコモン", 10002, true),
    RARE("§b", "§bレア", 10003, true),
    EPIC("§d", "§dエピック", 10004, true),
    LEGENDARY("§6", "§6レジェンダリー", 10005, true),
    ULTIMATE("§5", "§5アルティメット", 10006, false),
    GODLIKE("§3", "§3ゴッド", 10007, false),
    DIRT("§8", "§8ダート", 10008, false),
    MORIMORI("§2", "§2かんたもりもり", 10009, false),
    POTETO("§e", "§eポテト", 10010, false),
    GOKUJO("§c", "§c§l極上", 10011, false);

    private final String color;
    private final String rarityLabel;
    private final int customModelData;
    private final boolean chestLoot;

    GachaTicketRarity(String color, String rarityLabel, int customModelData, boolean chestLoot) {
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

    /** D-030 chest drops (independent per rarity roll). */
    public boolean chestLoot() {
        return chestLoot;
    }

    public String entitlementPayloadJson(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1");
        }
        return "{\"id\":\"" + itemId() + "\",\"count\":" + count + "}";
    }

    public String titleCase() {
        String n = name().toLowerCase(Locale.ROOT);
        return Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }

    public static Optional<GachaTicketRarity> fromItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        String key = itemId.trim().toLowerCase(Locale.ROOT);
        for (GachaTicketRarity r : values()) {
            if (r.itemId().equals(key)) {
                return Optional.of(r);
            }
        }
        return Optional.empty();
    }
}
