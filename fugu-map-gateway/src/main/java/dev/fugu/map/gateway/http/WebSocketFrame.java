package dev.fugu.map.gateway.http;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * RFC 6455 WebSocket frame codec.
 * Client-to-server frames must be masked (else 1002) and bounded to 4,096 B (else 1009);
 * server-to-client frames are bounded to 131,072 B. Supports 2-byte big-endian close codes (e.g. 4401).
 */
public final class WebSocketFrame {
    public static final int OPCODE_CONTINUATION = 0x0;
    public static final int OPCODE_TEXT = 0x1;
    public static final int OPCODE_BINARY = 0x2;
    public static final int OPCODE_CLOSE = 0x8;
    public static final int OPCODE_PING = 0x9;
    public static final int OPCODE_PONG = 0xA;

    public static final int MAX_CLIENT_PAYLOAD_BYTES = 4_096;
    public static final int MAX_SERVER_PAYLOAD_BYTES = 131_072;
    public static final int MAX_CONTROL_PAYLOAD_BYTES = 125;
    public static final int MAX_FRAGMENT_FRAMES = 64;
    public static final int MAX_INTERLEAVED_CONTROL_FRAMES = 16;

    public static final int CLOSE_NORMAL = 1000;
    public static final int CLOSE_GOING_AWAY = 1001;
    public static final int CLOSE_PROTOCOL_ERROR = 1002;
    public static final int CLOSE_INVALID_DATA = 1007;
    public static final int CLOSE_POLICY_VIOLATION = 1008;
    public static final int CLOSE_MESSAGE_TOO_BIG = 1009;
    public static final int CLOSE_AUTH_REVOKED = 4401;

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final SecureRandom RANDOM = new SecureRandom();

    private WebSocketFrame() {
    }

    public static final class WebSocketProtocolException extends IOException {
        private final int closeCode;
        private final String errorCode;

        public WebSocketProtocolException(int closeCode, String errorCode, String message) {
            super(message);
            this.closeCode = closeCode;
            this.errorCode = errorCode;
        }

        public int closeCode() {
            return closeCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    public record Frame(boolean fin, int opcode, boolean masked, byte[] payload) {
        public Frame {
            payload = payload == null ? new byte[0] : payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    public record Message(int opcode, byte[] payload, int closeCode, String closeReason) {
        public Message {
            payload = payload == null ? new byte[0] : payload.clone();
            closeReason = closeReason == null ? "" : closeReason;
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        public boolean isText() {
            return opcode == OPCODE_TEXT;
        }

        public boolean isBinary() {
            return opcode == OPCODE_BINARY;
        }

        public boolean isClose() {
            return opcode == OPCODE_CLOSE;
        }

        public boolean isPing() {
            return opcode == OPCODE_PING;
        }

        public boolean isPong() {
            return opcode == OPCODE_PONG;
        }

        public String text() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    public static String computeAcceptKey(String secWebSocketKey) {
        Objects.requireNonNull(secWebSocketKey, "secWebSocketKey");
        String input = secWebSocketKey.trim() + WS_GUID;
        try {
            byte[] sha1 = MessageDigest.getInstance("SHA-1").digest(input.getBytes(StandardCharsets.ISO_8859_1));
            return Base64.getEncoder().encodeToString(sha1);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-1 unavailable", ex);
        }
    }

    public static Frame readFrame(InputStream in, boolean expectMasked, int maxPayloadBytes) throws IOException {
        int b0 = in.read();
        if (b0 < 0) {
            return null;
        }
        int b1 = in.read();
        if (b1 < 0) {
            throw new EOFException("Truncated WebSocket frame header");
        }
        boolean fin = (b0 & 0x80) != 0;
        int rsv = b0 & 0x70;
        if (rsv != 0) {
            throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "rsv_nonzero", "Non-zero RSV bits");
        }
        int opcode = b0 & 0x0F;
        if (!isKnownOpcode(opcode)) {
            throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "unknown_opcode", "Unknown opcode: " + opcode);
        }
        boolean isControl = (opcode & 0x08) != 0;
        if (isControl && !fin) {
            throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "fragmented_control",
                    "Control frames must not be fragmented");
        }
        boolean masked = (b1 & 0x80) != 0;
        if (expectMasked && !masked) {
            throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "unmasked_frame",
                    "Client frames must be masked");
        }
        long len = b1 & 0x7F;
        if (len == 126) {
            byte[] ext = readExact(in, 2);
            len = ((ext[0] & 0xFF) << 8) | (ext[1] & 0xFF);
        } else if (len == 127) {
            byte[] ext = readExact(in, 8);
            if ((ext[0] & 0x80) != 0) {
                throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "negative_length",
                        "64-bit payload length MSB must be zero");
            }
            len = 0L;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | (ext[i] & 0xFFL);
            }
        }
        if (isControl && len > MAX_CONTROL_PAYLOAD_BYTES) {
            throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "control_too_big",
                    "Control frame exceeds 125 bytes");
        }
        if (len > maxPayloadBytes) {
            throw new WebSocketProtocolException(CLOSE_MESSAGE_TOO_BIG, "payload_too_large",
                    "WebSocket payload exceeds cap " + maxPayloadBytes + ": " + len);
        }
        byte[] maskKey = masked ? readExact(in, 4) : null;
        int payloadLen = (int) len;
        byte[] payload = payloadLen == 0 ? new byte[0] : readExact(in, payloadLen);
        if (masked) {
            for (int i = 0; i < payloadLen; i++) {
                payload[i] = (byte) (payload[i] ^ maskKey[i & 3]);
            }
        }
        return new Frame(fin, opcode, masked, payload);
    }

    public static Message readMessage(
            InputStream in,
            boolean expectMasked,
            int maxMessageBytes,
            Consumer<Frame> interleavedControlHandler) throws IOException {
        int activeOpcode = -1;
        int fragmentFrames = 0;
        int interleavedControlFrames = 0;
        ByteArrayOutputStream assembled = null;

        while (true) {
            Frame frame = readFrame(in, expectMasked, maxMessageBytes);
            if (frame == null) {
                if (activeOpcode >= 0) {
                    throw new EOFException("EOF inside fragmented WebSocket message");
                }
                return null;
            }
            int op = frame.opcode();
            boolean isControl = (op & 0x08) != 0;
            if (isControl) {
                if (op == OPCODE_CLOSE) {
                    return parseCloseMessage(frame.payload());
                }
                if (activeOpcode < 0) {
                    return new Message(op, frame.payload(), 0, "");
                }
                interleavedControlFrames++;
                if (interleavedControlFrames > MAX_INTERLEAVED_CONTROL_FRAMES) {
                    throw new WebSocketProtocolException(CLOSE_MESSAGE_TOO_BIG, "too_many_control_frames",
                            "Too many interleaved control frames inside fragmented message");
                }
                if (interleavedControlHandler != null) {
                    interleavedControlHandler.accept(frame);
                }
                continue;
            }

            if (op == OPCODE_CONTINUATION) {
                if (activeOpcode < 0 || assembled == null) {
                    throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "unexpected_continuation",
                            "Continuation frame without initial frame");
                }
                fragmentFrames++;
                if (fragmentFrames > MAX_FRAGMENT_FRAMES) {
                    throw new WebSocketProtocolException(CLOSE_MESSAGE_TOO_BIG, "too_many_fragments",
                            "Fragmented message exceeds frame limit " + MAX_FRAGMENT_FRAMES);
                }
                if (assembled.size() + frame.payload().length > maxMessageBytes) {
                    throw new WebSocketProtocolException(CLOSE_MESSAGE_TOO_BIG, "fragmented_too_large",
                            "Fragmented message exceeds cap " + maxMessageBytes);
                }
                assembled.write(frame.payload());
                if (frame.fin()) {
                    byte[] full = assembled.toByteArray();
                    if (activeOpcode == OPCODE_TEXT) {
                        decodeUtf8Strict(full);
                    }
                    return new Message(activeOpcode, full, 0, "");
                }
            } else {
                if (activeOpcode >= 0) {
                    throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "interleaved_data_frame",
                            "Data frame started before previous message finished");
                }
                if (frame.fin()) {
                    byte[] full = frame.payload();
                    if (op == OPCODE_TEXT) {
                        decodeUtf8Strict(full);
                    }
                    return new Message(op, full, 0, "");
                }
                activeOpcode = op;
                fragmentFrames = 1;
                assembled = new ByteArrayOutputStream(Math.min(maxMessageBytes, Math.max(256, frame.payload().length * 2)));
                assembled.write(frame.payload());
            }
        }
    }

    public static byte[] encodeServerText(String text) {
        byte[] utf8 = Objects.requireNonNull(text, "text").getBytes(StandardCharsets.UTF_8);
        return encodeFrame(true, OPCODE_TEXT, false, utf8, MAX_SERVER_PAYLOAD_BYTES);
    }

    public static byte[] encodeServerBinary(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        return encodeFrame(true, OPCODE_BINARY, false, payload, MAX_SERVER_PAYLOAD_BYTES);
    }

    public static byte[] encodeServerClose(int closeCode, String reason) {
        return encodeClose(closeCode, reason, false);
    }

    public static byte[] encodeServerPing(byte[] payload) {
        byte[] data = payload == null ? new byte[0] : payload;
        return encodeFrame(true, OPCODE_PING, false, data, MAX_CONTROL_PAYLOAD_BYTES);
    }

    public static byte[] encodeServerPong(byte[] payload) {
        byte[] data = payload == null ? new byte[0] : payload;
        return encodeFrame(true, OPCODE_PONG, false, data, MAX_CONTROL_PAYLOAD_BYTES);
    }

    public static byte[] encodeClientText(String text) {
        byte[] utf8 = Objects.requireNonNull(text, "text").getBytes(StandardCharsets.UTF_8);
        return encodeFrame(true, OPCODE_TEXT, true, utf8, MAX_CLIENT_PAYLOAD_BYTES);
    }

    public static byte[] encodeClientBinary(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        return encodeFrame(true, OPCODE_BINARY, true, payload, MAX_CLIENT_PAYLOAD_BYTES);
    }

    public static byte[] encodeClientClose(int closeCode, String reason) {
        return encodeClose(closeCode, reason, true);
    }

    public static byte[] encodeClientPing(byte[] payload) {
        byte[] data = payload == null ? new byte[0] : payload;
        return encodeFrame(true, OPCODE_PING, true, data, MAX_CONTROL_PAYLOAD_BYTES);
    }

    public static byte[] encodeClientPong(byte[] payload) {
        byte[] data = payload == null ? new byte[0] : payload;
        return encodeFrame(true, OPCODE_PONG, true, data, MAX_CONTROL_PAYLOAD_BYTES);
    }

    public static byte[] encodeClose(int closeCode, String reason, boolean masked) {
        if (closeCode < 1000 || closeCode > 4999) {
            throw new IllegalArgumentException("Invalid WebSocket close code: " + closeCode);
        }
        byte[] reasonBytes = truncateUtf8(reason == null ? "" : reason, MAX_CONTROL_PAYLOAD_BYTES - 2);
        byte[] payload = new byte[2 + reasonBytes.length];
        payload[0] = (byte) ((closeCode >>> 8) & 0xFF);
        payload[1] = (byte) (closeCode & 0xFF);
        System.arraycopy(reasonBytes, 0, payload, 2, reasonBytes.length);
        return encodeFrame(true, OPCODE_CLOSE, masked, payload, MAX_CONTROL_PAYLOAD_BYTES);
    }

    public static byte[] encodeFrame(boolean fin, int opcode, boolean masked, byte[] payload, int maxPayloadBytes) {
        if (!isKnownOpcode(opcode)) {
            throw new IllegalArgumentException("Unknown opcode: " + opcode);
        }
        byte[] data = payload == null ? new byte[0] : payload;
        boolean isControl = (opcode & 0x08) != 0;
        if (isControl && (!fin || data.length > MAX_CONTROL_PAYLOAD_BYTES)) {
            throw new IllegalArgumentException("Invalid control frame");
        }
        if (data.length > maxPayloadBytes) {
            throw new IllegalArgumentException("Frame payload exceeds max " + maxPayloadBytes + ": " + data.length);
        }
        int len = data.length;
        int headerLen = 2 + (len <= 125 ? 0 : (len <= 65_535 ? 2 : 8)) + (masked ? 4 : 0);
        byte[] out = new byte[headerLen + len];
        int pos = 0;
        out[pos++] = (byte) ((fin ? 0x80 : 0x00) | (opcode & 0x0F));
        int maskBit = masked ? 0x80 : 0x00;
        if (len <= 125) {
            out[pos++] = (byte) (maskBit | len);
        } else if (len <= 65_535) {
            out[pos++] = (byte) (maskBit | 126);
            out[pos++] = (byte) ((len >>> 8) & 0xFF);
            out[pos++] = (byte) (len & 0xFF);
        } else {
            out[pos++] = (byte) (maskBit | 127);
            long l = len;
            for (int i = 7; i >= 0; i--) {
                out[pos++] = (byte) ((l >>> (i * 8)) & 0xFF);
            }
        }
        if (masked) {
            byte[] mask = new byte[4];
            RANDOM.nextBytes(mask);
            System.arraycopy(mask, 0, out, pos, 4);
            pos += 4;
            for (int i = 0; i < len; i++) {
                out[pos + i] = (byte) (data[i] ^ mask[i & 3]);
            }
        } else if (len > 0) {
            System.arraycopy(data, 0, out, pos, len);
        }
        return out;
    }

    private static Message parseCloseMessage(byte[] payload) throws WebSocketProtocolException {
        if (payload.length == 0) {
            return new Message(OPCODE_CLOSE, payload, 1005, "");
        }
        if (payload.length == 1) {
            throw new WebSocketProtocolException(CLOSE_PROTOCOL_ERROR, "invalid_close_payload",
                    "Close frame payload cannot be 1 byte");
        }
        int code = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
        byte[] reasonBytes = new byte[payload.length - 2];
        System.arraycopy(payload, 2, reasonBytes, 0, reasonBytes.length);
        String reason = decodeUtf8Strict(reasonBytes);
        return new Message(OPCODE_CLOSE, payload, code, reason);
    }

    private static String decodeUtf8Strict(byte[] bytes) throws WebSocketProtocolException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new WebSocketProtocolException(CLOSE_INVALID_DATA, "invalid_utf8", "Invalid UTF-8 payload");
        }
    }

    private static byte[] truncateUtf8(String s, int maxBytes) {
        byte[] full = s.getBytes(StandardCharsets.UTF_8);
        if (full.length <= maxBytes) {
            return full;
        }
        int len = maxBytes;
        // Back up past UTF-8 continuation bytes (10xxxxxx) to avoid splitting a multi-byte char.
        while (len > 0 && (full[len] & 0xC0) == 0x80) {
            len--;
        }
        byte[] out = new byte[len];
        System.arraycopy(full, 0, out, 0, len);
        return out;
    }

    private static boolean isKnownOpcode(int opcode) {
        return opcode == OPCODE_CONTINUATION
                || opcode == OPCODE_TEXT
                || opcode == OPCODE_BINARY
                || opcode == OPCODE_CLOSE
                || opcode == OPCODE_PING
                || opcode == OPCODE_PONG;
    }

    private static byte[] readExact(InputStream in, int length) throws IOException {
        byte[] buf = in.readNBytes(length);
        if (buf.length != length) {
            throw new EOFException("Truncated WebSocket frame: expected " + length + " bytes, got " + buf.length);
        }
        return buf;
    }
}
