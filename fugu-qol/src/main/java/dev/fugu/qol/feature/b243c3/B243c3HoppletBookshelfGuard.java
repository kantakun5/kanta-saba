package dev.fugu.qol.feature.b243c3;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

/**
 * Hopplet {@code PreFilterEditByPlayerEvent} and Bookshelf {@code PlayerOpenBookshelfEvent}
 * dynamic guards (Q3-1 filter length / protected-area editing, Q4-2 protected-area opening).
 */
public final class B243c3HoppletBookshelfGuard {

    /** Hard filter text cap enforced on top of the Hopplet config value. */
    public static final int MAX_FILTER_LENGTH = 256;

    private final B243c3ProtectionLookup lookup;

    public B243c3HoppletBookshelfGuard(B243c3ProtectionLookup lookup) {
        this.lookup = lookup == null ? new B243c3ProtectionLookup() : lookup;
    }

    // ---- pure decisions (unit-test seams) ----

    /** True when the raw filter text exceeds the 256-character cap. */
    public static boolean exceedsFilterLimit(Object raw) {
        return B243c3DynamicEventAdapter.rawLength(raw) > MAX_FILTER_LENGTH;
    }

    /** Hopplet filter edit: cancel on overlong text or protected target/player area. */
    public static boolean decideFilterEditCancelled(Object raw, boolean protectedAreaBlocked) {
        return exceedsFilterLimit(raw) || protectedAreaBlocked;
    }

    /** Bookshelf open: cancel when the target area is protected for this actor. */
    public static boolean decideBookshelfOpenCancelled(boolean protectedAreaBlocked) {
        return protectedAreaBlocked;
    }

    private boolean isAreaBlockedFor(Location location, Player player) {
        if (location != null) {
            return lookup.isAreaBlocked(location, player, true);
        }
        if (player != null) {
            return lookup.isAreaBlocked(B243c3ProtectionLookup.safeLocation(player), player, true);
        }
        return true;
    }

    // ---- dynamic event handlers ----

    /** {@code PreFilterEditByPlayerEvent}: 256-char cap + protected-area edit blocking. */
    public void handlePreFilterEdit(Object event) {
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "player");
        if (player == null) {
            player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        }
        Location location = resolveTargetLocation(event);
        Object raw = B243c3DynamicEventAdapter.invokeGetter(event, "raw");
        if (raw == null) {
            raw = B243c3DynamicEventAdapter.invokeGetter(event, "getRaw");
        }
        boolean blocked = isAreaBlockedFor(location, player);
        if (decideFilterEditCancelled(raw, blocked)) {
            B243c3DynamicEventAdapter.tryCancel(event);
        }
    }

    private static Location resolveTargetLocation(Object event) {
        Object target = B243c3DynamicEventAdapter.invokeGetter(event, "target");
        if (target instanceof Location location) {
            return location;
        }
        if (target != null) {
            Location location = B243c3DynamicEventAdapter.invokeLocationGetter(target, "location");
            if (location != null) {
                return location;
            }
            location = B243c3DynamicEventAdapter.invokeLocationGetter(target, "getLocation");
            if (location != null) {
                return location;
            }
        }
        return B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
    }

    /** {@code PlayerOpenBookshelfEvent}: protected-area opening blocking. */
    public void handlePlayerOpenBookshelf(Object event) {
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (location == null) {
            Block block = B243c3DynamicEventAdapter.invokeGetter(event, "getBlock", Block.class);
            if (block != null) {
                try {
                    location = block.getLocation();
                } catch (RuntimeException ignored) {
                    location = null;
                }
            }
        }
        if (decideBookshelfOpenCancelled(isAreaBlockedFor(location, player))) {
            B243c3DynamicEventAdapter.tryCancel(event);
        }
    }
}
