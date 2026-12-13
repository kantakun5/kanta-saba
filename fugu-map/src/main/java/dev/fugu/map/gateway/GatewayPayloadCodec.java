package dev.fugu.map.gateway;

import dev.fugu.api.map.MapActorMotionListener;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    /** Maximum emoji-catalog chunks per sync (wire budget: 16 chunks + count fits easily). */
    public static final int MAX_EMOJI_CATALOG_CHUNKS = 16;
    /** Maximum UTF-8 bytes per emoji-catalog chunk (well below {@link #MAX_FIELD_BYTES}). */
    public static final int MAX_EMOJI_CATALOG_CHUNK_BYTES = 12_000;

    /**
     * Local emoji-catalog entry (wire form {@code id:name:alias:0|1}). Deliberately independent
     * of any soft-dependency SPI type so this codec (and its callers on the gateway stream) can
     * load and run even when that SPI class is absent; the isolated bridge converts SPI entries
     * into this record.
     */
    public record EmojiEntry(String id, String name, String alias, boolean animated) {
        public EmojiEntry {
            id = id == null ? "" : id;
            name = name == null ? "" : name;
            alias = alias == null || alias.isBlank() ? name : alias;
        }
    }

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

    /** Chat broadcast payload (DELTA_STATE, {@code _kind=chat}). */
    public static byte[] encodeChatBroadcast(String source, String senderName, String message, long timestampMs) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("_kind", "chat");
        fields.put("source", source == null || source.isBlank() ? "MC" : source);
        fields.put("senderName", senderName == null ? "" : senderName);
        fields.put("message", message == null ? "" : message);
        fields.put("timestampMs", Long.toString(timestampMs));
        return encodeFields(fields);
    }

    /**
     * Emoji catalog sync payload (DELTA_STATE, {@code _kind=emoji_catalog}):
     * {@code version}, {@code chunkCount} and {@code chunk.0..N}. Each chunk holds at most
     * {@link #MAX_EMOJI_CATALOG_CHUNK_BYTES} UTF-8 bytes and there are at most
     * {@link #MAX_EMOJI_CATALOG_CHUNKS} chunks, so the field budget is never approached.
     */
    public static byte[] encodeEmojiCatalogSync(String version, List<EmojiEntry> entries) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("_kind", "emoji_catalog");
        fields.put("version", version == null ? "" : version);
        encodeEmojiCatalogChunks("", entries, fields);
        return encodeFields(fields);
    }

    /**
     * Writes {@code <prefix>.chunkCount} and {@code <prefix>.chunk.0..N} into {@code outFields}
     * (a {@code null}/blank prefix writes {@code chunkCount} / {@code chunk.N} directly) with the
     * default budget of {@link #MAX_EMOJI_CATALOG_CHUNKS} chunks.
     *
     * @return the number of chunks written
     */
    public static int encodeEmojiCatalogChunks(String prefix, List<EmojiEntry> entries,
            Map<String, String> outFields) {
        return encodeEmojiCatalogChunks(prefix, entries, outFields, MAX_EMOJI_CATALOG_CHUNKS);
    }

    /**
     * Chunked variant with an explicit per-call cap: writes {@code <prefix>.chunkCount} and
     * {@code <prefix>.chunk.0..N} into {@code outFields}. One entry is {@code id:name:alias:0|1};
     * entries are joined with {@code ';'} per chunk and each chunk stays within
     * {@link #MAX_EMOJI_CATALOG_CHUNK_BYTES} UTF-8 bytes. {@code maxChunks} is clamped to
     * {@code [0, MAX_EMOJI_CATALOG_CHUNKS]}; entries beyond the cap are dropped (fail-closed
     * truncation, never oversize), so callers can structurally bound a whole RPC response.
     *
     * @return the number of chunks written
     */
    public static int encodeEmojiCatalogChunks(String prefix, List<EmojiEntry> entries,
            Map<String, String> outFields, int maxChunks) {
        Objects.requireNonNull(outFields, "outFields");
        String p = prefix == null ? "" : prefix.trim();
        while (p.endsWith(".")) {
            p = p.substring(0, p.length() - 1);
        }
        int limit = Math.max(0, Math.min(maxChunks, MAX_EMOJI_CATALOG_CHUNKS));
        List<String> chunks = chunkEmojiEntries(entries, limit);
        outFields.put(p.isEmpty() ? "chunkCount" : p + ".chunkCount", Integer.toString(chunks.size()));
        for (int i = 0; i < chunks.size(); i++) {
            outFields.put(p.isEmpty() ? "chunk." + i : p + ".chunk." + i, chunks.get(i));
        }
        return chunks.size();
    }

    private static List<String> chunkEmojiEntries(List<EmojiEntry> entries, int maxChunks) {
        List<String> chunks = new ArrayList<>();
        if (entries == null || entries.isEmpty() || maxChunks <= 0) {
            return chunks;
        }
        StringBuilder current = new StringBuilder();
        int currentBytes = 0;
        for (EmojiEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            String alias = entry.alias() == null || entry.alias().isBlank() ? entry.name() : entry.alias();
            String formatted = entry.id() + ":" + entry.name() + ":" + alias + ":"
                    + (entry.animated() ? "1" : "0");
            int entryBytes = formatted.getBytes(StandardCharsets.UTF_8).length;
            if (entryBytes > MAX_EMOJI_CATALOG_CHUNK_BYTES) {
                continue; // cannot happen for validated catalog entries; never emit an oversize chunk
            }
            int separatorBytes = currentBytes == 0 ? 0 : 1;
            if (currentBytes > 0 && currentBytes + separatorBytes + entryBytes > MAX_EMOJI_CATALOG_CHUNK_BYTES) {
                chunks.add(current.toString());
                if (chunks.size() >= maxChunks) {
                    return chunks;
                }
                current = new StringBuilder();
                currentBytes = 0;
                separatorBytes = 0;
            }
            if (currentBytes > 0) {
                current.append(';');
            }
            current.append(formatted);
            currentBytes += separatorBytes + entryBytes;
        }
        if (currentBytes > 0 && chunks.size() < maxChunks) {
            chunks.add(current.toString());
        }
        return chunks;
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
