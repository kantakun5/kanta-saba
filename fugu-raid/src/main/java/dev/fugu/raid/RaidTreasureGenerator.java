package dev.fugu.raid;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import org.bukkit.Material;

/**
 * Pure-Java deterministic treasure and mob-drop generator for B-130 P5.
 *
 * <p>All tables, row orders, weights, amount ranges, oracle unit prices, and drop probabilities
 * follow {@code B-130-P5-CATALOG.md} sections 3 and 4 verbatim.
 */
public final class RaidTreasureGenerator {
    public static final double MIN_ROLLS_MULTIPLIER = 0.25;
    public static final double MAX_ROLLS_MULTIPLIER = 3.0;
    public static final int CHANCE_DENOMINATOR = 10_000;

    private static final long CHEST_SEED_SALT = 0x9E3779B97F4A7C15L;
    private static final long MOB_DROP_SEED_SALT = 0xD6E8FEB86659FD93L;

    private static final Map<RaidLootTier, TierTable> TIER_TABLES;
    private static final Map<RaidMobArchetype, List<MobDropEntry>> MOB_DROP_TABLES;
    private static final Map<Material, Double> ORACLE_UNIT_PRICES;

    static {
        EnumMap<RaidLootTier, TierTable> tiers = new EnumMap<>(RaidLootTier.class);
        tiers.put(RaidLootTier.NONE, TierTable.empty());
        tiers.put(
                RaidLootTier.TIER_1_FACILITY,
                TierTable.of(
                        List.of(
                                new LootEntry(Material.COPPER_INGOT, 18, 24, 48, 3.0),
                                new LootEntry(Material.REDSTONE, 18, 32, 64, 3.0),
                                new LootEntry(Material.LAPIS_LAZULI, 16, 24, 48, 4.0),
                                new LootEntry(Material.GLOWSTONE_DUST, 14, 16, 32, 4.0),
                                new LootEntry(Material.QUARTZ, 12, 16, 32, 6.0),
                                new LootEntry(Material.RAW_IRON, 10, 12, 24, 8.0),
                                new LootEntry(Material.IRON_INGOT, 10, 8, 16, 10.0),
                                new LootEntry(Material.AMETHYST_SHARD, 8, 8, 16, 10.0),
                                new LootEntry(Material.RAW_GOLD, 6, 6, 12, 20.0),
                                new LootEntry(Material.GOLD_INGOT, 5, 4, 8, 25.0),
                                new LootEntry(Material.REDSTONE_BLOCK, 4, 4, 8, 32.4),
                                new LootEntry(Material.AMETHYST_BLOCK, 4, 3, 6, 40.0),
                                new LootEntry(Material.PRISMARINE_CRYSTALS, 4, 4, 8, 40.0))));
        tiers.put(
                RaidLootTier.TIER_2_ARCHIVE,
                TierTable.of(
                        List.of(
                                new LootEntry(Material.GOLD_INGOT, 14, 8, 16, 25.0),
                                new LootEntry(Material.AMETHYST_BLOCK, 12, 4, 8, 40.0),
                                new LootEntry(Material.PRISMARINE_CRYSTALS, 12, 4, 8, 40.0),
                                new LootEntry(Material.EMERALD, 10, 3, 6, 80.0),
                                new LootEntry(Material.RAW_IRON_BLOCK, 8, 1, 3, 86.4),
                                new LootEntry(Material.ANGLER_POTTERY_SHERD, 7, 1, 2, 100.0),
                                new LootEntry(Material.IRON_BLOCK, 8, 1, 3, 108.0),
                                new LootEntry(Material.ENDER_PEARL, 8, 1, 3, 125.0),
                                new LootEntry(Material.RAW_GOLD_BLOCK, 6, 1, 2, 216.0),
                                new LootEntry(Material.NAUTILUS_SHELL, 4, 1, 2, 250.0),
                                new LootEntry(Material.BLAZE_ROD, 6, 1, 2, 250.0),
                                new LootEntry(Material.GOLDEN_APPLE, 4, 1, 2, 250.0),
                                new LootEntry(Material.GOLD_BLOCK, 5, 1, 2, 270.0),
                                new LootEntry(Material.DIAMOND, 3, 1, 2, 375.0))));
        tiers.put(
                RaidLootTier.TIER_3_VAULT,
                TierTable.of(
                        List.of(
                                new LootEntry(Material.EMERALD, 12, 4, 8, 80.0),
                                new LootEntry(Material.IRON_BLOCK, 10, 2, 4, 108.0),
                                new LootEntry(Material.NAUTILUS_SHELL, 8, 1, 3, 250.0),
                                new LootEntry(Material.GOLDEN_APPLE, 8, 1, 3, 250.0),
                                new LootEntry(Material.GOLD_BLOCK, 10, 1, 3, 270.0),
                                new LootEntry(Material.DIAMOND, 10, 1, 3, 375.0),
                                new LootEntry(Material.ECHO_SHARD, 7, 1, 2, 625.0),
                                new LootEntry(Material.GHAST_TEAR, 7, 1, 2, 625.0),
                                new LootEntry(Material.EMERALD_BLOCK, 6, 1, 2, 864.0),
                                new LootEntry(Material.HEART_OF_THE_SEA, 4, 1, 1, 1250.0),
                                new LootEntry(Material.ANCIENT_DEBRIS, 3, 1, 1, 2400.0),
                                new LootEntry(Material.NETHERITE_SCRAP, 2, 1, 1, 2500.0))));
        tiers.put(
                RaidLootTier.TIER_4_ELITE_VAULT,
                TierTable.of(
                        List.of(
                                new LootEntry(Material.DIAMOND, 14, 2, 4, 375.0),
                                new LootEntry(Material.ECHO_SHARD, 12, 1, 3, 625.0),
                                new LootEntry(Material.TOTEM_OF_UNDYING, 8, 1, 1, 625.0),
                                new LootEntry(Material.EMERALD_BLOCK, 10, 1, 3, 864.0),
                                new LootEntry(Material.HEART_OF_THE_SEA, 8, 1, 2, 1250.0),
                                new LootEntry(Material.ANCIENT_DEBRIS, 6, 1, 2, 2400.0),
                                new LootEntry(Material.NETHERITE_SCRAP, 6, 1, 2, 2500.0),
                                new LootEntry(Material.DIAMOND_BLOCK, 5, 1, 1, 4050.0),
                                new LootEntry(Material.ENCHANTED_GOLDEN_APPLE, 4, 1, 1, 5000.0),
                                new LootEntry(Material.NETHER_STAR, 2, 1, 1, 6250.0),
                                new LootEntry(Material.NETHERITE_INGOT, 1, 1, 1, 10000.0))));
        for (RaidLootTier tier : RaidLootTier.values()) {
            if (!tiers.containsKey(tier)) {
                throw new IllegalStateException("Missing loot table for tier: " + tier);
            }
        }
        TIER_TABLES = Map.copyOf(tiers);

        EnumMap<RaidMobArchetype, List<MobDropEntry>> mobDrops =
                new EnumMap<>(RaidMobArchetype.class);
        mobDrops.put(
                RaidMobArchetype.FACILITY_GUARD_ZOMBIE,
                List.of(
                        new MobDropEntry(Material.RAW_IRON, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.IRON_INGOT, 1, 1, 2_500)));
        mobDrops.put(
                RaidMobArchetype.FACILITY_MINER_SKELETON,
                List.of(
                        new MobDropEntry(Material.REDSTONE, 2, 2, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.QUARTZ, 1, 1, 3_500)));
        mobDrops.put(
                RaidMobArchetype.FACILITY_CAVE_SPIDER,
                List.of(
                        new MobDropEntry(Material.GLOWSTONE_DUST, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.PRISMARINE_CRYSTALS, 1, 1, 1_000)));
        mobDrops.put(
                RaidMobArchetype.ARCHIVE_HUSK,
                List.of(
                        new MobDropEntry(Material.GOLD_INGOT, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.EMERALD, 1, 1, 2_000)));
        mobDrops.put(
                RaidMobArchetype.ARCHIVE_STRAY,
                List.of(
                        new MobDropEntry(Material.LAPIS_LAZULI, 2, 2, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.ENDER_PEARL, 1, 1, 2_000)));
        mobDrops.put(
                RaidMobArchetype.ARCHIVE_PILLAGER,
                List.of(
                        new MobDropEntry(Material.EMERALD, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.GOLD_BLOCK, 1, 1, 1_000)));
        mobDrops.put(
                RaidMobArchetype.VAULT_WITHER_SKELETON,
                List.of(
                        new MobDropEntry(Material.GOLD_BLOCK, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.DIAMOND, 1, 1, 2_000)));
        mobDrops.put(
                RaidMobArchetype.VAULT_VINDICATOR,
                List.of(
                        new MobDropEntry(Material.GOLD_INGOT, 2, 2, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.EMERALD, 1, 1, 3_000)));
        mobDrops.put(
                RaidMobArchetype.VAULT_PIGLIN_BRUTE,
                List.of(
                        new MobDropEntry(Material.RAW_GOLD_BLOCK, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.NETHERITE_SCRAP, 1, 1, 200)));
        mobDrops.put(
                RaidMobArchetype.ELITE_VAULT_KNIGHT,
                List.of(
                        new MobDropEntry(Material.DIAMOND, 2, 2, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.ECHO_SHARD, 1, 1, 5_000),
                        new MobDropEntry(Material.NETHER_STAR, 1, 1, 300)));
        mobDrops.put(
                RaidMobArchetype.ELITE_FORGE_CHAMPION,
                List.of(
                        new MobDropEntry(Material.ANCIENT_DEBRIS, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.NETHERITE_SCRAP, 1, 1, 2_500),
                        new MobDropEntry(Material.NETHERITE_INGOT, 1, 1, 50)));
        mobDrops.put(
                RaidMobArchetype.ABYSS_VOID_STALKER,
                List.of(
                        new MobDropEntry(Material.ECHO_SHARD, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.AMETHYST_BLOCK, 1, 1, 3_500)));
        mobDrops.put(
                RaidMobArchetype.ABYSS_SHARD_ARCHER,
                List.of(
                        new MobDropEntry(Material.AMETHYST_SHARD, 2, 2, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.ENDER_PEARL, 1, 1, 3_000)));
        mobDrops.put(
                RaidMobArchetype.ABYSS_RIFT_ZEALOT,
                List.of(
                        new MobDropEntry(Material.DIAMOND, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.ECHO_SHARD, 1, 1, 3_000)));
        mobDrops.put(
                RaidMobArchetype.ELITE_ABYSS_REAPER,
                List.of(
                        new MobDropEntry(Material.ECHO_SHARD, 2, 2, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.ANCIENT_DEBRIS, 1, 1, 3_500),
                        new MobDropEntry(Material.NETHER_STAR, 1, 1, 500)));
        mobDrops.put(
                RaidMobArchetype.ELITE_VOID_SENTINEL,
                List.of(
                        new MobDropEntry(Material.ANCIENT_DEBRIS, 1, 1, CHANCE_DENOMINATOR),
                        new MobDropEntry(Material.NETHERITE_SCRAP, 1, 1, 3_500),
                        new MobDropEntry(Material.NETHERITE_INGOT, 1, 1, 100)));
        for (RaidMobArchetype archetype : RaidMobArchetype.values()) {
            List<MobDropEntry> entries = mobDrops.get(archetype);
            if (entries == null || entries.isEmpty()) {
                throw new IllegalStateException("Missing mob drop table for archetype: " + archetype);
            }
        }
        MOB_DROP_TABLES = Map.copyOf(mobDrops);

        EnumMap<Material, Double> prices = new EnumMap<>(Material.class);
        for (TierTable table : tiers.values()) {
            for (LootEntry entry : table.entries()) {
                prices.putIfAbsent(entry.material(), entry.oracleUnitPrice());
            }
        }
        ORACLE_UNIT_PRICES = Map.copyOf(prices);
    }

    /** Returns oracle unit value of {@code material}, or {@code 1.0} fallback for misc items. */
    public static double oracleUnitPrice(Material material) {
        if (material == null || material.isAir()) {
            return 0.0;
        }
        return ORACLE_UNIT_PRICES.getOrDefault(material, 1.0);
    }

    private RaidTreasureGenerator() {}

    /** Pure-Java rolled item stack carrying only a vanilla {@link Material} and positive amount. */
    public record LootStack(Material material, int amount) {
        public LootStack {
            Objects.requireNonNull(material, "material");
            if (amount <= 0) {
                throw new IllegalArgumentException("amount must be > 0: " + amount);
            }
        }
    }

    /** One weighted row in a chest loot tier table. */
    public record LootEntry(
            Material material, int weight, int minAmount, int maxAmount, double oracleUnitPrice) {
        public LootEntry {
            Objects.requireNonNull(material, "material");
            if (weight <= 0) {
                throw new IllegalArgumentException("weight must be > 0: " + weight);
            }
            if (minAmount <= 0) {
                throw new IllegalArgumentException("minAmount must be > 0: " + minAmount);
            }
            if (maxAmount < minAmount) {
                throw new IllegalArgumentException(
                        "maxAmount (" + maxAmount + ") < minAmount (" + minAmount + ")");
            }
            if (!Double.isFinite(oracleUnitPrice) || oracleUnitPrice < 0.0) {
                throw new IllegalArgumentException("invalid oracleUnitPrice: " + oracleUnitPrice);
            }
        }

        /** Uniform expected item count {@code (minAmount + maxAmount) / 2.0}. */
        public double expectedAmount() {
            return (minAmount + maxAmount) / 2.0;
        }

        /** Expected value of one roll hitting this entry. */
        public double expectedValue() {
            return oracleUnitPrice * expectedAmount();
        }
    }

    /** One independent drop entry for a raid mob archetype. */
    public record MobDropEntry(
            Material material, int minAmount, int maxAmount, int chanceBasisPoints) {
        public MobDropEntry {
            Objects.requireNonNull(material, "material");
            if (minAmount <= 0) {
                throw new IllegalArgumentException("minAmount must be > 0: " + minAmount);
            }
            if (maxAmount < minAmount) {
                throw new IllegalArgumentException(
                        "maxAmount (" + maxAmount + ") < minAmount (" + minAmount + ")");
            }
            if (chanceBasisPoints <= 0 || chanceBasisPoints > CHANCE_DENOMINATOR) {
                throw new IllegalArgumentException(
                        "chanceBasisPoints out of range 1.." + CHANCE_DENOMINATOR + ": " + chanceBasisPoints);
            }
        }

        public boolean guaranteed() {
            return chanceBasisPoints >= CHANCE_DENOMINATOR;
        }

        public double probability() {
            return chanceBasisPoints / (double) CHANCE_DENOMINATOR;
        }
    }

    private record TierTable(List<LootEntry> entries, int totalWeight, double weightedValueSum) {
        static TierTable empty() {
            return new TierTable(List.of(), 0, 0.0);
        }

        static TierTable of(List<LootEntry> entries) {
            List<LootEntry> immutable = List.copyOf(entries);
            int weightSum = 0;
            double valueSum = 0.0;
            for (LootEntry entry : immutable) {
                weightSum = Math.addExact(weightSum, entry.weight());
                valueSum += entry.weight() * entry.oracleUnitPrice() * entry.expectedAmount();
            }
            return new TierTable(immutable, weightSum, valueSum);
        }
    }

    /** Returns the immutable loot table entries for {@code tier} in exact catalog row order. */
    public static List<LootEntry> entries(RaidLootTier tier) {
        Objects.requireNonNull(tier, "tier");
        return tableFor(tier).entries();
    }

    /** Returns the exact integer weight sum for {@code tier} (0 for {@link RaidLootTier#NONE}). */
    public static int totalWeight(RaidLootTier tier) {
        Objects.requireNonNull(tier, "tier");
        return tableFor(tier).totalWeight();
    }

    /** Returns the minimum base rolls per chest for {@code tier}. */
    public static int minRolls(RaidLootTier tier) {
        Objects.requireNonNull(tier, "tier");
        return tier.minRolls();
    }

    /** Returns the maximum base rolls per chest for {@code tier}. */
    public static int maxRolls(RaidLootTier tier) {
        Objects.requireNonNull(tier, "tier");
        return tier.maxRolls();
    }

    /** Analytical expected value of a single weighted roll in {@code tier}. */
    public static double expectedRollValue(RaidLootTier tier) {
        Objects.requireNonNull(tier, "tier");
        TierTable table = tableFor(tier);
        if (table.totalWeight() == 0) {
            return 0.0;
        }
        return table.weightedValueSum() / table.totalWeight();
    }

    /** Analytical expected total value of one chest in {@code tier} at multiplier 1.0. */
    public static double expectedChestValue(RaidLootTier tier) {
        Objects.requireNonNull(tier, "tier");
        if (!tier.hasLoot()) {
            return 0.0;
        }
        double avgRolls = (tier.minRolls() + tier.maxRolls()) / 2.0;
        return expectedRollValue(tier) * avgRolls;
    }

    /**
     * Analytical expected total loot value prorated to an actual generated run chest composition
     * (NOT a fixed 24-chest reference composition), summing
     * {@code expectedChestValue(chest.lootTier()) * clampRollsMultiplier(rollsMultiplier)} over
     * every {@link RaidChestSpec} in {@code chests} (P2-04).
     */
    public static double expectedLootValue(List<RaidChestSpec> chests, double rollsMultiplier) {
        if (chests == null || chests.isEmpty()) {
            return 0.0;
        }
        double clamped =
                clampRollsMultiplier(Double.isFinite(rollsMultiplier) ? rollsMultiplier : 1.0);
        double total = 0.0;
        for (RaidChestSpec chest : chests) {
            if (chest != null) {
                total += expectedChestValue(chest.lootTier()) * clamped;
            }
        }
        return total;
    }

    /** Clamps {@code rollsMultiplier} to {@code [0.25, 3.0]}, defaulting {@code NaN} to {@code 1.0}. */
    public static double clampRollsMultiplier(double rollsMultiplier) {
        if (Double.isNaN(rollsMultiplier)) {
            return 1.0;
        }
        if (rollsMultiplier < MIN_ROLLS_MULTIPLIER) {
            return MIN_ROLLS_MULTIPLIER;
        }
        if (rollsMultiplier > MAX_ROLLS_MULTIPLIER) {
            return MAX_ROLLS_MULTIPLIER;
        }
        return rollsMultiplier;
    }

    /** Rolls one chest of {@code tier} deterministically at default {@code rollsMultiplier = 1.0}. */
    public static List<LootStack> rollChest(RaidLootTier tier, long lootSeed) {
        return rollChest(tier, lootSeed, 1.0);
    }

    /**
     * Rolls one chest of {@code tier} deterministically using a dedicated SplitMix64-mixed RNG.
     *
     * <p>Each roll independently selects an entry in exact catalog row order and returns a separate
     * {@link LootStack} so vanilla stack limits are never exceeded.
     */
    public static List<LootStack> rollChest(
            RaidLootTier tier, long lootSeed, double rollsMultiplier) {
        Objects.requireNonNull(tier, "tier");
        if (!tier.hasLoot()) {
            return List.of();
        }
        TierTable table = tableFor(tier);
        double clampedMultiplier = clampRollsMultiplier(rollsMultiplier);
        SplittableRandom rng = new SplittableRandom(mix64(lootSeed ^ CHEST_SEED_SALT));
        int baseRolls = rollUniformInt(rng, tier.minRolls(), tier.maxRolls());
        int rolls = Math.max(1, (int) Math.round(baseRolls * clampedMultiplier));
        List<LootStack> stacks = new ArrayList<>(rolls);
        for (int i = 0; i < rolls; i++) {
            int pick = rng.nextInt(table.totalWeight());
            LootEntry entry = selectEntry(table.entries(), pick);
            int amount = rollUniformInt(rng, entry.minAmount(), entry.maxAmount());
            stacks.add(new LootStack(entry.material(), amount));
        }
        return List.copyOf(stacks);
    }

    /** Returns the immutable mob drop entries for {@code archetype} in exact catalog row order. */
    public static List<MobDropEntry> mobDropEntries(RaidMobArchetype archetype) {
        Objects.requireNonNull(archetype, "archetype");
        List<MobDropEntry> entries = MOB_DROP_TABLES.get(archetype);
        if (entries == null) {
            throw new IllegalStateException("No mob drop table for archetype: " + archetype);
        }
        return entries;
    }

    /**
     * Rolls kill drops for {@code archetype} deterministically using a dedicated SplitMix64-mixed
     * RNG and exact basis-point probability checks ({@code nextInt(10_000) < chanceBasisPoints}).
     */
    public static List<LootStack> rollMobDrop(RaidMobArchetype archetype, long dropSeed) {
        Objects.requireNonNull(archetype, "archetype");
        List<MobDropEntry> entries = mobDropEntries(archetype);
        SplittableRandom rng = new SplittableRandom(mix64(dropSeed ^ MOB_DROP_SEED_SALT));
        List<LootStack> drops = new ArrayList<>(entries.size());
        for (MobDropEntry entry : entries) {
            if (entry.guaranteed() || rng.nextInt(CHANCE_DENOMINATOR) < entry.chanceBasisPoints()) {
                int amount = rollUniformInt(rng, entry.minAmount(), entry.maxAmount());
                drops.add(new LootStack(entry.material(), amount));
            }
        }
        return List.copyOf(drops);
    }

    /** Stafford variant 13 SplitMix64 bit finalizer for deterministic seed mixing. */
    public static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static TierTable tableFor(RaidLootTier tier) {
        TierTable table = TIER_TABLES.get(tier);
        if (table == null) {
            throw new IllegalStateException("No loot table configured for tier: " + tier);
        }
        return table;
    }

    private static LootEntry selectEntry(List<LootEntry> entries, int pick) {
        int cumulative = 0;
        for (LootEntry entry : entries) {
            cumulative += entry.weight();
            if (pick < cumulative) {
                return entry;
            }
        }
        throw new IllegalStateException("Weighted pick out of range: " + pick);
    }

    private static int rollUniformInt(SplittableRandom rng, int min, int max) {
        if (min == max) {
            return min;
        }
        return min + rng.nextInt(max - min + 1);
    }
}
