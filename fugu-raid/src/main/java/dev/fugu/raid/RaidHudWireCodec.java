package dev.fugu.raid;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java binary encoder/decoder for {@code fugu:raid_hud_s2c} ({@code FRH1} v1), wire-identical
 * to {@code RaidHudProtocolCodec} in {@code fugu-companion-client}.
 */
public final class RaidHudWireCodec {
    public static final String CHANNEL = "fugu:raid_hud_s2c";
    public static final byte[] MAGIC = {'F', 'R', 'H', '1'};
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 32_768;
    public static final int MAX_STRING_CHARS = 128;
    public static final int MAX_PARTY_MEMBERS = 4;
    public static final int MAX_GRID_SIZE = 8;
    public static final int MAX_MAP_CELLS = 64;

    public static final int EXTRACT_NONE = 0;
    public static final int EXTRACT_PRIMARY = 1;
    public static final int EXTRACT_SECONDARY = 2;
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
    public static final int LINK_ALL_MASK = 0x0F;

    public record PartyMember(
            String name,
            int floorIndex,
            double distanceBlocks,
            boolean downed,
            int downedRemainingMs) {
        public PartyMember {
            name = name == null ? "" : name;
        }
    }

    public record MapCell(int x, int z, int cellType, int linkMask, boolean visited) {}

    public record Snapshot(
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
        public Snapshot {
            tierName = tierName == null ? "" : tierName;
            floorThemeName = floorThemeName == null ? "" : floorThemeName;
            currentRoomName = currentRoomName == null ? "" : currentRoomName;
            mutatorLabel = mutatorLabel == null ? "" : mutatorLabel;
            bossName = bossName == null ? "" : bossName;
            partyMembers = partyMembers == null ? List.of() : List.copyOf(partyMembers);
            mapCells = mapCells == null ? List.of() : List.copyOf(mapCells);
        }

        public static Snapshot inactive() {
            return new Snapshot(
                    false,
                    1,
                    "",
                    0,
                    0,
                    0,
                    1,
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
    }

    private static final byte[] INACTIVE_BYTES = {'F', 'R', 'H', '1', 1, 0};

    private RaidHudWireCodec() {}

    /** Returns the fixed 6-byte {@code FRH1} v1 inactive payload. */
    public static byte[] encodeInactive() {
        return INACTIVE_BYTES.clone();
    }

    public static byte[] encode(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (!snapshot.active()) {
            return encodeInactive();
        }
        validateActiveSnapshot(snapshot);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
            DataOutputStream out = new DataOutputStream(baos);
            out.write(MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeBoolean(true);
            out.writeByte(snapshot.tier());
            out.writeUTF(snapshot.tierName());
            out.writeInt(snapshot.remainingSec());
            out.writeInt(snapshot.totalSec());
            out.writeByte(snapshot.floorIndex());
            out.writeByte(snapshot.floorCount());
            out.writeUTF(snapshot.floorThemeName());
            out.writeUTF(snapshot.currentRoomName());
            out.writeLong(snapshot.estimatedLootCoins());
            out.writeInt(snapshot.lootItemCount());
            out.writeInt(snapshot.keyCount());
            out.writeInt(snapshot.threatPercent());
            out.writeUTF(snapshot.mutatorLabel());
            out.writeByte(snapshot.extractState());
            out.writeInt(snapshot.extractRemainingMs());
            out.writeInt(snapshot.extractTotalMs());
            out.writeBoolean(snapshot.alarmActive());
            out.writeBoolean(snapshot.bossActive());
            out.writeUTF(snapshot.bossName());
            out.writeDouble(snapshot.bossHp());
            out.writeDouble(snapshot.bossMaxHp());
            out.writeByte(snapshot.bossPhase());
            out.writeBoolean(snapshot.downed());
            out.writeInt(snapshot.downedRemainingMs());
            List<PartyMember> party = snapshot.partyMembers();
            out.writeByte(party.size());
            for (PartyMember member : party) {
                out.writeUTF(member.name());
                out.writeByte(member.floorIndex());
                out.writeDouble(member.distanceBlocks());
                out.writeBoolean(member.downed());
                out.writeInt(member.downedRemainingMs());
            }
            out.writeByte(snapshot.gridW());
            out.writeByte(snapshot.gridD());
            out.writeByte(snapshot.playerCellX());
            out.writeByte(snapshot.playerCellZ());
            List<MapCell> cells = snapshot.mapCells();
            out.writeShort(cells.size());
            for (MapCell cell : cells) {
                out.writeByte(cell.x());
                out.writeByte(cell.z());
                out.writeByte(cell.cellType());
                out.writeByte(cell.linkMask());
                out.writeBoolean(cell.visited());
            }
            out.flush();
            byte[] encoded = baos.toByteArray();
            if (encoded.length > MAX_S2C_BYTES) {
                throw new IllegalArgumentException(
                        "raid_hud_s2c payload exceeds " + MAX_S2C_BYTES + " bytes: " + encoded.length);
            }
            return encoded;
        } catch (IOException ex) {
            throw new IllegalArgumentException("raid_hud_s2c encode failed", ex);
        }
    }

    public static Snapshot decode(byte[] payload) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException(
                    "raid_hud_s2c payload length out of range: "
                            + (payload == null ? -1 : payload.length));
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (payload[i] != MAGIC[i]) {
                throw new IllegalArgumentException("unexpected raid_hud_s2c magic");
            }
        }
        int version = Byte.toUnsignedInt(payload[4]);
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported raid_hud_s2c version: " + version);
        }
        try {
            ByteArrayInputStream bais =
                    new ByteArrayInputStream(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
            DataInputStream in = new DataInputStream(bais);
            boolean active = in.readBoolean();
            if (!active) {
                if (in.available() != 0) {
                    throw new IllegalArgumentException(
                            "unexpected trailing bytes in inactive raid_hud_s2c");
                }
                return Snapshot.inactive();
            }
            int tier = requireRange(in.readByte(), 1, 3, "tier");
            String tierName = readBoundedUtf(in, "tierName");
            int remainingSec = requireNonNegativeInt(in.readInt(), "remainingSec");
            int totalSec = requireNonNegativeInt(in.readInt(), "totalSec");
            int floorIndex = requireRange(in.readByte(), 0, 3, "floorIndex");
            int floorCount = requireRange(in.readByte(), 1, 4, "floorCount");
            String floorThemeName = readBoundedUtf(in, "floorThemeName");
            String currentRoomName = readBoundedUtf(in, "currentRoomName");
            long estimatedLootCoins = requireNonNegativeLong(in.readLong(), "estimatedLootCoins");
            int lootItemCount = requireNonNegativeInt(in.readInt(), "lootItemCount");
            int keyCount = requireNonNegativeInt(in.readInt(), "keyCount");
            int threatPercent = requireRange(in.readInt(), 0, 100, "threatPercent");
            String mutatorLabel = readBoundedUtf(in, "mutatorLabel");
            int extractState =
                    requireRange(in.readByte(), EXTRACT_NONE, EXTRACT_LIFT_CHARGING, "extractState");
            int extractRemainingMs = requireNonNegativeInt(in.readInt(), "extractRemainingMs");
            int extractTotalMs = requireNonNegativeInt(in.readInt(), "extractTotalMs");
            boolean alarmActive = in.readBoolean();
            boolean bossActive = in.readBoolean();
            String bossName = readBoundedUtf(in, "bossName");
            double bossHp = requireFiniteNonNegative(in.readDouble(), "bossHp");
            double bossMaxHp = requireFiniteNonNegative(in.readDouble(), "bossMaxHp");
            int bossPhase = requireRange(in.readByte(), 0, Byte.MAX_VALUE, "bossPhase");
            boolean downed = in.readBoolean();
            int downedRemainingMs = requireNonNegativeInt(in.readInt(), "downedRemainingMs");

            int partyCount = requireRange(in.readByte(), 0, MAX_PARTY_MEMBERS, "partyCount");
            List<PartyMember> party = new ArrayList<>(partyCount);
            for (int i = 0; i < partyCount; i++) {
                String name = readBoundedUtf(in, "partyMember.name");
                int mFloor = requireRange(in.readByte(), 0, 3, "partyMember.floorIndex");
                double dist = requireFiniteNonNegative(in.readDouble(), "partyMember.distanceBlocks");
                boolean mDowned = in.readBoolean();
                int mDownedMs = requireNonNegativeInt(in.readInt(), "partyMember.downedRemainingMs");
                party.add(new PartyMember(name, mFloor, dist, mDowned, mDownedMs));
            }

            int gridW = requireRange(in.readByte(), 0, MAX_GRID_SIZE, "gridW");
            int gridD = requireRange(in.readByte(), 0, MAX_GRID_SIZE, "gridD");
            int playerCellX = in.readByte();
            int playerCellZ = in.readByte();
            validatePlayerCell(playerCellX, gridW, "playerCellX");
            validatePlayerCell(playerCellZ, gridD, "playerCellZ");

            int cellCount = requireRange(in.readShort(), 0, MAX_MAP_CELLS, "cellCount");
            if (cellCount > 0 && (gridW == 0 || gridD == 0)) {
                throw new IllegalArgumentException(
                        "mapCells present with empty grid " + gridW + "x" + gridD);
            }
            List<MapCell> cells = new ArrayList<>(cellCount);
            for (int i = 0; i < cellCount; i++) {
                int cx = in.readByte();
                int cz = in.readByte();
                validateMapCellCoord(cx, gridW, "cell.x");
                validateMapCellCoord(cz, gridD, "cell.z");
                int cellType = requireRange(in.readByte(), CELL_UNVISITED, CELL_ALTAR, "cellType");
                int linkMask = Byte.toUnsignedInt(in.readByte());
                if ((linkMask & ~LINK_ALL_MASK) != 0) {
                    throw new IllegalArgumentException(
                            "linkMask out of range: 0x" + Integer.toHexString(linkMask));
                }
                boolean visited = in.readBoolean();
                cells.add(new MapCell(cx, cz, cellType, linkMask, visited));
            }
            if (in.available() != 0) {
                throw new IllegalArgumentException(
                        "unexpected trailing bytes in active raid_hud_s2c");
            }
            return new Snapshot(
                    true,
                    tier,
                    tierName,
                    remainingSec,
                    totalSec,
                    floorIndex,
                    floorCount,
                    floorThemeName,
                    currentRoomName,
                    estimatedLootCoins,
                    lootItemCount,
                    keyCount,
                    threatPercent,
                    mutatorLabel,
                    extractState,
                    extractRemainingMs,
                    extractTotalMs,
                    alarmActive,
                    bossActive,
                    bossName,
                    bossHp,
                    bossMaxHp,
                    bossPhase,
                    downed,
                    downedRemainingMs,
                    party,
                    gridW,
                    gridD,
                    playerCellX,
                    playerCellZ,
                    cells);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new IllegalArgumentException("raid_hud_s2c decode failed", ex);
        }
    }

    public static String truncateString(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= MAX_STRING_CHARS ? value : value.substring(0, MAX_STRING_CHARS);
    }

    public static int cellTypeForModule(RaidModuleType type) {
        if (type == null) {
            return CELL_UNVISITED;
        }
        return switch (type) {
            case ENTRANCE -> CELL_ENTRANCE;
            case CORRIDOR -> CELL_CORRIDOR;
            case JUNCTION -> CELL_JUNCTION;
            case LOOT -> CELL_LOOT;
            case ELEVATOR -> CELL_ELEVATOR;
            case SECONDARY_EXIT -> CELL_SECONDARY_EXIT;
            case EXIT -> CELL_EXIT;
            case BOSS_ARENA -> CELL_BOSS_ARENA;
        };
    }

    public static int linkMaskForDirections(Set<RaidDirection> directions) {
        if (directions == null || directions.isEmpty()) {
            return 0;
        }
        int mask = 0;
        for (RaidDirection dir : directions) {
            if (dir == null) {
                continue;
            }
            mask |= switch (dir) {
                case NORTH -> LINK_NORTH;
                case EAST -> LINK_EAST;
                case SOUTH -> LINK_SOUTH;
                case WEST -> LINK_WEST;
            };
        }
        return mask & LINK_ALL_MASK;
    }

    private static void validateActiveSnapshot(Snapshot s) {
        requireRange(s.tier(), 1, 3, "tier");
        requireBoundedString(s.tierName(), "tierName");
        requireNonNegativeInt(s.remainingSec(), "remainingSec");
        requireNonNegativeInt(s.totalSec(), "totalSec");
        requireRange(s.floorIndex(), 0, 3, "floorIndex");
        requireRange(s.floorCount(), 1, 4, "floorCount");
        requireBoundedString(s.floorThemeName(), "floorThemeName");
        requireBoundedString(s.currentRoomName(), "currentRoomName");
        requireNonNegativeLong(s.estimatedLootCoins(), "estimatedLootCoins");
        requireNonNegativeInt(s.lootItemCount(), "lootItemCount");
        requireNonNegativeInt(s.keyCount(), "keyCount");
        requireRange(s.threatPercent(), 0, 100, "threatPercent");
        requireBoundedString(s.mutatorLabel(), "mutatorLabel");
        requireRange(s.extractState(), EXTRACT_NONE, EXTRACT_LIFT_CHARGING, "extractState");
        requireNonNegativeInt(s.extractRemainingMs(), "extractRemainingMs");
        requireNonNegativeInt(s.extractTotalMs(), "extractTotalMs");
        requireBoundedString(s.bossName(), "bossName");
        requireFiniteNonNegative(s.bossHp(), "bossHp");
        requireFiniteNonNegative(s.bossMaxHp(), "bossMaxHp");
        requireRange(s.bossPhase(), 0, Byte.MAX_VALUE, "bossPhase");
        requireNonNegativeInt(s.downedRemainingMs(), "downedRemainingMs");

        List<PartyMember> party = s.partyMembers();
        if (party.size() > MAX_PARTY_MEMBERS) {
            throw new IllegalArgumentException("partyMembers exceeds max: " + party.size());
        }
        for (PartyMember m : party) {
            Objects.requireNonNull(m, "partyMember");
            requireBoundedString(m.name(), "partyMember.name");
            requireRange(m.floorIndex(), 0, 3, "partyMember.floorIndex");
            requireFiniteNonNegative(m.distanceBlocks(), "partyMember.distanceBlocks");
            requireNonNegativeInt(m.downedRemainingMs(), "partyMember.downedRemainingMs");
        }

        int gridW = requireRange(s.gridW(), 0, MAX_GRID_SIZE, "gridW");
        int gridD = requireRange(s.gridD(), 0, MAX_GRID_SIZE, "gridD");
        validatePlayerCell(s.playerCellX(), gridW, "playerCellX");
        validatePlayerCell(s.playerCellZ(), gridD, "playerCellZ");

        List<MapCell> cells = s.mapCells();
        if (cells.size() > MAX_MAP_CELLS) {
            throw new IllegalArgumentException("mapCells exceeds max: " + cells.size());
        }
        if (!cells.isEmpty() && (gridW == 0 || gridD == 0)) {
            throw new IllegalArgumentException("mapCells present with empty grid");
        }
        for (MapCell cell : cells) {
            Objects.requireNonNull(cell, "mapCell");
            validateMapCellCoord(cell.x(), gridW, "cell.x");
            validateMapCellCoord(cell.z(), gridD, "cell.z");
            requireRange(cell.cellType(), CELL_UNVISITED, CELL_ALTAR, "cellType");
            if ((cell.linkMask() & ~LINK_ALL_MASK) != 0) {
                throw new IllegalArgumentException("linkMask out of range");
            }
        }
    }

    private static String readBoundedUtf(DataInputStream in, String field) throws IOException {
        String s = in.readUTF();
        return requireBoundedString(s, field);
    }

    private static String requireBoundedString(String s, String field) {
        if (s != null && s.length() > MAX_STRING_CHARS) {
            throw new IllegalArgumentException(
                    field + " exceeds max length " + MAX_STRING_CHARS + ": " + s.length());
        }
        return s == null ? "" : s;
    }

    private static int requireRange(int val, int min, int max, String field) {
        if (val < min || val > max) {
            throw new IllegalArgumentException(
                    field + " out of range [" + min + ".." + max + "]: " + val);
        }
        return val;
    }

    private static int requireNonNegativeInt(int val, String field) {
        if (val < 0) {
            throw new IllegalArgumentException(field + " must be >= 0: " + val);
        }
        return val;
    }

    private static long requireNonNegativeLong(long val, String field) {
        if (val < 0L) {
            throw new IllegalArgumentException(field + " must be >= 0: " + val);
        }
        return val;
    }

    private static double requireFiniteNonNegative(double val, String field) {
        if (!Double.isFinite(val) || val < 0.0) {
            throw new IllegalArgumentException(field + " must be finite and >= 0: " + val);
        }
        return val;
    }

    private static void validatePlayerCell(int coord, int gridSize, String field) {
        int upper = gridSize > 0 ? gridSize - 1 : MAX_GRID_SIZE - 1;
        if (coord < -1 || coord > upper) {
            throw new IllegalArgumentException(
                    field + " out of range [-1.." + upper + "]: " + coord);
        }
    }

    private static void validateMapCellCoord(int coord, int gridSize, String field) {
        int upper = gridSize > 0 ? gridSize - 1 : MAX_GRID_SIZE - 1;
        if (coord < 0 || coord > upper) {
            throw new IllegalArgumentException(
                    field + " out of range [0.." + upper + "]: " + coord);
        }
    }
}
