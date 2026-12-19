package dev.fugu.discord.hub.link;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * First-link evidence over DiscordSRV's append-only link history ({@code
 * plugins/DiscordSRV/accounts.aof}).
 *
 * <p>Line formats mirror DiscordSRV 1.30.5 {@code AppendOnlyFileAccountLinkManager}: a link line
 * is {@code <discordId> <uuid>} and an unlink (modification) line starts with {@code -}. {@code
 * AccountLinkedEvent} fires before the new link line is appended, so at event time a genuinely
 * first link still has zero link rows and zero unlink rows for the target. The pairs counted here
 * are taken from a snapshot captured on the DiscordSRV event thread; the grant stage later
 * re-reads the file and requires the exact event pair to have been appended exactly once.
 *
 * <p><b>Completeness gate.</b> Zero rows alone never prove a first link. {@link
 * Verdict#FIRST_LINK_CANDIDATE} is produced only when a completeness context is proven: the
 * backend is the append-only file manager, the DiscordSRV version is a supported one, and a
 * baseline (size/line count/SHA-256 prefix) recorded at attach time still matches a prefix of the
 * current file (monotonic, append-only growth with no replacement, deletion, or loss). Missing or
 * unreadable files (including JSON/JDBC backends, which produce no {@code accounts.aof}),
 * oversized files, malformed lines, unestablished baselines, and baseline mismatches all yield
 * {@link Verdict#UNKNOWN} (fail-closed: manual operation). Player join history ({@code
 * hasPlayedBefore}) is never consulted.
 */
public final class DiscordSrvLinkHistory {

    /** DiscordSRV versions whose AOF ordering/format this evidence check is proven against. */
    public static final java.util.Set<String> SUPPORTED_VERSIONS = java.util.Set.of("1.30.5");

    /** Hard cap on AOF size considered; anything larger is UNKNOWN (fail-closed). */
    public static final long MAX_AOF_BYTES = 16L * 1024L * 1024L;

    public enum Verdict {
        /** Zero target rows with proven completeness: a first-link candidate only. */
        FIRST_LINK_CANDIDATE,
        /** The file already contains a link or unlink row for the target. */
        ALREADY_LINKED_HISTORY,
        /** Evidence missing, unproven, unreadable, oversized, or malformed. */
        UNKNOWN
    }

    /**
     * @param completenessProven backend+version+baseline all verified for this result
     * @param malformed at least one line matched neither DiscordSRV line pattern
     * @param pairLinkRows link rows matching both the target UUID and the expected Discord id
     * @param pairUnlinkRows unlink rows matching both the target UUID and the expected Discord id
     */
    public record Result(
            Verdict verdict,
            int linkRows,
            int unlinkRows,
            int pairLinkRows,
            int pairUnlinkRows,
            boolean malformed,
            boolean completenessProven) {

        public static Result unknown() {
            return new Result(Verdict.UNKNOWN, 0, 0, 0, 0, false, false);
        }

        public boolean isFirstLinkCandidate() {
            return verdict == Verdict.FIRST_LINK_CANDIDATE && completenessProven;
        }
    }

    /** Pure line parsing outcome (no completeness claim). */
    public record Parsed(int linkRows, int unlinkRows, int pairLinkRows, int pairUnlinkRows, boolean malformed) {}

    /** Durable attach-time baseline of the AOF, stored independently of the auto-add state. */
    public record Baseline(
            String backend, String version, long sizeBytes, long lineCount, String sha256Hex) {

        public boolean matchesVersionAndBackend(String backendName, String versionText) {
            return backend.equals(backendName)
                    && version.equals(versionText)
                    && SUPPORTED_VERSIONS.contains(versionText);
        }
    }

    /**
     * Completeness evidence supplied by the production adapter: backend manager simple name,
     * DiscordSRV version, and the attach-time baseline (empty when never established/rejected).
     */
    public record CompletenessContext(
            String backendName, String version, Optional<Baseline> baseline) {

        public boolean proven() {
            return backendName != null
                    && "AppendOnlyFileAccountLinkManager".equals(backendName)
                    && version != null
                    && SUPPORTED_VERSIONS.contains(version.strip())
                    && baseline != null
                    && baseline.isPresent()
                    && baseline.get().matchesVersionAndBackend(backendName, version.strip());
        }
    }

    // Mirrors DiscordSRV 1.30.5 AppendOnlyFileAccountLinkManager.LINK_PATTERN.
    private static final Pattern LINK_PATTERN =
            Pattern.compile(
                    "^(?<discord>\\d+) (?<uuid>[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}).*");
    // Mirrors DiscordSRV 1.30.5 AppendOnlyFileAccountLinkManager.MODIFICATION_PATTERN.
    private static final Pattern UNLINK_PATTERN =
            Pattern.compile(
                    "^-(?>(?>(?<discord>\\d{17,}+)|(?<uuid>[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})) ?){1,2}.*");

    private static final String BASELINE_KEY_BACKEND = "backend";
    private static final String BASELINE_KEY_VERSION = "version";
    private static final String BASELINE_KEY_SIZE = "size-bytes";
    private static final String BASELINE_KEY_LINES = "line-count";
    private static final String BASELINE_KEY_SHA = "sha256";

    private DiscordSrvLinkHistory() {}

    /** Pure parsing: counts target rows and exact (discord, uuid) pair rows. */
    public static Parsed parseLines(List<String> lines, UUID targetUuid, String expectedDiscordId) {
        if (lines == null || targetUuid == null) {
            return new Parsed(0, 0, 0, 0, true);
        }
        String target = targetUuid.toString();
        String expectedDiscord = expectedDiscordId == null ? "" : expectedDiscordId.strip();
        int linkRows = 0;
        int unlinkRows = 0;
        int pairLinkRows = 0;
        int pairUnlinkRows = 0;
        for (String raw : lines) {
            if (raw == null) {
                return new Parsed(linkRows, unlinkRows, pairLinkRows, pairUnlinkRows, true);
            }
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isEmpty()) {
                return new Parsed(linkRows, unlinkRows, pairLinkRows, pairUnlinkRows, true);
            }
            Matcher linkMatcher = LINK_PATTERN.matcher(line);
            if (linkMatcher.matches()) {
                if (target.equals(linkMatcher.group("uuid"))) {
                    linkRows++;
                    if (expectedDiscord.equals(linkMatcher.group("discord"))) {
                        pairLinkRows++;
                    }
                }
                continue;
            }
            Matcher unlinkMatcher = UNLINK_PATTERN.matcher(line);
            if (unlinkMatcher.matches()) {
                String uuidGroup = unlinkMatcher.group("uuid");
                String discordGroup = unlinkMatcher.group("discord");
                if (target.equals(uuidGroup)) {
                    unlinkRows++;
                    if (expectedDiscord.equals(discordGroup)) {
                        pairUnlinkRows++;
                    }
                } else if (uuidGroup == null && expectedDiscord.equals(discordGroup)) {
                    // Discord-id-only unlink row (-<discordId>): attributable to the pair
                    // identified by the expected Discord id.
                    unlinkRows++;
                    pairUnlinkRows++;
                }
                continue;
            }
            return new Parsed(linkRows, unlinkRows, pairLinkRows, pairUnlinkRows, true);
        }
        return new Parsed(linkRows, unlinkRows, pairLinkRows, pairUnlinkRows, false);
    }

    /**
     * Evaluates the AOF at call time. Without a proven completeness context every outcome is
     * {@link Verdict#UNKNOWN}, including a clean zero-row file.
     */
    public static Result evaluate(Path aofFile, UUID targetUuid, String discordId, CompletenessContext context) {
        if (aofFile == null || targetUuid == null || context == null || !context.proven()) {
            return Result.unknown();
        }
        Optional<byte[]> bytes = readBounded(aofFile);
        Optional<Baseline> baseline = context.baseline();
        if (bytes.isEmpty() || baseline.isEmpty()) {
            return Result.unknown();
        }
        List<String> lines = splitLines(bytes.get());
        if (!prefixMatches(bytes.get(), baseline.get()) || lines.size() < baseline.get().lineCount()) {
            return Result.unknown();
        }
        Parsed parsed = parseLines(lines, targetUuid, discordId);
        if (parsed.malformed()) {
            return new Result(
                    Verdict.UNKNOWN,
                    parsed.linkRows(),
                    parsed.unlinkRows(),
                    parsed.pairLinkRows(),
                    parsed.pairUnlinkRows(),
                    true,
                    true);
        }
        Verdict verdict =
                parsed.linkRows() == 0 && parsed.unlinkRows() == 0
                        ? Verdict.FIRST_LINK_CANDIDATE
                        : Verdict.ALREADY_LINKED_HISTORY;
        return new Result(
                verdict,
                parsed.linkRows(),
                parsed.unlinkRows(),
                parsed.pairLinkRows(),
                parsed.pairUnlinkRows(),
                false,
                true);
    }

    /** Line-only evaluation without completeness: zero rows can never be a proven first link. */
    public static Result evaluateLines(List<String> lines, UUID targetUuid, String discordId) {
        Parsed parsed = parseLines(lines, targetUuid, discordId);
        if (parsed.malformed()) {
            return new Result(
                    Verdict.UNKNOWN,
                    parsed.linkRows(),
                    parsed.unlinkRows(),
                    parsed.pairLinkRows(),
                    parsed.pairUnlinkRows(),
                    true,
                    false);
        }
        if (parsed.linkRows() > 0 || parsed.unlinkRows() > 0) {
            return new Result(
                    Verdict.ALREADY_LINKED_HISTORY,
                    parsed.linkRows(),
                    parsed.unlinkRows(),
                    parsed.pairLinkRows(),
                    parsed.pairUnlinkRows(),
                    false,
                    false);
        }
        // Clean but unproven: without backend/version/baseline evidence this stays UNKNOWN.
        return Result.unknown();
    }

    /**
     * Records the attach-time baseline exactly once. The baseline is pair-managed with an
     * independent establishment mark holding its fingerprint: if either file exists without the
     * other (or the fingerprint mismatches), establishment is refused forever (fail-closed), so
     * deleting or replacing the baseline can never silently re-base onto a replaced AOF.
     *
     * @return true when a valid paired baseline exists afterwards
     */
    public static boolean establishBaseline(
            Path baselineFile, Path aofFile, String backendName, String version) {
        if (baselineFile == null || aofFile == null || backendName == null || version == null) {
            return false;
        }
        Path markFile = establishedMarkPathFor(baselineFile);
        if (Files.exists(baselineFile) || Files.exists(markFile)) {
            Optional<Baseline> loaded = loadBaseline(baselineFile);
            return loaded.isPresent()
                    && loaded.get().matchesVersionAndBackend(backendName, version.strip());
        }
        if (!"AppendOnlyFileAccountLinkManager".equals(backendName)
                || !SUPPORTED_VERSIONS.contains(version.strip())) {
            return false;
        }
        Optional<byte[]> bytes = readBounded(aofFile);
        if (bytes.isEmpty()) {
            return false;
        }
        Baseline baseline =
                new Baseline(
                        backendName,
                        version.strip(),
                        bytes.get().length,
                        splitLines(bytes.get()).size(),
                        sha256Hex(bytes.get(), bytes.get().length));
        if (!writeBaseline(baselineFile, baseline)) {
            return false;
        }
        if (!writeTextAtomic(markFile, fingerprintOf(baseline) + "\n")) {
            return false;
        }
        return loadBaseline(baselineFile).isPresent();
    }

    /** Sibling mark file proving a baseline was established (and with which fingerprint). */
    static Path establishedMarkPathFor(Path baselineFile) {
        return baselineFile.resolveSibling(baselineFile.getFileName() + ".established");
    }

    private static String fingerprintOf(Baseline baseline) {
        String canonical =
                baseline.backend()
                        + "\n"
                        + baseline.version()
                        + "\n"
                        + baseline.sizeBytes()
                        + "\n"
                        + baseline.lineCount()
                        + "\n"
                        + baseline.sha256Hex();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | LinkageError ex) {
            return "";
        }
    }

    /**
     * Reads the durable baseline only when its establishment mark is present and its fingerprint
     * matches; absent/corrupt/partial/unpaired files are empty (unproven).
     */
    public static Optional<Baseline> loadBaseline(Path baselineFile) {
        if (baselineFile == null) {
            return Optional.empty();
        }
        Optional<Baseline> contents = parseBaselineContents(baselineFile);
        if (contents.isEmpty()) {
            return Optional.empty();
        }
        Path markFile = establishedMarkPathFor(baselineFile);
        try {
            if (!Files.isRegularFile(markFile)) {
                return Optional.empty();
            }
            String mark = Files.readString(markFile, StandardCharsets.UTF_8).strip();
            return mark.equals(fingerprintOf(contents.get())) ? contents : Optional.empty();
        } catch (IOException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static Optional<Baseline> parseBaselineContents(Path baselineFile) {
        if (baselineFile == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(baselineFile)) {
                return Optional.empty();
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(baselineFile.toFile());
            String backend = yaml.getString(BASELINE_KEY_BACKEND);
            String version = yaml.getString(BASELINE_KEY_VERSION);
            String sha = yaml.getString(BASELINE_KEY_SHA);
            if (backend == null || version == null || sha == null || sha.isBlank()) {
                return Optional.empty();
            }
            // SnakeYAML materializes small plain integers as Integer (not Long), so accept any
            // integral Number here instead of Bukkit's exact-type isLong check. Strings and
            // floating point values remain corrupt.
            Object sizeValue = yaml.get(BASELINE_KEY_SIZE);
            Object linesValue = yaml.get(BASELINE_KEY_LINES);
            if (!isIntegralNumber(sizeValue) || !isIntegralNumber(linesValue)) {
                return Optional.empty();
            }
            long size = ((Number) sizeValue).longValue();
            long lines = ((Number) linesValue).longValue();
            if (size < 0 || lines < 0) {
                return Optional.empty();
            }
            return Optional.of(new Baseline(backend, version, size, lines, sha.strip()));
        } catch (IOException | InvalidConfigurationException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static boolean writeBaseline(Path baselineFile, Baseline baseline) {
        try {
            Path dir = baselineFile.toAbsolutePath().getParent();
            if (dir == null) {
                return false;
            }
            Files.createDirectories(dir);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set(BASELINE_KEY_BACKEND, baseline.backend());
            yaml.set(BASELINE_KEY_VERSION, baseline.version());
            yaml.set(BASELINE_KEY_SIZE, baseline.sizeBytes());
            yaml.set(BASELINE_KEY_LINES, baseline.lineCount());
            yaml.set(BASELINE_KEY_SHA, baseline.sha256Hex());
            Path tmp = Files.createTempFile(dir, baselineFile.getFileName() + ".", ".tmp");
            try {
                yaml.save(tmp.toFile());
                try {
                    Files.move(
                            tmp,
                            baselineFile,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, baselineFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return parseBaselineContents(baselineFile)
                    .map(loaded -> loaded.equals(baseline))
                    .orElse(false);
        } catch (IOException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isIntegralNumber(Object value) {
        return value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long;
    }

    private static boolean writeTextAtomic(Path file, String content) {
        try {
            Path dir = file.toAbsolutePath().getParent();
            if (dir == null) {
                return false;
            }
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, file.getFileName() + ".", ".tmp");
            try {
                Files.writeString(tmp, content, StandardCharsets.UTF_8);
                try {
                    Files.move(
                            tmp,
                            file,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return Files.isRegularFile(file)
                    && Files.readString(file, StandardCharsets.UTF_8).strip().equals(content.strip());
        } catch (IOException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean prefixMatches(byte[] bytes, Baseline baseline) {
        long baselineSize = baseline.sizeBytes();
        if (baselineSize < 0 || baselineSize > bytes.length) {
            return false;
        }
        return sha256Hex(bytes, baselineSize).equals(baseline.sha256Hex());
    }

    private static Optional<byte[]> readBounded(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            long size = Files.size(file);
            if (size > MAX_AOF_BYTES) {
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(file));
        } catch (IOException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static List<String> splitLines(byte[] bytes) {
        String content = new String(bytes, StandardCharsets.UTF_8);
        if (content.isEmpty()) {
            return List.of();
        }
        String normalized = content.endsWith("\n") ? content.substring(0, content.length() - 1) : content;
        return List.of(normalized.split("\n", -1));
    }

    private static String sha256Hex(byte[] bytes, long length) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long bounded = Math.max(0L, Math.min(length, (long) bytes.length));
            digest.update(bytes, 0, (int) bounded);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | RuntimeException | LinkageError ex) {
            return "";
        }
    }
}
