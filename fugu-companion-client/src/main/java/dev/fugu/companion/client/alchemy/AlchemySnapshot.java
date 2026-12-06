package dev.fugu.companion.client.alchemy;

import java.util.List;
import java.util.Locale;

/**
 * Immutable snapshot decoded from {@code fugu:alchemy_s2c} ({@code FAL1} v1).
 * Mirrors {@code docs/audits/2026-12-06-B-187-design.md} §3 field-for-field.
 */
public record AlchemySnapshot(
        boolean open,
        long seq,
        String tab,
        String selectedId,
        int rankLevel,
        String rankTitleJa,
        int xp,
        int nextRankXp,
        int concentrateChancePct,
        int discoveredCount,
        int totalFuguCount,
        boolean masterTitleUnlocked,
        boolean completionRewardClaimed,
        boolean minigameEnabled,
        int bottleCount,
        boolean hasNearbyCauldron,
        String cauldronSummary,
        List<String> cauldronIngredients,
        boolean cauldronStirring,
        String cauldronPreviewName,
        int cauldronPreviewRgb,
        List<FuguEntry> fuguEntries,
        List<VanillaEntry> vanillaEntries,
        List<ActiveEffect> activeEffects,
        String notice) {

    public static final String TAB_DEX = "DEX";
    public static final String TAB_VANILLA = "VANILLA";
    public static final String TAB_ACTIVE = "ACTIVE";
    public static final String TAB_CAULDRON = "CAULDRON";

    public static final int DEFAULT_LIQUID_RGB = 0x385DC6;

    public static final AlchemySnapshot EMPTY =
            new AlchemySnapshot(
                    false,
                    0L,
                    TAB_DEX,
                    "",
                    1,
                    "見習い錬金術師",
                    0,
                    100,
                    5,
                    0,
                    23,
                    false,
                    false,
                    true,
                    0,
                    false,
                    "",
                    List.of(),
                    false,
                    "",
                    DEFAULT_LIQUID_RGB,
                    List.of(),
                    List.of(),
                    List.of(),
                    "");

    public AlchemySnapshot {
        tab = normalizeTab(tab);
        selectedId = nonNull(selectedId);
        rankLevel = Math.max(1, rankLevel);
        rankTitleJa = nonNull(rankTitleJa);
        xp = Math.max(0, xp);
        nextRankXp = Math.max(1, nextRankXp);
        concentrateChancePct = Math.max(0, Math.min(100, concentrateChancePct));
        discoveredCount = Math.max(0, discoveredCount);
        totalFuguCount = Math.max(0, totalFuguCount);
        bottleCount = Math.max(0, bottleCount);
        cauldronSummary = nonNull(cauldronSummary);
        cauldronIngredients = cauldronIngredients == null ? List.of() : List.copyOf(cauldronIngredients);
        cauldronPreviewName = nonNull(cauldronPreviewName);
        liquidCheck(cauldronPreviewRgb);
        fuguEntries = fuguEntries == null ? List.of() : List.copyOf(fuguEntries);
        vanillaEntries = vanillaEntries == null ? List.of() : List.copyOf(vanillaEntries);
        activeEffects = activeEffects == null ? List.of() : List.copyOf(activeEffects);
        notice = nonNull(notice);
    }

    public record FuguEntry(
            String id,
            String nameJa,
            String shortNameJa,
            String summaryJa,
            String detailJa,
            int durationSec,
            int concentratedSec,
            long shopPrice,
            int liquidRgb,
            boolean discovered,
            int brewCount,
            boolean isNew,
            List<String> ingredients,
            List<String> ingredientNamesJa,
            boolean hasAllIngredients) {
        public FuguEntry {
            id = nonNull(id);
            nameJa = nonNull(nameJa);
            shortNameJa = nonNull(shortNameJa);
            summaryJa = nonNull(summaryJa);
            detailJa = nonNull(detailJa);
            durationSec = Math.max(0, durationSec);
            concentratedSec = Math.max(0, concentratedSec);
            shopPrice = Math.max(0L, shopPrice);
            brewCount = Math.max(0, brewCount);
            ingredients = ingredients == null ? List.of() : List.copyOf(ingredients);
            ingredientNamesJa = ingredientNamesJa == null ? List.of() : List.copyOf(ingredientNamesJa);
        }

        public String displayShortLabel() {
            if (!shortNameJa.isEmpty()) {
                return shortNameJa;
            }
            return nameJa.isEmpty() ? id : nameJa;
        }
    }

    public record VanillaEntry(
            String id,
            String nameJa,
            String summaryJa,
            int liquidRgb,
            List<String> ingredients,
            List<String> ingredientNamesJa,
            String modifiersJa,
            boolean hasAllIngredients) {
        public VanillaEntry {
            id = nonNull(id);
            nameJa = nonNull(nameJa);
            summaryJa = nonNull(summaryJa);
            ingredients = ingredients == null ? List.of() : List.copyOf(ingredients);
            ingredientNamesJa = ingredientNamesJa == null ? List.of() : List.copyOf(ingredientNamesJa);
            modifiersJa = nonNull(modifiersJa);
        }
    }

    public record ActiveEffect(
            String id,
            String nameJa,
            int remainingSec,
            int totalSec,
            int liquidRgb) {
        public ActiveEffect {
            id = nonNull(id);
            nameJa = nonNull(nameJa);
            remainingSec = Math.max(0, remainingSec);
            totalSec = Math.max(1, totalSec);
        }

        public float remainingRatio() {
            return Math.max(0f, Math.min(1f, remainingSec / (float) totalSec));
        }
    }

    public FuguEntry findFugu(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (FuguEntry entry : fuguEntries) {
            if (entry.id().equalsIgnoreCase(id)) {
                return entry;
            }
        }
        return null;
    }

    public VanillaEntry findVanilla(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (VanillaEntry entry : vanillaEntries) {
            if (entry.id().equalsIgnoreCase(id)) {
                return entry;
            }
        }
        return null;
    }

    public float rankProgressRatio() {
        if (nextRankXp <= 0) {
            return 1.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, xp / (float) nextRankXp));
    }

    public static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return TAB_DEX;
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return switch (up) {
            case TAB_DEX, TAB_VANILLA, TAB_ACTIVE, TAB_CAULDRON -> up;
            default -> TAB_DEX;
        };
    }

    public static String tabLabelJa(String tab) {
        return switch (normalizeTab(tab)) {
            case TAB_VANILLA -> "通常醸造";
            case TAB_ACTIVE -> "発動中";
            case TAB_CAULDRON -> "錬金釜";
            default -> "Fugu図鑑";
        };
    }

    public static String formatDuration(int sec) {
        int safe = Math.max(0, sec);
        if (safe < 60) {
            return safe + "s";
        }
        int min = safe / 60;
        int rem = safe % 60;
        if (rem == 0) {
            return min + "m";
        }
        return min + "m" + rem + "s";
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static void liquidCheck(int ignored) {}
}
