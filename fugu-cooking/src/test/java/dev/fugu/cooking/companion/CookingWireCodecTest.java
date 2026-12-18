package dev.fugu.cooking.companion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CookingWireCodecTest {

    @Test
    void s2cAndC2sRoundTrip() {
        String json = "{\"kind\":\"SNAPSHOT\",\"open\":true,\"tab\":\"classic\"}";
        assertEquals(json, CookingWireCodec.decodeS2C(CookingWireCodec.encodeS2C(json)));
        assertEquals(json, CookingWireCodec.decodeC2S(CookingWireCodec.encodeC2S(json)));
        byte[] s2c = CookingWireCodec.encodeS2C("{}");
        assertEquals(0x46474353, readInt(s2c, 0));
        byte[] c2s = CookingWireCodec.encodeC2S("{}");
        assertEquals(0x46474343, readInt(c2s, 0));
        String unicode = "{\"notice\":\"見た目スタジオ\"}";
        assertEquals(unicode, CookingWireCodec.decodeS2C(CookingWireCodec.encodeS2C(unicode)));
    }

    @Test
    void rejectsLegacyMagicsCrossDirectionAndVersion() {
        byte[] frame = CookingWireCodec.encodeS2C("{\"a\":1}");
        // legacy FCK1 magic must be rejected
        byte[] legacy = frame.clone();
        legacy[0] = 'F';
        legacy[1] = 'C';
        legacy[2] = 'K';
        legacy[3] = '1';
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(legacy));
        byte[] legacyA = frame.clone();
        legacyA[2] = 'A';
        legacyA[3] = '1';
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(legacyA));
        // S2C frame decoded as C2S (and vice versa) must fail
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeC2S(frame));
        assertThrows(IllegalArgumentException.class,
                () -> CookingWireCodec.decodeS2C(CookingWireCodec.encodeC2S("{}")));
        // version tampering
        byte[] v2 = frame.clone();
        v2[7] = 2;
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(v2));
    }

    @Test
    void rejectsLengthTamperingTrailingGarbageAndTruncation() {
        byte[] frame = CookingWireCodec.encodeS2C("{\"a\":1}");
        byte[] tampered = frame.clone();
        tampered[11] = (byte) (tampered[11] + 1);
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(tampered));
        byte[] trailing = Arrays.copyOf(frame, frame.length + 3);
        trailing[frame.length] = 'x';
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(trailing));
        byte[] truncated = Arrays.copyOf(frame, frame.length - 1);
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(truncated));
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(null));
    }

    @Test
    void rejectsOverLimitFrames() {
        String bigC2s = "{\"data\":\"" + "x".repeat(CookingWireCodec.MAX_C2S_BYTES) + "\"}";
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.encodeC2S(bigC2s));
        String bigS2c = "{\"data\":\"" + "x".repeat(CookingWireCodec.MAX_S2C_BYTES) + "\"}";
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.encodeS2C(bigS2c));
        // A hand-built over-limit C2S frame is rejected on decode too.
        byte[] valid = CookingWireCodec.encodeC2S("{}");
        byte[] oversize = Arrays.copyOf(valid, CookingWireCodec.MAX_C2S_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeC2S(oversize));
        // Exact-boundary payload encodes and round-trips.
        int overhead = "{\"d\":\"\"}".getBytes(StandardCharsets.UTF_8).length;
        String exact = "{\"d\":\"" + "x".repeat(CookingWireCodec.MAX_S2C_BYTES - CookingWireCodec.HEADER_BYTES - overhead) + "\"}";
        assertArrayEquals(
                exact.getBytes(StandardCharsets.UTF_8),
                CookingWireCodec.decodeS2C(CookingWireCodec.encodeS2C(exact)).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsInvalidUtf8AndZeroLengthPayload() {
        // Payload byte 0xFF is never valid UTF-8.
        byte[] frame = new byte[CookingWireCodec.HEADER_BYTES + 1];
        writeInt(frame, 0, CookingWireCodec.MAGIC_S2C);
        writeInt(frame, 4, CookingWireCodec.VERSION);
        writeInt(frame, 8, 1);
        frame[CookingWireCodec.HEADER_BYTES] = (byte) 0xFF;
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(frame));

        // Overlong / truncated multibyte sequence is rejected too.
        byte[] frame2 = frame.clone();
        frame2[CookingWireCodec.HEADER_BYTES] = (byte) 0xC3;
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeS2C(frame2));

        // Zero-length payload is rejected immediately.
        byte[] empty = new byte[CookingWireCodec.HEADER_BYTES];
        writeInt(empty, 0, CookingWireCodec.MAGIC_C2S);
        writeInt(empty, 4, CookingWireCodec.VERSION);
        writeInt(empty, 8, 0);
        assertThrows(IllegalArgumentException.class, () -> CookingWireCodec.decodeC2S(empty));
    }

    @Test
    void strictEquipmentContractGuards() {
        assertTrue(CookingWireCodec.isStrictEquipmentContractVersion(2L));
        assertFalse(CookingWireCodec.isStrictEquipmentContractVersion(1L));
        assertFalse(CookingWireCodec.isStrictEquipmentContractVersion(3L));
        assertFalse(CookingWireCodec.hasUsableQuoteId(""));
        assertFalse(CookingWireCodec.hasUsableQuoteId(null));
        assertTrue(CookingWireCodec.hasUsableQuoteId("quote-1"));

        assertTrue(
                CookingWireCodec.isStrictEquipmentPurchase(
                        2, "EQ:fugu-cooking:iron_skillet", "quote-1", "order-1", 50_000L));
        assertFalse(
                CookingWireCodec.isStrictEquipmentPurchase(
                        1, "EQ:fugu-cooking:iron_skillet", "quote-1", "order-1", 50_000L));
        assertFalse(
                CookingWireCodec.isStrictEquipmentPurchase(
                        2, "EQ:fugu-cooking:iron_skillet", "", "order-1", 50_000L));
        assertFalse(
                CookingWireCodec.isStrictEquipmentPurchase(
                        2, "EQ:fugu-cooking:iron_skillet", "quote-1", "", 50_000L));
        assertFalse(
                CookingWireCodec.isStrictEquipmentPurchase(
                        2, "EQ:fugu-cooking:secret_dashi", "quote-1", "order-1", 50_000L));
        assertTrue(CookingWireCodec.isEquipmentStableKey("EQ:fugu-cooking:smoker_hearth"));
        assertFalse(CookingWireCodec.isEquipmentStableKey("EQ:fugu-cooking:gold_leaf"));

        assertTrue(CookingWireCodec.hasStrictEquipmentContract(Map.of("equipmentContractVersion", 2L)));
        assertFalse(CookingWireCodec.hasStrictEquipmentContract(Map.of("equipmentContractVersion", 3L)));
        assertFalse(CookingWireCodec.hasStrictEquipmentContract(Map.of()));
        assertFalse(CookingWireCodec.hasStrictEquipmentContract(null));
    }

    private static void writeInt(byte[] b, int off, int value) {
        b[off] = (byte) (value >>> 24);
        b[off + 1] = (byte) (value >>> 16);
        b[off + 2] = (byte) (value >>> 8);
        b[off + 3] = (byte) value;
    }

    private static int readInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }
}
