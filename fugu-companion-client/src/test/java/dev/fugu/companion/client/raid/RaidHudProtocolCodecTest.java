package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidHudSnapshot.MapCell;
import dev.fugu.companion.client.raid.RaidHudSnapshot.PartyMember;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RaidHudProtocolCodecTest {
    @Test
    void roundTripsInactiveSnapshotAndStateReset() {
        RaidHudSnapshot inactive = RaidHudSnapshot.inactive();
        byte[] wire = RaidHudProtocolCodec.encodeS2C(inactive);
        assertEquals('F', wire[0]);
        assertEquals('R', wire[1]);
        assertEquals('H', wire[2]);
        assertEquals('1', wire[3]);
        assertEquals(1, wire[4]);

        RaidHudSnapshot decoded = RaidHudProtocolCodec.decodeS2C(wire);
        assertFalse(decoded.active());
        assertEquals(inactive, decoded);

        RaidHudState state = new RaidHudState();
        state.onPayloadBytes(wire);
        assertFalse(state.snapshot().active());
        assertTrue(state.lastUpdatedMs() > 0L);
        state.reset();
        assertEquals(0L, state.lastUpdatedMs());
        assertFalse(state.snapshot().active());
    }

    @Test
    void roundTripsFullActiveSnapshotWithJapanesePartyAnd64Cells() {
        List<PartyMember> party = List.of(
                new PartyMember("ふぐ太郎", 2, 14.5, false, 0),
                new PartyMember("剣士アリス", 2, 28.25, true, 12_400),
                new PartyMember("賢者ボブ", 0, 64.0, false, 0),
                new PartyMember("狩人ミカ", 3, 9.75, false, 0));

        List<MapCell> cells = new ArrayList<>(64);
        for (int z = 0; z < 8; z++) {
            for (int x = 0; x < 8; x++) {
                int idx = z * 8 + x;
                int cellType = idx % 11;
                int linkMask = (z > 0 ? RaidHudSnapshot.LINK_NORTH : 0)
                        | (x < 7 ? RaidHudSnapshot.LINK_EAST : 0)
                        | (z < 7 ? RaidHudSnapshot.LINK_SOUTH : 0)
                        | (x > 0 ? RaidHudSnapshot.LINK_WEST : 0);
                cells.add(new MapCell(x, z, cellType, linkMask, (idx % 3) != 0));
            }
        }

        RaidHudSnapshot snap = new RaidHudSnapshot(
                true,
                3,
                "Tier3 深淵",
                742,
                1200,
                2,
                3,
                "古書庫",
                "封印された閲覧室",
                128_450L,
                14,
                2,
                68,
                "霧・視界狭小",
                RaidHudSnapshot.EXTRACT_CHARGING_PRIMARY,
                6_500,
                10_000,
                true,
                true,
                "深淵の書庫番",
                420.5,
                1000.0,
                2,
                true,
                11_000,
                party,
                8,
                8,
                3,
                4,
                cells);

        byte[] wire = RaidHudProtocolCodec.encodeS2C(snap);
        assertTrue(wire.length <= RaidHudProtocolCodec.MAX_S2C_BYTES);
        assertEquals(64, snap.mapCells().size());
        assertEquals(4, snap.partyMembers().size());

        RaidHudSnapshot decoded = RaidHudProtocolCodec.decodeS2C(wire);
        assertEquals(snap, decoded);
        assertTrue(decoded.active());
        assertEquals("Tier3 深淵", decoded.tierName());
        assertEquals("古書庫", decoded.floorThemeName());
        assertEquals("封印された閲覧室", decoded.currentRoomName());
        assertEquals("深淵の書庫番", decoded.bossName());
        assertEquals(4, decoded.partyMembers().size());
        assertEquals(64, decoded.mapCells().size());
    }

    @Test
    void rejectsInvalidHeaderLengthTrailingAndOverCount() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(null));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(new byte[] {'F', 'R', 'H', '1', 1}));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidHudProtocolCodec.decodeS2C(new byte[RaidHudProtocolCodec.MAX_S2C_BYTES + 1]));

        byte[] validInactive = RaidHudProtocolCodec.encodeS2C(RaidHudSnapshot.inactive());

        byte[] badMagic = validInactive.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(badMagic));

        byte[] badVersion = validInactive.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(badVersion));

        byte[] trailingInactive = new byte[validInactive.length + 1];
        System.arraycopy(validInactive, 0, trailingInactive, 0, validInactive.length);
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(trailingInactive));

        byte[] validActive = RaidHudProtocolCodec.encodeS2C(validMinimalActive());
        byte[] trailingActive = new byte[validActive.length + 1];
        System.arraycopy(validActive, 0, trailingActive, 0, validActive.length);
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(trailingActive));

        byte[] truncatedActive = new byte[] {'F', 'R', 'H', '1', 1, 1, 2, 0, 3, 'a'};
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(truncatedActive));

        // Raw wire partyCount > 4 and < 0
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(5, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 1.0, 1.0, 1.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(-1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 1.0, 1.0, 1.0, "T1")));

        // Raw wire cellCount > 64 and < 0
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 8, 8, 0, 0, 65, 0, 0, 1, 1, 0, 0, 1.0, 1.0, 1.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 8, 8, 0, 0, -1, 0, 0, 1, 1, 0, 0, 1.0, 1.0, 1.0, "T1")));
    }

    @Test
    void rejectsNonFiniteDoublesNegativeFieldsOversizedGridAndOverlongStringsOnDecodeAndEncode() throws IOException {
        // Non-finite doubles on decodeS2C
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, Double.NaN, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, Double.POSITIVE_INFINITY, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, Double.NEGATIVE_INFINITY, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, -0.5, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, -1.0, "T1")));

        // Negative / out-of-range tier, floorIndex, floorCount, mFloor, remainingSec, loot, extractState, downedMs
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 0, 0, 0, 0, 4, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 0, 0, 0, 0, 1, -1, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 0, 0, 0, 0, 1, 4, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, -1, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(1, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 4, 10.0, 100.0, 5.0, "T1")));

        // Oversized grid (> 8), negative grid, out-of-range playerCell, out-of-range cell coords, invalid cellType
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 9, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 9, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, -1, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 4, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, -2, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 1, 4, 0, 1, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 1, 0, 0, 11, 1, 0, 0, 10.0, 100.0, 5.0, "T1")));

        // Overlong UTF string (> 128 chars)
        String tooLong = "あ".repeat(RaidHudProtocolCodec.MAX_STRING_CHARS + 1);
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.decodeS2C(buildRawPacket(0, 4, 4, 0, 0, 0, 0, 0, 0, 1, 0, 0, 10.0, 100.0, 5.0, tooLong)));

        // Symmetric encodeS2C rejection
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 0, "T0", 60, 60, 1, 2, "A", "B", 0L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0, List.of(), 4, 4, 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 1, "T1", -1, 60, 1, 2, "A", "B", 0L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0, List.of(), 4, 4, 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 1, "T1", 60, 60, 1, 2, "A", "B", -1L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0, List.of(), 4, 4, 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 1, "T1", 60, 60, 1, 2, "A", "B", 0L, 0, 0, 0, "",
                0, 0, 0, false, true, "Boss", Double.NaN, 100.0, 1, false, 0, List.of(), 4, 4, 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 1, "T1", 60, 60, 1, 2, "A", "B", 0L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0,
                List.of(new PartyMember("p1", 1, Double.POSITIVE_INFINITY, false, 0)),
                4, 4, 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 1, tooLong, 60, 60, 1, 2, "A", "B", 0L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0, List.of(), 4, 4, 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> RaidHudProtocolCodec.encodeS2C(new RaidHudSnapshot(
                true, 1, "T1", 60, 60, 1, 2, "A", "B", 0L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0, 0, 0, false, 0, List.of(), 9, 4, 0, 0, List.of())));
    }

    private static RaidHudSnapshot validMinimalActive() {
        return new RaidHudSnapshot(
                true, 1, "T1", 60, 60, 1, 2, "石室", "入口", 0L, 0, 0, 0, "",
                0, 0, 0, false, false, "", 0.0, 0.0, 0, false, 0,
                List.of(), 4, 4, -1, -1, List.of());
    }

    private static byte[] buildRawPacket(
            int partyCount,
            int gridW,
            int gridD,
            int playerX,
            int playerZ,
            int cellCount,
            int cellX,
            int cellZ,
            int cellType,
            int tier,
            int floorIndex,
            int memberFloor,
            double bossHp,
            double bossMaxHp,
            double memberDist,
            String tierName)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.write(RaidHudProtocolCodec.MAGIC);
        out.writeByte(RaidHudProtocolCodec.PROTOCOL_VERSION);
        out.writeBoolean(true);
        out.writeByte(tier);
        out.writeUTF(tierName);
        out.writeInt(60);
        out.writeInt(120);
        out.writeByte(floorIndex);
        out.writeByte(3);
        out.writeUTF("Theme");
        out.writeUTF("Room");
        out.writeLong(100L);
        out.writeInt(1);
        out.writeInt(0);
        out.writeInt(25);
        out.writeUTF("");
        out.writeByte(0);
        out.writeInt(0);
        out.writeInt(0);
        out.writeBoolean(false);
        out.writeBoolean(true);
        out.writeUTF("Boss");
        out.writeDouble(bossHp);
        out.writeDouble(bossMaxHp);
        out.writeByte(1);
        out.writeBoolean(false);
        out.writeInt(0);
        out.writeByte(partyCount);
        int actualParty = Math.max(0, Math.min(4, partyCount));
        for (int i = 0; i < actualParty; i++) {
            out.writeUTF("M" + i);
            out.writeByte(memberFloor);
            out.writeDouble(memberDist);
            out.writeBoolean(false);
            out.writeInt(0);
        }
        out.writeByte(gridW);
        out.writeByte(gridD);
        out.writeByte(playerX);
        out.writeByte(playerZ);
        out.writeShort(cellCount);
        int actualCells = Math.max(0, Math.min(64, cellCount));
        for (int i = 0; i < actualCells; i++) {
            out.writeByte(cellX);
            out.writeByte(cellZ);
            out.writeByte(cellType);
            out.writeByte(0);
            out.writeBoolean(true);
        }
        out.flush();
        return baos.toByteArray();
    }
}
