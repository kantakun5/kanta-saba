package dev.fugu.potions;

import java.util.Set;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;

public final class BossSignals {
    public static final String HUNT_BOSS_TAG = "fugu_hunt_boss";
    public static final String BOSS_TAG = "boss";
    public static final String RAID_BOSS_TAG = "fugu_raid_boss";
    public static final String RAID_MINIBOSS_TAG = "fugu_raid_miniboss";
    public static final String RAID_BOSS_PILLAR_TAG = "fugu_raid_boss_pillar";

    private BossSignals() {}

    public static boolean isHuntBoss(Entity entity) {
        if (entity == null) {
            return false;
        }
        return entity.getScoreboardTags().contains(HUNT_BOSS_TAG) || entity.getScoreboardTags().contains(BOSS_TAG);
    }

    public static boolean isAnyBoss(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (isHuntBoss(entity)) {
            return true;
        }
        Set<String> tags = entity.getScoreboardTags();
        if (tags.contains(RAID_BOSS_TAG)
                || tags.contains(RAID_MINIBOSS_TAG)
                || tags.contains(RAID_BOSS_PILLAR_TAG)) {
            return true;
        }
        EntityType type = entity.getType();
        return type == EntityType.ENDER_DRAGON
                || type == EntityType.WITHER
                || type == EntityType.WARDEN
                || type == EntityType.ELDER_GUARDIAN;
    }
}
