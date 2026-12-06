package dev.fugu.hub;

/** Raid-world isolation helpers shared by commands, the chest GUI and the Companion channel. */
public final class HubSecurity {
    public static final String RAID_WORLD = "fugu_raid";
    public static final String RAID_DENIED = "レイド中は /menu を開けません";

    private HubSecurity() {}

    public static boolean isRaidWorldName(String worldName) {
        return worldName != null && RAID_WORLD.equalsIgnoreCase(worldName.trim());
    }
}
