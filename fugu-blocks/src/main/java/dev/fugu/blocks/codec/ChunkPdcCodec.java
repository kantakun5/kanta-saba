package dev.fugu.blocks.codec;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Chunk PDC split-mirror codec (B-233b design 2.3). Pure value codec: the
 * Paper lane maps these values onto the chunk PersistentDataContainer keys
 * {@code fugu_blocks:chunk_gen} (LONG mirror generation),
 * {@code fugu_blocks:chunk_palette_v1} (STRING index JSON, &lt; 1 KiB) and
 * {@code fugu_blocks:chunk_palette_part_<i>} (BYTE_ARRAY parts).
 *
 * <p>Frozen budgets: each part &le; 32,768 B, at most 32 parts, total
 * &le; 1 MiB, at most 512 cells per chunk. The empty-chunk canonical form is
 * {@code cellCount=0, totalBytes=0, partCount=0} with the SHA-256 of the empty
 * byte string and zero surplus parts -- readers must still verify
 * {@code chunk_gen} and the full index (skipping is a design violation).
 */
public final class ChunkPdcCodec {
    private ChunkPdcCodec() {}

    public static final String KEY_CHUNK_GEN = "fugu_blocks:chunk_gen";
    public static final String KEY_PALETTE_V1 = "fugu_blocks:chunk_palette_v1";
    public static final String KEY_PART_PREFIX = "fugu_blocks:chunk_palette_part_";

    public static final int MAX_PART_BYTES = 32_768;
    public static final int MAX_PARTS = 32;
    public static final int MAX_TOTAL_BYTES = 1_048_576;
    public static final int MAX_CELLS_PER_CHUNK = 512;
    /** Index JSON must be strictly below 1 KiB in UTF-8 bytes. */
    public static final int MAX_INDEX_JSON_BYTES = 1_024;
    public static final int FORMAT_VERSION = 1;
    public static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    /** Block coordinate to chunk coordinate: always {@code Math.floorDiv(coord, 16)}. */
    public static int chunkCoord(int blockCoord) {
        return Math.floorDiv(blockCoord, 16);
    }

    public static String partKey(int index) {
        if (index < 0 || index >= MAX_PARTS) {
            throw new IllegalArgumentException("part index out of range: " + index);
        }
        return KEY_PART_PREFIX + index;
    }

    /**
     * Index document ({@code chunk_palette_v1}). {@code pulseId}/{@code pulseGen}
     * are an all-or-none optional pair, omitted from JSON when absent.
     */
    public record ChunkPaletteIndex(
            int formatVersion,
            String worldUuid,
            String worldKey,
            int chunkX,
            int chunkZ,
            long mirrorGen,
            long contentVersion,
            String intentId,
            String pulseId,
            Long pulseGen,
            int cellCount,
            int totalBytes,
            int partCount,
            String sha256) {

        public ChunkPaletteIndex {
            if (formatVersion != FORMAT_VERSION) {
                throw new IllegalArgumentException("formatVersion must be 1: " + formatVersion);
            }
            if (!CustomBlockContract.isValidCanonicalUuid(worldUuid)) {
                throw new IllegalArgumentException("worldUuid must be canonical lowercase UUID");
            }
            Objects.requireNonNull(worldKey, "worldKey");
            if (worldKey.isEmpty()) {
                throw new IllegalArgumentException("worldKey must not be empty");
            }
            if (mirrorGen < 0 || contentVersion < 0) {
                throw new IllegalArgumentException("mirrorGen/contentVersion must be >= 0");
            }
            Objects.requireNonNull(intentId, "intentId");
            if (intentId.isEmpty()) {
                throw new IllegalArgumentException("intentId must not be empty");
            }
            if ((pulseId == null) != (pulseGen == null)) {
                throw new IllegalArgumentException("pulseId/pulseGen must be both present or both absent");
            }
            if (pulseId != null && (pulseId.isEmpty() || pulseGen < 1)) {
                throw new IllegalArgumentException("pulseId must be non-empty and pulseGen >= 1");
            }
            if (cellCount < 0 || cellCount > MAX_CELLS_PER_CHUNK) {
                throw new IllegalArgumentException("cellCount out of range 0..512: " + cellCount);
            }
            if (totalBytes < 0 || totalBytes > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("totalBytes out of range: " + totalBytes);
            }
            if (partCount < 0 || partCount > MAX_PARTS) {
                throw new IllegalArgumentException("partCount out of range: " + partCount);
            }
            if (!CustomBlockContract.isValidSha256(sha256)) {
                throw new IllegalArgumentException("sha256 must be 64 lowercase hex");
            }
            if (cellCount == 0) {
                if (totalBytes != 0 || partCount != 0 || !EMPTY_SHA256.equals(sha256)) {
                    throw new IllegalArgumentException(
                            "empty-chunk canonical form requires totalBytes=0, partCount=0, sha256=empty-hash");
                }
            } else {
                if (totalBytes < 1) {
                    throw new IllegalArgumentException("non-empty chunk requires totalBytes >= 1");
                }
                int expectedParts = (totalBytes + MAX_PART_BYTES - 1) / MAX_PART_BYTES;
                if (partCount != expectedParts) {
                    throw new IllegalArgumentException("partCount=" + partCount
                            + " inconsistent with totalBytes=" + totalBytes + " (expected " + expectedParts + ")");
                }
            }
        }

        public boolean isEmptyCanonical() {
            return cellCount == 0;
        }

        /** Canonical (sorted-key, compact) index JSON. */
        public String toCanonicalJson() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("formatVersion", (long) formatVersion);
            map.put("worldUuid", worldUuid);
            map.put("worldKey", worldKey);
            map.put("chunkX", (long) chunkX);
            map.put("chunkZ", (long) chunkZ);
            map.put("mirrorGen", mirrorGen);
            map.put("contentVersion", contentVersion);
            map.put("intentId", intentId);
            if (pulseId != null) {
                map.put("pulseId", pulseId);
                map.put("pulseGen", pulseGen);
            }
            map.put("cellCount", (long) cellCount);
            map.put("totalBytes", (long) totalBytes);
            map.put("partCount", (long) partCount);
            map.put("sha256", sha256);
            return CanonicalJson.encode(map);
        }
    }

    /** Encoded chunk PDC values ready to map onto container keys. */
    public record EncodedChunkPdc(
            long chunkGen,
            ChunkPaletteIndex index,
            String indexJson,
            List<byte[]> parts) {

        public EncodedChunkPdc {
            Objects.requireNonNull(index, "index");
            Objects.requireNonNull(indexJson, "indexJson");
            Objects.requireNonNull(parts, "parts");
            if (chunkGen != index.mirrorGen()) {
                throw new IllegalArgumentException("chunkGen must equal index mirrorGen");
            }
            List<byte[]> copy = new ArrayList<>(parts.size());
            for (byte[] part : parts) {
                copy.add(Arrays.copyOf(Objects.requireNonNull(part, "part"), part.length));
            }
            parts = List.copyOf(copy);
        }

        public boolean isEmptyCanonical() {
            return index.isEmptyCanonical();
        }

        /** Read-back of the index document (strict). */
        public ChunkPaletteIndex parsedIndex() {
            return parseIndexJson(indexJson);
        }
    }

    /** Decoded payload plus its verified index. */
    public record DecodedChunkPdc(ChunkPaletteIndex index, byte[] payload) {
        public DecodedChunkPdc {
            Objects.requireNonNull(index, "index");
            Objects.requireNonNull(payload, "payload");
            payload = Arrays.copyOf(payload, payload.length);
        }
    }

    // ------------------------------------------------------------------ encode

    public static EncodedChunkPdc encode(
            String worldUuid, String worldKey, int chunkX, int chunkZ,
            long mirrorGen, long contentVersion, String intentId,
            String pulseId, Long pulseGen, int cellCount, byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        if (cellCount == 0 && payload.length != 0) {
            throw new IllegalArgumentException("empty chunk requires zero-length payload");
        }
        if (cellCount > 0 && payload.length == 0) {
            throw new IllegalArgumentException("non-empty chunk requires non-empty payload");
        }
        if (payload.length > MAX_TOTAL_BYTES) {
            throw new IllegalArgumentException("payload exceeds 1 MiB total budget: " + payload.length);
        }
        List<byte[]> parts = new ArrayList<>();
        for (int off = 0; off < payload.length; off += MAX_PART_BYTES) {
            int len = Math.min(MAX_PART_BYTES, payload.length - off);
            parts.add(Arrays.copyOfRange(payload, off, off + len));
        }
        if (parts.size() > MAX_PARTS) {
            throw new IllegalArgumentException("payload needs more than 32 parts");
        }
        ChunkPaletteIndex index = new ChunkPaletteIndex(
                FORMAT_VERSION, worldUuid, worldKey, chunkX, chunkZ,
                mirrorGen, contentVersion, intentId, pulseId, pulseGen,
                cellCount, payload.length, parts.size(), Sha256.hex(Sha256.digest(payload)));
        String json = index.toCanonicalJson();
        checkIndexSize(json);
        return new EncodedChunkPdc(mirrorGen, index, json, parts);
    }

    public static EncodedChunkPdc encodeEmpty(
            String worldUuid, String worldKey, int chunkX, int chunkZ,
            long mirrorGen, long contentVersion, String intentId) {
        return encode(worldUuid, worldKey, chunkX, chunkZ, mirrorGen, contentVersion,
                intentId, null, null, 0, new byte[0]);
    }

    private static void checkIndexSize(String json) {
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes >= MAX_INDEX_JSON_BYTES) {
            throw new IllegalArgumentException("index JSON must be < 1 KiB, got " + bytes + " bytes");
        }
    }

    // ------------------------------------------------------------------ decode

    /**
     * Strict read-back: verifies chunk_gen/mirrorGen agreement, index budget,
     * part count and canonical part filling (all but last exactly 32,768 B),
     * total length and payload SHA-256, and the empty canonical form.
     */
    public static DecodedChunkPdc decode(long chunkGen, String indexJson, List<byte[]> parts) {
        Objects.requireNonNull(indexJson, "indexJson");
        Objects.requireNonNull(parts, "parts");
        checkIndexSize(indexJson);
        ChunkPaletteIndex index = parseIndexJson(indexJson);
        if (chunkGen != index.mirrorGen()) {
            throw new IllegalArgumentException("chunk_gen=" + chunkGen
                    + " does not match index mirrorGen=" + index.mirrorGen());
        }
        if (parts.size() != index.partCount()) {
            throw new IllegalArgumentException("surplus/missing parts: index partCount="
                    + index.partCount() + " actual=" + parts.size());
        }
        int total = 0;
        for (int i = 0; i < parts.size(); i++) {
            byte[] part = Objects.requireNonNull(parts.get(i), "part " + i);
            if (part.length > MAX_PART_BYTES) {
                throw new IllegalArgumentException("part " + i + " exceeds 32768 B: " + part.length);
            }
            if (i < parts.size() - 1 && part.length != MAX_PART_BYTES) {
                throw new IllegalArgumentException(
                        "non-final part " + i + " must be exactly 32768 B, got " + part.length);
            }
            total = Math.addExact(total, part.length);
        }
        if (total != index.totalBytes()) {
            throw new IllegalArgumentException("totalBytes mismatch: index="
                    + index.totalBytes() + " reassembled=" + total);
        }
        byte[] payload = new byte[total];
        int off = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, payload, off, part.length);
            off += part.length;
        }
        String actualSha = Sha256.hex(Sha256.digest(payload));
        if (!actualSha.equals(index.sha256())) {
            throw new IllegalArgumentException("payload SHA-256 mismatch: index="
                    + index.sha256() + " actual=" + actualSha);
        }
        return new DecodedChunkPdc(index, payload);
    }

    /** Convenience encode→decode round-trip equality check used by verification lanes. */
    public static boolean verifyRoundTrip(EncodedChunkPdc encoded) {
        Objects.requireNonNull(encoded, "encoded");
        DecodedChunkPdc decoded = decode(encoded.chunkGen(), encoded.indexJson(), encoded.parts());
        return decoded.index().equals(encoded.index());
    }

    // ------------------------------------------------------------- JSON parsing

    /** Keys a chunk index document may carry (pulse pair optional, everything else required). */
    private static final java.util.Set<String> INDEX_KEYS = java.util.Set.of(
            "formatVersion", "worldUuid", "worldKey", "chunkX", "chunkZ", "mirrorGen",
            "contentVersion", "intentId", "pulseId", "pulseGen", "cellCount", "totalBytes",
            "partCount", "sha256");

    /** Strict flat-object parse of the index JSON (duplicate keys / nesting / floats / unknown keys rejected). */
    public static ChunkPaletteIndex parseIndexJson(String json) {
        Objects.requireNonNull(json, "json");
        Map<String, Object> map = new FlatJsonParser(json).parseObject();
        for (String key : map.keySet()) {
            if (!INDEX_KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown chunk index key: " + key);
            }
        }
        return new ChunkPaletteIndex(
                reqInt(map, "formatVersion"),
                reqString(map, "worldUuid"),
                reqString(map, "worldKey"),
                reqInt(map, "chunkX"),
                reqInt(map, "chunkZ"),
                reqLong(map, "mirrorGen"),
                reqLong(map, "contentVersion"),
                reqString(map, "intentId"),
                optString(map, "pulseId"),
                optLong(map, "pulseGen"),
                reqInt(map, "cellCount"),
                reqInt(map, "totalBytes"),
                reqInt(map, "partCount"),
                reqString(map, "sha256"));
    }

    private static String reqString(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("index field " + key + " must be a string");
        }
        return s;
    }

    private static String optString(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("index field " + key + " must be a string or absent/null");
        }
        return s;
    }

    private static long reqLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Long n)) {
            throw new IllegalArgumentException("index field " + key + " must be an integer");
        }
        return n;
    }

    private static Long optLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof Long n)) {
            throw new IllegalArgumentException("index field " + key + " must be an integer or absent/null");
        }
        return n;
    }

    private static int reqInt(Map<String, Object> map, String key) {
        long v = reqLong(map, key);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("index field " + key + " out of int range: " + v);
        }
        return (int) v;
    }

    /** Minimal strict parser for one flat JSON object with string/integer/null values. */
    private static final class FlatJsonParser {
        private final String s;
        private int pos;

        FlatJsonParser(String s) {
            this.s = s;
        }

        Map<String, Object> parseObject() {
            skipWs();
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peekIs('}')) {
                pos++;
                skipWs();
                requireEnd();
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate index key: " + key);
                }
                skipWs();
                expect(':');
                skipWs();
                Object value = parseValue();
                map.put(key, value);
                skipWs();
                if (peekIs(',')) {
                    pos++;
                    continue;
                }
                if (peekIs('}')) {
                    pos++;
                    break;
                }
                throw error("expected ',' or '}'");
            }
            skipWs();
            requireEnd();
            return map;
        }

        private Object parseValue() {
            char c = peek();
            if (c == '"') {
                return parseString();
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return parseInteger();
            }
            throw error("unsupported index JSON value (only string/integer/null allowed)");
        }

        private Long parseInteger() {
            int start = pos;
            if (peekIs('-')) {
                pos++;
            }
            if (pos >= s.length() || !Character.isDigit(s.charAt(pos))) {
                throw error("malformed integer");
            }
            if (s.charAt(pos) == '0') {
                pos++;
                if (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                    throw error("leading zero in integer");
                }
            } else {
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < s.length() && (s.charAt(pos) == '.' || s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                throw error("non-integer numbers are not allowed in chunk index");
            }
            try {
                return Long.parseLong(s.substring(start, pos));
            } catch (NumberFormatException ex) {
                throw error("integer out of range");
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= s.length()) {
                    throw error("unterminated string");
                }
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= s.length()) {
                        throw error("unterminated escape");
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length()) {
                                throw error("bad \\u escape");
                            }
                            try {
                                sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            } catch (NumberFormatException ex) {
                                throw error("bad \\u escape");
                            }
                            pos += 4;
                        }
                        default -> throw error("unsupported escape: \\" + e);
                    }
                } else {
                    if (c < 0x20) {
                        throw error("control character in string");
                    }
                    sb.append(c);
                }
            }
        }

        private void expectLiteral(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw error("expected " + literal);
            }
            pos += literal.length();
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        private char peek() {
            if (pos >= s.length()) {
                throw error("unexpected end of JSON");
            }
            return s.charAt(pos);
        }

        private boolean peekIs(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }

        private void expect(char c) {
            if (!peekIs(c)) {
                throw error("expected '" + c + "'");
            }
            pos++;
        }

        private void requireEnd() {
            if (pos != s.length()) {
                throw error("trailing characters after JSON object");
            }
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " (at index " + pos + ")");
        }
    }
}
