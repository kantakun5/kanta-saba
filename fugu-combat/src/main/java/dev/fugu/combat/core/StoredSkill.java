package dev.fugu.combat.core;

import java.util.Comparator;
import java.util.UUID;

/** Virtual-storage skill entry persisted in players.yml without carrying paper items. */
public record StoredSkill(String uid, SkillItem item, boolean locked) {
    public static final Comparator<StoredSkill> BEST_FIRST =
            Comparator.comparingLong((StoredSkill s) -> score(s.item()))
                    .reversed()
                    .thenComparing(StoredSkill::uid);

    public StoredSkill {
        if (item == null) {
            throw new IllegalArgumentException("item");
        }
        uid = (uid == null || uid.isBlank()) ? UUID.randomUUID().toString() : uid.trim();
    }

    public StoredSkill withItem(SkillItem next) {
        return new StoredSkill(uid, next, locked);
    }

    public StoredSkill withLocked(boolean nextLocked) {
        return new StoredSkill(uid, item, nextLocked);
    }

    /** Priority score: evolved > rarity > level > stat sum. */
    public static long score(SkillItem item) {
        if (item == null) {
            return Long.MIN_VALUE;
        }
        long statSum = 0L;
        for (Integer value : item.stats().values()) {
            if (value != null && value > 0) {
                statSum += value;
            }
        }
        return (item.evolved() ? 1_000_000_000L : 0L)
                + item.rarity().ordinal() * 1_000_000L
                + item.level() * 10_000L
                + Math.min(9_999L, statSum);
    }
}
