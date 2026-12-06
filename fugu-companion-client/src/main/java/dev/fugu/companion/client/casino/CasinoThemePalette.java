package dev.fugu.companion.client.casino;

/**
 * High-dopamine VIP Las Vegas / Balatro Gold-Velvet Neon palette exclusively authorized for the
 * Fugu Casino Reborn screen ({@code B-170}).
 */
public final class CasinoThemePalette {
    // Deep Midnight Velvet & Felt surfaces
    public static final int BG_BACKDROP = 0xC805030C;
    public static final int CABINET_BG = 0xF50E081C;
    public static final int PANEL_DARK = 0xFF150D29;
    public static final int PANEL_ELEVATED = 0xFF1E1338;
    public static final int PANEL_HOVER = 0xFF2B1C4F;
    public static final int FELT_EMERALD = 0xFF0B2D22;
    public static final int FELT_EMERALD_INNER = 0xFF0F3D2D;
    public static final int HEADER_BG = 0xFF1A0E30;
    public static final int FOOTER_BG = 0xFF120A22;

    // 24K Metallic Gold
    public static final int GOLD_BRIGHT = 0xFFFFE57F;
    public static final int GOLD = 0xFFFFD24A;
    public static final int GOLD_DEEP = 0xFFD4961C;
    public static final int GOLD_BORDER_DIM = 0xFF6B4C18;

    // Electric Neon Accents
    public static final int NEON_CYAN = 0xFF00F0FF;
    public static final int NEON_CYAN_DARK = 0xFF004F5E;
    public static final int NEON_MAGENTA = 0xFFFF2E93;
    public static final int NEON_MAGENTA_DARK = 0xFF5A0D35;
    public static final int NEON_EMERALD = 0xFF2BFF88;
    public static final int NEON_EMERALD_DARK = 0xFF0B4D2B;
    public static final int NEON_CRIMSON = 0xFFFF3355;
    public static final int NEON_CRIMSON_DARK = 0xFF5A0F1D;
    public static final int NEON_PURPLE = 0xFFB366FF;

    // High-contrast crisp text inks on dark velvet
    public static final int INK_WHITE = 0xFFFFFFFF;
    public static final int INK_CREAM = 0xFFFFF4D6;
    public static final int INK_MUTED = 0xFFA99BC7;
    public static final int INK_DARK = 0xFF140D22;

    // Playing card face colors
    public static final int CARD_IVORY = 0xFFFAF6EE;
    public static final int CARD_SHADOW = 0x66000000;
    public static final int CARD_RED = 0xFFD91E36;
    public static final int CARD_BLACK = 0xFF1A1626;
    public static final int CARD_BACK_BLUE = 0xFF1A2A6C;
    public static final int CARD_BACK_GOLD = 0xFFE6B84C;

    // Roulette pocket colors
    public static final int ROULETTE_RED = 0xFFD92638;
    public static final int ROULETTE_BLACK = 0xFF1A1726;
    public static final int ROULETTE_GREEN = 0xFF00C968;

    private CasinoThemePalette() {}

    /** Computes an electric HSV rainbow ARGB color for FEVER border & confetti effects. */
    public static int rainbowArgb(float hue01, float sat, float val, int alpha) {
        float h = ((hue01 % 1.0f) + 1.0f) % 1.0f;
        float c = val * sat;
        float x = c * (1.0f - Math.abs((h * 6.0f) % 2.0f - 1.0f));
        float m = val - c;
        float rf, gf, bf;
        int sector = (int) (h * 6.0f);
        switch (sector) {
            case 0 -> { rf = c; gf = x; bf = 0; }
            case 1 -> { rf = x; gf = c; bf = 0; }
            case 2 -> { rf = 0; gf = c; bf = x; }
            case 3 -> { rf = 0; gf = x; bf = c; }
            case 4 -> { rf = x; gf = 0; bf = c; }
            default -> { rf = c; gf = 0; bf = x; }
        }
        int r = Math.min(255, Math.max(0, Math.round((rf + m) * 255f)));
        int g = Math.min(255, Math.max(0, Math.round((gf + m) * 255f)));
        int b = Math.min(255, Math.max(0, Math.round((bf + m) * 255f)));
        int a = Math.min(255, Math.max(0, alpha));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static int withAlpha(int rgb, int alpha) {
        return ((Math.min(255, Math.max(0, alpha)) & 0xFF) << 24) | (rgb & 0x00FFFFFF);
    }

    public static int lerpColor(int a, int b, float t) {
        float c = Math.max(0f, Math.min(1f, t));
        int aa = (a >>> 24) & 0xFF;
        int ar = (a >>> 16) & 0xFF;
        int ag = (a >>> 8) & 0xFF;
        int ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF;
        int br = (b >>> 16) & 0xFF;
        int bg = (b >>> 8) & 0xFF;
        int bb = b & 0xFF;
        int oa = Math.round(aa + (ba - aa) * c);
        int or = Math.round(ar + (br - ar) * c);
        int og = Math.round(ag + (bg - ag) * c);
        int ob = Math.round(ab + (bb - ab) * c);
        return (oa << 24) | (or << 16) | (og << 8) | ob;
    }
}
