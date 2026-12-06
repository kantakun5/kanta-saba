package dev.fugu.combat.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/** Rolls artifact stat lines. Duplicates are allowed and add together. */
public final class StatRoll {
    /**
     * B-133: only stats that actually have a live combat effect may be rolled.
     *
     * <p>SOUL_DAMAGE / ELEMENT_DAMAGE / HEALING / CC_RESIST / SKILL_RANGE / CAST_SPEED are kept in
     * {@link StatKey} for save-data compatibility but must never be handed out as new prize stats.
     */
    private static final List<StatKey> ROLLABLE_KEYS =
            List.of(
                    StatKey.SOUL_CAP,
                    StatKey.COOLDOWN,
                    StatKey.SOUL_GAIN,
                    StatKey.SOUL_COST,
                    StatKey.DAMAGE,
                    StatKey.SKILL_DAMAGE,
                    StatKey.ELITE_DAMAGE,
                    StatKey.CRIT_CHANCE,
                    StatKey.CRIT_DAMAGE,
                    StatKey.DAMAGE_REDUCTION,
                    StatKey.MAX_HEALTH,
                    StatKey.MOVE_SPEED);

    private StatRoll() {}

    /** The live stat pool used by {@link #roll(Rarity, RandomGenerator)}. */
    public static List<StatKey> rollableKeys() {
        return ROLLABLE_KEYS;
    }

    public static Map<StatKey, Integer> roll(Rarity rarity, RandomGenerator rng) {
        Map<StatKey, Integer> out = new LinkedHashMap<>();
        if (rarity == null || rng == null) {
            return out;
        }
        for (int i = 0; i < rarity.statLines(); i++) {
            StatKey key = ROLLABLE_KEYS.get(rng.nextInt(ROLLABLE_KEYS.size()));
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
