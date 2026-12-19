package dev.fugu.hub;

import org.bukkit.entity.Player;

/** Raid-world isolation helpers shared by commands, the chest GUI and the Companion channel. */
public final class HubSecurity {
    public static final String RAID_WORLD = "fugu_raid";
    public static final String RAID_DENIED = "レイド中は /menu を開けません";
    public static final String GUIDE_RAID_DENIED = "レイド中は /kasegi を開けません";
    public static final String RAID_OPERATION_DENIED = "レイド中はこの操作は使えません";
    public static final String UNKNOWN_WORLD_DENIED = "現在地を確認できないためこの操作は使えません";

    /** Fail-closed boundary decision for a world name (unknown worlds are denied). */
    public enum BoundaryDecision {
        ALLOW,
        DENY_RAID,
        DENY_UNKNOWN_WORLD
    }

    private HubSecurity() {}

    public static boolean isRaidWorldName(String worldName) {
        return worldName != null && RAID_WORLD.equalsIgnoreCase(worldName.trim());
    }

    public static BoundaryDecision decideBoundary(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return BoundaryDecision.DENY_UNKNOWN_WORLD;
        }
        return isRaidWorldName(worldName) ? BoundaryDecision.DENY_RAID : BoundaryDecision.ALLOW;
    }

    public static String denyMessage(BoundaryDecision decision) {
        return switch (decision) {
            case DENY_RAID -> RAID_DENIED;
            case DENY_UNKNOWN_WORLD -> UNKNOWN_WORLD_DENIED;
            case ALLOW -> "";
        };
    }

    static String worldNameOf(Player player) {
        if (player == null) {
            return null;
        }
        try {
            return player.getWorld() == null ? null : player.getWorld().getName();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
