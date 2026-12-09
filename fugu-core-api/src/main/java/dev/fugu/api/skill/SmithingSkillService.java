package dev.fugu.api.skill;

import java.util.UUID;

/**
 * Pure-Java SPI connecting FuguEnchantBridge's Enchant Forge with the future Smithing life-skill
 * plugin.
 *
 * <p>When no life-skill provider is registered on Bukkit's ServicesManager, callers fall back to
 * {@link #NOOP} (level 1, zero bonuses). Once the Smithing skill plugin registers an
 * implementation, success bonuses, great-success bonuses, crit-fail/curse mitigation, and XP
 * notifications take effect automatically.
 */
public interface SmithingSkillService {
    /** Maximum success-rate bonus percentage points granted by Smithing skill. */
    double MAX_SUCCESS_BONUS_PCT = 30.0;

    /** Maximum great-success bonus percentage points granted by Smithing skill. */
    double MAX_GREAT_SUCCESS_BONUS_PCT = 15.0;

    /** Maximum critical-failure reduction percentage points (15% -> 7%). */
    double MAX_CRIT_FAIL_REDUCTION_PCT = 8.0;

    /** Maximum curse-transfer resistance factor (0.50 = halves curse risk). */
    double MAX_CURSE_RESIST_FACTOR = 0.50;

    /** Immutable record of a completed Enchant Forge attempt for life-skill XP awarding. */
    record ForgeAttemptRecord(
            UUID playerId,
            String outcome,
            int maxTargetLevel,
            int selectedEnchantCount,
            long costMinor,
            boolean curseInflicted,
            int resultingMaxLevel) {
        public ForgeAttemptRecord {
            outcome = outcome == null ? "" : outcome;
            maxTargetLevel = Math.max(0, maxTargetLevel);
            selectedEnchantCount = Math.max(0, selectedEnchantCount);
            costMinor = Math.max(0L, costMinor);
            resultingMaxLevel = Math.max(0, resultingMaxLevel);
        }
    }

    /** Default no-op provider used until a dedicated Smithing life-skill plugin is registered. */
    SmithingSkillService NOOP = new SmithingSkillService() {};

    /** Current Smithing skill level for {@code playerId} (1-based). */
    default int getSmithingLevel(UUID playerId) {
        return 1;
    }

    /** Additive success-rate bonus in percentage points, clamped to {@code [0, 30]}. */
    default double getSuccessBonusPct(UUID playerId) {
        return 0.0;
    }

    /** Additive great-success chance bonus within successful forges, clamped to {@code [0, 15]}. */
    default double getGreatSuccessBonusPct(UUID playerId) {
        return 0.0;
    }

    /** Reduction to critical-failure chance within failed forges, clamped to {@code [0, 8]}. */
    default double getCritFailReductionPct(UUID playerId) {
        return 0.0;
    }

    /** Multiplicative reduction factor for curse transfer risk, clamped to {@code [0, 0.50]}. */
    default double getCurseResistFactor(UUID playerId) {
        return 0.0;
    }

    /**
     * Notifies the Smithing life-skill provider that a forge attempt completed (success or fail)
     * so Smithing XP can be awarded. Implementations must never throw.
     */
    default void recordForgeAttempt(ForgeAttemptRecord record) {
        // no-op by default
    }
}
