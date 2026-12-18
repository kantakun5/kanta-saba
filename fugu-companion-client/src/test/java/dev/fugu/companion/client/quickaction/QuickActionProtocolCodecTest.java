package dev.fugu.companion.client.quickaction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.ActionRequest;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.C2s;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.OpenRequest;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.OpenSession;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.Result;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec.S2c;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Golden vectors were computed independently from the frame spec
 * ({@code [magic BE][version=1][bodyLen BE][type][fields...]}) and fixed here as hex.
 */
class QuickActionProtocolCodecTest {
    private static final long SID = 0x0102030405060708L;
    private static final UUID TARGET = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    @Test
    void goldenVectors() {
        OpenSession open = new OpenSession(
                SID, TARGET, "Steve",
                QuickActionProtocolCodec.CAP_CHINCHIRO
                        | QuickActionProtocolCodec.CAP_TRADE
                        | QuickActionProtocolCodec.CAP_PARTY_INVITE);
        assertArrayEquals(
                hex("46515331010000002101010203040506070800112233445566778899aabbccddeeff0005537465766515"),
                QuickActionProtocolCodec.encodeS2c(open));
        assertEquals(Optional.of(open), QuickActionProtocolCodec.decodeS2c(
                hex("46515331010000002101010203040506070800112233445566778899aabbccddeeff0005537465766515")));

        assertArrayEquals(hex("46515331010000000a02010203040506070802"),
                QuickActionProtocolCodec.encodeS2c(new Result(SID, QuickActionProtocolCodec.RESULT_TOO_FAR)));
        assertEquals(new Result(SID, 2),
                QuickActionProtocolCodec.decodeS2c(hex("46515331010000000a02010203040506070802")).orElseThrow());

        assertArrayEquals(hex("465143310100000015010000002a00112233445566778899aabbccddeeff"),
                QuickActionProtocolCodec.encodeC2s(new OpenRequest(42, TARGET)));
        assertEquals(new OpenRequest(42, TARGET),
                QuickActionProtocolCodec.decodeC2s(hex("465143310100000015010000002a00112233445566778899aabbccddeeff"))
                        .orElseThrow());

        assertArrayEquals(hex("46514331010000000a02010203040506070803"),
                QuickActionProtocolCodec.encodeC2s(
                        new ActionRequest(SID, QuickActionProtocolCodec.ACTION_PAY)));
    }

    @Test
    void roundTripsEveryMessageKind() {
        List<S2c> s2c = List.of(
                new OpenSession(-1L, UUID.randomUUID(), "", 0),
                new OpenSession(0L, TARGET, "あ".repeat(10) + "ab", 31),
                new OpenSession(Long.MAX_VALUE, TARGET, "x".repeat(32),
                        QuickActionProtocolCodec.CAP_PAY),
                new Result(0L, 0),
                new Result(-99L, 6));
        for (S2c msg : s2c) {
            byte[] encoded = QuickActionProtocolCodec.encodeS2c(msg);
            assertTrue(encoded.length <= QuickActionProtocolCodec.MAX_S2C_BYTES, msg.toString());
            assertEquals(Optional.of(msg), QuickActionProtocolCodec.decodeS2c(encoded), msg.toString());
        }
        List<C2s> c2s = List.of(
                new OpenRequest(0, TARGET),
                new OpenRequest(-7, UUID.randomUUID()),
                new ActionRequest(123L, 0),
                new ActionRequest(-1L, 4));
        for (C2s msg : c2s) {
            byte[] encoded = QuickActionProtocolCodec.encodeC2s(msg);
            assertTrue(encoded.length <= QuickActionProtocolCodec.MAX_C2S_BYTES, msg.toString());
            assertEquals(Optional.of(msg), QuickActionProtocolCodec.decodeC2s(encoded), msg.toString());
        }
    }

    @Test
    void constantsAndMapping() {
        assertEquals(1, QuickActionProtocolCodec.CAP_CHINCHIRO);
        assertEquals(2, QuickActionProtocolCodec.CAP_COINTOSS);
        assertEquals(4, QuickActionProtocolCodec.CAP_TRADE);
        assertEquals(8, QuickActionProtocolCodec.CAP_PAY);
        assertEquals(16, QuickActionProtocolCodec.CAP_PARTY_INVITE);
        assertEquals(31, QuickActionProtocolCodec.CAPABILITY_MASK);
        assertEquals(QuickActionProtocolCodec.CAP_CHINCHIRO,
                QuickActionProtocolCodec.capabilityForAction(0));
        assertEquals(QuickActionProtocolCodec.CAP_PAY,
                QuickActionProtocolCodec.capabilityForAction(3));
        assertEquals(0, QuickActionProtocolCodec.capabilityForAction(5));
        assertEquals(0, QuickActionProtocolCodec.capabilityForAction(-1));
        OpenSession s = new OpenSession(1L, TARGET, "Bob", QuickActionProtocolCodec.CAP_PAY);
        assertTrue(s.isPayAvailable());
        assertTrue(s.hasCapability(QuickActionProtocolCodec.CAP_PAY));
        assertEquals(false, s.hasCapability(QuickActionProtocolCodec.CAP_TRADE));
        assertEquals(false, s.hasCapability(0));
    }

    @Test
    void decodeRejectsFrameCorruption() {
        byte[] good = QuickActionProtocolCodec.encodeS2c(new OpenSession(SID, TARGET, "Steve", 21));

        assertTrue(QuickActionProtocolCodec.decodeS2c(null).isEmpty());
        assertTrue(QuickActionProtocolCodec.decodeS2c(new byte[0]).isEmpty());
        assertTrue(QuickActionProtocolCodec.decodeS2c(new byte[9]).isEmpty());

        byte[] badMagic = good.clone();
        badMagic[3] ^= 0x01;
        assertTrue(QuickActionProtocolCodec.decodeS2c(badMagic).isEmpty(), "magic");

        byte[] badVersion = good.clone();
        badVersion[4] = 0;
        assertTrue(QuickActionProtocolCodec.decodeS2c(badVersion).isEmpty(), "version 0");

        byte[] bodyLenOff = good.clone();
        bodyLenOff[8]--;
        assertTrue(QuickActionProtocolCodec.decodeS2c(bodyLenOff).isEmpty(), "bodyLen");

        byte[] surplus = java.util.Arrays.copyOf(good, good.length + 1);
        assertTrue(QuickActionProtocolCodec.decodeS2c(surplus).isEmpty(), "surplus");
        byte[] truncated = java.util.Arrays.copyOf(good, good.length - 1);
        assertTrue(QuickActionProtocolCodec.decodeS2c(truncated).isEmpty(), "truncated");

        byte[] oversize = new byte[QuickActionProtocolCodec.MAX_S2C_BYTES + 1];
        System.arraycopy(good, 0, oversize, 0, good.length);
        assertTrue(QuickActionProtocolCodec.decodeS2c(oversize).isEmpty(), "oversize");
        byte[] oversizeC2s = new byte[QuickActionProtocolCodec.MAX_C2S_BYTES + 1];
        assertTrue(QuickActionProtocolCodec.decodeC2s(oversizeC2s).isEmpty(), "c2s oversize");

        // Unknown type and cross-direction types.
        assertTrue(QuickActionProtocolCodec.decodeS2c(hex("46515331010000000109")).isEmpty(), "type 09");
        assertTrue(QuickActionProtocolCodec.decodeS2c(hex("46514331010000000101")).isEmpty(),
                "c2s magic on s2c decode");
    }

    @Test
    void decodeRejectsOutOfRangeFields() {
        // Result code 7, and Result with a surplus body byte.
        assertTrue(QuickActionProtocolCodec.decodeS2c(hex("46515331010000000a02010203040506070807")).isEmpty(),
                "code 7");
        assertTrue(QuickActionProtocolCodec.decodeS2c(hex("46515331010000000b0201020304050607080200")).isEmpty(),
                "result surplus");
        // Action 5 and 255.
        assertTrue(QuickActionProtocolCodec.decodeC2s(hex("46514331010000000a02010203040506070805")).isEmpty(),
                "action 5");
        assertTrue(QuickActionProtocolCodec.decodeC2s(hex("46514331010000000a020102030405060708ff")).isEmpty(),
                "action ff");
        // OpenRequest truncated (20 of 21 body bytes) via bodyLen-consistent short frame.
        assertTrue(QuickActionProtocolCodec.decodeC2s(hex("465143310100000014010000002a00112233445566778899aabbccddee"))
                .isEmpty(), "openrequest short");
        // OpenSession capabilities with bit5 set (0x20) and bit7 set (0x80): reuse golden, last byte.
        String golden = "46515331010000002101010203040506070800112233445566778899aabbccddeeff0005537465766515";
        byte[] cap20 = hex(golden.substring(0, golden.length() - 2) + "20");
        assertTrue(QuickActionProtocolCodec.decodeS2c(cap20).isEmpty(), "capability bit5");
        byte[] cap80 = hex(golden.substring(0, golden.length() - 2) + "80");
        assertTrue(QuickActionProtocolCodec.decodeS2c(cap80).isEmpty(), "capability bit7");
        // OpenSession name length lying about the body: declared 6, actual 5 (+cap byte).
        byte[] nameLenLie = hex(golden.replace("00055374657665", "00065374657665"));
        assertTrue(QuickActionProtocolCodec.decodeS2c(nameLenLie).isEmpty(), "name len mismatch");
        // Invalid UTF-8 in the name: replace 'S'(0x53) with 0xFF.
        byte[] badUtf8 = hex(golden.replace("00055374657665", "0005ff74657665"));
        assertTrue(QuickActionProtocolCodec.decodeS2c(badUtf8).isEmpty(), "name utf8");
    }

    @Test
    void encodeRejectsInvalidMessages() {
        assertThrows(IllegalArgumentException.class, () -> QuickActionProtocolCodec.encodeS2c(null));
        assertThrows(IllegalArgumentException.class, () -> QuickActionProtocolCodec.encodeC2s(null));
        assertThrows(IllegalArgumentException.class, () -> new OpenSession(1L, null, "Bob", 0));
        assertThrows(IllegalArgumentException.class, () -> new OpenSession(1L, TARGET, null, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new OpenSession(1L, TARGET, "x".repeat(33), 0));
        // 11 Japanese chars = 33 UTF-8 bytes > 32 cap.
        assertThrows(IllegalArgumentException.class, () -> new OpenSession(1L, TARGET, "あ".repeat(11), 0));
        assertEquals(33, "あ".repeat(11).getBytes(StandardCharsets.UTF_8).length);
        assertThrows(IllegalArgumentException.class, () -> new OpenSession(1L, TARGET, "Bob", 32));
        assertThrows(IllegalArgumentException.class, () -> new OpenSession(1L, TARGET, "Bob", -1));
        assertThrows(IllegalArgumentException.class, () -> new OpenSession(1L, TARGET, "Bob", 0x80));
        assertThrows(IllegalArgumentException.class, () -> new Result(1L, 7));
        assertThrows(IllegalArgumentException.class, () -> new Result(1L, -1));
        assertThrows(IllegalArgumentException.class, () -> new OpenRequest(1, null));
        assertThrows(IllegalArgumentException.class, () -> new ActionRequest(1L, 5));
        assertThrows(IllegalArgumentException.class, () -> new ActionRequest(1L, -1));
        // Exactly 32 UTF-8 bytes is accepted.
        assertTrue(QuickActionProtocolCodec.decodeS2c(QuickActionProtocolCodec.encodeS2c(
                new OpenSession(1L, TARGET, "あ".repeat(10) + "ab", 0))).isPresent());
    }
}
