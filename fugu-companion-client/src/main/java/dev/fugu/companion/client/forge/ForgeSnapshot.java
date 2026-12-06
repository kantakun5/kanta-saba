package dev.fugu.companion.client.forge;

import java.util.List;

/** Immutable S2C snapshot for the Enchant Forge Companion UI ({@code fugu:forge_s2c}, FFG1 v1). */
public record ForgeSnapshot(
        String phase,
        String anvilWorld,
        int anvilX,
        int anvilY,
        int anvilZ,
        long balanceMinor,
        int currencyScale,
        int playerXpLevel,
        int smithingLevel,
        double smithingSuccessBonusPct,
        double smithingGreatBonusPct,
        double smithingCritFailRedPct,
        double smithingCurseResistPct,
        int selectedBaseSlot,
        int selectedMaterialSlot,
        List<SlotEntry> inventorySlots,
        List<EnchantRow> baseEnchants,
        List<MaterialEnchantChoice> materialEnchants,
        ForgePreview preview,
        ForgeSequence sequence,
        String termsFingerprint,
        String notice,
        boolean noticeError) {

    public static final String PHASE_PREP = "PREP";
    public static final String PHASE_FORGING = "FORGING";
    public static final String PHASE_RESULT = "RESULT";

    public static final String OUTCOME_NONE = "NONE";
    public static final String OUTCOME_GREAT_SUCCESS = "GREAT_SUCCESS";
    public static final String OUTCOME_SUCCESS = "SUCCESS";
    public static final String OUTCOME_FAIL = "FAIL";
    public static final String OUTCOME_CRIT_FAIL = "CRIT_FAIL";

    public static final String DRAMA_STEADY = "STEADY";
    public static final String DRAMA_BACK_AND_FORTH = "BACK_AND_FORTH";
    public static final String DRAMA_COMEBACK_WIN = "COMEBACK_WIN";
    public static final String DRAMA_HEARTBREAK_FAIL = "HEARTBREAK_FAIL";

    public ForgeSnapshot {
        phase = normalizePhase(phase);
        anvilWorld = anvilWorld == null ? "" : anvilWorld;
        currencyScale = Math.max(0, Math.min(4, currencyScale));
        playerXpLevel = Math.max(0, playerXpLevel);
        smithingLevel = Math.max(1, smithingLevel);
        inventorySlots = inventorySlots == null ? List.of() : List.copyOf(inventorySlots);
        baseEnchants = baseEnchants == null ? List.of() : List.copyOf(baseEnchants);
        materialEnchants = materialEnchants == null ? List.of() : List.copyOf(materialEnchants);
        preview = preview == null ? ForgePreview.empty() : preview;
        termsFingerprint = termsFingerprint == null ? "" : termsFingerprint;
        notice = notice == null ? "" : notice;
    }

    public static String normalizePhase(String raw) {
        if (PHASE_FORGING.equals(raw) || PHASE_RESULT.equals(raw)) {
            return raw;
        }
        return PHASE_PREP;
    }

    public SlotEntry findSlot(int invSlot) {
        if (invSlot < 0) {
            return null;
        }
        for (SlotEntry entry : inventorySlots) {
            if (entry.slot() == invSlot) {
                return entry;
            }
        }
        return null;
    }

    public record SlotEntry(
            int slot,
            String materialKey,
            String displayName,
            int count,
            boolean baseEligible,
            boolean materialEligible,
            boolean cursed,
            boolean gachaPrize,
            int durabilityPct,
            int enchantCount,
            String enchantSummary) {
        public SlotEntry {
            materialKey = materialKey == null ? "minecraft:iron_sword" : materialKey;
            displayName = displayName == null ? "" : displayName;
            count = Math.max(1, count);
            durabilityPct = Math.max(-1, Math.min(100, durabilityPct));
            enchantCount = Math.max(0, enchantCount);
            enchantSummary = enchantSummary == null ? "" : enchantSummary;
        }
    }

    public record EnchantRow(String key, String jaName, int level, boolean cursed) {
        public EnchantRow {
            key = key == null ? "" : key;
            jaName = jaName == null ? key : jaName;
            level = Math.max(1, level);
        }
    }

    public record MaterialEnchantChoice(
            String key,
            String jaName,
            int materialLevel,
            int baseLevel,
            int previewNormalLevel,
            int previewGreatLevel,
            long singleCostMinor,
            boolean selected,
            boolean selectable,
            String conflictReason) {
        public MaterialEnchantChoice {
            key = key == null ? "" : key;
            jaName = jaName == null ? key : jaName;
            materialLevel = Math.max(1, materialLevel);
            baseLevel = Math.max(0, baseLevel);
            previewNormalLevel = Math.max(1, previewNormalLevel);
            previewGreatLevel = Math.max(1, previewGreatLevel);
            singleCostMinor = Math.max(0L, singleCostMinor);
            conflictReason = conflictReason == null ? "" : conflictReason;
        }
    }

    public record ForgePreview(
            boolean canStart,
            String blockReason,
            int selectedCount,
            int maxTargetLevel,
            double baseSuccessPct,
            double multiPenaltyPct,
            double smithingBonusPct,
            double finalSuccessPct,
            double greatSuccessPct,
            double critFailPct,
            boolean materialHasCurse,
            double curseRiskSuccessPct,
            double curseRiskFailPct,
            double curseRiskCritFailPct,
            long totalCostMinor,
            int requiredXpLevels,
            boolean hasEnoughCoins,
            boolean hasEnoughXp) {
        public ForgePreview {
            blockReason = blockReason == null ? "" : blockReason;
            selectedCount = Math.max(0, selectedCount);
            maxTargetLevel = Math.max(0, maxTargetLevel);
            totalCostMinor = Math.max(0L, totalCostMinor);
            requiredXpLevels = Math.max(0, requiredXpLevels);
        }

        public static ForgePreview empty() {
            return new ForgePreview(
                    false,
                    "ベース装備と素材を選んでください",
                    0,
                    0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    10.0,
                    15.0,
                    false,
                    0.0,
                    0.0,
                    0.0,
                    0L,
                    0,
                    true,
                    true);
        }
    }

    public record ForgeSequence(
            long attemptId,
            String outcome,
            String dramaPattern,
            int totalDurationMs,
            int[] strikeTimesMs,
            int[] tugPositions,
            String baseMaterialKey,
            String baseDisplayName,
            String matMaterialKey,
            String matDisplayName,
            String resultHeadline,
            String resultDetail,
            boolean curseInflicted,
            String degradedEnchantJa,
            int degradedFromLv,
            int degradedToLv,
            int durabilityLostPct) {
        public ForgeSequence {
            outcome = outcome == null ? OUTCOME_NONE : outcome;
            dramaPattern = dramaPattern == null ? DRAMA_STEADY : dramaPattern;
            totalDurationMs = Math.max(1000, Math.min(10000, totalDurationMs));
            strikeTimesMs = strikeTimesMs == null ? new int[0] : strikeTimesMs.clone();
            tugPositions = tugPositions == null ? new int[0] : tugPositions.clone();
            baseMaterialKey = baseMaterialKey == null ? "minecraft:iron_sword" : baseMaterialKey;
            baseDisplayName = baseDisplayName == null ? "" : baseDisplayName;
            matMaterialKey = matMaterialKey == null ? "minecraft:enchanted_book" : matMaterialKey;
            matDisplayName = matDisplayName == null ? "" : matDisplayName;
            resultHeadline = resultHeadline == null ? "" : resultHeadline;
            resultDetail = resultDetail == null ? "" : resultDetail;
            degradedEnchantJa = degradedEnchantJa == null ? "" : degradedEnchantJa;
            degradedFromLv = Math.max(0, degradedFromLv);
            degradedToLv = Math.max(0, degradedToLv);
            durabilityLostPct = Math.max(0, Math.min(100, durabilityLostPct));
        }

        public int[] strikeTimesCopy() {
            return strikeTimesMs.clone();
        }

        public int[] tugPositionsCopy() {
            return tugPositions.clone();
        }

        public boolean isWin() {
            return OUTCOME_GREAT_SUCCESS.equals(outcome) || OUTCOME_SUCCESS.equals(outcome);
        }

        public boolean isGreat() {
            return OUTCOME_GREAT_SUCCESS.equals(outcome);
        }

        public boolean isCritFail() {
            return OUTCOME_CRIT_FAIL.equals(outcome);
        }
    }
}
