package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class AffixRoller {
    private static final int KEEP_RARITY_MAX_ATTEMPTS = 8;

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
        return buildRecord(rarity, picked, tables);
    }

    AffixRecord rollKeepRarity(GearKind gear, AffixRecord previous, RollSource random, CraftTables tables) {
        if (gear == null || !gear.craftTarget()) {
            throw new IllegalArgumentException("not a craft target");
        }
        if (previous == null || random == null || tables == null) {
            throw new IllegalArgumentException("previous, random, and tables are required");
        }
        List<AffixKind> pool = AffixKind.applicable(gear);
        if (pool.isEmpty()) {
            throw new IllegalStateException("no affixes for " + gear);
        }
        Rarity rarity = previous.rarity();
        int slots = Math.max(1, previous.affixes().size());
        int take = Math.min(slots, pool.size());
        Set<AffixKind> previousKinds = previous.affixes().stream().map(RolledAffix::kind).collect(java.util.stream.Collectors.toSet());
        boolean canDiffer = take < pool.size() || !Set.copyOf(pool).containsAll(previousKinds);
        List<AffixKind> picked = pickDistinct(pool, slots, random);
        if (canDiffer) {
            for (int attempt = 1; attempt < KEEP_RARITY_MAX_ATTEMPTS && Set.copyOf(picked).equals(previousKinds); attempt++) {
                picked = pickDistinct(pool, slots, random);
            }
        }
        return buildRecord(rarity, picked, tables);
    }

    private static AffixRecord buildRecord(Rarity rarity, List<AffixKind> picked, CraftTables tables) {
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
