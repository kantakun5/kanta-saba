package dev.fugu.raid;

import java.util.Locale;
import java.util.Objects;

/** Four-tier difficulty and economy model for Fugu Raid Reborn (TIER_1 through TIER_4). */
public enum RaidTier {
    TIER_1(
            "Tier 1 偵察",
            2,
            900,
            1_000,
            600,
            false,
            "施設監督機「アイアン・ウォーデン」",
            10_000,
            15_000,
            2_000),
    TIER_2(
            "Tier 2 潜入",
            3,
            1_200,
            5_000,
            900,
            false,
            "古書庫の司書長「アーク・リッチ」",
            25_000,
            40_000,
            4_500),
    TIER_3(
            "Tier 3 深層",
            3,
            1_500,
            15_000,
            1_800,
            true,
            "炉心王「フォージ・タイタン」",
            50_000,
            80_000,
            8_000),
    TIER_4(
            "Tier 4 深淵",
            4,
            1_800,
            35_000,
            2_700,
            true,
            "深淵の監視者「ヴォイド・ソヴリン」",
            110_000,
            180_000,
            13_000);

    private final String displayName;
    private final int floors;
    private final int durationSeconds;
    private final long entryCostCoins;
    private final int cooldownSeconds;
    private final boolean hasMutator;
    private final String bossName;
    private final long expectedTreasureMin;
    private final long expectedTreasureMax;
    private final double soloBossHp;

    RaidTier(
            String displayName,
            int floors,
            int durationSeconds,
            long entryCostCoins,
            int cooldownSeconds,
            boolean hasMutator,
            String bossName,
            long expectedTreasureMin,
            long expectedTreasureMax,
            double soloBossHp) {
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.floors = floors;
        this.durationSeconds = durationSeconds;
        this.entryCostCoins = entryCostCoins;
        this.cooldownSeconds = cooldownSeconds;
        this.hasMutator = hasMutator;
        this.bossName = Objects.requireNonNull(bossName, "bossName");
        this.expectedTreasureMin = expectedTreasureMin;
        this.expectedTreasureMax = expectedTreasureMax;
        this.soloBossHp = soloBossHp;
    }

    public String displayName() {
        return displayName;
    }

    public int floors() {
        return floors;
    }

    public int durationSeconds() {
        return durationSeconds;
    }

    public long entryCostCoins() {
        return entryCostCoins;
    }

    public int cooldownSeconds() {
        return cooldownSeconds;
    }

    public boolean hasMutator() {
        return hasMutator;
    }

    public String bossName() {
        return bossName;
    }

    public long expectedTreasureMin() {
        return expectedTreasureMin;
    }

    public long expectedTreasureMax() {
        return expectedTreasureMax;
    }

    public double soloBossHp() {
        return soloBossHp;
    }

    /** Parses CLI arguments such as {@code tier1}, {@code t1}, {@code 1}, or {@code TIER_1}. */
    public static RaidTier fromArg(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace("-", "_");
        return switch (normalized) {
            case "tier1", "tier_1", "t1", "1" -> TIER_1;
            case "tier2", "tier_2", "t2", "2" -> TIER_2;
            case "tier3", "tier_3", "t3", "3" -> TIER_3;
            case "tier4", "tier_4", "t4", "4" -> TIER_4;
            default -> null;
        };
    }
}
