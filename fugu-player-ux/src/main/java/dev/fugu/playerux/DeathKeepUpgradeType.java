package dev.fugu.playerux;

import org.bukkit.Material;

/** Permanent player-scoped upgrade categories for DeathKeep. */
public enum DeathKeepUpgradeType {
    DISCOUNT("discount", "買い戻し割引", Material.GOLD_INGOT),
    TTL("ttl", "保管期限延長", Material.CLOCK),
    FREE_SLOTS("free-slots", "高額無料キープ枠", Material.NETHER_STAR);

    private final String configKey;
    private final String displayName;
    private final Material icon;

    DeathKeepUpgradeType(String configKey, String displayName, Material icon) {
        this.configKey = configKey;
        this.displayName = displayName;
        this.icon = icon;
    }

    public String configKey() {
        return configKey;
    }

    public String displayName() {
        return displayName;
    }

    public Material icon() {
        return icon;
    }

    public static DeathKeepUpgradeType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        for (DeathKeepUpgradeType type : values()) {
            if (type.name().equalsIgnoreCase(raw) || type.configKey.equalsIgnoreCase(raw)) {
                return type;
            }
        }
        if ("free_slots".equalsIgnoreCase(raw)) {
            return FREE_SLOTS;
        }
        return null;
    }
}
