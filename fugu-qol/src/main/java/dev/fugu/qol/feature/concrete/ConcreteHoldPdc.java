package dev.fugu.qol.feature.concrete;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Separation of the two item PDC marks (§3.1 Q-10 ②):
 * <ul>
 *   <li>{@code fuguqol:concrete_hold_op_id} — HOLDING_UNPERSISTED result drops; deleted on
 *       {@code RELEASED_TO_WORLD}; re-applied after restart via {@code EntitiesLoadEvent}.</li>
 *   <li>{@code fuguqol:concrete_track_op_id} — a different mark (throw tracking / allay evidence),
 *       never confused with the hold mark.</li>
 * </ul>
 * Hold runtime flags (applied at LOWEST protection and re-applied on load): unlimited lifetime,
 * player/mob pickup disabled, pickup delay 32767, owner = source player. Release restores
 * {@code setUnlimitedLifetime(false)}, {@code setCanPlayerPickup(true)}, pickup delay 0.
 */
public final class ConcreteHoldPdc {

    public static final String HOLD_OP_ID_KEY = "fuguqol:concrete_hold_op_id";
    public static final String TRACK_OP_ID_KEY = "fuguqol:concrete_track_op_id";

    public static final NamespacedKey HOLD_KEY = Objects.requireNonNull(NamespacedKey.fromString(HOLD_OP_ID_KEY));
    public static final NamespacedKey TRACK_KEY = Objects.requireNonNull(NamespacedKey.fromString(TRACK_OP_ID_KEY));

    public static final int HOLD_PICKUP_DELAY = 32767;

    private ConcreteHoldPdc() {}

    public static boolean isHoldKey(NamespacedKey key) {
        return key != null && HOLD_KEY.equals(key);
    }

    public static boolean isTrackKey(NamespacedKey key) {
        return key != null && TRACK_KEY.equals(key);
    }

    public static Optional<String> holdOpId(Entity entity) {
        return read(entity, HOLD_KEY);
    }

    public static Optional<String> trackOpId(Entity entity) {
        return read(entity, TRACK_KEY);
    }

    private static Optional<String> read(Entity entity, NamespacedKey key) {
        if (entity == null) {
            return Optional.empty();
        }
        try {
            String v = entity.getPersistentDataContainer().get(key, PersistentDataType.STRING);
            return v == null || v.isBlank() ? Optional.empty() : Optional.of(v.trim());
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    public static void setHoldOpId(Entity entity, String opId) {
        if (entity == null || opId == null || opId.isBlank()) {
            return;
        }
        entity.getPersistentDataContainer().set(HOLD_KEY, PersistentDataType.STRING, opId.trim());
    }

    public static void setTrackOpId(Entity entity, String opId) {
        if (entity == null || opId == null || opId.isBlank()) {
            return;
        }
        entity.getPersistentDataContainer().set(TRACK_KEY, PersistentDataType.STRING, opId.trim());
    }

    public static void clearHoldOpId(Entity entity) {
        if (entity != null) {
            entity.getPersistentDataContainer().remove(HOLD_KEY);
        }
    }

    public static void clearTrackOpId(Entity entity) {
        if (entity != null) {
            entity.getPersistentDataContainer().remove(TRACK_KEY);
        }
    }

    /** Applies the full holding flag set (also used for restart re-application). */
    public static void applyHoldFlags(Item item, UUID ownerUuid) {
        if (item == null) {
            return;
        }
        item.setUnlimitedLifetime(true);
        item.setCanPlayerPickup(false);
        item.setCanMobPickup(false);
        item.setPickupDelay(HOLD_PICKUP_DELAY);
        if (ownerUuid != null) {
            item.setOwner(ownerUuid);
        }
    }

    /** Re-applies hold flags when the hold PDC is present; returns true when applied. */
    public static boolean reapplyHoldFlagsIfHeld(Item item, UUID ownerUuid) {
        if (item == null || holdOpId(item).isEmpty()) {
            return false;
        }
        applyHoldFlags(item, ownerUuid);
        return true;
    }

    /** Release to world: drop the hold PDC and restore vanilla pickup behaviour. */
    public static void releaseHold(Item item) {
        if (item == null) {
            return;
        }
        clearHoldOpId(item);
        item.setUnlimitedLifetime(false);
        item.setCanPlayerPickup(true);
        item.setCanMobPickup(true);
        item.setPickupDelay(0);
        item.setOwner(null);
    }

    /** Unlocks a throw-in source drop whose APPLying reservation failed (vanilla behaviour back). */
    public static void unlockSourceDrop(Item item) {
        if (item == null) {
            return;
        }
        clearTrackOpId(item);
        item.setUnlimitedLifetime(false);
        item.setCanPlayerPickup(true);
        item.setCanMobPickup(true);
        item.setPickupDelay(0);
        item.setOwner(null);
    }

    public static PersistentDataContainer containerOf(Entity entity) {
        return entity == null ? null : entity.getPersistentDataContainer();
    }
}
