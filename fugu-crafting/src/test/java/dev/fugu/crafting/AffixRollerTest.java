package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AffixRollerTest {
    private final CraftTables tables = CraftTables.defaults();
    private final AffixRoller roller = new AffixRoller();

    @Test
    void levelOneWeightBoundaries() {
        double[] weights = tables.weightsFor(1);
        assertEquals(Rarity.COMMON, AffixRoller.pickRarity(weights, 0.0));
        assertEquals(Rarity.COMMON, AffixRoller.pickRarity(weights, 0.599));
        assertEquals(Rarity.UNCOMMON, AffixRoller.pickRarity(weights, 0.60));
        assertEquals(Rarity.RARE, AffixRoller.pickRarity(weights, 0.85));
        assertEquals(Rarity.EPIC, AffixRoller.pickRarity(weights, 0.95));
        assertEquals(Rarity.LEGENDARY, AffixRoller.pickRarity(weights, 0.99));
    }

    @Test
    void levelFiveWeightBoundaries() {
        double[] weights = tables.weightsFor(5);
        double total = 103.0;
        assertEquals(Rarity.COMMON, AffixRoller.pickRarity(weights, 40.0 / total - 1.0e-6));
        assertEquals(Rarity.UNCOMMON, AffixRoller.pickRarity(weights, 40.0 / total + 1.0e-6));
        assertEquals(Rarity.RARE, AffixRoller.pickRarity(weights, 70.0 / total + 1.0e-6));
        assertEquals(Rarity.EPIC, AffixRoller.pickRarity(weights, 88.0 / total + 1.0e-6));
        assertEquals(Rarity.LEGENDARY, AffixRoller.pickRarity(weights, 97.0 / total + 1.0e-6));
    }

    @Test
    void rareCanRollOneOrTwoSlotsAndStoresPercents() {
        AffixRecord two =
                roller.roll(GearKind.SWORD, 1, new ScriptedRolls().doubles(0.90, 0.0).ints(0, 0), tables);
        assertEquals(Rarity.RARE, two.rarity());
        assertEquals(List.of(AffixKind.ATTACK, AffixKind.DURABILITY), kinds(two));
        assertEquals(4, two.affixes().get(0).percent());
        assertEquals(15, two.affixes().get(1).percent());

        AffixRecord one =
                roller.roll(GearKind.SWORD, 1, new ScriptedRolls().doubles(0.90, 0.5).ints(1), tables);
        assertEquals(List.of(AffixKind.DURABILITY), kinds(one));
        assertEquals(15, one.affixes().get(0).percent());
    }

    @Test
    void theSameAffixIsNotRolledTwice() {
        Random random = new Random(7);
        for (int i = 0; i < 300; i++) {
            for (GearKind gear : List.of(GearKind.AXE, GearKind.BOOTS, GearKind.PICKAXE, GearKind.SWORD, GearKind.HELMET)) {
                AffixRecord record = roller.roll(gear, 5, RollSource.of(random), tables);
                assertEquals(record.affixes().size(), Set.copyOf(kinds(record)).size());
                assertFalse(record.affixes().isEmpty());
                assertTrue(record.affixes().size() <= 2);
            }
        }
    }

    @Test
    void bowsAndCrossbowsRollAttackDurabilityAndCrit() {
        for (GearKind gear : List.of(GearKind.BOW, GearKind.CROSSBOW)) {
            assertEquals(List.of(AffixKind.ATTACK, AffixKind.DURABILITY, AffixKind.CRIT), AffixKind.applicable(gear));
            AffixRecord attack = roller.roll(gear, 1, new ScriptedRolls().doubles(0.0).ints(0), tables);
            assertEquals(List.of(AffixKind.ATTACK), kinds(attack));
            assertEquals(2, attack.affixes().get(0).percent());
            AffixRecord both = roller.roll(gear, 5, new ScriptedRolls().doubles(0.99).ints(0, 1), tables);
            assertEquals(List.of(AffixKind.ATTACK, AffixKind.CRIT), kinds(both));
            assertEquals(15, both.affixes().get(1).percent());
            for (int seed = 0; seed < 20; seed++) {
                AffixRecord record = roller.roll(gear, 3, RollSource.of(new Random(seed)), tables);
                for (AffixKind kind : kinds(record)) {
                    assertTrue(
                            kind == AffixKind.ATTACK || kind == AffixKind.DURABILITY || kind == AffixKind.CRIT,
                            kind.name());
                }
            }
        }
    }

    @Test
    void helmetLegendaryRollsTwoDistinctAffixesFromExpandedPool() {
        AffixRecord record =
                roller.roll(GearKind.HELMET, 5, new ScriptedRolls().doubles(0.99).ints(1, 2), tables);
        assertEquals(Rarity.LEGENDARY, record.rarity());
        assertEquals(List.of(AffixKind.HEALTH, AffixKind.KNOCKBACK), kinds(record));
        assertEquals(12, record.affixes().get(0).percent());
        assertEquals(20, record.affixes().get(1).percent());
    }

    @Test
    void rollKeepRarityKeepsRarityAndSlotCountAndAvoidsSameSet() {
        AffixRecord previous =
                new AffixRecord(
                        Rarity.EPIC,
                        List.of(new RolledAffix(AffixKind.ATTACK, 6), new RolledAffix(AffixKind.DURABILITY, 20)));
        // First attempt picks ATTACK + DURABILITY (indices 0, 0), second attempt picks HASTE + CRIT (indices 2, 2)
        AffixRecord rerolled =
                roller.rollKeepRarity(
                        GearKind.SWORD,
                        previous,
                        new ScriptedRolls().ints(0, 0, 2, 2),
                        tables);
        assertEquals(Rarity.EPIC, rerolled.rarity());
        assertEquals(2, rerolled.affixes().size());
        assertNotEquals(Set.copyOf(kinds(previous)), Set.copyOf(kinds(rerolled)));
        assertEquals(List.of(AffixKind.HASTE, AffixKind.CRIT), kinds(rerolled));
        assertEquals(11, rerolled.affixes().get(0).percent());
        assertEquals(11, rerolled.affixes().get(1).percent());
    }

    @Test
    void rollKeepRarityRerollsBothSlotsOfATwoSlotItem() {
        AffixRecord previous =
                new AffixRecord(
                        Rarity.EPIC,
                        List.of(new RolledAffix(AffixKind.ATTACK, 6), new RolledAffix(AffixKind.DURABILITY, 20)));
        Set<AffixKind> firstSlotKinds = new java.util.HashSet<>();
        Set<AffixKind> secondSlotKinds = new java.util.HashSet<>();
        for (int seed = 0; seed < 200; seed++) {
            AffixRecord rerolled =
                    roller.rollKeepRarity(GearKind.AXE, previous, RollSource.of(new Random(seed)), tables);
            assertEquals(Rarity.EPIC, rerolled.rarity());
            assertEquals(2, rerolled.affixes().size());
            firstSlotKinds.add(rerolled.affixes().get(0).kind());
            secondSlotKinds.add(rerolled.affixes().get(1).kind());
        }
        assertTrue(firstSlotKinds.size() > 1, "slot 0 must not be pinned: " + firstSlotKinds);
        assertTrue(secondSlotKinds.size() > 1, "slot 1 must not be pinned: " + secondSlotKinds);
        assertTrue(firstSlotKinds.contains(AffixKind.ATTACK) || secondSlotKinds.contains(AffixKind.ATTACK));
        assertTrue(firstSlotKinds.stream().anyMatch(kind -> kind != AffixKind.ATTACK));
        assertTrue(secondSlotKinds.stream().anyMatch(kind -> kind != AffixKind.DURABILITY));
    }

    @Test
    void rollKeepRarityStopsAfterEightAttemptsEvenIfRngRepeats() {
        AffixRecord previous =
                new AffixRecord(Rarity.RARE, List.of(new RolledAffix(AffixKind.ATTACK, 4)));
        ScriptedRolls alwaysZero = new ScriptedRolls().ints(0, 0, 0, 0, 0, 0, 0, 0);
        AffixRecord rerolled = roller.rollKeepRarity(GearKind.BOW, previous, alwaysZero, tables);
        assertEquals(Rarity.RARE, rerolled.rarity());
        assertEquals(List.of(AffixKind.ATTACK), kinds(rerolled));
    }

    @Test
    void applicablePoolsMatchThePlan() {
        assertEquals(
                List.of(AffixKind.ATTACK, AffixKind.DURABILITY, AffixKind.HASTE, AffixKind.CRIT),
                AffixKind.applicable(GearKind.SWORD));
        assertEquals(
                List.of(AffixKind.ATTACK, AffixKind.MINING, AffixKind.DURABILITY, AffixKind.HASTE, AffixKind.CRIT, AffixKind.REACH),
                AffixKind.applicable(GearKind.AXE));
        assertEquals(
                List.of(AffixKind.MINING, AffixKind.DURABILITY, AffixKind.LUCK, AffixKind.REACH),
                AffixKind.applicable(GearKind.PICKAXE));
        assertEquals(
                List.of(AffixKind.MINING, AffixKind.DURABILITY, AffixKind.LUCK, AffixKind.REACH),
                AffixKind.applicable(GearKind.SHOVEL));
        assertEquals(
                List.of(AffixKind.MINING, AffixKind.DURABILITY, AffixKind.LUCK, AffixKind.REACH),
                AffixKind.applicable(GearKind.HOE));
        assertEquals(
                List.of(AffixKind.ATTACK, AffixKind.DURABILITY, AffixKind.HASTE, AffixKind.CRIT),
                AffixKind.applicable(GearKind.MACE));
        assertEquals(
                List.of(AffixKind.ATTACK, AffixKind.DURABILITY, AffixKind.HASTE, AffixKind.CRIT),
                AffixKind.applicable(GearKind.SPEAR));
        assertEquals(List.of(AffixKind.ATTACK, AffixKind.DURABILITY, AffixKind.CRIT), AffixKind.applicable(GearKind.BOW));
        assertEquals(List.of(AffixKind.ATTACK, AffixKind.DURABILITY, AffixKind.CRIT), AffixKind.applicable(GearKind.CROSSBOW));
        assertEquals(
                List.of(AffixKind.DURABILITY, AffixKind.HEALTH, AffixKind.DEFENSE, AffixKind.KNOCKBACK),
                AffixKind.applicable(GearKind.HELMET));
        assertEquals(
                List.of(AffixKind.DURABILITY, AffixKind.HEALTH, AffixKind.DEFENSE, AffixKind.KNOCKBACK),
                AffixKind.applicable(GearKind.CHESTPLATE));
        assertEquals(
                List.of(AffixKind.DURABILITY, AffixKind.MOVE, AffixKind.HEALTH, AffixKind.DEFENSE, AffixKind.KNOCKBACK),
                AffixKind.applicable(GearKind.LEGGINGS));
        assertEquals(
                List.of(AffixKind.DURABILITY, AffixKind.MOVE, AffixKind.FALL, AffixKind.DEFENSE),
                AffixKind.applicable(GearKind.BOOTS));
        assertTrue(AffixKind.applicable(GearKind.OTHER).isEmpty());
    }

    @Test
    void storedBodyRoundTripsAndDropsADuplicateAffix() {
        AffixRecord original =
                new AffixRecord(
                        Rarity.EPIC,
                        List.of(new RolledAffix(AffixKind.ATTACK, 6), new RolledAffix(AffixKind.DURABILITY, 20)));
        assertEquals("attack=6,durability=20", original.encodeBody());
        assertEquals(original, AffixRecord.decode(original.rarity().id(), original.encodeBody()));
        assertEquals(
                "attack=6,luck=2",
                new AffixRecord(Rarity.RARE, List.of(new RolledAffix(AffixKind.ATTACK, 6), new RolledAffix(AffixKind.LUCK, 2)))
                        .encodeBody());
        AffixRecord decoded = AffixRecord.decode("EPIC", "attack=6,attack=9,nope=1,durability=20");
        assertEquals(original, decoded);
        assertNull(AffixRecord.decode("nope", "attack=2"));
        assertNull(AffixRecord.decode("rare", ""));
    }

    private static List<AffixKind> kinds(AffixRecord record) {
        return record.affixes().stream().map(RolledAffix::kind).toList();
    }

    private static final class ScriptedRolls implements RollSource {
        private final java.util.ArrayDeque<Double> doubles = new java.util.ArrayDeque<>();
        private final java.util.ArrayDeque<Integer> ints = new java.util.ArrayDeque<>();

        ScriptedRolls doubles(double... values) {
            for (double value : values) {
                doubles.add(value);
            }
            return this;
        }

        ScriptedRolls ints(int... values) {
            for (int value : values) {
                ints.add(value);
            }
            return this;
        }

        @Override
        public double nextDouble() {
            return doubles.removeFirst();
        }

        @Override
        public int nextInt(int bound) {
            int value = ints.removeFirst();
            if (value < 0 || value >= bound) {
                throw new IllegalStateException(value + " not in 0.." + (bound - 1));
            }
            return value;
        }
    }
}
