package dev.fugu.fishing;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.Material;

/**
 * Consumable fishing baits sold in the fishing shop (100% currency SINK).
 */
public enum BaitType {
    WORM("worm", "ミミズ餌", 50L, 10, Material.BROWN_DYE, "Rare以上率 +3%"),
    GLOW_LURE("glow_lure", "発光ルアー", 250L, 10, Material.GLOW_INK_SAC, "夜・洞窟・深海系2倍 & Rare以上率 +4%"),
    MAGMA_BAIT("magma_bait", "耐火マグマ餌", 400L, 10, Material.MAGMA_CREAM, "ネザー溶岩 Rare以上率 +8% & 待ち時間 -20%"),
    GOLDEN_CHUM("golden_chum", "黄金撒き餌", 800L, 5, Material.GOLD_NUGGET, "サイズ平均 +20% & Legendary +1%");

    private final String id;
    private final String jaName;
    private final long priceCoins;
    private final int bundleCount;
    private final Material material;
    private final String description;

    BaitType(
            String id,
            String jaName,
            long priceCoins,
            int bundleCount,
            Material material,
            String description) {
        this.id = id;
        this.jaName = jaName;
        this.priceCoins = priceCoins;
        this.bundleCount = bundleCount;
        this.material = material;
        this.description = description;
    }

    public String id() {
        return id;
    }

    public String jaName() {
        return jaName;
    }

    public long priceCoins() {
        return priceCoins;
    }

    public int bundleCount() {
        return bundleCount;
    }

    public Material material() {
        return material;
    }

    public String description() {
        return description;
    }

    public static Optional<BaitType> fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (BaitType type : values()) {
            if (type.id.equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
