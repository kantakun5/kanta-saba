package dev.fugu.combat.core;

import java.util.random.RandomGenerator;

/** Skill item drop table. Boss is the P1 elite leader. */
public final class DropTable {
    public enum Source {
        ELITE,
        BOSS
    }

    private static final int[] ELITE = {700, 250, 45, 5};
    private static final int[] BOSS = {400, 400, 170, 30};

    private DropTable() {}

    public static Rarity rollRarity(Source source, RandomGenerator rng) {
        int[] weights = source == Source.BOSS ? BOSS : ELITE;
        int roll = rng.nextInt(1000);
        int acc = 0;
        Rarity[] values = Rarity.values();
        for (int i = 0; i < weights.length; i++) {
            acc += weights[i];
            if (roll < acc) {
                return values[i];
            }
        }
        return Rarity.COMMON;
    }

    /** Elite 1-2, boss 1-3. */
    public static int rollSkillLevel(Source source, RandomGenerator rng) {
        int bound = source == Source.BOSS ? 3 : 2;
        return 1 + rng.nextInt(bound);
    }

    /** Boss drops an ultimate 10% of skill-item drops. */
    public static boolean rollUltimate(Source source, RandomGenerator rng) {
        return source == Source.BOSS && rng.nextInt(100) < 10;
    }

    public static boolean pityReached(int killsSinceDrop, int threshold) {
        return threshold > 0 && killsSinceDrop >= threshold;
    }
}
