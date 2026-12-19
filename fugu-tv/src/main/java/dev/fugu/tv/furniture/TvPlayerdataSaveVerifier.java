package dev.fugu.tv.furniture;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * Primary-world .dat verification on tv-evidence-io. Marker PDC key
 * {@code fugu_tv:last_consume_evidence} holds "v1|opId|token|generation|seq|nonce".
 * Limits: compressed/decompressed <=16MiB, depth <=64, nodes <=200,000.
 * Player#saveData() is void and gives no power-loss guarantee (documented boundary).
 */
public final class TvPlayerdataSaveVerifier {

    public static final String MARKER_KEY = "fugu_tv:last_consume_evidence";
    public static final String PLACEMENT_TOKEN_KEY = "fugu_tv:placement_token";
    public static final long MAX_BYTES = 16L * 1024 * 1024;
    public static final int MAX_DEPTH = 64;
    public static final int MAX_NODES = 200_000;
    /** Whole-verification deadline (read + gunzip + parse); expiry is an unreadable snapshot. */
    public static final long TOTAL_DEADLINE_MS = 2_000L;

    public enum MarkerState { INITIAL_ABSENT, KNOWN_MATCH, UNKNOWN_OR_MISMATCH }

    public record ConsumeEvidence(
            boolean verified, UUID actorUuid, Path primaryDatRealPath, String opId,
            String placementToken, long installationGeneration, long consumeSeq, String saveNonce,
            int consumeSlot, String beforeSha256, String beforeMarkerState, String beforeMarkerValue,
            int beforeTokenCount, String afterSha256, String afterMarkerValue, int afterTokenCount,
            long verifiedAtEpochMs) {}

    public record DatSnapshot(Path realPath, String sha256, String markerValue, int targetTokenCount,
            boolean readable, String error) {
        public static DatSnapshot unreadable(Path p, String err) {
            return new DatSnapshot(p, "", null, 0, false, err);
        }
    }

    public record ConfirmedRow(String opId, String placementToken, long installationGeneration,
            long consumeSeq, String saveNonce, String state) {
        public String markerValue() {
            return formatMarker(opId, placementToken, installationGeneration, consumeSeq, saveNonce);
        }
    }

    public static String formatMarker(String opId, String token, long generation, long seq, String nonce) {
        return "v1|" + opId + "|" + token + "|" + generation + "|" + seq + "|" + nonce;
    }

    public static Path resolveLevelRoot(Path worldFolder) {
        Path p = worldFolder.toAbsolutePath().normalize();
        for (int i = 0; i < 8 && p != null; i++) {
            if (Files.isDirectory(p.resolve("players")) || Files.isRegularFile(p.resolve("level.dat"))) {
                return p;
            }
            p = p.getParent();
        }
        return worldFolder.toAbsolutePath().normalize();
    }

    public static Path resolvePrimaryDat(Path primaryWorldFolder, UUID uuid) {
        Path levelRoot = resolveLevelRoot(primaryWorldFolder);
        Path modern = levelRoot.resolve("players").resolve("data").resolve(uuid + ".dat");
        if (Files.isRegularFile(modern) || Files.isDirectory(levelRoot.resolve("players"))) {
            return modern;
        }
        return levelRoot.resolve("playerdata").resolve(uuid + ".dat");
    }

    /** Snapshot plus per-token residual counts from a single parse of the .dat tree. */
    public record DatTokenCounts(DatSnapshot snapshot, Map<String, Integer> countsByToken) {}

    private static boolean deadlineExceeded(long deadlineNanos) {
        return System.nanoTime() > deadlineNanos;
    }

    /** Reads (gzip or raw) NBT .dat, extracts marker + exact placement-token entry count. */
    public DatSnapshot readDat(Path datFile, String placementToken) {
        long deadline = System.nanoTime()
                + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(TOTAL_DEADLINE_MS);
        return readDatInternal(datFile, placementToken == null ? Set.of() : Set.of(placementToken), deadline)
                .snapshot();
    }

    /**
     * Reads the .dat once and counts residual entries for every given token.
     * A {@code fugu_tv:placement_token} entry whose value is not a string is an
     * immediate failure (unreadable snapshot, empty counts) regardless of the
     * requested token set.
     */
    public DatTokenCounts readDatForTokens(Path datFile, java.util.Collection<String> tokens) {
        long deadline = System.nanoTime()
                + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(TOTAL_DEADLINE_MS);
        Set<String> wanted = tokens == null ? Set.of() : new java.util.LinkedHashSet<>(tokens);
        return readDatInternal(datFile, wanted, deadline);
    }

    private DatTokenCounts readDatInternal(Path datFile, Set<String> tokens, long deadlineNanos) {
        try {
            if (datFile == null || !Files.isRegularFile(datFile)) {
                return new DatTokenCounts(DatSnapshot.unreadable(datFile, "missing"), Map.of());
            }
            Path real = datFile.toRealPath();
            byte[] compressed = Files.readAllBytes(real);
            if (compressed.length > MAX_BYTES) {
                return new DatTokenCounts(DatSnapshot.unreadable(real, "compressed-too-large"), Map.of());
            }
            if (deadlineExceeded(deadlineNanos)) {
                return new DatTokenCounts(DatSnapshot.unreadable(real, "deadline-exceeded"), Map.of());
            }
            byte[] raw = maybeGunzip(compressed, deadlineNanos);
            if (raw.length > MAX_BYTES) {
                return new DatTokenCounts(DatSnapshot.unreadable(real, "decompressed-too-large"), Map.of());
            }
            if (deadlineExceeded(deadlineNanos)) {
                return new DatTokenCounts(DatSnapshot.unreadable(real, "deadline-exceeded"), Map.of());
            }
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
            Object root = new NbtParser(raw, deadlineNanos).parseRoot();
            if (deadlineExceeded(deadlineNanos)) {
                return new DatTokenCounts(DatSnapshot.unreadable(real, "deadline-exceeded"), Map.of());
            }
            String marker = extractMarker(root);
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (String token : tokens) {
                counts.put(token, countTokenEntries(root, token, new int[] {0}, 0));
            }
            // Type-mismatch sweep: any placement_token entry with a non-string value fails outright,
            // even when no token was requested for that entry.
            assertNoTokenTypeMismatch(root, new int[] {0}, 0);
            String primary = tokens.isEmpty() ? null : tokens.iterator().next();
            int primaryCount = primary == null ? 0 : counts.getOrDefault(primary, 0);
            DatSnapshot snapshot = new DatSnapshot(real, sha, marker, primaryCount, true, null);
            return new DatTokenCounts(snapshot, counts);
        } catch (Exception e) {
            return new DatTokenCounts(
                    DatSnapshot.unreadable(datFile, e.getClass().getSimpleName() + ": " + e.getMessage()),
                    Map.of());
        }
    }

    private static byte[] maybeGunzip(byte[] bytes, long deadlineNanos) throws IOException {
        if (bytes.length >= 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes));
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > MAX_BYTES) {
                        throw new IOException("decompressed-too-large");
                    }
                    if (deadlineExceeded(deadlineNanos)) {
                        throw new IOException("deadline-exceeded");
                    }
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }
        return bytes;
    }

    @SuppressWarnings("unchecked")
    private static String extractMarker(Object root) {
        if (root instanceof Map<?, ?> map) {
            // A present BukkitValues key whose value is not a compound is a type
            // mismatch (unreadable, fail-closed), never a silent absent-marker null:
            // only a truly absent key maps to null (INITIAL_ABSENT path).
            if (map.containsKey("BukkitValues") && !(map.get("BukkitValues") instanceof Map<?, ?>)) {
                throw new IllegalStateException("BukkitValues type mismatch");
            }
            Object bv = map.get("BukkitValues");
            if (bv instanceof Map<?, ?> bvMap) {
                // Present-but-non-string marker is unreadable (fail-closed), never a silent
                // "absent" null: only a truly absent key maps to null (INITIAL_ABSENT path).
                if (!bvMap.containsKey(MARKER_KEY)) {
                    return null;
                }
                Object v = ((Map<Object, Object>) bvMap).get(MARKER_KEY);
                if (!(v instanceof String s)) {
                    throw new IllegalStateException("marker BukkitValues type mismatch");
                }
                return s;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static int countTokenEntries(Object node, String token, int[] budget, int depth) {
        if (++budget[0] > MAX_NODES) {
            throw new IllegalStateException("node-limit");
        }
        if (depth > MAX_DEPTH) {
            throw new IllegalStateException("depth-limit");
        }
        int count = 0;
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<Object, Object> e : ((Map<Object, Object>) map).entrySet()) {
                if (PLACEMENT_TOKEN_KEY.equals(e.getKey())) {
                    if (!(e.getValue() instanceof String)) {
                        throw new IllegalStateException("placement_token type mismatch");
                    }
                    if (token.equals(e.getValue())) {
                        count++;
                    }
                }
                count += countTokenEntries(e.getValue(), token, budget, depth + 1);
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                count += countTokenEntries(item, token, budget, depth + 1);
            }
        }
        return count;
    }

    @SuppressWarnings("unchecked")
    private static void assertNoTokenTypeMismatch(Object node, int[] budget, int depth) {
        if (++budget[0] > MAX_NODES) {
            throw new IllegalStateException("node-limit");
        }
        if (depth > MAX_DEPTH) {
            throw new IllegalStateException("depth-limit");
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<Object, Object> e : ((Map<Object, Object>) map).entrySet()) {
                if (PLACEMENT_TOKEN_KEY.equals(e.getKey()) && !(e.getValue() instanceof String)) {
                    throw new IllegalStateException("placement_token type mismatch");
                }
                assertNoTokenTypeMismatch(e.getValue(), budget, depth + 1);
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                assertNoTokenTypeMismatch(item, budget, depth + 1);
            }
        }
    }

    /** Before-state 3-valued classification. */
    public MarkerState evaluateBefore(DatSnapshot before, String latestConfirmedMarker, boolean hasConfirmedHistory) {
        if (before == null || !before.readable()) {
            return MarkerState.UNKNOWN_OR_MISMATCH;
        }
        if (before.markerValue() == null) {
            return (!hasConfirmedHistory && before.targetTokenCount() == 1)
                    ? MarkerState.INITIAL_ABSENT : MarkerState.UNKNOWN_OR_MISMATCH;
        }
        if (latestConfirmedMarker != null && latestConfirmedMarker.equals(before.markerValue())) {
            return MarkerState.KNOWN_MATCH;
        }
        return MarkerState.UNKNOWN_OR_MISMATCH;
    }

    public ConsumeEvidence verifyAfter(UUID actorUuid, String opId, String placementToken,
            long generation, long consumeSeq, String saveNonce, int consumeSlot,
            DatSnapshot before, DatSnapshot after, MarkerState beforeState) {
        String expectedMarker = formatMarker(opId, placementToken, generation, consumeSeq, saveNonce);
        boolean ok = after != null && after.readable()
                && expectedMarker.equals(after.markerValue())
                && after.targetTokenCount() == 0
                && before != null && before.sha256() != null && !before.sha256().isEmpty()
                && !after.sha256().equals(before.sha256());
        return new ConsumeEvidence(ok, actorUuid, after == null ? null : after.realPath(), opId, placementToken,
                generation, consumeSeq, saveNonce, consumeSlot,
                before == null ? "" : before.sha256(),
                beforeState == null ? "" : beforeState.name(),
                before == null ? null : before.markerValue(),
                before == null ? 0 : before.targetTokenCount(),
                after == null ? "" : after.sha256(),
                after == null ? null : after.markerValue(),
                after == null ? 0 : after.targetTokenCount(),
                System.currentTimeMillis());
    }

    /** Criterion A: no confirmed-consumed token remains (excluding the single marker node). */
    public static boolean criterionA(Set<String> residualTokens) {
        return residualTokens == null || residualTokens.isEmpty();
    }

    public static boolean criterionAForRow(ConfirmedRow row, int residualCount) {
        return row != null && residualCount == 0;
    }

    /**
     * Criterion B: strict latest-marker match, but a later unconfirmed row blocks
     * propagation to already-COMPLETED rows (healthy COMPLETED rows are not destroyed).
     */
    public static boolean criterionB(String latestConfirmedMarker, String datMarker, boolean hasLaterUnconfirmed) {
        if (hasLaterUnconfirmed) {
            return true;
        }
        return latestConfirmedMarker != null && latestConfirmedMarker.equals(datMarker);
    }

    /** Criterion C (fence A): any U_old/I_classified row for the person blocks all their TVs. */
    public static boolean criterionC(boolean hasUnclassifiedOrIsolated) {
        return !hasUnclassifiedOrIsolated;
    }

    // ---------------- minimal NBT parser (all 12 tag types) ----------------

    static final class NbtParser {
        private final byte[] data;
        private final long deadlineNanos;
        private int pos;
        private int nodes;

        NbtParser(byte[] data) {
            this(data, Long.MAX_VALUE);
        }

        NbtParser(byte[] data, long deadlineNanos) {
            this.data = data;
            this.deadlineNanos = deadlineNanos;
        }

        Object parseRoot() throws IOException {
            int type = readU8();
            if (type != 10) {
                throw new IOException("root compound expected, got " + type);
            }
            readString();
            Object root = readCompound();
            if (pos != data.length) {
                throw new IOException("trailing bytes");
            }
            return root;
        }

        private int readU8() throws IOException {
            if (pos >= data.length) {
                throw new IOException("eof");
            }
            if (++nodes > MAX_NODES) {
                throw new IOException("node-limit");
            }
            if ((nodes & 0x3FF) == 0 && System.nanoTime() > deadlineNanos) {
                throw new IOException("deadline-exceeded");
            }
            return data[pos++] & 0xff;
        }

        private int readU16() throws IOException {
            return (readU8() << 8) | readU8();
        }

        private int readI32() throws IOException {
            return (readU16() << 16) | readU16();
        }

        private long readI64() throws IOException {
            return ((long) readI32() << 32) | (readI32() & 0xffffffffL);
        }

        private String readString() throws IOException {
            int len = readU16();
            if (pos + len > data.length) {
                throw new IOException("eof-string");
            }
            String s = new String(data, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }

        private Object readCompound() throws IOException {
            return readPayload(10, 0);
        }

        private Object readPayload(int type, int depth) throws IOException {
            if (depth > MAX_DEPTH) {
                throw new IOException("depth-limit");
            }
            return switch (type) {
                case 0 -> null;
                case 1 -> (byte) readU8();
                case 2 -> (short) readI32Skip(2);
                case 3 -> readI32();
                case 4 -> readI64();
                case 5 -> Float.intBitsToFloat(readI32());
                case 6 -> Double.longBitsToDouble(readI64());
                case 7 -> readByteArray();
                case 8 -> readString();
                case 9 -> readList(depth);
                case 10 -> readCompoundEntries(depth);
                case 11 -> readIntArray();
                case 12 -> readLongArray();
                default -> throw new IOException("unknown tag " + type);
            };
        }

        private int readI32Skip(int n) throws IOException {
            int v = 0;
            for (int i = 0; i < n; i++) {
                v = (v << 8) | readU8();
            }
            return v;
        }

        private byte[] readByteArray() throws IOException {
            int len = readI32();
            if (len < 0 || pos + len > data.length) {
                throw new IOException("bad byte array");
            }
            byte[] out = Arrays.copyOfRange(data, pos, pos + len);
            pos += len;
            nodes += len;
            if (nodes > MAX_NODES) {
                throw new IOException("node-limit");
            }
            return out;
        }

        private List<Object> readList(int depth) throws IOException {
            int elemType = readU8();
            int len = readI32();
            if (len < 0) {
                throw new IOException("bad list length");
            }
            List<Object> out = new ArrayList<>(Math.min(len, 1024));
            for (int i = 0; i < len; i++) {
                out.add(readPayload(elemType, depth + 1));
            }
            return out;
        }

        private Map<String, Object> readCompoundEntries(int depth) throws IOException {
            Map<String, Object> map = new LinkedHashMap<>();
            while (true) {
                int type = readU8();
                if (type == 0) {
                    break;
                }
                String name = readString();
                if (map.put(name, readPayload(type, depth + 1)) != null) {
                    throw new IOException("duplicate key " + name);
                }
            }
            return map;
        }

        private int[] readIntArray() throws IOException {
            int len = readI32();
            if (len < 0 || pos + len * 4L > data.length) {
                throw new IOException("bad int array");
            }
            int[] out = new int[len];
            for (int i = 0; i < len; i++) {
                out[i] = readI32();
            }
            nodes += len;
            return out;
        }

        private long[] readLongArray() throws IOException {
            int len = readI32();
            if (len < 0 || pos + len * 8L > data.length) {
                throw new IOException("bad long array");
            }
            long[] out = new long[len];
            for (int i = 0; i < len; i++) {
                out[i] = readI64();
            }
            nodes += len;
            return out;
        }
    }
}
