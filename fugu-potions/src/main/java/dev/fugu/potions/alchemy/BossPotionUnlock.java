package dev.fugu.potions.alchemy;

import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.potions.BossPotionSpecs;
import dev.fugu.potions.PotionKind;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java ALCHEMIST level unlock rules for the four boss slayer potions (B-268).
 * The existing config gate ({@code boss-potions.enabled}, default OFF) stays the top-level
 * switch; when it is ON, the basic three potions require ALCHEMIST Lv10 and the abyss
 * elixir requires Lv30. Non-boss kinds have no level requirement here (their existing
 * enablement is decided by the caller).
 */
public final class BossPotionUnlock {
    /** Required ALCHEMIST level for the basic three boss potions (and refined residues in general). */
    public static final int BASIC_LEVEL = 10;

    /** Required ALCHEMIST level for the abyss elixir and its two refined residues. */
    public static final int ABYSS_LEVEL = 30;

    private static final Map<String, Integer> REFINED_REQUIRED_LEVEL = buildRefinedRequiredLevels();

    private BossPotionUnlock() {}

    private static Map<String, Integer> buildRefinedRequiredLevels() {
        Map<String, Integer> map = new HashMap<>();
        for (BossPotionSpecs.Spec spec : BossPotionSpecs.specs()) {
            int required = requiredLevelForKind(spec.kind());
            for (String refinedId : spec.refinedIds()) {
                map.put(refinedId, required);
            }
        }
        return Map.copyOf(map);
    }

    /** ALCHEMIST level required for {@code kind}: 0 for non-boss kinds and null. */
    public static int requiredLevelForKind(PotionKind kind) {
        if (kind == null) {
            return 0;
        }
        return switch (kind) {
            case ABYSS_ELIXIR -> ABYSS_LEVEL;
            case BOSS_SLAYER_GUARD, BOSS_SLAYER_FOCUS, BOSS_SLAYER_PURGE -> BASIC_LEVEL;
            default -> 0;
        };
    }

    /**
     * ALCHEMIST level required to use the refined residue {@code refinedId}:
     * the abyss elixir residues (void sovereign / ashvald) require Lv30, every other
     * refined residue requires Lv10, and null/blank requires nothing.
     */
    public static int requiredLevelForRefinedId(String refinedId) {
        if (refinedId == null || refinedId.isBlank()) {
            return 0;
        }
        String norm = refinedId.strip().toLowerCase(Locale.ROOT);
        return REFINED_REQUIRED_LEVEL.getOrDefault(norm, BASIC_LEVEL);
    }

    /** Required level for one cauldron ingredient key ({@code refined:<id>} or a plain material key). */
    public static int requiredLevelForIngredientKey(String ingredientKey) {
        if (ingredientKey == null) {
            return 0;
        }
        return BossPotionSpecs.parseRefinedIngredientKey(ingredientKey)
                .map(BossPotionUnlock::requiredLevelForRefinedId)
                .orElse(0);
    }

    /** Maximum required level over a collection of cauldron ingredient keys (0 when none are refined). */
    public static int requiredLevelForIngredientKeys(Collection<String> ingredientKeys) {
        if (ingredientKeys == null || ingredientKeys.isEmpty()) {
            return 0;
        }
        int max = 0;
        for (String key : ingredientKeys) {
            max = Math.max(max, requiredLevelForIngredientKey(key));
        }
        return max;
    }

    /** Whether {@code alchemistLevel} unlocks {@code kind} (non-boss kinds are always unlocked). */
    public static boolean isUnlocked(PotionKind kind, int alchemistLevel) {
        if (kind == null) {
            return false;
        }
        if (!kind.isBossPrep()) {
            return true;
        }
        return alchemistLevel >= requiredLevelForKind(kind);
    }

    /** Whether {@code alchemistLevel} may insert/use the refined residue {@code refinedId}. */
    public static boolean isUnlockedForRefinedId(String refinedId, int alchemistLevel) {
        return alchemistLevel >= requiredLevelForRefinedId(refinedId);
    }

    /** Player-facing unlock hint for a required level (empty when nothing is required). */
    public static String unlockMessage(int requiredLevel) {
        return requiredLevel <= 0 ? "" : "錬金術師 Lv" + requiredLevel + " で解禁";
    }

    /**
     * Whether completing a boss-potion brew grants boss-processing XP: the config gate must
     * be ON, the brewed kind must be a boss slayer potion, and the produced count must be
     * within the recorded maximum (1..3 bottles, matching {@code boss_brew} in
     * {@link BossProcessingRewards}).
     */
    public static boolean shouldRecordBrewXp(boolean bossPotionsEnabled, PotionKind kind, int producedCount) {
        if (!bossPotionsEnabled || kind == null || !kind.isBossPrep()) {
            return false;
        }
        int maxCount = BossProcessingRewards.find(BossProcessingRewards.ACTION_BOSS_BREW)
                .map(BossProcessingRewards.Spec::maxCount)
                .orElse(3);
        return producedCount >= 1 && producedCount <= maxCount;
    }
}
