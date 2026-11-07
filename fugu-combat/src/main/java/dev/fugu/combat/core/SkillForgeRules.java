package dev.fugu.combat.core;

/** Pure rules for the Hunter skill forge. */
public final class SkillForgeRules {
    public static final int MAX_LEVEL = 5;
    public static final int EVOLUTION_COST = 4;

    private SkillForgeRules() {}

    /** Proofs gained by dismantling one skill item. */
    public static int proofsFor(Rarity rarity) {
        if (rarity == null) {
            return 1;
        }
        return switch (rarity) {
            case COMMON -> 1;
            case RARE -> 2;
            case EPIC -> 3;
            case LEGENDARY -> 4;
        };
    }

    /** Proofs needed to go from {@code currentLevel} to the next level. */
    public static int upgradeCost(int currentLevel) {
        if (currentLevel < 1 || currentLevel >= MAX_LEVEL) {
            return 0;
        }
        return switch (currentLevel) {
            case 1, 2 -> 1;
            case 3 -> 2;
            case 4 -> 3;
            default -> 0;
        };
    }

    public static boolean canUpgrade(int level, int proofs) {
        int cost = upgradeCost(level);
        return cost > 0 && proofs >= cost;
    }

    public static boolean canEvolve(int level, boolean evolved, int proofs) {
        return level >= MAX_LEVEL && !evolved && proofs >= EVOLUTION_COST;
    }
}
