package dev.fugu.map.gateway.paper;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Wire codec for FMG1 RPC / push field maps, byte-identical to
 * {@code dev.fugu.map.gateway.GatewayPayloadCodec}.
 */
public final class GatewayPayloadWire {
    public static final int MAX_FIELDS = 256;
    public static final int MAX_FIELD_BYTES = 16_384;

    private GatewayPayloadWire() {
    }

    public static byte[] encodeFields(Map<String, String> fields) {
        Objects.requireNonNull(fields, "fields");
        if (fields.size() > MAX_FIELDS) {
            throw new IllegalArgumentException("too many fields: " + fields.size());
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(fields.size());
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                writeUtf8(dos, Objects.requireNonNull(entry.getKey(), "field key"));
                writeUtf8(dos, entry.getValue() == null ? "" : entry.getValue());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalArgumentException("GatewayPayloadWire encode failed", ex);
        }
    }

    public static Map<String, String> decodeFields(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        ByteBuffer buf = ByteBuffer.wrap(payload);
        if (buf.remaining() < 4) {
            throw new IllegalArgumentException("payload truncated: " + payload.length);
        }
        int count = buf.getInt();
        if (count < 0 || count > MAX_FIELDS) {
            throw new IllegalArgumentException("field count out of range: " + count);
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String key = readUtf8(buf);
            String value = readUtf8(buf);
            out.put(key, value);
        }
        if (buf.hasRemaining()) {
            throw new IllegalArgumentException("payload has trailing bytes: " + buf.remaining());
        }
        return out;
    }

    private static void writeUtf8(DataOutputStream dos, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("field exceeds max bytes: " + bytes.length);
        }
        dos.writeInt(bytes.length);
        dos.write(bytes);
    }

    private static String readUtf8(ByteBuffer buf) {
        if (buf.remaining() < 4) {
            throw new IllegalArgumentException("field length truncated");
        }
        int len = buf.getInt();
        if (len < 0 || len > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("field length out of range: " + len);
        }
        if (buf.remaining() < len) {
            throw new IllegalArgumentException("field bytes truncated: need " + len + " have " + buf.remaining());
        }
        byte[] bytes = new byte[len];
        buf.get(bytes);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("field is not valid UTF-8", ex);
        }
    }
}
