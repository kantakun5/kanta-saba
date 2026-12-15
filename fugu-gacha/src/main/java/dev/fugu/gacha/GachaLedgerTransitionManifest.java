package dev.fugu.gacha;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downgrade/re-upgrade transition manifest (design contract 1.1/1.3). The current manifest ({@code
 * ledger-transition-manifest.json}) is the only file startup may act on; the waiting generation
 * ({@code ledger-transition-manifest.pending.json}) records uncommitted export evidence and must
 * never be treated as an activation signal.
 */
public final class GachaLedgerTransitionManifest {
    public static final String CURRENT_FILE_NAME = "ledger-transition-manifest.json";
    public static final String WAITING_FILE_NAME = "ledger-transition-manifest.pending.json";
    public static final String LOCK_FILE_NAME = ".ledger-transition.lock";

    public static final String STATUS_EXPORTED_FOR_DOWNGRADE = "EXPORTED_FOR_DOWNGRADE";
    public static final String STATUS_MIGRATION_COMMITTED_PENDING_RENAME =
            "MIGRATION_COMMITTED_PENDING_RENAME";
    public static final String STATUS_ACTIVE_SQLITE = "ACTIVE_SQLITE";
    public static final String STATUS_EXPORT_PENDING = "EXPORT_PENDING";

    /** NTP rollback tolerance: 5 minutes. */
    public static final long HIGH_WATER_TOLERANCE_MS = 300_000L;

    public static final List<String> LEGACY_YAML_FILES =
            List.of(
                    "pity.yml",
                    "pending-prizes.yml",
                    "sessions.yml",
                    "chest-claims.yml",
                    "ticket-shop.yml",
                    "gokujo-wins.yml",
                    "casino-wagers.yml");

    private static final Pattern STATUS_PATTERN = Pattern.compile("\"status\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern EPOCH_PATTERN =
            Pattern.compile("\"transition_epoch\"\\s*:\\s*(-?\\d+)");
    private static final Pattern HIGH_WATER_PATTERN =
            Pattern.compile("\"high_water_mark_ms\"\\s*:\\s*(-?\\d+)");
    private static final Pattern SHA_ENTRY_PATTERN =
            Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([0-9a-fA-F]{64})\"");

    private GachaLedgerTransitionManifest() {}

    public static final class ManifestException extends IllegalStateException {
        public ManifestException(String message) {
            super(message);
        }

        public ManifestException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public enum ReupgradeCase {
        CASE_1A_INACTIVE_ROLLBACK,
        CASE_1B_AFTER_OLD_RAN,
        NOT_ELIGIBLE
    }

    public record ReupgradeVerdict(ReupgradeCase caseKind, boolean eligible, String reason) {
        public boolean isCase1A() {
            return caseKind == ReupgradeCase.CASE_1A_INACTIVE_ROLLBACK;
        }

        public boolean isCase1B() {
            return caseKind == ReupgradeCase.CASE_1B_AFTER_OLD_RAN;
        }
    }

    public record Manifest(
            String status,
            long transitionEpoch,
            long highWaterMarkMs,
            Map<String, String> exportedYamlSha256,
            Map<String, String> inputYamlSha256) {
        public Manifest {
            status = status == null || status.isBlank() ? "" : status.trim();
            exportedYamlSha256 =
                    exportedYamlSha256 == null
                            ? Map.of()
                            : Map.copyOf(new LinkedHashMap<>(exportedYamlSha256));
            inputYamlSha256 =
                    inputYamlSha256 == null
                            ? Map.of()
                            : Map.copyOf(new LinkedHashMap<>(inputYamlSha256));
        }

        public boolean isExportedForDowngrade() {
            return STATUS_EXPORTED_FOR_DOWNGRADE.equals(status);
        }

        public boolean isMigrationCommittedPendingRename() {
            return STATUS_MIGRATION_COMMITTED_PENDING_RENAME.equals(status);
        }

        public Manifest withStatus(String newStatus, long newHighWaterMarkMs) {
            return new Manifest(
                    newStatus, transitionEpoch, newHighWaterMarkMs, exportedYamlSha256,
                    inputYamlSha256);
        }
    }

    /** Exclusive lock handle for {@code .ledger-transition.lock}; close releases it. */
    public static final class TransitionLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;
        private boolean closed;

        private TransitionLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (lock != null && lock.isValid()) {
                    lock.release();
                }
            } catch (IOException ignored) {
                // best effort
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    public static Path currentManifestPath(Path pluginDir) {
        return Objects.requireNonNull(pluginDir, "pluginDir").resolve(CURRENT_FILE_NAME);
    }

    public static Path waitingManifestPath(Path pluginDir) {
        return Objects.requireNonNull(pluginDir, "pluginDir").resolve(WAITING_FILE_NAME);
    }

    public static Path lockPath(Path pluginDir) {
        return Objects.requireNonNull(pluginDir, "pluginDir").resolve(LOCK_FILE_NAME);
    }

    public static TransitionLock acquireLock(Path pluginDir) {
        Objects.requireNonNull(pluginDir, "pluginDir");
        try {
            Files.createDirectories(pluginDir);
            FileChannel channel =
                    FileChannel.open(
                            lockPath(pluginDir),
                            StandardOpenOption.CREATE,
                            StandardOpenOption.WRITE);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // best effort
                }
                throw new ManifestException("ledger transition lock is already held");
            }
            return new TransitionLock(channel, lock);
        } catch (IOException ex) {
            throw new ManifestException("ledger transition lock acquisition failed", ex);
        }
    }

    public static Optional<Manifest> loadCurrent(Path pluginDir) {
        Path path = currentManifestPath(pluginDir);
        return Files.isRegularFile(path) ? Optional.of(load(path)) : Optional.empty();
    }

    public static Optional<Manifest> loadWaiting(Path pluginDir) {
        Path path = waitingManifestPath(pluginDir);
        return Files.isRegularFile(path) ? Optional.of(load(path)) : Optional.empty();
    }

    public static Manifest load(Path manifestFile) {
        try {
            String json = Files.readString(manifestFile, StandardCharsets.UTF_8);
            return parse(json);
        } catch (IOException ex) {
            throw new ManifestException("manifest read failed: " + manifestFile, ex);
        }
    }

    public static Manifest parse(String json) {
        if (json == null || json.isBlank()) {
            throw new ManifestException("empty ledger transition manifest");
        }
        String status = group(STATUS_PATTERN, json, "status");
        long epoch = parseLong(group(EPOCH_PATTERN, json, "transition_epoch"), "transition_epoch");
        long highWater =
                parseLong(group(HIGH_WATER_PATTERN, json, "high_water_mark_ms"), "high_water_mark_ms");
        Map<String, String> exported = extractShaMap(json, "exported_yaml_sha256");
        Map<String, String> input = extractShaMap(json, "input_yaml_sha256");
        return new Manifest(status, epoch, highWater, exported, input);
    }

    public static void writeCurrent(Path pluginDir, Manifest manifest) {
        writeAtomic(currentManifestPath(pluginDir), manifest);
    }

    public static void writeWaiting(Path pluginDir, Manifest manifest) {
        writeAtomic(waitingManifestPath(pluginDir), manifest);
    }

    public static void writeAtomic(Path target, Manifest manifest) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(manifest, "manifest");
        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp =
                    target.resolveSibling(target.getFileName() + ".tmp-" + System.nanoTime());
            Files.writeString(temp, toJson(manifest), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            throw new ManifestException("manifest write failed: " + target, ex);
        }
    }

    public static String toJson(Manifest manifest) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        appendStringField(sb, "status", manifest.status(), true);
        sb.append(",\"transition_epoch\":").append(manifest.transitionEpoch());
        sb.append(",\"high_water_mark_ms\":").append(manifest.highWaterMarkMs());
        sb.append(",\"exported_yaml_sha256\":");
        appendShaMap(sb, manifest.exportedYamlSha256());
        sb.append(",\"input_yaml_sha256\":");
        appendShaMap(sb, manifest.inputYamlSha256());
        sb.append('}');
        return sb.toString();
    }

    /** True when {@code now + 5min < manifest.high_water_mark_ms} (clock rollback anomaly). */
    public static boolean isHighWaterMarkRegressed(Manifest manifest, long nowMs) {
        Objects.requireNonNull(manifest, "manifest");
        return nowMs + HIGH_WATER_TOLERANCE_MS < manifest.highWaterMarkMs();
    }

    public static void validateHighWaterMark(Manifest manifest, long nowMs) {
        if (isHighWaterMarkRegressed(manifest, nowMs)) {
            throw new ManifestException(
                    "ledger transition high-water mark is in the future beyond tolerance: "
                            + manifest.highWaterMarkMs()
                            + " now="
                            + nowMs);
        }
    }

    /**
     * Classifies a re-upgrade from current YAML state. Case 1A requires every current file SHA to
     * equal the exported SHA; Case 1B requires at least one difference (old version ran) — both
     * require every existing file to pass priority rule 1.
     */
    public static ReupgradeVerdict classifyReupgrade(
            Manifest manifest,
            Map<String, String> currentYamlSha256,
            Predicate<String> priority1PassesForFile) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(currentYamlSha256, "currentYamlSha256");
        Objects.requireNonNull(priority1PassesForFile, "priority1PassesForFile");
        if (!manifest.isExportedForDowngrade()) {
            return new ReupgradeVerdict(
                    ReupgradeCase.NOT_ELIGIBLE, false, "manifest status is not EXPORTED_FOR_DOWNGRADE");
        }
        if (manifest.transitionEpoch() < 1L) {
            return new ReupgradeVerdict(ReupgradeCase.NOT_ELIGIBLE, false, "transition_epoch < 1");
        }
        boolean anyDifferent = false;
        boolean anyPresent = false;
        for (String file : LEGACY_YAML_FILES) {
            String current = currentYamlSha256.get(file);
            if (current == null) {
                continue;
            }
            anyPresent = true;
            if (!priority1PassesForFile.test(file)) {
                return new ReupgradeVerdict(
                        ReupgradeCase.NOT_ELIGIBLE, false, "priority rule 1 failed for " + file);
            }
            String exported = manifest.exportedYamlSha256().get(file);
            if (exported == null || !exported.equalsIgnoreCase(current.trim())) {
                anyDifferent = true;
            }
        }
        if (!anyPresent && !manifest.exportedYamlSha256().isEmpty()) {
            return new ReupgradeVerdict(
                    ReupgradeCase.NOT_ELIGIBLE, false, "exported YAML files are missing");
        }
        if (anyDifferent) {
            return new ReupgradeVerdict(ReupgradeCase.CASE_1B_AFTER_OLD_RAN, true, "case 1B");
        }
        return new ReupgradeVerdict(ReupgradeCase.CASE_1A_INACTIVE_ROLLBACK, true, "case 1A");
    }

    public static Map<String, String> sha256OfYamlFiles(Path pluginDir, List<String> fileNames) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String name : fileNames) {
            Path file = pluginDir.resolve(name);
            if (Files.isRegularFile(file)) {
                out.put(name, sha256Hex(file));
            }
        }
        return out;
    }

    public static Map<String, String> sha256OfLegacyYamlFiles(Path pluginDir) {
        return sha256OfYamlFiles(pluginDir, LEGACY_YAML_FILES);
    }

    public static List<Path> existingLegacyYamlPaths(Path pluginDir) {
        List<Path> out = new ArrayList<>();
        for (String name : LEGACY_YAML_FILES) {
            Path file = pluginDir.resolve(name);
            if (Files.isRegularFile(file)) {
                out.add(file);
            }
        }
        return out;
    }

    public static String sha256Hex(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(Files.readAllBytes(file));
            return HexFormat.of().formatHex(hash);
        } catch (IOException ex) {
            throw new ManifestException("sha256 read failed: " + file, ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new ManifestException("SHA-256 unavailable", ex);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes == null ? new byte[0] : bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new ManifestException("SHA-256 unavailable", ex);
        }
    }

    // ---- JSON helpers ----

    private static String group(Pattern pattern, String json, String field) {
        Matcher m = pattern.matcher(json);
        if (!m.find()) {
            throw new ManifestException("manifest missing field: " + field);
        }
        return m.group(1);
    }

    private static long parseLong(String raw, String field) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new ManifestException("manifest invalid numeric field: " + field, ex);
        }
    }

    private static Map<String, String> extractShaMap(String json, String key) {
        int keyIndex = json.indexOf('"' + key + '"');
        if (keyIndex < 0) {
            return Map.of();
        }
        int open = json.indexOf('{', keyIndex);
        if (open < 0) {
            return Map.of();
        }
        int depth = 0;
        int end = -1;
        for (int i = open; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        if (end < 0) {
            throw new ManifestException("manifest malformed sha map: " + key);
        }
        String body = json.substring(open + 1, end);
        Map<String, String> out = new LinkedHashMap<>();
        Matcher m = SHA_ENTRY_PATTERN.matcher(body);
        while (m.find()) {
            out.put(m.group(1), m.group(2).toLowerCase(java.util.Locale.ROOT));
        }
        return out;
    }

    private static void appendStringField(StringBuilder sb, String key, String value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':');
        appendJsonString(sb, value == null ? "" : value);
    }

    private static void appendShaMap(StringBuilder sb, Map<String, String> map) {
        sb.append('{');
        boolean first = true;
        List<String> keys = new ArrayList<>(map.keySet());
        java.util.Collections.sort(keys);
        for (String key : keys) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            appendJsonString(sb, key);
            sb.append(':');
            appendJsonString(sb, map.get(key));
        }
        sb.append('}');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        String safe = value == null ? "" : value;
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
