package dev.fugu.companion.client.craft;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import java.util.Objects;

/** Immutable crafting bench level, progression, and rarity odds snapshot synced from Paper. */
public record WorkbenchPanelSnapshot(
        int level,
        int maxLevel,
        int craftCount,
        int currentThreshold,
        int nextThreshold,
        int toNext,
        List<RarityOdds> odds) {
    public static final int RARITY_COUNT = 5;

    /** Rarity probability pair in 0.1% integer units (0..1000). */
    public record RarityOdds(int currentTenths, int nextTenths) {
        public RarityOdds {
            if (currentTenths < 0 || currentTenths > 1000) {
                throw new IllegalArgumentException("currentTenths out of range: " + currentTenths);
            }
            if (nextTenths < 0 || nextTenths > 1000) {
                throw new IllegalArgumentException("nextTenths out of range: " + nextTenths);
            }
        }

        public int deltaTenths() {
            return nextTenths - currentTenths;
        }
    }

    public WorkbenchPanelSnapshot {
        if (maxLevel < 1 || maxLevel > WorkbenchProtocolCodec.MAX_LEVEL_CAP) {
            throw new IllegalArgumentException("maxLevel out of range: " + maxLevel);
        }
        if (level < 1 || level > maxLevel) {
            throw new IllegalArgumentException("level out of range: " + level);
        }
        if (craftCount < 0) {
            throw new IllegalArgumentException("craftCount must be >= 0: " + craftCount);
        }
        if (currentThreshold < 0 || nextThreshold < currentThreshold) {
            throw new IllegalArgumentException(
                    "invalid thresholds: " + currentThreshold + ".." + nextThreshold);
        }
        if (toNext < 0) {
            throw new IllegalArgumentException("toNext must be >= 0: " + toNext);
        }
        Objects.requireNonNull(odds, "odds");
        if (odds.size() != RARITY_COUNT) {
            throw new IllegalArgumentException("odds size must be " + RARITY_COUNT + ": " + odds.size());
        }
        odds = List.copyOf(odds);
    }

    public boolean isMaxLevel() {
        return level >= maxLevel;
    }

    public float progressRatio() {
        if (isMaxLevel()) {
            return 1.0f;
        }
        int span = nextThreshold - currentThreshold;
        if (span <= 0) {
            return 1.0f;
        }
        int gained = Math.max(0, craftCount - currentThreshold);
        return Math.max(0.0f, Math.min(1.0f, (float) gained / (float) span));
    }

    public static String formatTenths(int tenths) {
        int clamped = Math.max(0, Math.min(1000, tenths));
        return (clamped / 10) + "." + (clamped % 10) + "%";
    }

    public static String formatSignedDeltaTenths(int deltaTenths) {
        if (deltaTenths == 0) {
            return "±0.0%";
        }
        int abs = Math.abs(deltaTenths);
        String sign = deltaTenths > 0 ? "+" : "-";
        return sign + (abs / 10) + "." + (abs % 10) + "%";
    }

    public static String rarityLabel(int index, boolean compact) {
        return switch (index) {
            case 0 -> "コモン";
            case 1 -> compact ? "アンコモ" : "アンコモン";
            case 2 -> "レア";
            case 3 -> "エピック";
            case 4 -> compact ? "伝説" : "レジェンド";
            default -> "";
        };
    }

    /** High-contrast dark ink on #C6C6C6 stone panel (>= 5.0:1 WCAG AA across all 5 rarities). */
    public static int rarityColorArgb(int index) {
        return switch (index) {
            case 0 -> 0xFF2F2F2F;
            case 1 -> 0xFF124D29;
            case 2 -> 0xFF0B3D91;
            case 3 -> 0xFF5B1486;
            case 4 -> 0xFF5E3700;
            default -> McUiPalette.INK_PRIMARY;
        };
    }

    public static int levelBarColorArgb(int level) {
        if (level >= 5) {
            return McUiPalette.CREATIVE_TAB_GOLD;
        }
        return switch (level) {
            case 4 -> 0xFF8A4BB8;
            case 3 -> 0xFF3A75B8;
            case 2 -> McUiPalette.BAR_GOOD;
            default -> 0xFF6F9368;
        };
    }

    public static int headerAccentArgb(int level) {
        if (level >= 5) {
            return McUiPalette.CREATIVE_TAB_GOLD;
        }
        return switch (level) {
            case 4 -> 0xFF9C5EC7;
            case 3 -> 0xFF4B89D6;
            case 2 -> McUiPalette.BAR_GOOD;
            default -> 0xFF9E9E9E;
        };
    }
}
