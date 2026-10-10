package dev.fugu.rpg;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * ATK06 突き: forward-only poke beyond attribute reach.
 * ATK07 薙ぎ: thin lateral hits within attribute reach (off-crosshair).
 */
public final class AttackDirectionalReach {
    private final AttackTreeService attackTree;
    private final double atk06Forward;
    private final double atk07Sweep;
    private final double atk07MinAngleDeg;
    private final double atk07MaxAngleDeg;
    private final Map<UUID, Long> lastSwingMs = new ConcurrentHashMap<>();
    private final long debounceMs;

    public AttackDirectionalReach(FuguRpgPlugin plugin, AttackTreeService attackTree) {
        this.attackTree = attackTree;
        this.atk06Forward = plugin.getConfig().getDouble("reach.atk06-forward", 0.40d);
        this.atk07Sweep = plugin.getConfig().getDouble("reach.atk07-sweep", 0.35d);
        this.atk07MinAngleDeg = plugin.getConfig().getDouble("reach.atk07-min-angle-deg", 3.0d);
        this.atk07MaxAngleDeg = plugin.getConfig().getDouble("reach.atk07-max-angle-deg", 18.0d);
        this.debounceMs = plugin.getConfig().getLong("reach.directional-debounce-ms", 250L);
    }

    public double forwardExtra(Set<String> unlocked) {
        return unlocked.contains("ATK06") ? atk06Forward : 0.0d;
    }

    public boolean trySwing(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        Set<String> unlocked = attackTree.unlocked(player.getUniqueId());
        boolean has06 = unlocked.contains("ATK06");
        boolean has07 = unlocked.contains("ATK07");
        if (!has06 && !has07) {
            return false;
        }
        if (player.getAttackCooldown() < 0.85f) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long prev = lastSwingMs.put(player.getUniqueId(), now);
        if (prev != null && now - prev < debounceMs) {
            return false;
        }

        AttributeInstance rangeInst = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = rangeInst != null ? rangeInst.getValue() : 3.0d;
        double maxDist = reach + (has06 ? atk06Forward : 0.0d);
        double raySize = has07 ? atk07Sweep : 0.05d;

        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();

        RayTraceResult blockHit =
                player.getWorld()
                        .rayTraceBlocks(eye, dir, maxDist, FluidCollisionMode.NEVER, true);
        double blockLimit =
                blockHit != null
                        ? blockHit.getHitPosition().distance(eye.toVector())
                        : maxDist;

        double traceDist = Math.min(maxDist, blockLimit);
        if (traceDist <= 0.05d) {
            return false;
        }

        RayTraceResult entityHit =
                player.getWorld()
                        .rayTraceEntities(
                                eye,
                                dir,
                                traceDist,
                                raySize,
                                e ->
                                        e instanceof LivingEntity
                                                && !(e instanceof Player)
                                                && e != player
                                                && e.isValid());
        if (entityHit == null || !(entityHit.getHitEntity() instanceof LivingEntity living)) {
            return false;
        }

        double dist = eye.toVector().distance(entityHit.getHitPosition());
        if (has06 && dist > reach - 0.02d) {
            player.attack(living);
            return true;
        }
        if (has07 && dist <= reach + 0.02d) {
            Vector toHit = entityHit.getHitPosition().clone().subtract(eye.toVector());
            if (toHit.lengthSquared() < 1.0e-6) {
                return false;
            }
            double angleDeg = Math.toDegrees(dir.angle(toHit));
            if (angleDeg >= atk07MinAngleDeg && angleDeg <= atk07MaxAngleDeg) {
                player.attack(living);
                return true;
            }
        }
        return false;
    }
}
