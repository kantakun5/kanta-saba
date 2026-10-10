package dev.fugu.rpg.hunt;

/** Lethal-hit and arena-death filters for Cho'Gath. No Bukkit. */
final class HuntDefeat {
    private HuntDefeat() {}

    static boolean lethal(double health, double absorption, double finalDamage) {
        return health + Math.max(0.0, absorption) - finalDamage <= 0.0;
    }

    /** Wall / void / fire etc. Boss must not vanilla-die to these. */
    static boolean environmental(String causeName) {
        if (causeName == null || causeName.isBlank()) {
            return false;
        }
        return switch (causeName) {
            case "SUFFOCATION",
                    "DROWNING",
                    "CRAMMING",
                    "VOID",
                    "FALL",
                    "CONTACT",
                    "FIRE",
                    "FIRE_TICK",
                    "LAVA",
                    "HOT_FLOOR",
                    "CAMPFIRE",
                    "FREEZE",
                    "WORLD_BORDER",
                    "STARVATION" -> true;
            default -> false;
        };
    }
}
