package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidTreasureGenerator.LootEntry;
import dev.fugu.raid.RaidTreasureGenerator.LootStack;
import dev.fugu.raid.RaidTreasureGenerator.MobDropEntry;
import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Pure-Java contract tests for {@link RaidTreasureGenerator}: tier weight sums, analytical
 * expected chest values, vanilla max-stack-size bounds, rollsMultiplier clamping, same-seed
 * determinism, and all 11 mob archetype drop tables.
 */
final class RaidTreasureGeneratorTest {
    private static final double VALUE_EPSILON = 1e-5;

    private static final RaidLootTier[] LOOT_TIERS = {
        RaidLootTier.TIER_1_FACILITY,
        RaidLootTier.TIER_2_ARCHIVE,
        RaidLootTier.TIER_3_VAULT,
        RaidLootTier.TIER_4_ELITE_VAULT
    };

    @Test
    void tierWeightSumsAndAnalyticalExpectedChestValuesMatchSpec() {
        assertEquals(0, RaidTreasureGenerator.totalWeight(RaidLootTier.NONE));
        assertTrue(RaidTreasureGenerator.entries(RaidLootTier.NONE).isEmpty());
        assertEquals(0.0, RaidTreasureGenerator.expectedRollValue(RaidLootTier.NONE), 1e-12);
        assertEquals(0.0, RaidTreasureGenerator.expectedChestValue(RaidLootTier.NONE), 1e-12);
        assertTrue(RaidTreasureGenerator.rollChest(RaidLootTier.NONE, 42L).isEmpty());

        assertEquals(129, RaidTreasureGenerator.totalWeight(RaidLootTier.TIER_1_FACILITY));
        assertEquals(107, RaidTreasureGenerator.totalWeight(RaidLootTier.TIER_2_ARCHIVE));
        assertEquals(87, RaidTreasureGenerator.totalWeight(RaidLootTier.TIER_3_VAULT));
        assertEquals(76, RaidTreasureGenerator.totalWeight(RaidLootTier.TIER_4_ELITE_VAULT));

        assertEquals(
                827.888372,
                RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_1_FACILITY),
                VALUE_EPSILON);
        assertEquals(
                1717.396262,
                RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_2_ARCHIVE),
                VALUE_EPSILON);
        assertEquals(
                3908.103448,
                RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_3_VAULT),
                VALUE_EPSILON);
        assertEquals(
                11505.263158,
                RaidTreasureGenerator.expectedChestValue(RaidLootTier.TIER_4_ELITE_VAULT),
                VALUE_EPSILON);

        // Independently recompute each tier's weight sum and analytical expectation from entries.
        for (RaidLootTier tier : LOOT_TIERS) {
            List<LootEntry> entries = RaidTreasureGenerator.entries(tier);
            assertFalse(entries.isEmpty(), tier.name());
            int weightSum = 0;
            double weightedValueSum = 0.0;
            for (LootEntry entry : entries) {
                weightSum += entry.weight();
                double avgAmount = (entry.minAmount() + entry.maxAmount()) / 2.0;
                assertEquals(avgAmount, entry.expectedAmount(), 1e-12);
                assertEquals(entry.oracleUnitPrice() * avgAmount, entry.expectedValue(), 1e-12);
                weightedValueSum += entry.weight() * entry.oracleUnitPrice() * avgAmount;
            }
            assertEquals(weightSum, RaidTreasureGenerator.totalWeight(tier), tier.name());
            double rollEv = weightedValueSum / weightSum;
            assertEquals(rollEv, RaidTreasureGenerator.expectedRollValue(tier), 1e-9, tier.name());
            double avgRolls =
                    (RaidTreasureGenerator.minRolls(tier) + RaidTreasureGenerator.maxRolls(tier))
                            / 2.0;
            assertEquals(
                    rollEv * avgRolls,
                    RaidTreasureGenerator.expectedChestValue(tier),
                    1e-9,
                    tier.name());
        }
    }

    @Test
    void allEntriesAndRolledStacksStayWithinVanillaMaxStackSize() {
        assertEquals(1, Material.TOTEM_OF_UNDYING.getMaxStackSize());
        assertEquals(16, Material.ENDER_PEARL.getMaxStackSize());

        for (RaidLootTier tier : LOOT_TIERS) {
            for (LootEntry entry : RaidTreasureGenerator.entries(tier)) {
                int maxStack = entry.material().getMaxStackSize();
                assertTrue(maxStack >= 1, entry.material().name());
                assertTrue(
                        entry.minAmount() >= 1 && entry.minAmount() <= entry.maxAmount(),
                        tier + " " + entry.material());
                assertTrue(
                        entry.maxAmount() <= maxStack,
                        tier
                                + " "
                                + entry.material()
                                + " maxAmount="
                                + entry.maxAmount()
                                + " > maxStack="
                                + maxStack);
            }
        }

        for (RaidMobArchetype archetype : RaidMobArchetype.values()) {
            for (MobDropEntry entry : RaidTreasureGenerator.mobDropEntries(archetype)) {
                int maxStack = entry.material().getMaxStackSize();
                assertTrue(entry.minAmount() >= 1 && entry.minAmount() <= entry.maxAmount());
                assertTrue(
                        entry.maxAmount() <= maxStack,
                        archetype + " " + entry.material() + " exceeds maxStack");
            }
        }

        double[] multipliers = {0.25, 1.0, 3.0};
        for (RaidLootTier tier : LOOT_TIERS) {
            for (double mult : multipliers) {
                for (long seed = -50L; seed < 150L; seed++) {
                    List<LootStack> stacks = RaidTreasureGenerator.rollChest(tier, seed, mult);
                    assertFalse(stacks.isEmpty(), tier + " mult=" + mult + " seed=" + seed);
                    for (LootStack stack : stacks) {
                        int maxStack = stack.material().getMaxStackSize();
                        assertTrue(
                                stack.amount() >= 1 && stack.amount() <= maxStack,
                                "rolled stack out of maxStackSize: " + stack + " max=" + maxStack);
                    }
                }
            }
        }
    }

    @Test
    void chestRollsAreDeterministicForSameSeed() {
        long[] seeds = {Long.MIN_VALUE, -99999L, -1L, 0L, 1L, 42L, 12345L, Long.MAX_VALUE};
        for (RaidLootTier tier : LOOT_TIERS) {
            for (long seed : seeds) {
                List<LootStack> first = RaidTreasureGenerator.rollChest(tier, seed);
                List<LootStack> second = RaidTreasureGenerator.rollChest(tier, seed);
                assertEquals(first, second, tier + " seed=" + seed);
                assertTrue(
                        first.size() >= tier.minRolls() && first.size() <= tier.maxRolls(),
                        tier + " roll count out of range: " + first.size());

                List<LootStack> scaledA = RaidTreasureGenerator.rollChest(tier, seed, 1.75);
                List<LootStack> scaledB = RaidTreasureGenerator.rollChest(tier, seed, 1.75);
                assertEquals(scaledA, scaledB, tier + " scaled seed=" + seed);
            }
        }
    }

    @Test
    void rollsMultiplierClampsHandlesNaNAndGuaranteesAtLeastOneRoll() {
        assertEquals(0.25, RaidTreasureGenerator.clampRollsMultiplier(0.0), 1e-12);
        assertEquals(0.25, RaidTreasureGenerator.clampRollsMultiplier(-5.0), 1e-12);
        assertEquals(0.25, RaidTreasureGenerator.clampRollsMultiplier(0.25), 1e-12);
        assertEquals(1.0, RaidTreasureGenerator.clampRollsMultiplier(1.0), 1e-12);
        assertEquals(3.0, RaidTreasureGenerator.clampRollsMultiplier(3.0), 1e-12);
        assertEquals(3.0, RaidTreasureGenerator.clampRollsMultiplier(100.0), 1e-12);
        assertEquals(1.0, RaidTreasureGenerator.clampRollsMultiplier(Double.NaN), 1e-12);

        for (RaidLootTier tier : LOOT_TIERS) {
            for (long seed = 0L; seed < 200L; seed++) {
                List<LootStack> zeroMult = RaidTreasureGenerator.rollChest(tier, seed, 0.0);
                List<LootStack> minMult = RaidTreasureGenerator.rollChest(tier, seed, 0.25);
                assertEquals(minMult, zeroMult, "0.0 must clamp to 0.25");
                assertTrue(zeroMult.size() >= 1, "minimum 1 roll must be guaranteed");

                List<LootStack> hugeMult = RaidTreasureGenerator.rollChest(tier, seed, 100.0);
                List<LootStack> maxMult = RaidTreasureGenerator.rollChest(tier, seed, 3.0);
                assertEquals(maxMult, hugeMult, "100.0 must clamp to 3.0");
                assertTrue(
                        hugeMult.size() >= tier.minRolls() * 3
                                && hugeMult.size() <= tier.maxRolls() * 3,
                        tier + " 3x rolls out of range: " + hugeMult.size());

                List<LootStack> nanMult = RaidTreasureGenerator.rollChest(tier, seed, Double.NaN);
                List<LootStack> defaultMult = RaidTreasureGenerator.rollChest(tier, seed, 1.0);
                assertEquals(defaultMult, nanMult, "NaN must default to 1.0");
            }
        }
    }

    @Test
    void allElevenMobArchetypesDropGuaranteedItemsDeterministicallyAndTriggerRareDrops() {
        RaidMobArchetype[] archetypes = RaidMobArchetype.values();
        assertEquals(16, archetypes.length, "catalog must define 16 mob archetypes (11 base + 5 Abyss)");

        // Verify key rare-drop basis-point probabilities from the catalog specification.
        assertHasMobDrop(RaidMobArchetype.ELITE_FORGE_CHAMPION, Material.NETHERITE_INGOT, 50);
        assertHasMobDrop(RaidMobArchetype.ELITE_FORGE_CHAMPION, Material.NETHERITE_SCRAP, 2_500);
        assertHasMobDrop(RaidMobArchetype.VAULT_PIGLIN_BRUTE, Material.NETHERITE_SCRAP, 200);
        assertHasMobDrop(RaidMobArchetype.ELITE_VAULT_KNIGHT, Material.NETHER_STAR, 300);
        assertHasMobDrop(RaidMobArchetype.ELITE_VAULT_KNIGHT, Material.ECHO_SHARD, 5_000);
        assertHasMobDrop(RaidMobArchetype.FACILITY_GUARD_ZOMBIE, Material.IRON_INGOT, 2_500);

        int trials = 25_000;
        for (RaidMobArchetype archetype : archetypes) {
            List<MobDropEntry> entries = RaidTreasureGenerator.mobDropEntries(archetype);
            assertFalse(entries.isEmpty(), archetype.name());
            assertTrue(entries.get(0).guaranteed(), archetype + " slot 0 must be 100% guaranteed");

            // Same-seed determinism check.
            for (long seed = -25L; seed < 75L; seed++) {
                assertEquals(
                        RaidTreasureGenerator.rollMobDrop(archetype, seed),
                        RaidTreasureGenerator.rollMobDrop(archetype, seed),
                        archetype + " seed=" + seed);
            }

            // Multi-seed statistical presence check for guaranteed and rare entries.
            int[] hits = new int[entries.size()];
            for (int trial = 0; trial < trials; trial++) {
                long seed = 1_000_000L * archetype.ordinal() + trial;
                List<LootStack> rolled = RaidTreasureGenerator.rollMobDrop(archetype, seed);
                for (int idx = 0; idx < entries.size(); idx++) {
                    MobDropEntry entry = entries.get(idx);
                    LootStack matched = findMaterial(rolled, entry.material());
                    if (matched != null) {
                        assertTrue(
                                matched.amount() >= entry.minAmount()
                                        && matched.amount() <= entry.maxAmount(),
                                archetype + " " + entry.material() + " amount=" + matched.amount());
                        hits[idx]++;
                    } else if (entry.guaranteed()) {
                        throw new AssertionError(
                                "Guaranteed drop missing for "
                                        + archetype
                                        + " material="
                                        + entry.material()
                                        + " seed="
                                        + seed);
                    }
                }
            }

            for (int idx = 0; idx < entries.size(); idx++) {
                MobDropEntry entry = entries.get(idx);
                if (entry.guaranteed()) {
                    assertEquals(trials, hits[idx], archetype + " guaranteed " + entry.material());
                } else {
                    assertTrue(
                            hits[idx] > 0,
                            "Rare drop never appeared in "
                                    + trials
                                    + " trials: "
                                    + archetype
                                    + " "
                                    + entry.material()
                                    + " ("
                                    + entry.chanceBasisPoints()
                                    + " bps)");
                    assertTrue(
                            hits[idx] < trials,
                            "Probabilistic drop triggered 100% of trials: "
                                    + archetype
                                    + " "
                                    + entry.material());
                }
            }
        }
    }

    private static void assertHasMobDrop(
            RaidMobArchetype archetype, Material material, int expectedBasisPoints) {
        for (MobDropEntry entry : RaidTreasureGenerator.mobDropEntries(archetype)) {
            if (entry.material() == material && entry.chanceBasisPoints() == expectedBasisPoints) {
                return;
            }
        }
        throw new AssertionError(
                "Missing expected mob drop "
                        + material
                        + " ("
                        + expectedBasisPoints
                        + " bps) for "
                        + archetype);
    }

    private static LootStack findMaterial(List<LootStack> stacks, Material material) {
        for (LootStack stack : stacks) {
            if (stack.material() == material) {
                return stack;
            }
        }
        return null;
    }
}
