package dev.fugu.fishing;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.Material;

/**
 * Placeable Display Entity kits sold in the fishing shop (100% currency SINK).
 */
public enum DisplayKitKind {
    GYOTAKU("gyotaku", "魚拓フレーム", 1_500L, 1, Material.ITEM_FRAME, 1, "壁掛けサイズ比例魚拓 (最大1匹)"),
    AQUARIUM("aquarium", "ガラス水槽キット", 5_000L, 1, Material.LIGHT_BLUE_STAINED_GLASS, 5, "泳ぐ生体水槽 (最大5匹)");

    private final String id;
    private final String jaName;
    private final long priceCoins;
    private final int bundleCount;
    private final Material material;
    private final int maxFish;
    private final String description;

    DisplayKitKind(
            String id,
            String jaName,
            long priceCoins,
            int bundleCount,
            Material material,
            int maxFish,
            String description) {
        this.id = id;
        this.jaName = jaName;
        this.priceCoins = priceCoins;
        this.bundleCount = bundleCount;
        this.material = material;
        this.maxFish = maxFish;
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

    public int maxFish() {
        return maxFish;
    }

    public String description() {
        return description;
    }

    public static Optional<DisplayKitKind> fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (DisplayKitKind kind : values()) {
            if (kind.id.equals(normalized) || kind.name().equalsIgnoreCase(normalized)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
