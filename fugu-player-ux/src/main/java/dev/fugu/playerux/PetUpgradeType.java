package dev.fugu.playerux;

import org.bukkit.Material;

/** Per-pet PDC-backed permanent upgrade categories. */
public enum PetUpgradeType {
    ATTACK("attack", "攻撃力強化", Material.IRON_SWORD),
    HEALTH("health", "最大体力強化", Material.GOLDEN_APPLE),
    DEFENSE("defense", "防御軽減強化", Material.IRON_CHESTPLATE),
    SPEED("speed", "移動速度強化", Material.FEATHER),
    REGEN("regen", "自動回復強化", Material.GLISTERING_MELON_SLICE),
    PICKUP("pickup", "アイテム拾得", Material.HOPPER);

    private final String id;
    private final String displayName;
    private final Material icon;

    PetUpgradeType(String id, String displayName, Material icon) {
        this.id = id;
        this.displayName = displayName;
        this.icon = icon;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public Material icon() {
        return icon;
    }

    public static PetUpgradeType fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        for (PetUpgradeType type : values()) {
            if (type.name().equalsIgnoreCase(raw) || type.id.equalsIgnoreCase(raw)) {
                return type;
            }
        }
        return null;
    }
}
