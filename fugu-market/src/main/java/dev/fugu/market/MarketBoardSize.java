package dev.fugu.market;

import java.util.List;
import java.util.Locale;

/**
 * Wall-mounted real-time market board dimensions (each tile is 128x128 map pixels).
 */
public enum MarketBoardSize {
    SIZE_1X1("1x1", 1, 1, "1×1 コンパクト", 100_000L),
    SIZE_2X2("2x2", 2, 2, "2×2 チャート", 300_000L),
    SIZE_4X4("4x4", 4, 4, "4×4 大型ウォール", 1_000_000L),
    SIZE_6X2("6x2", 6, 2, "6×2 横長ティッカー", 800_000L),
    SIZE_2X6("2x6", 2, 6, "2×6 縦長タワー", 800_000L);

    public static final int TILE_PIXELS = 128;
    public static final List<String> TOKENS = List.of("1x1", "2x2", "4x4", "6x2", "2x6");

    private final String token;
    private final int width;
    private final int height;
    private final String displayName;
    private final long defaultPriceMinor;

    MarketBoardSize(String token, int width, int height, String displayName, long defaultPriceMinor) {
        this.token = token;
        this.width = width;
        this.height = height;
        this.displayName = displayName;
        this.defaultPriceMinor = defaultPriceMinor;
    }

    public String token() {
        return token;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int tileCount() {
        return width * height;
    }

    public int pixelWidth() {
        return width * TILE_PIXELS;
    }

    public int pixelHeight() {
        return height * TILE_PIXELS;
    }

    public String displayName() {
        return displayName;
    }

    public long defaultPriceMinor() {
        return defaultPriceMinor;
    }

    public static MarketBoardSize parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT).replace('×', 'x').replace('*', 'x');
        return switch (norm) {
            case "1x1" -> SIZE_1X1;
            case "2x2" -> SIZE_2X2;
            case "4x4" -> SIZE_4X4;
            case "6x2", "2x6w", "6x2w" -> SIZE_6X2;
            case "2x6", "2x6h", "2x6v" -> SIZE_2X6;
            default -> null;
        };
    }
}
