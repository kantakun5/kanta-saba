package dev.fugu.potions;

import org.bukkit.entity.Entity;

public final class BossSignals {
    public static final String HUNT_BOSS_TAG = "fugu_hunt_boss";
    public static final String BOSS_TAG = "boss";

    private BossSignals() {}

    public static boolean isHuntBoss(Entity entity) {
        if (entity == null) {
            return false;
        }
        return entity.getScoreboardTags().contains(HUNT_BOSS_TAG) || entity.getScoreboardTags().contains(BOSS_TAG);
    }
}
