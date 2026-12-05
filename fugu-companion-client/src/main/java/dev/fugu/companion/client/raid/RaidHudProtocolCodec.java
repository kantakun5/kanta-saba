package dev.fugu.companion.client.raid;

import dev.fugu.companion.client.raid.RaidHudSnapshot.MapCell;
import dev.fugu.companion.client.raid.RaidHudSnapshot.PartyMember;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Binary codec for the independent {@code fugu:raid_hud_s2c} ({@code FRH1} v1) plugin channel.
 */
public final class RaidHudProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:raid_hud_s2c";
    public static final byte[] MAGIC = {'F', 'R', 'H', '1'};
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 32_768;
    public static final int MAX_STRING_CHARS = 128;

    public static final int MIN_TIER = 1;
    public static final int MAX_TIER = 3;
    public static final int MIN_FLOOR_INDEX = 0;
    public static final int MAX_FLOOR_INDEX = 3;
    public static final int MIN_FLOOR_COUNT = 1;
    public static final int MAX_FLOOR_COUNT = 4;

    private RaidHudProtocolCodec() {}

    public static byte[] encodeS2C(RaidHudSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (snapshot.active()) {
            validateActiveSnapshot(snapshot);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
            DataOutputStream out = new DataOutputStream(baos);
            out.write(MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeBoolean(snapshot.active());
            if (snapshot.active()) {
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

    public static RaidHudSnapshot decodeS2C(byte[] payload) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException(
                    "raid_hud_s2c payload length out of range: " + (payload == null ? -1 : payload.length));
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
            ByteArrayInputStream bais = new ByteArrayInputStream(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
            DataInputStream in = new DataInputStream(bais);
            boolean active = in.readBoolean();
            if (!active) {
                if (in.available() != 0) {
                    throw new IllegalArgumentException("unexpected trailing bytes in inactive raid_hud_s2c");
                }
                return RaidHudSnapshot.inactive();
            }
            int tier = requireRange(in.readByte(), MIN_TIER, MAX_TIER, "tier");
            String tierName = readBoundedUtf(in, "tierName");
            int remainingSec = requireNonNegativeInt(in.readInt(), "remainingSec");
            int totalSec = requireNonNegativeInt(in.readInt(), "totalSec");
            int floorIndex = requireRange(in.readByte(), MIN_FLOOR_INDEX, MAX_FLOOR_INDEX, "floorIndex");
            int floorCount = requireRange(in.readByte(), MIN_FLOOR_COUNT, MAX_FLOOR_COUNT, "floorCount");
            String floorThemeName = readBoundedUtf(in, "floorThemeName");
            String currentRoomName = readBoundedUtf(in, "currentRoomName");
            long estimatedLootCoins = requireNonNegativeLong(in.readLong(), "estimatedLootCoins");
            int lootItemCount = requireNonNegativeInt(in.readInt(), "lootItemCount");
            int keyCount = requireNonNegativeInt(in.readInt(), "keyCount");
            int threatPercent = requireRange(in.readInt(), 0, 100, "threatPercent");
            String mutatorLabel = readBoundedUtf(in, "mutatorLabel");
            int extractState =
                    requireRange(
                            in.readByte(),
                            RaidHudSnapshot.EXTRACT_NONE,
                            RaidHudSnapshot.EXTRACT_LIFT_CHARGING,
                            "extractState");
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

            int partyCount = requireRange(in.readByte(), 0, RaidHudSnapshot.MAX_PARTY_MEMBERS, "partyCount");
            List<PartyMember> party = new ArrayList<>(partyCount);
            for (int i = 0; i < partyCount; i++) {
                String name = readBoundedUtf(in, "partyMember.name");
                int mFloor = requireRange(in.readByte(), MIN_FLOOR_INDEX, MAX_FLOOR_INDEX, "partyMember.floorIndex");
                double dist = requireFiniteNonNegative(in.readDouble(), "partyMember.distanceBlocks");
                boolean mDowned = in.readBoolean();
                int mDownedMs = requireNonNegativeInt(in.readInt(), "partyMember.downedRemainingMs");
                party.add(new PartyMember(name, mFloor, dist, mDowned, mDownedMs));
            }

            int gridW = requireRange(in.readByte(), 0, RaidHudSnapshot.MAX_GRID_SIZE, "gridW");
            int gridD = requireRange(in.readByte(), 0, RaidHudSnapshot.MAX_GRID_SIZE, "gridD");
            int playerCellX = in.readByte();
            int playerCellZ = in.readByte();
            validatePlayerCell(playerCellX, gridW, "playerCellX");
            validatePlayerCell(playerCellZ, gridD, "playerCellZ");

            int cellCount = requireRange(in.readShort(), 0, RaidHudSnapshot.MAX_MAP_CELLS, "cellCount");
            if (cellCount > 0 && (gridW == 0 || gridD == 0)) {
                throw new IllegalArgumentException("mapCells present with empty grid " + gridW + "x" + gridD);
            }
            List<MapCell> cells = new ArrayList<>(cellCount);
            for (int i = 0; i < cellCount; i++) {
                int cx = in.readByte();
                int cz = in.readByte();
                validateMapCellCoord(cx, gridW, "cell.x");
                validateMapCellCoord(cz, gridD, "cell.z");
                int cellType =
                        requireRange(
                                in.readByte(),
                                RaidHudSnapshot.CELL_UNVISITED,
                                RaidHudSnapshot.CELL_ALTAR,
                                "cellType");
                int linkMask = Byte.toUnsignedInt(in.readByte());
                if ((linkMask & ~RaidHudSnapshot.LINK_ALL_MASK) != 0) {
                    throw new IllegalArgumentException("linkMask out of range: 0x" + Integer.toHexString(linkMask));
                }
                boolean visited = in.readBoolean();
                cells.add(new MapCell(cx, cz, cellType, linkMask, visited));
            }
            if (in.available() != 0) {
                throw new IllegalArgumentException("unexpected trailing bytes in active raid_hud_s2c");
            }
            return new RaidHudSnapshot(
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

    private static void validateActiveSnapshot(RaidHudSnapshot s) {
        requireRange(s.tier(), MIN_TIER, MAX_TIER, "tier");
        requireBoundedString(s.tierName(), "tierName");
        requireNonNegativeInt(s.remainingSec(), "remainingSec");
        requireNonNegativeInt(s.totalSec(), "totalSec");
        requireRange(s.floorIndex(), MIN_FLOOR_INDEX, MAX_FLOOR_INDEX, "floorIndex");
        requireRange(s.floorCount(), MIN_FLOOR_COUNT, MAX_FLOOR_COUNT, "floorCount");
        requireBoundedString(s.floorThemeName(), "floorThemeName");
        requireBoundedString(s.currentRoomName(), "currentRoomName");
        requireNonNegativeLong(s.estimatedLootCoins(), "estimatedLootCoins");
        requireNonNegativeInt(s.lootItemCount(), "lootItemCount");
        requireNonNegativeInt(s.keyCount(), "keyCount");
        requireRange(s.threatPercent(), 0, 100, "threatPercent");
        requireBoundedString(s.mutatorLabel(), "mutatorLabel");
        requireRange(
                s.extractState(),
                RaidHudSnapshot.EXTRACT_NONE,
                RaidHudSnapshot.EXTRACT_LIFT_CHARGING,
                "extractState");
        requireNonNegativeInt(s.extractRemainingMs(), "extractRemainingMs");
        requireNonNegativeInt(s.extractTotalMs(), "extractTotalMs");
        requireBoundedString(s.bossName(), "bossName");
        requireFiniteNonNegative(s.bossHp(), "bossHp");
        requireFiniteNonNegative(s.bossMaxHp(), "bossMaxHp");
        requireRange(s.bossPhase(), 0, Byte.MAX_VALUE, "bossPhase");
        requireNonNegativeInt(s.downedRemainingMs(), "downedRemainingMs");

        List<PartyMember> party = s.partyMembers();
        if (party.size() > RaidHudSnapshot.MAX_PARTY_MEMBERS) {
            throw new IllegalArgumentException(
                    "partyMembers exceeds max " + RaidHudSnapshot.MAX_PARTY_MEMBERS + ": " + party.size());
        }
        for (PartyMember m : party) {
            if (m == null) {
                throw new IllegalArgumentException("partyMember must not be null");
            }
            requireBoundedString(m.name(), "partyMember.name");
            requireRange(m.floorIndex(), MIN_FLOOR_INDEX, MAX_FLOOR_INDEX, "partyMember.floorIndex");
            requireFiniteNonNegative(m.distanceBlocks(), "partyMember.distanceBlocks");
            requireNonNegativeInt(m.downedRemainingMs(), "partyMember.downedRemainingMs");
        }

        int gridW = requireRange(s.gridW(), 0, RaidHudSnapshot.MAX_GRID_SIZE, "gridW");
        int gridD = requireRange(s.gridD(), 0, RaidHudSnapshot.MAX_GRID_SIZE, "gridD");
        validatePlayerCell(s.playerCellX(), gridW, "playerCellX");
        validatePlayerCell(s.playerCellZ(), gridD, "playerCellZ");

        List<MapCell> cells = s.mapCells();
        if (cells.size() > RaidHudSnapshot.MAX_MAP_CELLS) {
            throw new IllegalArgumentException(
                    "mapCells exceeds max " + RaidHudSnapshot.MAX_MAP_CELLS + ": " + cells.size());
        }
        if (!cells.isEmpty() && (gridW == 0 || gridD == 0)) {
            throw new IllegalArgumentException("mapCells present with empty grid " + gridW + "x" + gridD);
        }
        for (MapCell cell : cells) {
            if (cell == null) {
                throw new IllegalArgumentException("mapCell must not be null");
            }
            validateMapCellCoord(cell.x(), gridW, "cell.x");
            validateMapCellCoord(cell.z(), gridD, "cell.z");
            requireRange(
                    cell.cellType(),
                    RaidHudSnapshot.CELL_UNVISITED,
                    RaidHudSnapshot.CELL_ALTAR,
                    "cellType");
            if ((cell.linkMask() & ~RaidHudSnapshot.LINK_ALL_MASK) != 0) {
                throw new IllegalArgumentException("linkMask out of range: 0x" + Integer.toHexString(cell.linkMask()));
            }
        }
    }

    private static String readBoundedUtf(DataInputStream in, String field) throws IOException {
        String s = in.readUTF();
        return requireBoundedString(s, field);
    }

    private static String requireBoundedString(String s, String field) {
        if (s != null && s.length() > MAX_STRING_CHARS) {
            throw new IllegalArgumentException(field + " exceeds max length " + MAX_STRING_CHARS + ": " + s.length());
        }
        return s == null ? "" : s;
    }

    private static int requireRange(int val, int min, int max, String field) {
        if (val < min || val > max) {
            throw new IllegalArgumentException(field + " out of range [" + min + ".." + max + "]: " + val);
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
        int upper = gridSize > 0 ? gridSize - 1 : RaidHudSnapshot.MAX_GRID_SIZE - 1;
        if (coord < -1 || coord > upper) {
            throw new IllegalArgumentException(field + " out of range [-1.." + upper + "]: " + coord);
        }
    }

    private static void validateMapCellCoord(int coord, int gridSize, String field) {
        int upper = gridSize > 0 ? gridSize - 1 : RaidHudSnapshot.MAX_GRID_SIZE - 1;
        if (coord < 0 || coord > upper) {
            throw new IllegalArgumentException(field + " out of range [0.." + upper + "]: " + coord);
        }
    }
}
