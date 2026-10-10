package dev.fugu.mob;

import java.util.function.DoubleSupplier;

/** Ticket count from guaranteed base + Looting-style extra rolls. */
public final class RainbowMobLoot {
    private RainbowMobLoot() {}

    /**
     * One guaranteed ticket, plus one extra per successful looting roll (50% each — same as
     * {@code LootingEnchantListener}).
     */
    public static int ticketCount(int lootingRolls, DoubleSupplier rng) {
        int count = 1;
        int rolls = Math.max(0, lootingRolls);
        for (int i = 0; i < rolls; i++) {
            if (rng.getAsDouble() < 0.50) {
                count++;
            }
        }
        return count;
    }
}
