package dev.fugu.companion.client.ui;

import java.util.Locale;
import java.util.Map;

/**
 * Pure Java authoritative color tokens and contrast helpers for the Minecraft-native Fugu UI
 * design system (matching {@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md}).
 */
public final class McUiPalette {
    // Screen backdrop & generic_54-style stone container panel
    public static final int SCREEN_DIM_TOP = 0x90101010;
    public static final int SCREEN_DIM_BOTTOM = 0xA8101010;
    public static final int PANEL_BG = 0xFFC6C6C6;
    public static final int STONE_GRAIN_TINT = 0x1CFFFFFF;
    public static final int PANEL_OUTLINE = 0xFF000000;
    public static final int PANEL_BEVEL_LIGHT = 0xFFFFFFFF;
    public static final int PANEL_BEVEL_DARK = 0xFF555555;
    public static final int DIVIDER_DARK = 0xFF555555;
    public static final int DIVIDER_LIGHT = 0xFFFFFFFF;
    public static final int CREATIVE_TAB_INACTIVE = 0xFFA6A6A6;
    public static final int CREATIVE_TAB_HOVER = 0xFFB8B8B8;
    public static final int CREATIVE_TAB_GOLD = 0xFFE0A838;

    // Recessed wells, 18x18 vanilla slots, dense slot tiles, stone cards & muted disabled buttons
    public static final int WELL_BG = 0xFF8B8B8B;
    public static final int SLOT_SHADOW = 0xFF373737;
    public static final int SLOT_LIGHT = 0xFFFFFFFF;
    public static final int SLOT_HOVER_OVERLAY = 0x68FFFFFF;
    public static final int SLOT_TILE_BG = 0xFFB6B6B6;
    public static final int SLOT_TILE_OUTLINE = 0xFF707070;
    public static final int SLOT_TILE_HOVER = 0xFFDAD4C2;
    public static final int SLOT_TILE_LOCKED = 0xFF9A9A9A;
    public static final int SLOT_TILE_LOCKED_OUTLINE = 0xFF5C5C5C;
    public static final int CARD_BG = 0xFFC6C6C6;
    public static final int CARD_BG_HOVER = 0xFFDAD6C8;
    public static final int CARD_BG_DISABLED = 0xFFA4A4A4;
    public static final int CARD_OUTLINE = 0xFF373737;
    public static final int CARD_OUTLINE_HOVER = 0xFFFFFFFF;
    public static final int CARD_BEVEL_LIGHT = 0xFFEAEAEA;
    public static final int CARD_BEVEL_DARK = 0xFF6B6B6B;
    public static final int DISABLED_BTN_BG = 0xFFA8A8A8;
    public static final int DISABLED_BTN_OUTLINE = 0xFF727272;
    public static final int DISABLED_BTN_LIGHT = 0xFFBEBEBE;
    public static final int DISABLED_BTN_DARK = 0xFF8E8E8E;
    public static final int DISABLED_BTN_TEXT = 0xFF4A4A4A;

    // Wood headers, lantern wood stall 3D stage, lectern parchment & dark micro-tags/counters
    public static final int WOOD_HEADER_TINT = 0xFFA4968A;
    public static final int WOOD_BORDER_DARK = 0xFF24170E;
    public static final int WOOD_BEVEL_LIGHT = 0xFF8E6442;
    public static final int WOOD_BEVEL_DARK = 0xFF362214;
    public static final int WOOD_HEADER_TEXT = 0xFFFFF7E6;
    public static final int STALL_WALL_TINT = 0xFF8A8075;
    public static final int STALL_AWNING_TINT = 0xFFB8A898;
    public static final int STALL_COUNTER_TINT = 0xFFC7B8A8;
    public static final int STALL_LANTERN_GLOW_INNER = 0x38FFB84D;
    public static final int STALL_LANTERN_GLOW_OUTER = 0x16FF9E2C;
    public static final int STAGE_BG_TOP = 0xFF1F1E1C;
    public static final int STAGE_BG_BOTTOM = 0xFF2E2C28;
    // Dark stage chips (rotate/reset toggles) and their hover state: dark surfaces intended
    // for DARK_TEXT_PRIMARY text at WCAG AA, unlike the light SLOT_TILE_HOVER parchment.
    public static final int STAGE_CHIP_BG = 0xFF26262A;
    public static final int STAGE_CHIP_HOVER_BG = 0xFF3A3A40;
    public static final int STAGE_FLOOR_SHADOW = 0x68000000;
    public static final int STAGE_BADGE_BG = 0xCC1E1D1B;
    public static final int PARCHMENT_BG = 0xFFECE4D0;
    public static final int PARCHMENT_BORDER = 0xFF5C5244;
    public static final int PARCHMENT_LIGHT = 0xFFF8F3E6;
    public static final int PARCHMENT_SHADOW = 0xFFD2C7AE;
    public static final int PARCHMENT_TEXT = 0xFF2B241B;
    public static final int PARCHMENT_THINKING = 0xFF7D4900;
    public static final int COUNTER_BG = 0xFF1A1A1C;
    public static final int MICRO_TAG_BG = 0xFF26262A;
    public static final int MICRO_TAG_SHADOW = 0xFF121214;
    public static final int MICRO_TAG_LIGHT = 0xFF48484E;

    // Light-surface semantic text (shadow=false)
    public static final int TEXT_TITLE = 0xFF404040;
    public static final int TEXT_PRIMARY = 0xFF222222;
    public static final int TEXT_SECONDARY = 0xFF555555;
    public static final int TEXT_MUTED = 0xFF6B6B6B;
    public static final int TEXT_ON_DISABLED = 0xFF333333;
    public static final int TEXT_PRICE_GOLD = 0xFF754400;
    public static final int TEXT_SELL_GREEN = 0xFF145E25;
    public static final int TEXT_ACCENT_BLUE = 0xFF1B5482;
    public static final int TEXT_DANGER = 0xFF680D0D;

    // High-contrast WCAG AA (>= 4.5:1) ink tokens on cream parchment (#EFEAD8 / #ECE4D0) and stone (#C6C6C6)
    public static final int CREAM_PARCHMENT_BG = 0xFFEFEAD8;
    public static final int INK_PRIMARY = 0xFF1E1E1E;
    public static final int INK_SECONDARY = 0xFF3F3F3F;
    public static final int INK_AMBER = 0xFF7A3B00;
    public static final int INK_GREEN = 0xFF14532D;
    public static final int INK_BLUE = 0xFF1E3A8A;
    public static final int INK_RED = 0xFF881337;
    // Dark ambers that stay >= 4.5:1 on SLOT_TILE_BG (#B6B6B6) where TEXT_PRICE_GOLD fails.
    public static final int INK_DARK_AMBER = 0xFF5A2B00;
    public static final int INK_DEEP_AMBER = 0xFF632E00;

    // Dark-surface text (shadow=true)
    public static final int DARK_TEXT_PRIMARY = 0xFFF2F2F2;
    public static final int DARK_TEXT_MUTED = 0xFFB8B4AA;
    public static final int DARK_GOLD = 0xFFFFAA00;
    public static final int DARK_YELLOW = 0xFFFFFF55;
    public static final int DARK_GREEN = 0xFF55FF55;
    public static final int DARK_AQUA = 0xFF55FFFF;
    public static final int DARK_RED = 0xFFFF5555;
    public static final int DARK_CORAL_RED = 0xFFFF6B6B;

    // Progress bars & active tab highlight
    public static final int BAR_TRACK = 0xFF555555;
    public static final int BAR_GOOD = 0xFF4CC348;
    public static final int BAR_MID = 0xFFD69B24;
    public static final int BAR_LOW = 0xFFC44040;
    public static final int BAR_HIGHLIGHT = 0x40FFFFFF;
    public static final int TAB_ACTIVE_GOLD = 0xFFD4961C;
    public static final int TAB_ACTIVE_LIGHT = 0xFFFFF4C2;

    // Muted Minecraft wool/banner dye accents (for 2px ribbon or subtle header strip only)
    public static final int ACCENT_NONE = 0;
    public static final int DEFAULT_TRADER_ACCENT = 0xFF3A7D44;
    private static final Map<String, Integer> TRADER_ACCENTS =
            Map.of(
                    "general", 0xFF3A7D44,
                    "blackmarket", 0xFF8C2D38,
                    "potion", 0xFF6E4494,
                    "weapons", 0xFF9E4B1E,
                    "armor", 0xFF3E618C,
                    "food", 0xFFA66321,
                    "ores", 0xFF247870,
                    "magic", 0xFF3B4D9B,
                    "blocks", 0xFF4E7A38);

    private McUiPalette() {}

    public static int traderAccent(String id) {
        if (id == null || id.isBlank()) {
            return DEFAULT_TRADER_ACCENT;
        }
        return TRADER_ACCENTS.getOrDefault(id.trim().toLowerCase(Locale.ROOT), DEFAULT_TRADER_ACCENT);
    }

    public static int moodBarColor(int mood) {
        if (mood >= 65) {
            return BAR_GOOD;
        }
        if (mood >= 35) {
            return BAR_MID;
        }
        return BAR_LOW;
    }

    public static int emotionBadgeColor(String emotion) {
        if (emotion == null || emotion.isBlank()) {
            return DARK_TEXT_MUTED;
        }
        return switch (emotion.trim().toUpperCase(Locale.ROOT)) {
            case "HAPPY" -> DARK_GREEN;
            case "THINKING" -> DARK_AQUA;
            case "ANNOYED" -> DARK_RED;
            case "DEAL" -> DARK_GOLD;
            default -> DARK_TEXT_MUTED;
        };
    }

    /**
     * Computes the WCAG 2.1 contrast ratio (1.0 to 21.0) between two opaque ARGB colors.
     */
    public static double contrastRatio(int fgArgb, int bgArgb) {
        double l1 = relativeLuminance(fgArgb);
        double l2 = relativeLuminance(bgArgb);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    /**
     * Computes WCAG 2.1 relative luminance (0.0 to 1.0) from the RGB channels of an ARGB color.
     */
    public static double relativeLuminance(int argb) {
        double r = linearizeChannel((argb >>> 16) & 0xFF);
        double g = linearizeChannel((argb >>> 8) & 0xFF);
        double b = linearizeChannel(argb & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    /**
     * Computes HSL saturation (0.0 to 1.0) from the RGB channels of an ARGB color.
     */
    public static double hslSaturation(int argb) {
        double r = ((argb >>> 16) & 0xFF) / 255.0;
        double g = ((argb >>> 8) & 0xFF) / 255.0;
        double b = (argb & 0xFF) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double delta = max - min;
        if (delta <= 1e-9) {
            return 0.0;
        }
        double lightness = (max + min) * 0.5;
        double denom = 1.0 - Math.abs(2.0 * lightness - 1.0);
        return denom <= 1e-9 ? 0.0 : delta / denom;
    }

    private static double linearizeChannel(int channel8Bit) {
        double c = channel8Bit / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
