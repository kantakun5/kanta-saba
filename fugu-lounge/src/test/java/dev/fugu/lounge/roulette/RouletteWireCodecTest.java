package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.roulette.RouletteWireCodec.RouletteSeatView;
import dev.fugu.lounge.roulette.RouletteWireCodec.SpotBetView;
import dev.fugu.lounge.roulette.RouletteWireCodec.WireAction;
import dev.fugu.lounge.roulette.RouletteWireCodec.WireSnapshot;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.api.Test;

class RouletteWireCodecTest {

    @Test
    void roundTripsSnapshotS2CWithJapaneseTextBetsSeatsAndHistory() {
        WireSnapshot original = new WireSnapshot(
                true,
                "rl-1234",
                "ルーレットテーブル",
                "WINE",
                true,
                false,
                "RESULT",
                42,
                0,
                70,
                70,
                987654321L,
                17,
                1_500_000L,
                50_000L,
                45_000_000L,
                50_000_000L,
                5_000_000L,
                1_500L,
                36_000L,
                34_500L,
                true,
                false,
                true,
                false,
                "当選番号: 黒 17 (#42)",
                19,
                "SPIN_RESULT",
                List.of(
                        new SpotBetView("S_17", 1_000L, 500L, true),
                        new SpotBetView("RED", 500L, 0L, false)),
                List.of(
                        new RouletteSeatView("Alice", true, false, false, 1_500L, 36_000L, 34_500L),
                        new RouletteSeatView("Bob", false, true, true, 500L, 0L, -500L)),
                List.of(17, 0, 32, 15, 19),
                List.of(17, 32),
                List.of(13, 26));

        byte[] encoded = RouletteWireCodec.encodeSnapshotS2C(original);
        ByteBuffer buf = ByteBuffer.wrap(encoded);
        assertEquals(0x464C5231, buf.getInt()); // "FLR1"
        assertEquals(1, buf.get() & 0xFF);

        WireSnapshot decoded = RouletteWireCodec.decodeSnapshotS2C(encoded);
        assertEquals(original, decoded);

        WireSnapshot closed = WireSnapshot.closed("rl-1234");
        byte[] closedBytes = RouletteWireCodec.encodeSnapshotS2C(closed);
        WireSnapshot closedDecoded = RouletteWireCodec.decodeSnapshotS2C(closedBytes);
        assertFalse(closedDecoded.open());
        assertEquals("rl-1234", closedDecoded.installId());
        assertEquals(-1, closedDecoded.winningNumber());
    }

    @Test
    void roundTripsAllValidC2SActions() {
        List<WireAction> actions = List.of(
                new WireAction("rl-1", RouletteWireCodec.ACT_PLACE_BET, "S_17", 0, 500L),
                new WireAction("rl-1", RouletteWireCodec.ACT_REMOVE_BET, "RED", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_UNDO_BET, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_CLEAR_BETS, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_REBET, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_DOUBLE_BETS, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_SET_MODE, "", 1, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_RESET_PRACTICE_CHIPS, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_SPIN, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_OPEN_LAUNCHER, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_OPEN_CLASSIC, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_LEAVE_TABLE, "", 0, 0L),
                new WireAction("rl-1", RouletteWireCodec.ACT_CLOSE, "", 0, 0L));

        for (WireAction act : actions) {
            assertTrue(act.isValid());
            byte[] encoded = RouletteWireCodec.encodeActionC2S(act);
            ByteBuffer buf = ByteBuffer.wrap(encoded);
            assertEquals(0x464C4331, buf.getInt()); // "FLC1"
            assertEquals(1, buf.get() & 0xFF);
            assertEquals(act, RouletteWireCodec.decodeActionC2S(encoded));
        }
    }

    @Test
    void rejectsMalformedOrTamperedPayloads() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeSnapshotS2C(new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeActionC2S(new byte[] {1, 2, 3}));

        byte[] validS2C = RouletteWireCodec.encodeSnapshotS2C(WireSnapshot.closed("rl-1"));
        byte[] badMagic = validS2C.clone();
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeSnapshotS2C(badMagic));

        byte[] badVer = validS2C.clone();
        badVer[4] = 99;
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeSnapshotS2C(badVer));

        byte[] trailing = new byte[validS2C.length + 1];
        System.arraycopy(validS2C, 0, trailing, 0, validS2C.length);
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeSnapshotS2C(trailing));

        byte[] validC2S = RouletteWireCodec.encodeActionC2S(
                new WireAction("rl-1", RouletteWireCodec.ACT_SPIN, "", 0, 0L));
        byte[] badC2SMagic = validC2S.clone();
        badC2SMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeActionC2S(badC2SMagic));

        byte[] badC2STrailing = new byte[validC2S.length + 2];
        System.arraycopy(validC2S, 0, badC2STrailing, 0, validC2S.length);
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeActionC2S(badC2STrailing));

        // Invalid action fields
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.encodeActionC2S(
                new WireAction("rl-1", RouletteWireCodec.ACT_PLACE_BET, "", 0, 500L)));
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.encodeActionC2S(
                new WireAction("rl-1", RouletteWireCodec.ACT_PLACE_BET, "RED", 0, 0L)));
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.encodeActionC2S(
                new WireAction("rl-1", RouletteWireCodec.ACT_SET_MODE, "", 2, 0L)));

        // Invalid UTF-8 bytes in C2S string
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(RouletteWireCodec.C2S_MAGIC);
        dos.writeByte(RouletteWireCodec.PROTOCOL_VERSION);
        dos.writeShort(2);
        dos.write(new byte[] {(byte) 0xFF, (byte) 0xFE});
        dos.writeShort(4);
        dos.writeBytes("SPIN");
        dos.writeShort(0);
        dos.writeInt(0);
        dos.writeLong(0L);
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> RouletteWireCodec.decodeActionC2S(baos.toByteArray()));
    }
}
