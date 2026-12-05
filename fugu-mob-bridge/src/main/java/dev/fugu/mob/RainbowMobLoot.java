package dev.fugu.mob;

import java.util.function.DoubleSupplier;

/** Ticket count from guaranteed base + Looting-style extra rolls. */
public final class RainbowMobLoot {
    public static final int DEFAULT_MAX_EXTRA_TICKETS = 15;
    static final int MAX_ROLL_ATTEMPTS = 1024;

    private RainbowMobLoot() {}

    /**
     * One guaranteed ticket, plus up to {@link #DEFAULT_MAX_EXTRA_TICKETS} extra tickets from
     * looting rolls (50% each — same as {@code LootingEnchantListener}).
     */
    public static int ticketCount(int lootingRolls, DoubleSupplier rng) {
        return ticketCount(lootingRolls, DEFAULT_MAX_EXTRA_TICKETS, rng);
    }

    /**
     * One guaranteed ticket, plus extra tickets from looting rolls capped at {@code maxExtraTickets}
     * and bounded in roll iterations so high-level enchants never stall the main thread.
     */
    public static int ticketCount(int lootingRolls, int maxExtraTickets, DoubleSupplier rng) {
        int capExtra = Math.max(0, maxExtraTickets);
        int rolls = Math.max(0, lootingRolls);
        if (capExtra == 0 || rolls == 0 || rng == null) {
            return 1;
        }
        int attempts = Math.min(rolls, MAX_ROLL_ATTEMPTS);
        int extra = 0;
        for (int i = 0; i < attempts; i++) {
            if (rng.getAsDouble() < 0.50) {
                extra++;
                if (extra >= capExtra) {
                    break;
                }
            }
        }
        return 1 + extra;
    }
}
