package dev.fugu.rpg.hunt;

import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/** D-052 hunt ticket weights: none 35 / U 35 / R 22 / E 7 / L 1. */
public final class HuntTicketTable {
    public enum Ticket {
        NONE,
        UNCOMMON,
        RARE,
        EPIC,
        LEGENDARY;

        public Ticket bump() {
            return switch (this) {
                case NONE -> UNCOMMON;
                case UNCOMMON -> RARE;
                case RARE -> EPIC;
                case EPIC, LEGENDARY -> LEGENDARY;
            };
        }

        public String itemId() {
            return switch (this) {
                case NONE -> "";
                case UNCOMMON -> "fugu:gacha_ticket_uncommon";
                case RARE -> "fugu:gacha_ticket_rare";
                case EPIC -> "fugu:gacha_ticket_epic";
                case LEGENDARY -> "fugu:gacha_ticket_legendary";
            };
        }

        public String displayJa() {
            return switch (this) {
                case NONE -> "なし";
                case UNCOMMON -> "アンコモン";
                case RARE -> "レア";
                case EPIC -> "エピック";
                case LEGENDARY -> "レジェンダリー";
            };
        }
    }

    public record Roll(int coins, Ticket ticket) {}

    private HuntTicketTable() {}

    public static Ticket fromUnitRoll(int unit0to99) {
        if (unit0to99 < 0 || unit0to99 > 99) {
            throw new IllegalArgumentException("unit0to99 must be 0..99");
        }
        if (unit0to99 < 35) {
            return Ticket.NONE;
        }
        if (unit0to99 < 70) {
            return Ticket.UNCOMMON;
        }
        if (unit0to99 < 92) {
            return Ticket.RARE;
        }
        if (unit0to99 < 99) {
            return Ticket.EPIC;
        }
        return Ticket.LEGENDARY;
    }

    public static int coins(int unitInclusive, int minCoins, int maxCoins) {
        if (minCoins > maxCoins) {
            throw new IllegalArgumentException("minCoins > maxCoins");
        }
        int span = maxCoins - minCoins;
        if (unitInclusive < 0 || unitInclusive > span) {
            throw new IllegalArgumentException("coin unit out of range");
        }
        return minCoins + unitInclusive;
    }

    public static Roll roll(int minCoins, int maxCoins) {
        return roll(
                minCoins,
                maxCoins,
                ThreadLocalRandom.current().nextInt(100),
                ThreadLocalRandom.current());
    }

    public static Roll roll(int minCoins, int maxCoins, int ticketUnit, Random rng) {
        Objects.requireNonNull(rng, "rng");
        int span = maxCoins - minCoins;
        int coinUnit = span <= 0 ? 0 : rng.nextInt(span + 1);
        return new Roll(coins(coinUnit, minCoins, maxCoins), fromUnitRoll(ticketUnit));
    }
}
