package dev.fugu.combat.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.random.RandomGenerator;

/** Rolls artifact stat lines. Duplicates are allowed and add together. */
public final class StatRoll {
    private StatRoll() {}

    public static Map<StatKey, Integer> roll(Rarity rarity, RandomGenerator rng) {
        Map<StatKey, Integer> out = new LinkedHashMap<>();
        if (rarity == null || rng == null) {
            return out;
        }
        for (int i = 0; i < rarity.statLines(); i++) {
            StatKey key = StatKey.values()[rng.nextInt(StatKey.values().length)];
            int value = key.value(rarity);
            if (value > 0) {
                out.merge(key, value, Integer::sum);
            }
        }
        return out;
    }

    /** Test helper: roll from a fixed sequence of keys. */
    public static Map<StatKey, Integer> rollFrom(Rarity rarity, StatKey... keys) {
        Map<StatKey, Integer> out = new LinkedHashMap<>();
        if (rarity == null || keys == null) {
            return out;
        }
        int allowed = rarity.statLines();
        for (int i = 0; i < Math.min(allowed, keys.length); i++) {
            StatKey key = keys[i];
            int value = key == null ? 0 : key.value(rarity);
            if (value > 0) {
                out.merge(key, value, Integer::sum);
            }
        }
        return out;
    }
}
