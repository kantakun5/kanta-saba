package dev.fugu.cooking.catalog;

import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingRank;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure quality (★1..★3), buff scaling, and feast servings calculation.
 */
public final class QualityLogic {
    public record QualityInput(
            DishStation station,
            int minigameSuccesses,
            boolean soulCampfire,
            boolean preferredStationMatched,
            int cookRankLevel,
            List<SeasoningType> seasonings,
            FishBonusLogic.FishEvaluation fishEvaluation,
            boolean forceThreeStarsFromStation) {

        public QualityInput {
            station = station == null ? DishStation.CAULDRON : station;
            minigameSuccesses = Math.max(0, minigameSuccesses);
            cookRankLevel = Math.max(1, Math.min(10, cookRankLevel));
            seasonings = seasonings == null ? List.of() : List.copyOf(seasonings);
            fishEvaluation = fishEvaluation == null ? FishBonusLogic.FishEvaluation.NONE : fishEvaluation;
        }

        /** Backwards-compatible 7-argument constructor (station force-three-stars = false). */
        public QualityInput(
                DishStation station,
                int minigameSuccesses,
                boolean soulCampfire,
                boolean preferredStationMatched,
                int cookRankLevel,
                List<SeasoningType> seasonings,
                FishBonusLogic.FishEvaluation fishEvaluation) {
            this(station, minigameSuccesses, soulCampfire, preferredStationMatched,
                    cookRankLevel, seasonings, fishEvaluation, false);
        }
    }

    public record QualityResult(
            int rawScore,
            int finalScore,
            int stars,
            double durationMultiplier,
            boolean amplifierUpgrade,
            int extraDurationPercent,
            boolean forceThreeStars) {

        public List<BuffSpec> applyToBuffs(List<BuffSpec> baseBuffs, List<BuffSpec> extraBuffs) {
            List<BuffSpec> combined = new ArrayList<>();
            double totalMult = durationMultiplier * (1.0 + extraDurationPercent / 100.0);
            if (baseBuffs != null) {
                for (BuffSpec spec : baseBuffs) {
                    if (spec == null || !spec.hasPotionEffect()) {
                        continue;
                    }
                    int nextAmp = amplifierUpgrade ? spec.amplifier() + 1 : spec.amplifier();
                    int nextDur = (int) Math.round(spec.durationSeconds() * totalMult);
                    CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), nextAmp, nextDur, spec.satiety()))
                            .ifPresent(combined::add);
                }
            }
            if (extraBuffs != null) {
                for (BuffSpec spec : extraBuffs) {
                    if (spec == null || !spec.hasPotionEffect()) {
                        continue;
                    }
                    int nextDur = (int) Math.round(spec.durationSeconds() * totalMult);
                    CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), spec.amplifier(), nextDur, spec.satiety()))
                            .ifPresent(combined::add);
                }
            }
            return CookingBuffCaps.clampAll(combined);
        }
    }

    private QualityLogic() {}

    public static double effectiveMinigameTolerance(double baseTolerance, boolean soulCampfire) {
        return soulCampfire ? baseTolerance * 1.25 : baseTolerance;
    }

    public static int minigameScoreBonus(DishStation station, int successes) {
        if (successes <= 0) {
            return 0;
        }
        if (station == null) {
            return successes >= 3 ? 2 : 1;
        }
        return switch (station) {
            case CAULDRON, STONE_OVEN, SMOKER_HEARTH -> successes >= 2 ? 2 : 1;
            case SKILLET, CUTTING_BOARD, CAFE_COUNTER -> successes >= 3 ? 2 : 1;
        };
    }

    public static QualityResult evaluate(QualityInput input) {
        Objects.requireNonNull(input, "input");
        int score = minigameScoreBonus(input.station(), input.minigameSuccesses());
        if (input.preferredStationMatched()) {
            score += 1;
        }
        boolean forceThree = input.forceThreeStarsFromStation() || input.fishEvaluation().forceThreeStars();
        int extraDurPct = 0;
        for (SeasoningType seasoning : input.seasonings()) {
            score += seasoning.qualityBonus();
            extraDurPct += seasoning.durationBonusPercent();
            if (seasoning.forceThreeStars()) {
                forceThree = true;
            }
        }
        score += input.fishEvaluation().qualityBonus();

        CookingRank rank = CookingRank.forLevel(input.cookRankLevel());
        int rankBonus = 0;
        if (score > 0 && rank.qualityBonusPercent() > 0) {
            rankBonus = (int) Math.ceil(score * (rank.qualityBonusPercent() / 100.0));
        }
        int finalScore = score + rankBonus;
        int stars = forceThree ? 3 : (finalScore >= 4 ? 3 : (finalScore >= 2 ? 2 : 1));
        double mult = switch (stars) {
            case 3 -> 1.5;
            case 2 -> 1.25;
            default -> 1.0;
        };
        boolean ampUpgrade = stars >= 2;
        return new QualityResult(score, finalScore, stars, mult, ampUpgrade, extraDurPct, forceThree);
    }

    public static int computeFeastServings(
            int baseServings, int maxServings, int rankLevel, FishBonusLogic.FishEvaluation fishEval) {
        int base = Math.max(1, baseServings);
        int cap = Math.max(base, maxServings);
        int bonus = CookingRank.forLevel(rankLevel).extraFeastServings();
        if (fishEval != null) {
            bonus += fishEval.extraServings();
        }
        return Math.min(cap, base + bonus);
    }
}
