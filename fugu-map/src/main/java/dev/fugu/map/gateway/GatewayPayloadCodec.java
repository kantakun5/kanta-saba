package dev.fugu.map.gateway;

import dev.fugu.api.map.MapActorMotionListener;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload codec for FMG1 RPC / push payloads (Paper &lt;-&gt; map-gateway, B-242b).
 *
 * <p>Format: {@code int32 count} then per entry {@code int32 keyLen, keyBytes, int32 valueLen, valueBytes}
 * (UTF-8, strict bounds). This deliberately carries only strings so later waves can extend the
 * method set without a new binary format version; numeric/boolean values travel as text.
 */
public final class GatewayPayloadCodec {
    public static final int MAX_FIELDS = 256;
    public static final int MAX_FIELD_BYTES = 16_384;

    private GatewayPayloadCodec() {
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
            for (Map.Entry<String, String> e : fields.entrySet()) {
                writeUtf8(dos, Objects.requireNonNull(e.getKey(), "field key"));
                writeUtf8(dos, e.getValue() == null ? "" : e.getValue());
            }
            dos.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalArgumentException("GatewayPayloadCodec encode failed", ex);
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

    public static byte[] encodeRevocation(UUID mcUuid, String discordId, String reason, long occurredAtMs) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("mcUuid", mcUuid == null ? "" : mcUuid.toString());
        fields.put("discordId", discordId == null ? "" : discordId);
        fields.put("reason", reason == null ? "" : reason);
        fields.put("occurredAtMs", Long.toString(occurredAtMs));
        return encodeFields(fields);
    }

    /** POV/navigation revocation payload (DELTA_STATE, {@code _kind=pov_revoked}); never a REVOCATION op. */
    public static byte[] encodePovRevoked(UUID viewerUuid, UUID targetUuid, String reason, long serverTimeMs) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("_kind", "pov_revoked");
        fields.put("viewerUuid", viewerUuid == null ? "" : viewerUuid.toString());
        fields.put("targetUuid", targetUuid == null ? "" : targetUuid.toString());
        fields.put("reason", reason == null ? "" : reason);
        fields.put("serverTimeMs", Long.toString(serverTimeMs));
        return encodeFields(fields);
    }

    public static byte[] encodeActorMotion(MapActorMotionListener.ActorMotionEvent event) {
        Objects.requireNonNull(event, "event");
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("_kind", "motion");
        fields.put("actorUuid", event.actorUuid().toString());
        fields.put("op", event.op().name());
        fields.put("motionId", event.motionId());
        fields.put("speed", Float.toString(event.speed()));
        fields.put("hitstopFrames", Integer.toString(event.hitstopFrames()));
        fields.put("serverTimeMs", Long.toString(event.serverTimeMs()));
        StringBuilder targets = new StringBuilder();
        for (MapActorMotionListener.MotionTargetPoint t : event.targets()) {
            if (!targets.isEmpty()) {
                targets.append(';');
            }
            targets.append(String.format(Locale.ROOT, "%.3f,%.3f,%.3f", t.x(), t.y(), t.z()));
        }
        fields.put("targets", targets.toString());
        return encodeFields(fields);
    }

    public static byte[] encodeWebWhisper(String fromName, UUID targetUuid, String message) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("method", PaperGatewayRpc.METHOD_WHISPER_DELIVER);
        fields.put("fromName", fromName == null ? "" : fromName);
        fields.put("targetUuid", targetUuid == null ? "" : targetUuid.toString());
        fields.put("message", message == null ? "" : message);
        return encodeFields(fields);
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
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException ex) {
            throw new IllegalArgumentException("field is not valid UTF-8", ex);
        }
    }
}
