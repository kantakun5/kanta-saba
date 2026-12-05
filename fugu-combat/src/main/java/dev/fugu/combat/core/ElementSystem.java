package dev.fugu.combat.core;

import java.util.Locale;

/** Pure rules for elemental reactions and non-negative biome/time affinities. */
public final class ElementSystem {
    public enum ReactionType {
        OVERLOAD("過負荷", 0.35, 3.0, 0),
        CATALYZE("激化", 0.30, 0.0, 0),
        BURN_SPREAD("燃焼拡散", 0.20, 2.5, 0),
        SHATTER("破魔", 0.25, 0.0, 8);

        private final String display;
        private final double damageMultiplier;
        private final double splashRadius;
        private final int soulRefund;

        ReactionType(String display, double damageMultiplier, double splashRadius, int soulRefund) {
            this.display = display;
            this.damageMultiplier = damageMultiplier;
            this.splashRadius = splashRadius;
            this.soulRefund = soulRefund;
        }

        public String display() {
            return display;
        }

        public double damageMultiplier() {
            return damageMultiplier;
        }

        public double splashRadius() {
            return splashRadius;
        }

        public int soulRefund() {
            return soulRefund;
        }
    }

    public enum BiomeAffinity {
        HOT,
        COLD,
        WET_STORM,
        LUSH,
        NEUTRAL
    }

    private ElementSystem() {}

    /** Resolves an elemental reaction for two distinct elements (order-independent). */
    public static ReactionType resolveReaction(ElementType aura, ElementType trigger) {
        if (aura == null || trigger == null || aura == trigger) {
            return null;
        }
        if (hasPair(aura, trigger, ElementType.FIRE, ElementType.LIGHTNING)
                || hasPair(aura, trigger, ElementType.ICE, ElementType.FIRE)
                || hasPair(aura, trigger, ElementType.ICE, ElementType.LIGHTNING)
                || hasPair(aura, trigger, ElementType.LIGHT, ElementType.LIGHTNING)) {
            return ReactionType.OVERLOAD;
        }
        if (hasPair(aura, trigger, ElementType.LIGHTNING, ElementType.NATURE)
                || hasPair(aura, trigger, ElementType.ICE, ElementType.NATURE)
                || hasPair(aura, trigger, ElementType.LIGHT, ElementType.NATURE)) {
            return ReactionType.CATALYZE;
        }
        if (hasPair(aura, trigger, ElementType.FIRE, ElementType.NATURE)
                || hasPair(aura, trigger, ElementType.FIRE, ElementType.LIGHT)) {
            return ReactionType.BURN_SPREAD;
        }
        if (aura == ElementType.DARK || trigger == ElementType.DARK
                || hasPair(aura, trigger, ElementType.LIGHT, ElementType.ICE)) {
            return ReactionType.SHATTER;
        }
        return null;
    }

    /** Returns a strictly non-negative (>= 0.0) biome/time bonus percent. */
    public static double biomeBonusPercent(ElementType element, BiomeAffinity affinity, boolean night) {
        if (element == null) {
            return 0.0;
        }
        BiomeAffinity aff = affinity == null ? BiomeAffinity.NEUTRAL : affinity;
        double bonus = switch (element) {
            case FIRE -> aff == BiomeAffinity.HOT ? 8.0 : 0.0;
            case ICE -> aff == BiomeAffinity.COLD ? 8.0 : 0.0;
            case LIGHTNING -> aff == BiomeAffinity.WET_STORM ? 8.0 : 0.0;
            case NATURE -> aff == BiomeAffinity.LUSH ? 8.0 : 0.0;
            case LIGHT -> !night ? 5.0 : 0.0;
            case DARK -> night ? 6.0 : 0.0;
        };
        return Math.max(0.0, bonus);
    }

    public static BiomeAffinity classifyBiome(String rawBiomeName, boolean storming) {
        if (storming) {
            return BiomeAffinity.WET_STORM;
        }
        if (rawBiomeName == null || rawBiomeName.isBlank()) {
            return BiomeAffinity.NEUTRAL;
        }
        String name = rawBiomeName.toLowerCase(Locale.ROOT);
        if (name.contains("desert")
                || name.contains("badlands")
                || name.contains("savanna")
                || name.contains("nether")
                || name.contains("basalt")
                || name.contains("crimson")
                || name.contains("warped")
                || name.contains("soul_sand")) {
            return BiomeAffinity.HOT;
        }
        if (name.contains("swamp")) {
            return BiomeAffinity.WET_STORM;
        }
        if (name.contains("snow")
                || name.contains("ice")
                || name.contains("frozen")
                || name.contains("grove")
                || name.contains("jagged_peaks")) {
            return BiomeAffinity.COLD;
        }
        if (name.contains("ocean")
                || name.contains("river")
                || name.contains("beach")) {
            return BiomeAffinity.WET_STORM;
        }
        if (name.contains("forest")
                || name.contains("jungle")
                || name.contains("lush")
                || name.contains("taiga")
                || name.contains("meadow")
                || name.contains("cherry")
                || name.contains("plains")) {
            return BiomeAffinity.LUSH;
        }
        return BiomeAffinity.NEUTRAL;
    }

    private static boolean hasPair(ElementType a, ElementType b, ElementType first, ElementType second) {
        return (a == first && b == second) || (a == second && b == first);
    }
}
