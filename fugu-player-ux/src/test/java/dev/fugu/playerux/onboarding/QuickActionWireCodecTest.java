package dev.fugu.playerux.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class QuickActionWireCodecTest {

    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final long SESSION = 0x0102030405060708L;

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] unhex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    void goldenOpenSessionAndResultFrames() {
        // caps 0x15 = chinchiro|trade|partyInvite; name "bob" = 626f62
        String expectedOpen =
                "4651533101" + "0000001f" + "01" + "0102030405060708"
                        + "0000000000000000" + "0000000000000001" + "0003" + "626f62" + "15";
        assertEquals(
                expectedOpen,
                hex(QuickActionWireCodec.encodeOpenSession(SESSION, TARGET, "bob", 0x15)));
        QuickActionWireCodec.OpenSessionMessage decoded =
                QuickActionWireCodec.decodeOpenSession(unhex(expectedOpen));
        assertEquals(SESSION, decoded.sessionId());
        assertEquals(TARGET, decoded.targetUuid());
        assertEquals("bob", decoded.targetName());
        assertEquals(0x15, decoded.capabilities());

        String expectedResult = "4651533101" + "0000000a" + "02" + "0102030405060708" + "04";
        assertEquals(
                expectedResult,
                hex(QuickActionWireCodec.encodeResult(
                        SESSION, QuickActionWireCodec.ResultCode.COMBAT)));
        assertEquals(
                new QuickActionWireCodec.ResultMessage(
                        SESSION, QuickActionWireCodec.ResultCode.COMBAT),
                QuickActionWireCodec.decodeResult(unhex(expectedResult)));
    }

    @Test
    void goldenC2sFrames() {
        String expectedOpenReq =
                "4651433101" + "00000015" + "01" + "0000002a"
                        + "0000000000000000" + "0000000000000001";
        assertEquals(
                expectedOpenReq,
                hex(QuickActionWireCodec.encodeOpenRequest(42, TARGET)));
        assertEquals(
                new QuickActionWireCodec.OpenRequestMessage(42, TARGET),
                QuickActionWireCodec.decodeC2S(unhex(expectedOpenReq)));

        String expectedAction = "4651433101" + "0000000a" + "02" + "0102030405060708" + "03";
        assertEquals(
                expectedAction,
                hex(QuickActionWireCodec.encodeActionRequest(SESSION, 3)));
        assertEquals(
                new QuickActionWireCodec.ActionRequestMessage(SESSION, 3),
                QuickActionWireCodec.decodeC2S(unhex(expectedAction)));
    }

    @Test
    void strictDecodeRejectsTampering() {
        byte[] good = QuickActionWireCodec.encodeActionRequest(SESSION, 1);
        byte[] badMagic = good.clone();
        badMagic[3] = '9';
        assertThrows(IllegalArgumentException.class, () -> QuickActionWireCodec.decodeC2S(badMagic));
        // action 5 out of range
        assertThrows(
                IllegalArgumentException.class,
                () -> QuickActionWireCodec.decodeC2S(
                        unhex("4651433101" + "0000000a" + "02" + "0102030405060708" + "05")));
        // capabilities bit5 set
        assertThrows(
                IllegalArgumentException.class,
                () -> QuickActionWireCodec.decodeOpenSession(
                        unhex("4651533101" + "0000001f" + "01" + "0102030405060708"
                                + "0000000000000000" + "0000000000000001" + "0003" + "626f62" + "20")));
        // trailing byte
        byte[] trailing = new byte[good.length + 1];
        System.arraycopy(good, 0, trailing, 0, good.length);
        assertThrows(IllegalArgumentException.class, () -> QuickActionWireCodec.decodeC2S(trailing));
        // encode validation
        assertThrows(
                IllegalArgumentException.class,
                () -> QuickActionWireCodec.encodeActionRequest(SESSION, 5));
        assertThrows(
                IllegalArgumentException.class,
                () -> QuickActionWireCodec.encodeOpenSession(SESSION, TARGET, "x".repeat(33), 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> QuickActionWireCodec.encodeOpenSession(SESSION, TARGET, "bob", 0x20));
        assertEquals(
                QuickActionWireCodec.ResultCode.EXPIRED,
                QuickActionWireCodec.ResultCode.fromWire(6));
        assertThrows(
                IllegalArgumentException.class, () -> QuickActionWireCodec.ResultCode.fromWire(7));
    }
}
