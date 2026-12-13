package dev.fugu.map.gateway.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WebSocketFrameTest {
    @Test
    void rejectsUnmaskedClientFrameWith1002() {
        byte[] unmasked = WebSocketFrame.encodeFrame(
                true, WebSocketFrame.OPCODE_TEXT, false, "hi".getBytes(StandardCharsets.UTF_8), 4096);
        WebSocketFrame.WebSocketProtocolException ex = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(
                        new ByteArrayInputStream(unmasked),
                        true,
                        WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                        null));
        assertEquals(WebSocketFrame.CLOSE_PROTOCOL_ERROR, ex.closeCode());
    }

    @Test
    void rejectsClientPayloadOver4096BytesWith1009() {
        byte[] exact = new byte[WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES];
        for (int i = 0; i < exact.length; i++) {
            exact[i] = 'a';
        }
        byte[] exactFrame = WebSocketFrame.encodeClientText(new String(exact, StandardCharsets.US_ASCII));
        WebSocketFrame.Message ok = assertDoesNotThrowRead(exactFrame);
        assertEquals(WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES, ok.payload().length);

        byte[] oversized = new byte[WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES + 1];
        byte[] oversizedFrame = WebSocketFrame.encodeFrame(
                true, WebSocketFrame.OPCODE_TEXT, true, oversized, WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES + 1);
        WebSocketFrame.WebSocketProtocolException ex = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(
                        new ByteArrayInputStream(oversizedFrame),
                        true,
                        WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                        null));
        assertEquals(WebSocketFrame.CLOSE_MESSAGE_TOO_BIG, ex.closeCode());
    }

    @Test
    void fragmentedAssemblyEnforces4096CapAndInterleavedPing() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(WebSocketFrame.encodeFrame(false, WebSocketFrame.OPCODE_TEXT, true, new byte[2000], 4096));
        wire.write(WebSocketFrame.encodeClientPing("p".getBytes(StandardCharsets.UTF_8)));
        wire.write(WebSocketFrame.encodeFrame(true, WebSocketFrame.OPCODE_CONTINUATION, true, new byte[2096], 4096));

        List<WebSocketFrame.Frame> controls = new ArrayList<>();
        WebSocketFrame.Message msg = WebSocketFrame.readMessage(
                new ByteArrayInputStream(wire.toByteArray()),
                true,
                WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                controls::add);
        assertTrue(msg.isText());
        assertEquals(4096, msg.payload().length);
        assertEquals(1, controls.size());
        assertEquals(WebSocketFrame.OPCODE_PING, controls.get(0).opcode());

        ByteArrayOutputStream overflowWire = new ByteArrayOutputStream();
        overflowWire.write(WebSocketFrame.encodeFrame(false, WebSocketFrame.OPCODE_TEXT, true, new byte[2048], 4096));
        overflowWire.write(WebSocketFrame.encodeFrame(
                true, WebSocketFrame.OPCODE_CONTINUATION, true, new byte[2049], 4096));
        WebSocketFrame.WebSocketProtocolException ex = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(
                        new ByteArrayInputStream(overflowWire.toByteArray()),
                        true,
                        WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                        null));
        assertEquals(WebSocketFrame.CLOSE_MESSAGE_TOO_BIG, ex.closeCode());
    }

    @Test
    void enforces131072ServerSendLimit() throws Exception {
        byte[] maxBytes = new byte[WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES];
        maxBytes[0] = 'F';
        maxBytes[1] = 'M';
        maxBytes[2] = '3';
        maxBytes[3] = 'D';
        byte[] encoded = WebSocketFrame.encodeServerBinary(maxBytes);
        WebSocketFrame.Message decoded = WebSocketFrame.readMessage(
                new ByteArrayInputStream(encoded),
                false,
                WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES,
                null);
        assertTrue(decoded.isBinary());
        assertArrayEquals(maxBytes, decoded.payload());

        byte[] tooBig = new byte[WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES + 1];
        assertThrows(IllegalArgumentException.class, () -> WebSocketFrame.encodeServerBinary(tooBig));
    }

    @Test
    void closeFrame4401RoundTripsBigEndianStatusAndReason() throws Exception {
        byte[] closeBytes = WebSocketFrame.encodeServerClose(WebSocketFrame.CLOSE_AUTH_REVOKED, "identity_revoked");
        WebSocketFrame.Message decoded = WebSocketFrame.readMessage(
                new ByteArrayInputStream(closeBytes),
                false,
                WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES,
                null);
        assertTrue(decoded.isClose());
        assertEquals(4401, decoded.closeCode());
        assertEquals("identity_revoked", decoded.closeReason());
        assertEquals(0x11, decoded.payload()[0] & 0xFF);
        assertEquals(0x31, decoded.payload()[1] & 0xFF);
    }

    @Test
    void rejectsRsvBitsAndOneByteClosePayloadWith1002() {
        byte[] badRsv = new byte[]{(byte) 0x91, (byte) 0x80, 1, 2, 3, 4};
        WebSocketFrame.WebSocketProtocolException rsvEx = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(new ByteArrayInputStream(badRsv), true, 4096, null));
        assertEquals(WebSocketFrame.CLOSE_PROTOCOL_ERROR, rsvEx.closeCode());

        byte[] oneByteClose = WebSocketFrame.encodeFrame(true, WebSocketFrame.OPCODE_CLOSE, true, new byte[]{0x01}, 4096);
        WebSocketFrame.WebSocketProtocolException closeEx = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(new ByteArrayInputStream(oneByteClose), true, 4096, null));
        assertEquals(WebSocketFrame.CLOSE_PROTOCOL_ERROR, closeEx.closeCode());
    }

    @Test
    void rejectsZeroByteContinuationFloodOverLimitWith1009() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(WebSocketFrame.encodeFrame(false, WebSocketFrame.OPCODE_TEXT, true, new byte[0], 4096));
        for (int i = 0; i < WebSocketFrame.MAX_FRAGMENT_FRAMES; i++) {
            wire.write(WebSocketFrame.encodeFrame(
                    i == WebSocketFrame.MAX_FRAGMENT_FRAMES - 1,
                    WebSocketFrame.OPCODE_CONTINUATION,
                    true,
                    new byte[0],
                    4096));
        }
        WebSocketFrame.WebSocketProtocolException ex = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(
                        new ByteArrayInputStream(wire.toByteArray()),
                        true,
                        WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                        null));
        assertEquals(WebSocketFrame.CLOSE_MESSAGE_TOO_BIG, ex.closeCode());
        assertEquals("too_many_fragments", ex.errorCode());
    }

    @Test
    void rejectsExcessiveInterleavedControlFramesWith1009() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(WebSocketFrame.encodeFrame(false, WebSocketFrame.OPCODE_TEXT, true, new byte[]{1}, 4096));
        for (int i = 0; i <= WebSocketFrame.MAX_INTERLEAVED_CONTROL_FRAMES; i++) {
            wire.write(WebSocketFrame.encodeClientPing(new byte[]{(byte) i}));
        }
        wire.write(WebSocketFrame.encodeFrame(true, WebSocketFrame.OPCODE_CONTINUATION, true, new byte[]{2}, 4096));
        WebSocketFrame.WebSocketProtocolException ex = assertThrows(
                WebSocketFrame.WebSocketProtocolException.class,
                () -> WebSocketFrame.readMessage(
                        new ByteArrayInputStream(wire.toByteArray()),
                        true,
                        WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                        null));
        assertEquals(WebSocketFrame.CLOSE_MESSAGE_TOO_BIG, ex.closeCode());
        assertEquals("too_many_control_frames", ex.errorCode());
    }

    private static WebSocketFrame.Message assertDoesNotThrowRead(byte[] wire) {
        try {
            return WebSocketFrame.readMessage(
                    new ByteArrayInputStream(wire), true, WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES, null);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }
}
