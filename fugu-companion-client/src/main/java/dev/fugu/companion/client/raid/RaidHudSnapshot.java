package dev.fugu.companion.client.raid;

import java.util.List;

/**
 * Immutable client-side snapshot of the active dungeon raid HUD received over
 * {@code fugu:raid_hud_s2c} ({@code FRH1} v1).
 */
public record RaidHudSnapshot(
        boolean active,
        int tier,
        String tierName,
        int remainingSec,
        int totalSec,
        int floorIndex,
        int floorCount,
        String floorThemeName,
        String currentRoomName,
        long estimatedLootCoins,
        int lootItemCount,
        int keyCount,
        int threatPercent,
        String mutatorLabel,
        int extractState,
        int extractRemainingMs,
        int extractTotalMs,
        boolean alarmActive,
        boolean bossActive,
        String bossName,
        double bossHp,
        double bossMaxHp,
        int bossPhase,
        boolean downed,
        int downedRemainingMs,
        List<PartyMember> partyMembers,
        int gridW,
        int gridD,
        int playerCellX,
        int playerCellZ,
        List<MapCell> mapCells) {

    public static final int EXTRACT_NONE = 0;
    public static final int EXTRACT_CHARGING_PRIMARY = 1;
    public static final int EXTRACT_CHARGING_SECONDARY = 2;
    public static final int EXTRACT_LIFT_CHARGING = 3;

    public static final int CELL_UNVISITED = 0;
    public static final int CELL_ENTRANCE = 1;
    public static final int CELL_CORRIDOR = 2;
    public static final int CELL_JUNCTION = 3;
    public static final int CELL_LOOT = 4;
    public static final int CELL_ELEVATOR = 5;
    public static final int CELL_SECONDARY_EXIT = 6;
    public static final int CELL_EXIT = 7;
    public static final int CELL_BOSS_ARENA = 8;
    public static final int CELL_VAULT_LOCKED = 9;
    public static final int CELL_ALTAR = 10;

    public static final int LINK_NORTH = 1;
    public static final int LINK_EAST = 1 << 1;
    public static final int LINK_SOUTH = 1 << 2;
    public static final int LINK_WEST = 1 << 3;
    public static final int LINK_ALL_MASK = LINK_NORTH | LINK_EAST | LINK_SOUTH | LINK_WEST;

    public static final int DOWNED_TOTAL_MS = 15_000;
    public static final int MAX_PARTY_MEMBERS = 4;
    public static final int MAX_GRID_SIZE = 8;
    public static final int MAX_MAP_CELLS = 64;

    public RaidHudSnapshot {
        tierName = safeText(tierName);
        floorThemeName = safeText(floorThemeName);
        currentRoomName = safeText(currentRoomName);
        mutatorLabel = safeText(mutatorLabel);
        bossName = safeText(bossName);
        partyMembers = partyMembers == null ? List.of() : List.copyOf(partyMembers);
        mapCells = mapCells == null ? List.of() : List.copyOf(mapCells);
    }

    public static RaidHudSnapshot inactive() {
        return new RaidHudSnapshot(
                false,
                0,
                "",
                0,
                0,
                0,
                0,
                "",
                "",
                0L,
                0,
                0,
                0,
                "",
                EXTRACT_NONE,
                0,
                0,
                false,
                false,
                "",
                0.0,
                0.0,
                0,
                false,
                0,
                List.of(),
                0,
                0,
                -1,
                -1,
                List.of());
    }

    private static String safeText(String value) {
        return value == null ? "" : value;
    }

    public record PartyMember(
            String name, int floorIndex, double distanceBlocks, boolean downed, int downedRemainingMs) {
        public PartyMember {
            name = name == null ? "" : name;
        }
    }

    public record MapCell(int x, int z, int cellType, int linkMask, boolean visited) {}
}
