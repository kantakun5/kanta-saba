package dev.fugu.lounge.lifegame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.lifegame.LifeGameWireCodec.NodeView;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.OptionView;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.SeatView;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireAction;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireSnapshot;
import dev.fugu.lounge.lifegame.engine.LifeGameBoardCatalog;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.BoardSpace;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeGameWireCodecTest {

    @Test
    void roundTripsSnapshotS2CWithNodesAndWithoutNodes() {
        List<NodeView> nodes = new ArrayList<>();
        for (BoardSpace sp : LifeGameBoardCatalog.shortCourse().spaces()) {
            nodes.add(new NodeView(
                    sp.id(), (float) sp.u(), (float) sp.v(), sp.kind().name(),
                    sp.label(), sp.tooltip(), sp.nextIds()));
        }

        List<SeatView> seats = List.of(
                new SeatView(
                        0, true, true, false, "", "Alice", "red", true, true, false, false, 0,
                        "S05", 124_000L, 1, "SLAYER_HUNTER", "討伐ハンター", "熟練",
                        true, 1, List.of("チビ狼", "黄金フグ"), 4,
                        40_000L, 199_000L, 12_500L, 0L, false, false),
                new SeatView(
                        1, true, false, true, "GAMBLER", "Bot-ギャンブラー派-1", "blue",
                        true, true, false, true, 1,
                        "S35", 180_000L, 0, "MARKET_TRADER", "金融トレーダー", "マスター",
                        false, 0, List.of(), 1,
                        0L, 245_000L, -12_500L, 0L, true, true));

        List<OptionView> options = List.of(
                new OptionView(0, "buy", "マイホーム購入", "査定 $48,000", -55_000L, true),
                new OptionView(1, "skip", "見送る", "今回は見送る", 0L, true));

        WireSnapshot withNodes = new WireSnapshot(
                true, "lg-1001", "3D フグ人生ゲーム", "navy", true, "SHORT_36", 2, 500_000L, false,
                "OPTION_CHOICE", 3L, 14L, 7L, 0, 0, true, 8, 24, 24, 987654321L, 19, false,
                false, false, false, 8L, 1_500_000L, "マイホーム検討", 42, "OPEN",
                "ルーレット 8 マス進む", 12_000L, 1, true,
                nodes, seats, options,
                List.of("ゲームスタート！", "給料日 +36000"),
                List.of("S03", "S04", "S05"));

        byte[] encodedWithNodes = LifeGameWireCodec.encodeSnapshotS2C(withNodes);
        assertTrue(encodedWithNodes.length <= LifeGameWireCodec.MAX_S2C_BYTES);
        ByteBuffer buf = ByteBuffer.wrap(encodedWithNodes);
        assertEquals(LifeGameWireCodec.S2C_MAGIC, buf.getInt());
        assertEquals(LifeGameWireCodec.PROTOCOL_VERSION, buf.get() & 0xFF);
        assertEquals(withNodes, LifeGameWireCodec.decodeSnapshotS2C(encodedWithNodes));

        WireSnapshot withoutNodes = new WireSnapshot(
                true, "lg-1001", "3D フグ人生ゲーム", "navy", true, "SHORT_36", 2, 500_000L, false,
                "TURN_READY", 3L, 15L, 8L, 1, 0, true, 0, 0, 24, 987654321L, 25, true,
                false, false, false, 8L, 1_500_000L, "手番進行中", 43, "TURN_READY",
                "見送った", 0L, 1, false,
                List.of(), seats, List.of(), List.of("見送った"), List.of());
        byte[] encodedNoNodes = LifeGameWireCodec.encodeSnapshotS2C(withoutNodes);
        assertTrue(encodedNoNodes.length < encodedWithNodes.length);
        assertEquals(withoutNodes, LifeGameWireCodec.decodeSnapshotS2C(encodedNoNodes));

        WireSnapshot closed = WireSnapshot.closed("lg-1001");
        WireSnapshot closedDecoded = LifeGameWireCodec.decodeSnapshotS2C(
                LifeGameWireCodec.encodeSnapshotS2C(closed));
        assertFalse(closedDecoded.open());
        assertEquals("lg-1001", closedDecoded.installId());
        assertEquals(-1, closedDecoded.currentSeatIndex());
    }

    @Test
    void roundTripsAll15C2SActions() {
        List<WireAction> actions = List.of(
                new WireAction(LifeGameWireCodec.ACT_JOIN_SEAT, "lg-1", 0L, 1L, 0L, 1, -1, ""),
                new WireAction(LifeGameWireCodec.ACT_LEAVE_SEAT, "lg-1", 0L, 2L, 0L, 2, 0, ""),
                new WireAction(LifeGameWireCodec.ACT_ADD_BOT, "lg-1", 0L, 3L, 0L, 3, 2, ""),
                new WireAction(LifeGameWireCodec.ACT_REMOVE_BOT, "lg-1", 0L, 4L, 0L, 4, 1, ""),
                new WireAction(LifeGameWireCodec.ACT_SET_COURSE, "lg-1", 0L, 5L, 0L, 5, 1, ""),
                new WireAction(LifeGameWireCodec.ACT_SET_RATE_TIER, "lg-1", 0L, 6L, 0L, 6, 4, ""),
                new WireAction(LifeGameWireCodec.ACT_READY_TOGGLE, "lg-1", 0L, 7L, 0L, 7, 0, ""),
                new WireAction(LifeGameWireCodec.ACT_START_MATCH, "lg-1", 0L, 8L, 0L, 8, 0, ""),
                new WireAction(LifeGameWireCodec.ACT_SPIN_WHEEL, "lg-1", 1L, 9L, 1L, 9, 0, ""),
                new WireAction(LifeGameWireCodec.ACT_CHOOSE_BRANCH, "lg-1", 1L, 10L, 1L, 10, 0, "S04"),
                new WireAction(LifeGameWireCodec.ACT_CHOOSE_OPTION, "lg-1", 1L, 11L, 2L, 11, 1, ""),
                new WireAction(LifeGameWireCodec.ACT_GOAL_PREDICT_HIGH_LOW, "lg-1", 1L, 12L, 3L, 12, 1, ""),
                new WireAction(LifeGameWireCodec.ACT_TOGGLE_FAST_BOT, "lg-1", 1L, 13L, 3L, 13, 0, ""),
                new WireAction(LifeGameWireCodec.ACT_FORFEIT_MATCH, "lg-1", 1L, 14L, 3L, 14, 0, ""),
                new WireAction(LifeGameWireCodec.ACT_CLOSE_UI, "lg-1", 1L, 14L, 3L, 15, 0, ""));

        for (WireAction act : actions) {
            assertTrue(act.isValid());
            byte[] encoded = LifeGameWireCodec.encodeActionC2S(act);
            ByteBuffer buf = ByteBuffer.wrap(encoded);
            assertEquals(LifeGameWireCodec.C2S_MAGIC, buf.getInt());
            assertEquals(LifeGameWireCodec.PROTOCOL_VERSION, buf.get() & 0xFF);
            assertEquals(act, LifeGameWireCodec.decodeActionC2S(encoded));
        }
    }

    @Test
    void rejectsMalformedTamperedOversizedAndInvalidUtf8Payloads() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeSnapshotS2C(new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeActionC2S(new byte[] {1, 2, 3}));

        byte[] validS2C = LifeGameWireCodec.encodeSnapshotS2C(WireSnapshot.closed("lg-1"));
        byte[] badMagic = validS2C.clone();
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeSnapshotS2C(badMagic));

        byte[] badVer = validS2C.clone();
        badVer[4] = 99;
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeSnapshotS2C(badVer));

        byte[] trailing = new byte[validS2C.length + 1];
        System.arraycopy(validS2C, 0, trailing, 0, validS2C.length);
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeSnapshotS2C(trailing));

        // Oversized buffer rejected before parsing
        assertThrows(IllegalArgumentException.class, () ->
                LifeGameWireCodec.decodeSnapshotS2C(new byte[LifeGameWireCodec.MAX_S2C_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () ->
                LifeGameWireCodec.decodeActionC2S(new byte[LifeGameWireCodec.MAX_C2S_BYTES + 1]));

        // Invalid action IDs / arguments rejected
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.encodeActionC2S(
                new WireAction(0, "lg-1", 0L, 0L, 0L, 1, 0, "")));
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.encodeActionC2S(
                new WireAction(16, "lg-1", 0L, 0L, 0L, 1, 0, "")));
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.encodeActionC2S(
                new WireAction(LifeGameWireCodec.ACT_SET_RATE_TIER, "lg-1", 0L, 0L, 0L, 1, 9, "")));
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.encodeActionC2S(
                new WireAction(LifeGameWireCodec.ACT_GOAL_PREDICT_HIGH_LOW, "lg-1", 0L, 0L, 0L, 1, 2, "")));

        // Invalid UTF-8 bytes in C2S string
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(LifeGameWireCodec.C2S_MAGIC);
        dos.writeByte(LifeGameWireCodec.PROTOCOL_VERSION);
        dos.writeByte(LifeGameWireCodec.ACT_SPIN_WHEEL);
        dos.writeShort(2);
        dos.write(new byte[] {(byte) 0xFF, (byte) 0xFE});
        dos.writeLong(1L);
        dos.writeLong(1L);
        dos.writeLong(1L);
        dos.writeInt(1);
        dos.writeInt(0);
        dos.writeShort(0);
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> LifeGameWireCodec.decodeActionC2S(baos.toByteArray()));

        // Tampered oversized seatCount in S2C rejected before allocation
        ByteArrayOutputStream badSeats = new ByteArrayOutputStream();
        DataOutputStream sdos = new DataOutputStream(badSeats);
        sdos.writeInt(LifeGameWireCodec.S2C_MAGIC);
        sdos.writeByte(LifeGameWireCodec.PROTOCOL_VERSION);
        sdos.writeBoolean(true);
        LifeGameWireCodec.writeStr(sdos, "lg-1");
        LifeGameWireCodec.writeStr(sdos, "title");
        LifeGameWireCodec.writeStr(sdos, "green");
        sdos.writeBoolean(true);
        LifeGameWireCodec.writeStr(sdos, "SHORT_36");
        sdos.writeInt(0);
        sdos.writeLong(0L);
        sdos.writeBoolean(true);
        LifeGameWireCodec.writeStr(sdos, "LOBBY");
        sdos.writeLong(0L);
        sdos.writeLong(0L);
        sdos.writeLong(0L);
        sdos.writeInt(-1);
        sdos.writeInt(-1);
        sdos.writeBoolean(false);
        sdos.writeInt(0);
        sdos.writeInt(0);
        sdos.writeInt(0);
        sdos.writeLong(0L);
        sdos.writeInt(0);
        sdos.writeBoolean(false);
        sdos.writeBoolean(false);
        sdos.writeBoolean(false);
        sdos.writeBoolean(false);
        sdos.writeLong(0L);
        sdos.writeLong(0L);
        LifeGameWireCodec.writeStr(sdos, "");
        sdos.writeInt(0);
        LifeGameWireCodec.writeStr(sdos, "");
        LifeGameWireCodec.writeStr(sdos, "");
        sdos.writeLong(0L);
        sdos.writeInt(1);
        sdos.writeBoolean(false); // nodesIncluded = false
        sdos.writeByte(99); // invalid seatCount > MAX_SEATS (6)
        sdos.flush();
        assertThrows(IllegalArgumentException.class, () ->
                LifeGameWireCodec.decodeSnapshotS2C(badSeats.toByteArray()));
    }
}
