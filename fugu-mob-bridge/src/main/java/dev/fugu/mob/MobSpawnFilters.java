package dev.fugu.mob;

import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.Drowned;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.entity.Pillager;
import org.bukkit.entity.Vindicator;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.persistence.PersistentDataType;

/** Shared eligibility checks for special natural-spawn mob tiers. */
final class MobSpawnFilters {
    private MobSpawnFilters() {}

    static boolean isEligibleReason(CreatureSpawnEvent.SpawnReason reason) {
        return switch (reason) {
            case NATURAL, REINFORCEMENTS, PATROL, RAID, NETHER_PORTAL, VILLAGE_INVASION -> true;
            default -> false;
        };
    }

    static boolean isEligibleType(LivingEntity entity) {
        return entity instanceof Zombie
                || entity instanceof AbstractSkeleton
                || entity instanceof PiglinAbstract
                || entity instanceof Vindicator
                || entity instanceof Pillager
                || entity instanceof Drowned;
    }

    static boolean shouldSkip(
            LivingEntity entity, NamespacedKey tierKey, String tierTag, List<String> skipTags) {
        if (entity.getPersistentDataContainer().has(tierKey, PersistentDataType.BYTE)) {
            return true;
        }
        if (entity.getScoreboardTags().contains(tierTag)) {
            return true;
        }
        for (String tag : skipTags) {
            if (entity.getScoreboardTags().contains(tag)) {
                return true;
            }
        }
        String typeName = entity.getType().name();
        return typeName.contains("WITHER") && entity.getType() != EntityType.WITHER_SKELETON
                || entity.getType() == EntityType.ENDER_DRAGON
                || entity.getType() == EntityType.WARDEN;
    }

    static boolean eligibleMonster(
            CreatureSpawnEvent event,
            Monster monster,
            NamespacedKey tierKey,
            String tierTag,
            List<String> skipTags) {
        if (!isEligibleReason(event.getSpawnReason())) {
            return false;
        }
        if (!isEligibleType(monster)) {
            return false;
        }
        return !shouldSkip(monster, tierKey, tierTag, skipTags);
    }
}
