package dev.fugu.companion.client.cooking;

import java.util.Locale;

/** One dish visual ({@code ai:<combo>} or {@code u_<16hex>}) synced via {@code VISUAL_DATA}. */
public record CookingVisualData(
        String visualKey,
        int revision,
        String source,
        String ownerUuid,
        String dishName,
        String pngBase64,
        int pngWidth,
        int pngHeight,
        String vessel,
        String vesselColor,
        String vesselRimColor,
        String fillColor,
        String voxelJson) {

    public static final String SOURCE_AI = "ai";
    public static final String SOURCE_CUSTOM = "custom";

    public CookingVisualData {
        visualKey = visualKey == null ? "" : visualKey.trim();
        revision = Math.max(0, revision);
        source = normalizeSource(source);
        ownerUuid = safe(ownerUuid);
        dishName = safe(dishName);
        pngBase64 = safe(pngBase64);
        pngWidth = Math.max(0, pngWidth);
        pngHeight = Math.max(0, pngHeight);
        vessel = normalizeVessel(vessel);
        vesselColor = safe(vesselColor);
        vesselRimColor = safe(vesselRimColor);
        fillColor = safe(fillColor);
        voxelJson = safe(voxelJson);
    }

    public boolean hasVoxel() {
        return voxelJson != null && !voxelJson.isBlank();
    }

    public boolean hasPng() {
        return pngBase64 != null && !pngBase64.isBlank();
    }

    static String normalizeSource(String raw) {
        if (raw == null || raw.isBlank()) {
            return SOURCE_AI;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return SOURCE_CUSTOM.equals(low) ? SOURCE_CUSTOM : SOURCE_AI;
    }

    static String normalizeVessel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "plate";
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return switch (low) {
            case "board", "plate", "ramen", "skillet", "donabe", "cauldron", "parfait", "none" -> low;
            default -> "plate";
        };
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
