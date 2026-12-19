package dev.fugu.tv.core.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TvInteractionProtocolTest {

    @Test
    void channelsAndErrorConstants() {
        assertEquals("fugu:tv_interact_c2s", TvInteractionProtocol.C2S_CHANNEL);
        assertEquals("fugu:tv_interact_s2c", TvInteractionProtocol.S2C_CHANNEL);
        assertEquals("NO_TV", TvInteractionProtocol.ERROR_NO_TV);
        assertEquals("OUT_OF_RANGE", TvInteractionProtocol.ERROR_OUT_OF_RANGE);
        assertEquals("TV_NOT_ACTIVE", TvInteractionProtocol.ERROR_TV_NOT_ACTIVE);
        assertEquals("PERMISSION_DENIED", TvInteractionProtocol.ERROR_PERMISSION_DENIED);
        assertEquals("NOT_READY", TvInteractionProtocol.ERROR_NOT_READY);
        assertEquals("BAD_REQUEST", TvInteractionProtocol.ERROR_BAD_REQUEST);
    }

    @Test
    void interactRequestIsExact() {
        byte[] encoded = TvInteractionProtocol.encodeInteractRequest();
        assertArrayEquals("interact".getBytes(StandardCharsets.UTF_8), encoded);
        assertTrue(TvInteractionProtocol.isInteractRequest(encoded));
        // defensive copy: mutating a returned array must not corrupt later encodes
        encoded[0] = 'X';
        assertArrayEquals("interact".getBytes(StandardCharsets.UTF_8),
                TvInteractionProtocol.encodeInteractRequest());
    }

    @Test
    void interactRequestRejectsAnythingElse() {
        assertFalse(TvInteractionProtocol.isInteractRequest(null));
        assertFalse(TvInteractionProtocol.isInteractRequest(new byte[0]));
        assertFalse(TvInteractionProtocol.isInteractRequest("interact ".getBytes(StandardCharsets.UTF_8)));
        assertFalse(TvInteractionProtocol.isInteractRequest(" interact".getBytes(StandardCharsets.UTF_8)));
        assertFalse(TvInteractionProtocol.isInteractRequest("INTERACT".getBytes(StandardCharsets.UTF_8)));
        assertFalse(TvInteractionProtocol.isInteractRequest("interact\n".getBytes(StandardCharsets.UTF_8)));
        assertFalse(TvInteractionProtocol.isInteractRequest("interactx".getBytes(StandardCharsets.UTF_8)));
        assertFalse(TvInteractionProtocol.isInteractRequest("ok".getBytes(StandardCharsets.UTF_8)));
        // over the 16-byte C2S cap
        assertFalse(TvInteractionProtocol.isInteractRequest(new byte[17]));
        byte[] withNul = "interact\0".getBytes(StandardCharsets.UTF_8);
        assertFalse(TvInteractionProtocol.isInteractRequest(withNul));
    }

    @Test
    void encodeOkAndDecodeRoundTrip() {
        assertArrayEquals("OK tv-1".getBytes(StandardCharsets.US_ASCII),
                TvInteractionProtocol.encodeOk("tv-1"));
        TvInteractionProtocol.Response r = TvInteractionProtocol.decodeResponse(
                TvInteractionProtocol.encodeOk("AbC-123"));
        assertTrue(r.ok());
        assertEquals("AbC-123", r.tvIdOrEmpty());
        assertEquals("", r.errorCodeOrEmpty());
        // 64-char tvId is the maximum and still fits the 80-byte S2C cap
        String maxId = "a".repeat(64);
        assertEquals(maxId, TvInteractionProtocol.decodeResponse(
                TvInteractionProtocol.encodeOk(maxId)).tvIdOrEmpty());
        assertEquals(1, TvInteractionProtocol.decodeResponse(
                TvInteractionProtocol.encodeOk("x")).tvIdOrEmpty().length());
    }

    @Test
    void encodeErrorAndDecodeRoundTrip() {
        for (String code : new String[] {
                TvInteractionProtocol.ERROR_NO_TV, TvInteractionProtocol.ERROR_OUT_OF_RANGE,
                TvInteractionProtocol.ERROR_TV_NOT_ACTIVE, TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                TvInteractionProtocol.ERROR_NOT_READY, TvInteractionProtocol.ERROR_BAD_REQUEST}) {
            assertArrayEquals(("ERR " + code).getBytes(StandardCharsets.US_ASCII),
                    TvInteractionProtocol.encodeError(code));
            TvInteractionProtocol.Response r = TvInteractionProtocol.decodeResponse(
                    TvInteractionProtocol.encodeError(code));
            assertFalse(r.ok());
            assertEquals("", r.tvIdOrEmpty());
            assertEquals(code, r.errorCodeOrEmpty());
        }
    }

    @Test
    void encodeRejectsInvalidTvIdAndErrorCode() {
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk(null));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk(""));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk("a".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk("has space"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk("under_score"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk("dot.name"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk("日本語"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeOk("tab\tid"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeError(null));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeError(""));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeError("UNKNOWN"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeError("no_tv"));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.encodeError("NO_TV "));
    }

    @Test
    void decodeRejectsMalformedResponses() {
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(null));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK ".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK  tv-1".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK tv-1 ".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK tv-1 extra".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "ok tv-1".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "ERR".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "ERR UNKNOWN".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "ERR NO_TV extra".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "ERR no_tv".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                ("OK " + "a".repeat(65)).getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK tv_1".getBytes(StandardCharsets.US_ASCII)));
        // control character and non-ASCII bytes
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                new byte[] {'O', 'K', ' ', 'a', 0x01}));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                new byte[] {'O', 'K', ' ', 'a', (byte) 0xC3, (byte) 0xA9}));
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                "OK tv-1\n".getBytes(StandardCharsets.US_ASCII)));
        // over the 80-byte S2C cap even when otherwise well-formed
        assertThrows(IllegalArgumentException.class, () -> TvInteractionProtocol.decodeResponse(
                ("OK " + "a".repeat(64) + " ").getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void responseRecordRejectsInconsistentFields() {
        assertThrows(IllegalArgumentException.class,
                () -> new TvInteractionProtocol.Response(true, "", ""));
        assertThrows(IllegalArgumentException.class,
                () -> new TvInteractionProtocol.Response(true, null, ""));
        assertThrows(IllegalArgumentException.class,
                () -> new TvInteractionProtocol.Response(false, "tv-1", TvInteractionProtocol.ERROR_NO_TV));
        assertThrows(IllegalArgumentException.class,
                () -> new TvInteractionProtocol.Response(false, "", ""));
    }
}
