package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;

final class AffixRoller {
    AffixRecord roll(GearKind gear, int level, RollSource random, CraftTables tables) {
        if (gear == null || !gear.craftTarget()) {
            throw new IllegalArgumentException("not a craft target");
        }
        List<AffixKind> pool = AffixKind.applicable(gear);
        if (pool.isEmpty()) {
            throw new IllegalStateException("no affixes for " + gear);
        }
        Rarity rarity = pickRarity(tables.weightsFor(level), random.nextDouble());
        int slots = tables.slots(rarity);
        if (rarity == Rarity.RARE && random.nextDouble() < tables.rareSecondSlotChance()) {
            slots++;
        }
        List<AffixKind> picked = pickDistinct(pool, slots, random);
        ArrayList<RolledAffix> affixes = new ArrayList<>();
        for (AffixKind kind : picked) {
            affixes.add(new RolledAffix(kind, tables.percent(kind, rarity)));
        }
        return new AffixRecord(rarity, affixes);
    }

    static Rarity pickRarity(double[] weights, double roll01) {
        double total = 0.0;
        if (weights != null) {
            for (double weight : weights) {
                if (weight > 0.0) {
                    total += weight;
                }
            }
        }
        if (total <= 0.0) {
            return Rarity.COMMON;
        }
        double needle = roll01 * total;
        double cursor = 0.0;
        for (int i = 0; i < weights.length; i++) {
            if (weights[i] > 0.0) {
                cursor += weights[i];
            }
            if (needle < cursor) {
                return Rarity.values()[i];
            }
        }
        return Rarity.values()[weights.length - 1];
    }

    static List<AffixKind> pickDistinct(List<AffixKind> pool, int slots, RollSource random) {
        ArrayList<AffixKind> bag = new ArrayList<>(pool);
        int take = Math.min(Math.max(slots, 0), bag.size());
        ArrayList<AffixKind> picked = new ArrayList<>();
        for (int i = 0; i < take; i++) {
            int index = bag.size() == 1 ? 0 : random.nextInt(bag.size());
            picked.add(bag.remove(index));
        }
        return picked;
    }
}
