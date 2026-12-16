package dev.fugu.paper.claim;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Independent in-deployment anchor for the claim-proof journal (B-238 design §3.4.2):
 * {@code claim-proofs-anchor.json} holding {@code deployment_id}, monotonic {@code
 * anchor_generation}, {@code restore_checkpoint_id}, timestamps, and a self-hash {@code
 * anchor_sha256} over the canonical JSON of every other field. The anchor is physically separate
 * from both {@code claim-proofs.db} and {@code fugu-core.db} so a lone DB rollback (or a lone
 * anchor rollback) is detectable at startup instead of being mistaken for a first boot.
 *
 * <p>Generation only ever increases, and only on an explicit (re-)initialization. Writes are
 * atomic (temp file + fsync + atomic move) and never silently repair a corrupt anchor.
 */
public final class ClaimProofAnchorStore {

    /** Parsed anchor document. */
    public record Anchor(
            String deploymentId,
            long anchorGeneration,
            String restoreCheckpointId,
            String initializedAtUtc,
            String legacyCutoffUtcOrNull,
            String anchorSha256) {
        public Anchor {
            Objects.requireNonNull(deploymentId, "deploymentId");
            Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
            Objects.requireNonNull(anchorSha256, "anchorSha256");
        }

        /** Recomputes the self-hash and compares it in constant time. */
        public boolean selfHashValid() {
            String expected = computeAnchorSha256(
                    deploymentId, anchorGeneration, restoreCheckpointId,
                    initializedAtUtc, legacyCutoffUtcOrNull);
            return constantTimeEquals(expected, anchorSha256);
        }
    }

    private final Path anchorFile;

    public ClaimProofAnchorStore(Path anchorFile) {
        this.anchorFile = Objects.requireNonNull(anchorFile, "anchorFile").toAbsolutePath().normalize();
    }

    public Path anchorFile() {
        return anchorFile;
    }

    /** Canonical self-hash input: every field except {@code anchor_sha256} itself. */
    public static String computeAnchorSha256(
            String deploymentId,
            long anchorGeneration,
            String restoreCheckpointId,
            String initializedAtUtc,
            String legacyCutoffUtcOrNull) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("deployment_id", deploymentId);
        map.put("anchor_generation", anchorGeneration);
        map.put("restore_checkpoint_id", restoreCheckpointId);
        map.put("initialized_at_utc", initializedAtUtc);
        map.put("legacy_cutoff_utc", legacyCutoffUtcOrNull);
        return Sha256.hexOfUtf8(CanonicalJson.encode(map));
    }

    public synchronized Optional<Anchor> read() throws IOException {
        if (!Files.isRegularFile(anchorFile)) {
            return Optional.empty();
        }
        String json = Files.readString(anchorFile, StandardCharsets.UTF_8);
        Map<String, Object> fields = parseFlatJsonObject(json);
        String deploymentId = stringField(fields, "deployment_id");
        Long generation = longField(fields, "anchor_generation");
        String checkpoint = stringField(fields, "restore_checkpoint_id");
        String sha = stringField(fields, "anchor_sha256");
        if (deploymentId == null || generation == null || checkpoint == null || sha == null) {
            throw new IOException("anchor file is missing required fields");
        }
        return Optional.of(new Anchor(
                deploymentId,
                generation,
                checkpoint,
                stringField(fields, "initialized_at_utc"),
                stringField(fields, "legacy_cutoff_utc"),
                sha));
    }

    /**
     * Explicit (re-)initialization: first anchor is generation 1, every re-initialization bumps
     * the generation and (unless a checkpoint id is supplied) mints a fresh restore checkpoint.
     */
    public synchronized Anchor initialize(
            String deploymentId, String checkpointIdOrNull, String legacyCutoffUtcOrNull)
            throws IOException {
        Objects.requireNonNull(deploymentId, "deploymentId");
        long generation = 1L;
        Optional<Anchor> existing = read();
        if (existing.isPresent()) {
            generation = existing.get().anchorGeneration() + 1L;
        }
        String checkpoint = checkpointIdOrNull == null || checkpointIdOrNull.isBlank()
                ? UUID.randomUUID().toString()
                : checkpointIdOrNull;
        String now = Instant.now().toString();
        String sha = computeAnchorSha256(deploymentId, generation, checkpoint, now, legacyCutoffUtcOrNull);
        Anchor anchor = new Anchor(deploymentId, generation, checkpoint, now, legacyCutoffUtcOrNull, sha);
        writeAtomically(anchor);
        return anchor;
    }

    private void writeAtomically(Anchor anchor) throws IOException {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("deployment_id", anchor.deploymentId());
        map.put("anchor_generation", anchor.anchorGeneration());
        map.put("restore_checkpoint_id", anchor.restoreCheckpointId());
        map.put("initialized_at_utc", anchor.initializedAtUtc());
        map.put("legacy_cutoff_utc", anchor.legacyCutoffUtcOrNull());
        map.put("anchor_sha256", anchor.anchorSha256());
        String json = CanonicalJson.encode(map);
        Path parent = anchorFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = anchorFile.resolveSibling(anchorFile.getFileName() + ".tmp");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel = FileChannel.open(
                temp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            channel.write(java.nio.ByteBuffer.wrap(bytes));
            channel.force(true);
        }
        try {
            Files.move(temp, anchorFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            Files.move(temp, anchorFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] ab = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        if (ab.length != bb.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < ab.length; i++) {
            diff |= ab[i] ^ bb[i];
        }
        return diff == 0;
    }

    // -------------------------------------------------------------------------------------------------
    // Minimal flat-JSON-object parser (string/long/null values), shared by the ledger store.
    // -------------------------------------------------------------------------------------------------

    static Map<String, Object> parseFlatJsonObject(String json) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        if (json == null) {
            throw new IOException("null json");
        }
        Cursor cursor = new Cursor(json);
        cursor.skipWhitespace();
        cursor.expect('{');
        cursor.skipWhitespace();
        if (cursor.consumeIf('}')) {
            return out;
        }
        while (true) {
            cursor.skipWhitespace();
            String key = cursor.readString();
            cursor.skipWhitespace();
            cursor.expect(':');
            cursor.skipWhitespace();
            Object value = cursor.readScalar();
            out.put(key, value);
            cursor.skipWhitespace();
            if (cursor.consumeIf(',')) {
                continue;
            }
            cursor.expect('}');
            return out;
        }
    }

    static String stringField(Map<String, Object> fields, String key) {
        Object value = fields.get(key);
        return value instanceof String s ? s : null;
    }

    static Long longField(Map<String, Object> fields, String key) {
        Object value = fields.get(key);
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static final class Cursor {
        private final String text;
        private int pos;

        Cursor(String text) {
            this.text = text;
        }

        void skipWhitespace() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        boolean consumeIf(char c) {
            if (pos < text.length() && text.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        void expect(char c) throws IOException {
            if (!consumeIf(c)) {
                throw new IOException("expected '" + c + "' at " + pos);
            }
        }

        String readString() throws IOException {
            if (pos >= text.length() || text.charAt(pos) != '"') {
                throw new IOException("expected string at " + pos);
            }
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= text.length()) {
                        break;
                    }
                    char next = text.charAt(pos++);
                    switch (next) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            if (pos + 4 > text.length()) {
                                throw new IOException("truncated \\u escape");
                            }
                            sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> sb.append(next);
                    }
                    continue;
                }
                sb.append(c);
            }
            throw new IOException("unterminated string");
        }

        Object readScalar() throws IOException {
            if (pos >= text.length()) {
                throw new IOException("unexpected end of json");
            }
            char c = text.charAt(pos);
            if (c == '"') {
                return readString();
            }
            if (text.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            if (text.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (text.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            int start = pos;
            if (c == '-') {
                pos++;
            }
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            if (pos == start || (pos == start + 1 && text.charAt(start) == '-')) {
                throw new IOException("invalid scalar at " + start);
            }
            try {
                return Long.parseLong(text.substring(start, pos));
            } catch (NumberFormatException ex) {
                throw new IOException("invalid number at " + start, ex);
            }
        }
    }
}
