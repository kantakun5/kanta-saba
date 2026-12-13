package dev.fugu.cooking.station;

import dev.fugu.cooking.core.CookingKeys;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Item;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

/**
 * Pure guard and cooldown helpers for station item drop absorption,
 * preventing infinite rare-fish respawn loops and same-tick double consumption.
 */
public final class DropAbsorptionLogic {
    public static final long STACK_ABSORB_COOLDOWN_MS = 350L;
    public static final long FULL_STATION_COOLDOWN_MS = 1_000L;
    public static final long REJECTED_DROP_TTL_MS = 600_000L;

    private DropAbsorptionLogic() {}

    public static boolean canProcessDrop(
            UUID itemUuid,
            boolean isValid,
            boolean isDead,
            int stackAmount,
            boolean hasRejectedTag,
            Set<UUID> handledThisTick,
            Map<UUID, Long> rejectedDrops,
            Map<UUID, Long> cooldownUntilMs,
            long nowMs) {
        if (itemUuid == null || !isValid || isDead || stackAmount <= 0) {
            return false;
        }
        if (hasRejectedTag) {
            return false;
        }
        if (rejectedDrops != null) {
            Long rejectedUntil = rejectedDrops.get(itemUuid);
            if (rejectedUntil != null && nowMs < rejectedUntil) {
                return false;
            }
        }
        if (cooldownUntilMs != null) {
            Long cdUntil = cooldownUntilMs.get(itemUuid);
            if (cdUntil != null && nowMs < cdUntil) {
                return false;
            }
        }
        return handledThisTick == null || handledThisTick.add(itemUuid);
    }

    public static boolean hasRejectedTag(Item item) {
        if (item == null) {
            return false;
        }
        Byte flag = item.getPersistentDataContainer().get(CookingKeys.DROP_REJECTED, PersistentDataType.BYTE);
        return flag != null && flag == 1;
    }

    public static void markDropRejected(
            Item item,
            double stationX,
            double stationZ,
            Map<UUID, Long> rejectedDrops,
            Map<UUID, ?> trackedDrops,
            long nowMs) {
        if (item == null) {
            return;
        }
        item.getPersistentDataContainer().set(CookingKeys.DROP_REJECTED, PersistentDataType.BYTE, (byte) 1);
        if (rejectedDrops != null) {
            rejectedDrops.put(item.getUniqueId(), nowMs + REJECTED_DROP_TTL_MS);
        }
        if (trackedDrops != null) {
            trackedDrops.remove(item.getUniqueId());
        }
        double[] vel = computeRejectPushVelocity(
                item.getLocation().getX(), item.getLocation().getZ(), stationX, stationZ);
        item.setVelocity(new Vector(vel[0], vel[1], vel[2]));
    }

    public static double[] computeRejectPushVelocity(
            double itemX, double itemZ, double stationX, double stationZ) {
        double dx = itemX - (stationX + 0.5);
        double dz = itemZ - (stationZ + 0.5);
        double len = Math.hypot(dx, dz);
        if (len < 1e-4) {
            return new double[] {0.28, 0.25, 0.0};
        }
        return new double[] {(dx / len) * 0.28, 0.25, (dz / len) * 0.28};
    }

    public static void pruneExpired(Map<UUID, Long> map, long nowMs) {
        if (map == null || map.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            if (nowMs >= it.next().getValue()) {
                it.remove();
            }
        }
    }
}
