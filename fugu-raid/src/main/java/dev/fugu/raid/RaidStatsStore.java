package dev.fugu.raid;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardOpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Crash-safe atomic YAML persistence for player lifetime raid stats, best records, rankings, and
 * tier entry cooldowns ({@code plugins/FuguRaid/raid-stats.yml}).
 *
 * <p>B-230 §3.3 / B-271 (CB210) load classification: {@link LoadStatus#EMPTY_NORMAL} only for a
 * file that does not exist yet (certain first run) or the canonical empty document
 * ({@code version: 1} + empty {@code players} section), {@link LoadStatus#OK},
 * {@link LoadStatus#PARTIAL_REJECTED} (valid rows kept; the original file is verified-copy
 * preserved to a {@code .corrupt-*} sibling first, and only then may a later save replace it),
 * {@link LoadStatus#ALL_REJECTED_DEGRADED} and {@link LoadStatus#UNREADABLE_DEGRADED} (original
 * file left untouched, {@link #isDegraded()} stays true so saves and in-memory recording are
 * refused). An existing zero-byte/blank file, or a non-empty file without the {@code players}
 * section, is degraded rather than a normal empty store.
 *
 * <p>B-271 §8.4 (revised): the public {@code record*} methods keep their HEAD ({@code eafb3052})
 * {@code void} signatures for compatibility and delegate to the result-bearing internal
 * {@code tryRecord*} boundaries, which return whether the mutation is durably saved. Approved
 * callers use the {@code try*} paths. A save that fails before the atomic replace rolls the
 * in-memory mutation back; a read-back failure after the replace keeps it under the write hold
 * as unconfirmed (disk and memory are never silently diverged by a rollback) and latches
 * {@link #isWriteHeld()} (part of {@link #isDegraded()}), so new ledger-dependent operations and
 * success notifications stop in this instance; the mutation is never re-recorded automatically.
 * {@link #loadGeneration()} increments on every {@link #load()} so callers can detect a generation
 * change across an asynchronous boundary. ({@link #clearCooldowns(UUID)} was already
 * {@code boolean} at HEAD and stays so.)
 */
public final class RaidStatsStore {
    public static final class PlayerStats {
        private final UUID playerId;
        private String lastName = "";
        private int runsStarted;
        private int extractions;
        private int deaths;
        private int timeouts;
        private int bossKills;
        private long totalLootCoins;
        private long bestRunCoins;
        private int fastestClearSecT1;
        private int fastestClearSecT2;
        private int fastestClearSecT3;
        private int fastestClearSecT4;
        private long cooldownUntilEpochMsT1;
        private long cooldownUntilEpochMsT2;
        private long cooldownUntilEpochMsT3;
        private long cooldownUntilEpochMsT4;

        public PlayerStats(UUID playerId) {
            this.playerId = Objects.requireNonNull(playerId, "playerId");
        }

        public UUID playerId() { return playerId; }
        public String lastName() { return lastName; }
        public int runsStarted() { return runsStarted; }
        public int extractions() { return extractions; }
        public int deaths() { return deaths; }
        public int timeouts() { return timeouts; }
        public int bossKills() { return bossKills; }
        public long totalLootCoins() { return totalLootCoins; }
        public long bestRunCoins() { return bestRunCoins; }
        public int fastestClearSec(RaidTier tier) {
            if (tier == null) return 0;
            return switch (tier) {
                case TIER_1 -> fastestClearSecT1;
                case TIER_2 -> fastestClearSecT2;
                case TIER_3 -> fastestClearSecT3;
                case TIER_4 -> fastestClearSecT4;
            };
        }
        public long cooldownUntilEpochMs(RaidTier tier) {
            if (tier == null) return 0L;
            return switch (tier) {
                case TIER_1 -> cooldownUntilEpochMsT1;
                case TIER_2 -> cooldownUntilEpochMsT2;
                case TIER_3 -> cooldownUntilEpochMsT3;
                case TIER_4 -> cooldownUntilEpochMsT4;
            };
        }
        public RaidRank rank() {
            return RaidRank.evaluate(extractions, bossKills, totalLootCoins);
        }

        private PlayerStats copy() {
            PlayerStats c = new PlayerStats(playerId);
            c.lastName = this.lastName;
            c.runsStarted = this.runsStarted;
            c.extractions = this.extractions;
            c.deaths = this.deaths;
            c.timeouts = this.timeouts;
            c.bossKills = this.bossKills;
            c.totalLootCoins = this.totalLootCoins;
            c.bestRunCoins = this.bestRunCoins;
            c.fastestClearSecT1 = this.fastestClearSecT1;
            c.fastestClearSecT2 = this.fastestClearSecT2;
            c.fastestClearSecT3 = this.fastestClearSecT3;
            c.fastestClearSecT4 = this.fastestClearSecT4;
            c.cooldownUntilEpochMsT1 = this.cooldownUntilEpochMsT1;
            c.cooldownUntilEpochMsT2 = this.cooldownUntilEpochMsT2;
            c.cooldownUntilEpochMsT3 = this.cooldownUntilEpochMsT3;
            c.cooldownUntilEpochMsT4 = this.cooldownUntilEpochMsT4;
            return c;
        }
    }

    public record RankingEntry(UUID playerId, String name, long score, RaidRank rank) {}

    /** B-230 load outcome classification; see class javadoc. */
    public enum LoadStatus {
        EMPTY_NORMAL,
        OK,
        PARTIAL_REJECTED,
        ALL_REJECTED_DEGRADED,
        UNREADABLE_DEGRADED
    }

    /** Summary of the most recent {@link #load()} call. */
    public record LoadReport(
            LoadStatus status, int acceptedCount, int rejectedCount, Path quarantinedPathOrNull) {
        public LoadReport {
            Objects.requireNonNull(status, "status");
        }

        public boolean degraded() {
            return status == LoadStatus.ALL_REJECTED_DEGRADED
                    || status == LoadStatus.UNREADABLE_DEGRADED
                    || (status == LoadStatus.PARTIAL_REJECTED && quarantinedPathOrNull == null);
        }
    }

    /**
     * B-271 P2: strict tri-state file presence. Only {@link NoSuchFileException} from a
     * no-follow attribute probe proves {@link #ABSENT}; any other {@link IOException}
     * (permission, I/O error, security refusal) is {@link #UNKNOWN} and must degrade /
     * refuse creation — never be collapsed into absent by {@code Files.exists} (which
     * would misclassify an unreadable existing store as a genuine first run).
     */
    enum Presence {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    interface FileOps {
        boolean exists(Path path);

        /** Tri-state presence probe (see {@link Presence}); default uses a no-follow attribute read. */
        default Presence probePresence(Path path) {
            try {
                Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                return Presence.PRESENT;
            } catch (NoSuchFileException ex) {
                return Presence.ABSENT;
            } catch (IOException | RuntimeException ex) {
                return Presence.UNKNOWN;
            }
        }

        String readString(Path path) throws IOException;

        void writeString(Path path, String content) throws IOException;

        void moveAtomicOrReplace(Path source, Path target) throws IOException;

        void createDirectories(Path dir) throws IOException;

        default byte[] readAllBytes(Path path) throws IOException {
            return Files.readAllBytes(path);
        }

        default long size(Path path) throws IOException {
            return Files.size(path);
        }

        /** Non-overwriting copy: fails instead of replacing an existing preservation file. */
        default void copy(Path source, Path target) throws IOException {
            Files.copy(source, target);
        }
    }

    private static final FileOps DEFAULT_FILE_OPS =
            new FileOps() {
                @Override
                public boolean exists(Path path) {
                    return Files.exists(path);
                }

                @Override
                public String readString(Path path) throws IOException {
                    return Files.readString(path, StandardCharsets.UTF_8);
                }

                @Override
                public void writeString(Path path, String content) throws IOException {
                    // B-271 §8.1: the temp file is forced to storage before the atomic
                    // replace, so a confirmed save is durable (not just page-cached).
                    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                    try (FileChannel channel =
                            FileChannel.open(
                                    path,
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.TRUNCATE_EXISTING,
                                    StandardOpenOption.WRITE)) {
                        ByteBuffer buffer = ByteBuffer.wrap(bytes);
                        while (buffer.hasRemaining()) {
                            channel.write(buffer);
                        }
                        channel.force(true);
                    }
                }

                @Override
                public void moveAtomicOrReplace(Path source, Path target) throws IOException {
                    // B-271: atomic replace only. When ATOMIC_MOVE is unsupported the failure
                    // propagates (save() returns false) instead of falling back to a
                    // non-atomic overwrite that could truncate the original on crash.
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                }

                @Override
                public void createDirectories(Path dir) throws IOException {
                    Files.createDirectories(dir);
                }
            };

    private final Path storeFile;
    private final Logger logger;
    private final FileOps fileOps;
    private final Map<UUID, PlayerStats> statsByPlayer = new LinkedHashMap<>();
    private volatile boolean readOnlyDegraded;
    /**
     * B-271 §8.4: latched when a save fails after a successful load. While held, recording and
     * saving are refused and {@link #isDegraded()} is true; never cleared within this instance
     * (a restart that loads the intact file normally is the recovery path).
     */
    private volatile boolean writeHeld;
    /** B-271 §8.4: incremented by every {@link #load()} (guarded by {@code synchronized}). */
    private long loadGeneration;
    private volatile Path lastQuarantinedPath;
    private volatile LoadReport lastLoadReport =
            new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);

    public RaidStatsStore(Path storeFile, Logger logger) {
        this(storeFile, logger, DEFAULT_FILE_OPS);
    }

    RaidStatsStore(Path storeFile, Logger logger, FileOps fileOps) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.fileOps = Objects.requireNonNull(fileOps, "fileOps");
    }

    public Path storeFile() {
        return storeFile;
    }

    /**
     * True while this store refuses ledger-dependent writes: either the load was incomplete
     * ({@code readOnlyDegraded}) or a later save failed and the store is write-held (§8.4).
     */
    public synchronized boolean isDegraded() {
        return readOnlyDegraded || writeHeld;
    }

    /** B-271 §8.4: true after a save failure latched the write hold in this instance. */
    public synchronized boolean isWriteHeld() {
        return writeHeld;
    }

    /**
     * B-271 §8.4: load generation, incremented by every {@link #load()}. Async callers capture
     * it at acceptance and refuse new side effects when it changes before confirmation.
     */
    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    public synchronized Path lastQuarantinedPath() {
        return lastQuarantinedPath;
    }

    /** Classification of the most recent load; {@code EMPTY_NORMAL} before any load. */
    public synchronized LoadReport lastLoadReport() {
        return lastLoadReport;
    }

    public synchronized void load() {
        // B-271 §8.4: any reload invalidates operations captured against the previous
        // generation, even when the new load itself succeeds.
        loadGeneration++;
        statsByPlayer.clear();
        lastQuarantinedPath = null;
        // B-271 P2 tri-state: only a proven ABSENT (NoSuchFileException) is a genuine
        // first run. UNKNOWN (permission/I/O on the probe) degrades fail-closed so a
        // later save can never overwrite an unreadable existing store.
        Presence presence = fileOps.probePresence(storeFile);
        if (presence == Presence.ABSENT) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return;
        }
        if (presence == Presence.UNKNOWN) {
            unreadableDegraded(
                    new IllegalStateException("raid-stats.yml presence unknown"), "presence unknown");
            return;
        }
        String content;
        try {
            content = fileOps.readString(storeFile);
        } catch (Exception ex) {
            unreadableDegraded(ex, "read failure");
            return;
        }
        if (content == null || content.isBlank()) {
            // B-271 (CB210): an existing zero-byte/blank file is NOT a certain first run
            // (the serializer always writes a version+players document), so it may be a
            // truncated store. Degrade fail-closed and preserve the original bytes.
            unreadableDegraded(
                    new IllegalStateException("Existing raid-stats.yml is blank"),
                    "blank existing file");
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                throw new IllegalStateException("Unsupported raid-stats.yml version");
            }
        } catch (Exception ex) {
            unreadableDegraded(ex, "parse failure");
            return;
        }
        if (!yaml.contains("players")) {
            unreadableDegraded(
                    new IllegalStateException(
                            "raid-stats.yml is missing the required players section"),
                    "missing players section");
            return;
        }
        ConfigurationSection playersSec = yaml.getConfigurationSection("players");
        if (playersSec == null) {
            unreadableDegraded(
                    new IllegalStateException("Invalid players section in raid-stats.yml"),
                    "invalid root schema");
            return;
        }
        if (playersSec.getKeys(false).isEmpty()) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return;
        }

        int rejected = 0;
        for (String key : playersSec.getKeys(false)) {
            UUID uuid;
            try {
                uuid = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                rejected++;
                logger.warning("Skipping raid-stats entry with invalid UUID key: " + key);
                continue;
            }
            ConfigurationSection s = playersSec.getConfigurationSection(key);
            if (s == null || !isValidStatsSection(s)) {
                rejected++;
                logger.warning("Skipping malformed raid-stats entry: " + key);
                continue;
            }
            PlayerStats ps = new PlayerStats(uuid);
            ps.lastName = s.getString("name", "");
            ps.runsStarted = Math.max(0, s.getInt("runsStarted", 0));
            ps.extractions = Math.max(0, s.getInt("extractions", 0));
            ps.deaths = Math.max(0, s.getInt("deaths", 0));
            ps.timeouts = Math.max(0, s.getInt("timeouts", 0));
            ps.bossKills = Math.max(0, s.getInt("bossKills", 0));
            ps.totalLootCoins = Math.max(0L, s.getLong("totalLootCoins", 0L));
            ps.bestRunCoins = Math.max(0L, s.getLong("bestRunCoins", 0L));
            ps.fastestClearSecT1 = Math.max(0, s.getInt("fastestClearSecT1", 0));
            ps.fastestClearSecT2 = Math.max(0, s.getInt("fastestClearSecT2", 0));
            ps.fastestClearSecT3 = Math.max(0, s.getInt("fastestClearSecT3", 0));
            ps.fastestClearSecT4 = Math.max(0, s.getInt("fastestClearSecT4", 0));
            ps.cooldownUntilEpochMsT1 = Math.max(0L, s.getLong("cooldownUntilEpochMsT1", 0L));
            ps.cooldownUntilEpochMsT2 = Math.max(0L, s.getLong("cooldownUntilEpochMsT2", 0L));
            ps.cooldownUntilEpochMsT3 = Math.max(0L, s.getLong("cooldownUntilEpochMsT3", 0L));
            ps.cooldownUntilEpochMsT4 = Math.max(0L, s.getLong("cooldownUntilEpochMsT4", 0L));
            statsByPlayer.put(uuid, ps);
        }

        if (rejected == 0) {
            readOnlyDegraded = false;
            lastLoadReport = new LoadReport(LoadStatus.OK, statsByPlayer.size(), 0, null);
            return;
        }
        if (statsByPlayer.isEmpty()) {
            Path preserved = tryPreserveOriginalVerified("all rows rejected");
            readOnlyDegraded = true;
            lastLoadReport =
                    new LoadReport(LoadStatus.ALL_REJECTED_DEGRADED, 0, rejected, preserved);
            logger.log(
                    Level.SEVERE,
                    "All "
                            + rejected
                            + " raid-stats.yml entries were rejected; leaving the original file"
                            + " untouched (preserved="
                            + (preserved != null)
                            + ") and entering readOnlyDegraded mode at "
                            + storeFile);
            return;
        }
        // Partial rejection: preserve the original bytes first (verified copy, original stays
        // in place). Only a size/SHA-256 verified copy allows a later save to replace it.
        Path preserved = tryPreserveOriginalVerified("partial rejection");
        if (preserved != null) {
            readOnlyDegraded = false;
            lastLoadReport =
                    new LoadReport(
                            LoadStatus.PARTIAL_REJECTED, statsByPlayer.size(), rejected, preserved);
            logger.log(
                    Level.WARNING,
                    "Rejected "
                            + rejected
                            + " invalid raid-stats.yml row(s); kept "
                            + statsByPlayer.size()
                            + " valid entries. Original preserved at "
                            + preserved);
        } else {
            readOnlyDegraded = true;
            lastLoadReport =
                    new LoadReport(
                            LoadStatus.PARTIAL_REJECTED, statsByPlayer.size(), rejected, null);
            logger.log(
                    Level.SEVERE,
                    "Rejected "
                            + rejected
                            + " raid-stats.yml row(s) but failed to verifiably preserve the"
                            + " original; entering readOnlyDegraded mode (refusing saves)");
        }
    }

    private static boolean isValidStatsSection(ConfigurationSection s) {
        if (s.contains("name") && !s.isString("name")) {
            return false;
        }
        String[] intFields = {
            "runsStarted",
            "extractions",
            "deaths",
            "timeouts",
            "bossKills",
            "fastestClearSecT1",
            "fastestClearSecT2",
            "fastestClearSecT3",
            "fastestClearSecT4"
        };
        for (String field : intFields) {
            if (s.contains(field) && !s.isInt(field)) {
                return false;
            }
        }
        String[] longFields = {
            "totalLootCoins",
            "bestRunCoins",
            "cooldownUntilEpochMsT1",
            "cooldownUntilEpochMsT2",
            "cooldownUntilEpochMsT3",
            "cooldownUntilEpochMsT4"
        };
        for (String field : longFields) {
            if (s.contains(field) && !s.isLong(field) && !s.isInt(field)) {
                return false;
            }
        }
        return true;
    }

    private void unreadableDegraded(Exception cause, String phase) {
        statsByPlayer.clear();
        Path preserved = tryPreserveOriginalVerified(phase);
        readOnlyDegraded = true;
        lastLoadReport = new LoadReport(LoadStatus.UNREADABLE_DEGRADED, 0, 0, preserved);
        // Do not log the cause message/stack: parser failures can embed raw file content.
        // The exception type plus phase/counts are enough to diagnose without leaking data.
        logger.log(
                Level.SEVERE,
                "raid-stats.yml unreadable ("
                        + phase
                        + ", cause="
                        + (cause == null ? "none" : cause.getClass().getSimpleName())
                        + ") at "
                        + storeFile
                        + "; leaving the original file untouched (preserved="
                        + (preserved != null)
                        + ") and entering readOnlyDegraded mode (refusing saves, including"
                        + " shutdown auto-save)");
    }

    /**
     * B-271: best-effort same-generation preservation copy to the next {@code .corrupt-*}
     * sibling. The copy is reported as success only when a non-overwriting copy was made and
     * size + SHA-256 match both the pre-copy source bytes and the post-copy source bytes (the
     * latter guards against the source generation changing mid-copy). The original file is
     * never moved, deleted, or modified. Returns {@code null} on any failure; callers keep
     * their fail-closed degraded state. Logs contain no file content or player data.
     */
    private Path tryPreserveOriginalVerified(String phase) {
        try {
            // B-271 P2 tri-state: ABSENT means nothing to preserve; UNKNOWN (permission/
            // I/O) must also refuse preservation-as-success — return null so callers keep
            // their fail-closed degraded state and saves stay refused.
            Presence presence = fileOps.probePresence(storeFile);
            if (presence == Presence.ABSENT) {
                return null;
            }
            if (presence == Presence.UNKNOWN) {
                logger.log(
                        Level.SEVERE,
                        "Preservation copy skipped (presence UNKNOWN) for raid-stats.yml;"
                                + " original left untouched and saves stay refused");
                return null;
            }
            byte[] before = fileOps.readAllBytes(storeFile);
            Path quarantine = nextQuarantinePath();
            fileOps.copy(storeFile, quarantine);
            byte[] copied = fileOps.readAllBytes(quarantine);
            byte[] after = fileOps.readAllBytes(storeFile);
            if (!verifiedSameBytes(before, copied, fileOps.size(storeFile), after.length)
                    || !verifiedSameBytes(before, after, after.length, after.length)) {
                logger.log(
                        Level.SEVERE,
                        "Preservation copy verification failed ("
                                + phase
                                + ") for raid-stats.yml; copy is not treated as preserved and"
                                + " saves stay refused");
                return null;
            }
            lastQuarantinedPath = quarantine;
            return quarantine;
        } catch (Exception ex) {
            logger.log(
                    Level.SEVERE,
                    "Preservation copy failed ("
                            + phase
                            + ", cause="
                            + ex.getClass().getSimpleName()
                            + ") for raid-stats.yml; original left untouched and saves stay"
                            + " refused");
            return null;
        }
    }

    private static boolean verifiedSameBytes(
            byte[] expected, byte[] actual, long expectedSize, long actualSize) {
        if (expected == null || actual == null) {
            return false;
        }
        if (expected.length != actual.length
                || expectedSize != actualSize
                || expected.length != expectedSize) {
            return false;
        }
        return Arrays.equals(expected, actual) && MessageDigest.isEqual(sha256(expected), sha256(actual));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private Path nextQuarantinePath() {
        String baseName = storeFile.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path quarantine = storeFile.resolveSibling(baseName);
        int seq = 1;
        while (true) {
            // B-271 P2 tri-state: only a proven ABSENT name may be selected. UNKNOWN
            // (permission/I/O) aborts preservation (thrown -> caught by
            // tryPreserveOriginalVerified -> null -> saves stay refused) instead of
            // risking a copy onto an existing preservation file.
            Presence presence = fileOps.probePresence(quarantine);
            if (presence == Presence.ABSENT) {
                return quarantine;
            }
            if (presence == Presence.UNKNOWN) {
                throw new IllegalStateException("raid-stats quarantine presence unknown");
            }
            quarantine = storeFile.resolveSibling(baseName + "-" + seq++);
        }
    }

    /**
     * B-271: outcome of one save attempt, distinguishing failures before the atomic replace
     * (disk still holds the previous snapshot, so callers roll memory back to match) from
     * failures after the replace (disk already holds a new snapshot whose read-back did not
     * verify — outcome unknown: memory is kept as-is under the write hold, never silently
     * rolled back to a state the disk no longer holds).
     */
    private enum SaveOutcome {
        SAVED,
        FAILED_BEFORE_REPLACE,
        UNKNOWN_AFTER_REPLACE
    }

    /**
     * Atomically replaces {@code raid-stats.yml} with the in-memory snapshot. Refused (false)
     * while degraded or write-held, re-checked immediately before the atomic replace, and
     * never falls back to a non-atomic overwrite. Any IO/runtime failure returns false and
     * latches the write hold (§8.4) so callers cannot treat in-memory state as durable.
     * B-271 §8.1 (revised): a save is confirmed only after the forced write, the atomic
     * replace, and a read-back whose bytes must equal the written snapshot; a mismatch is
     * held (write-held, false) instead of reported as saved.
     */
    public synchronized boolean save() {
        return saveInternal() == SaveOutcome.SAVED;
    }

    private synchronized SaveOutcome saveInternal() {
        if (readOnlyDegraded || writeHeld) {
            logger.severe("Refusing to save raid-stats.yml while degraded/writeHeld: " + storeFile);
            return SaveOutcome.FAILED_BEFORE_REPLACE;
        }
        Path tmpFile = storeFile.resolveSibling(storeFile.getFileName().toString() + ".tmp");
        boolean replaced = false;
        try {
            Path parent = storeFile.getParent();
            if (parent != null) {
                fileOps.createDirectories(parent);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("version", 1);
            yaml.createSection("players");
            for (Map.Entry<UUID, PlayerStats> e : statsByPlayer.entrySet()) {
                PlayerStats ps = e.getValue();
                String base = "players." + e.getKey();
                yaml.set(base + ".name", ps.lastName);
                yaml.set(base + ".runsStarted", ps.runsStarted);
                yaml.set(base + ".extractions", ps.extractions);
                yaml.set(base + ".deaths", ps.deaths);
                yaml.set(base + ".timeouts", ps.timeouts);
                yaml.set(base + ".bossKills", ps.bossKills);
                yaml.set(base + ".totalLootCoins", ps.totalLootCoins);
                yaml.set(base + ".bestRunCoins", ps.bestRunCoins);
                yaml.set(base + ".fastestClearSecT1", ps.fastestClearSecT1);
                yaml.set(base + ".fastestClearSecT2", ps.fastestClearSecT2);
                yaml.set(base + ".fastestClearSecT3", ps.fastestClearSecT3);
                yaml.set(base + ".fastestClearSecT4", ps.fastestClearSecT4);
                yaml.set(base + ".cooldownUntilEpochMsT1", ps.cooldownUntilEpochMsT1);
                yaml.set(base + ".cooldownUntilEpochMsT2", ps.cooldownUntilEpochMsT2);
                yaml.set(base + ".cooldownUntilEpochMsT3", ps.cooldownUntilEpochMsT3);
                yaml.set(base + ".cooldownUntilEpochMsT4", ps.cooldownUntilEpochMsT4);
            }
            String content = yaml.saveToString();
            fileOps.writeString(tmpFile, content);
            if (readOnlyDegraded || writeHeld) {
                // Same-generation re-check immediately before the atomic replace.
                logger.severe("Refusing to save raid-stats.yml while degraded/writeHeld: " + storeFile);
                return SaveOutcome.FAILED_BEFORE_REPLACE;
            }
            fileOps.moveAtomicOrReplace(tmpFile, storeFile);
            replaced = true;
            // B-271 §8.1: read back and require an exact byte match with the snapshot just
            // replaced. A mismatch (or read failure, caught below) is UNKNOWN_AFTER_REPLACE:
            // the disk snapshot already changed, so the in-memory mutation is kept under the
            // write hold (never silently rolled back) and no success is reported.
            String readBack = fileOps.readString(storeFile);
            if (!content.equals(readBack)) {
                writeHeld = true;
                logger.log(
                        Level.SEVERE,
                        "raid-stats save held reason=STATS_READBACK_MISMATCH unknownAfterReplace=true");
                return SaveOutcome.UNKNOWN_AFTER_REPLACE;
            }
            return SaveOutcome.SAVED;
        } catch (IOException | RuntimeException ex) {
            // §8.4: a failed save holds all further writes in this instance (no automatic
            // retry/re-record). Before the replace the disk still holds the previous snapshot
            // (FAILED_BEFORE_REPLACE); after it the outcome is unknown (UNKNOWN_AFTER_REPLACE).
            writeHeld = true;
            logger.log(
                    Level.SEVERE,
                    "raid-stats save failed reason=STATS_SAVE_FAILED type=" + ex.getClass().getSimpleName()
                            + " unknownAfterReplace=" + replaced);
            return replaced ? SaveOutcome.UNKNOWN_AFTER_REPLACE : SaveOutcome.FAILED_BEFORE_REPLACE;
        }
    }

    public synchronized PlayerStats snapshot(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        PlayerStats ps = statsByPlayer.get(playerId);
        return ps == null ? new PlayerStats(playerId) : ps.copy();
    }

    /**
     * B-271: while degraded or write-held, in-memory recording is refused as well as saving,
     * so callers cannot observe a half-recorded in-memory success that a later save would
     * silently drop. Logs carry no player data.
     */
    private boolean refuseRecordingIfDegraded(String operation) {
        if (!isDegraded()) {
            return false;
        }
        logger.warning(
                "Refusing to record raid stats (" + operation + ") while degraded/writeHeld at " + storeFile);
        return true;
    }

    /** Snapshot of one player's row before a recording mutation (null when absent). */
    private PlayerStats snapshotRowBefore(UUID playerId) {
        PlayerStats current = statsByPlayer.get(playerId);
        return current == null ? null : current.copy();
    }

    /** Restores one player's row after a failed save (§8.4: never keep a phantom success). */
    private void restoreRow(UUID playerId, PlayerStats before) {
        if (before == null) {
            statsByPlayer.remove(playerId);
        } else {
            statsByPlayer.put(playerId, before.copy());
        }
    }

    /**
     * HEAD-compatible void entry point (discards the durable-save result); see
     * {@link #tryRecordRunStarted}. §8.4: on a failed save the in-memory row is rolled back and
     * the store latches write-held; void callers must not report success from this entry point.
     */
    public synchronized void recordRunStarted(UUID playerId, String playerName) {
        tryRecordRunStarted(playerId, playerName);
    }

    /** §8.4 internal result boundary: true only when durably saved. */
    public synchronized boolean tryRecordRunStarted(UUID playerId, String playerName) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("recordRunStarted")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.runsStarted++;
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordExtraction}. */
    public synchronized void recordExtraction(
            UUID playerId, String playerName, RaidTier tier, int clearSec, long lootCoins) {
        tryRecordExtraction(playerId, playerName, tier, clearSec, lootCoins);
    }

    /** §8.4 internal result boundary: true only when durably saved; a failed save rolls back and write-holds the store. */
    public synchronized boolean tryRecordExtraction(
            UUID playerId, String playerName, RaidTier tier, int clearSec, long lootCoins) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("recordExtraction")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.extractions++;
        long positiveCoins = Math.max(0L, lootCoins);
        ps.totalLootCoins = saturatingAdd(ps.totalLootCoins, positiveCoins);
        if (positiveCoins > ps.bestRunCoins) {
            ps.bestRunCoins = positiveCoins;
        }
        if (clearSec > 0 && tier != null) {
            switch (tier) {
                case TIER_1 -> ps.fastestClearSecT1 = minPositive(ps.fastestClearSecT1, clearSec);
                case TIER_2 -> ps.fastestClearSecT2 = minPositive(ps.fastestClearSecT2, clearSec);
                case TIER_3 -> ps.fastestClearSecT3 = minPositive(ps.fastestClearSecT3, clearSec);
                case TIER_4 -> ps.fastestClearSecT4 = minPositive(ps.fastestClearSecT4, clearSec);
            }
        }
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordDeath}. */
    public synchronized void recordDeath(UUID playerId, String playerName) {
        tryRecordDeath(playerId, playerName);
    }

    /** §8.4 internal result boundary: true only when durably saved; a failed save rolls back and write-holds the store. */
    public synchronized boolean tryRecordDeath(UUID playerId, String playerName) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("recordDeath")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.deaths++;
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordTimeout}. */
    public synchronized void recordTimeout(UUID playerId, String playerName, long keptLootCoins) {
        tryRecordTimeout(playerId, playerName, keptLootCoins);
    }

    /** §8.4 internal result boundary: true only when durably saved; a failed save rolls back and write-holds the store. */
    public synchronized boolean tryRecordTimeout(UUID playerId, String playerName, long keptLootCoins) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("recordTimeout")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.timeouts++;
        long positiveCoins = Math.max(0L, keptLootCoins);
        ps.totalLootCoins = saturatingAdd(ps.totalLootCoins, positiveCoins);
        if (positiveCoins > ps.bestRunCoins) {
            ps.bestRunCoins = positiveCoins;
        }
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordBossKill}. */
    public synchronized void recordBossKill(UUID playerId, String playerName) {
        tryRecordBossKill(playerId, playerName);
    }

    /** §8.4 internal result boundary: true only when durably saved; a failed save rolls back and write-holds the store. */
    public synchronized boolean tryRecordBossKill(UUID playerId, String playerName) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("recordBossKill")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        ps.bossKills++;
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    public synchronized long cooldownRemainingSeconds(UUID playerId, RaidTier tier, long nowEpochMs) {
        if (playerId == null || tier == null) return 0L;
        PlayerStats ps = statsByPlayer.get(playerId);
        if (ps == null) return 0L;
        long until = ps.cooldownUntilEpochMs(tier);
        long remMs = until - nowEpochMs;
        if (remMs <= 0L) return 0L;
        return (remMs + 999L) / 1000L;
    }

    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordEntryCooldown}. */
    public synchronized void recordEntryCooldown(UUID playerId, String playerName, RaidTier tier, long nowEpochMs) {
        tryRecordEntryCooldown(playerId, playerName, tier, nowEpochMs);
    }

    /** §8.4 internal result boundary: true only when durably saved; a failed save rolls back and write-holds the store. */
    public synchronized boolean tryRecordEntryCooldown(UUID playerId, String playerName, RaidTier tier, long nowEpochMs) {
        if (playerId == null || tier == null) return false;
        if (refuseRecordingIfDegraded("recordEntryCooldown")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        applyCooldownInternal(ps, tier, nowEpochMs);
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    /**
     * Updates cooldowns (if enabled) and runsStarted for all entered players in a single disk
     * save. §8.4: true only when that save succeeds; on failure every touched row is rolled
     * back and the store latches write-held (no automatic re-record). An empty batch is a
     * successful no-op.
     */
    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordEnteredBatch}. */
    public synchronized void recordEnteredBatch(
            Map<UUID, String> namesByPlayer, RaidTier tier, long nowEpochMs, boolean recordCooldown) {
        tryRecordEnteredBatch(namesByPlayer, tier, nowEpochMs, recordCooldown);
    }

    /** §8.4 internal result boundary: true only when durably saved (see batch contract below). */
    public synchronized boolean tryRecordEnteredBatch(
            Map<UUID, String> namesByPlayer, RaidTier tier, long nowEpochMs, boolean recordCooldown) {
        if (namesByPlayer == null || namesByPlayer.isEmpty()) return true;
        if (refuseRecordingIfDegraded("recordEnteredBatch")) return false;
        Map<UUID, PlayerStats> beforeByPlayer = new LinkedHashMap<>();
        for (UUID id : namesByPlayer.keySet()) {
            if (id != null) {
                beforeByPlayer.put(id, snapshotRowBefore(id));
            }
        }
        for (Map.Entry<UUID, String> entry : namesByPlayer.entrySet()) {
            UUID id = entry.getKey();
            if (id == null) continue;
            PlayerStats ps = ensureStats(id, entry.getValue());
            if (recordCooldown && tier != null) {
                applyCooldownInternal(ps, tier, nowEpochMs);
            }
            ps.runsStarted++;
        }
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Replaced-but-unverified disk snapshot: keep every mutated row under the write
            // hold (never silently roll the batch back), report unconfirmed.
            return false;
        }
        for (Map.Entry<UUID, PlayerStats> before : beforeByPlayer.entrySet()) {
            restoreRow(before.getKey(), before.getValue());
        }
        return false;
    }

    /** §8.4: true only when durably saved; a failed save rolls back and write-holds the store. */
    /** HEAD-compatible void entry point (discards the durable-save result); see {@link #tryRecordRunStartedWithCooldown}. */
    public synchronized void recordRunStartedWithCooldown(
            UUID playerId, String playerName, RaidTier tier, long nowEpochMs, boolean recordCooldown) {
        tryRecordRunStartedWithCooldown(playerId, playerName, tier, nowEpochMs, recordCooldown);
    }

    /** §8.4 internal result boundary: true only when durably saved; a failed save rolls back and write-holds the store. */
    public synchronized boolean tryRecordRunStartedWithCooldown(
            UUID playerId, String playerName, RaidTier tier, long nowEpochMs, boolean recordCooldown) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("recordRunStartedWithCooldown")) return false;
        PlayerStats before = snapshotRowBefore(playerId);
        PlayerStats ps = ensureStats(playerId, playerName);
        if (recordCooldown && tier != null) {
            applyCooldownInternal(ps, tier, nowEpochMs);
        }
        ps.runsStarted++;
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    private static void applyCooldownInternal(PlayerStats ps, RaidTier tier, long nowEpochMs) {
        long until = nowEpochMs + tier.cooldownSeconds() * 1000L;
        switch (tier) {
            case TIER_1 -> ps.cooldownUntilEpochMsT1 = until;
            case TIER_2 -> ps.cooldownUntilEpochMsT2 = until;
            case TIER_3 -> ps.cooldownUntilEpochMsT3 = until;
            case TIER_4 -> ps.cooldownUntilEpochMsT4 = until;
        }
    }

    /**
     * §8.4: true only when a row existed AND the cleared cooldowns were durably saved. A
     * failed save rolls the row back, write-holds the store, and returns false so callers
     * show failure instead of success.
     */
    public synchronized boolean clearCooldowns(UUID playerId) {
        if (playerId == null) return false;
        if (refuseRecordingIfDegraded("clearCooldowns")) return false;
        PlayerStats ps = statsByPlayer.get(playerId);
        if (ps == null) {
            return false;
        }
        PlayerStats before = ps.copy();
        ps.cooldownUntilEpochMsT1 = 0L;
        ps.cooldownUntilEpochMsT2 = 0L;
        ps.cooldownUntilEpochMsT3 = 0L;
        ps.cooldownUntilEpochMsT4 = 0L;
        SaveOutcome outcome = saveInternal();
        if (outcome == SaveOutcome.SAVED) {
            return true;
        }
        if (outcome == SaveOutcome.UNKNOWN_AFTER_REPLACE) {
            // Disk already holds a replaced snapshot that did not verify: keep the in-memory
            // mutation under the write hold (never silently roll back), report unconfirmed.
            return false;
        }
        restoreRow(playerId, before);
        return false;
    }

    public synchronized UUID findUuidByLastName(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return null;
        }
        String target = playerName.trim();
        for (PlayerStats ps : statsByPlayer.values()) {
            if (target.equalsIgnoreCase(ps.lastName)) {
                return ps.playerId;
            }
        }
        return null;
    }

    public synchronized List<RankingEntry> topByExtractions(int limit) {
        return topBy(limit, ps -> (long) ps.extractions);
    }

    public synchronized List<RankingEntry> topByBestRunCoins(int limit) {
        return topBy(limit, ps -> ps.bestRunCoins);
    }

    public synchronized List<RankingEntry> topByBossKills(int limit) {
        return topBy(limit, ps -> (long) ps.bossKills);
    }

    private List<RankingEntry> topBy(int limit, java.util.function.ToLongFunction<PlayerStats> metric) {
        int cap = Math.max(1, limit);
        List<PlayerStats> candidates = new ArrayList<>();
        for (PlayerStats ps : statsByPlayer.values()) {
            if (metric.applyAsLong(ps) > 0L) {
                candidates.add(ps);
            }
        }
        candidates.sort(
                Comparator.comparingLong(metric)
                        .reversed()
                        .thenComparing(ps -> ps.playerId.toString()));
        List<RankingEntry> out = new ArrayList<>(Math.min(cap, candidates.size()));
        for (int i = 0; i < candidates.size() && i < cap; i++) {
            PlayerStats ps = candidates.get(i);
            String name = (ps.lastName == null || ps.lastName.isBlank())
                    ? ps.playerId.toString().substring(0, 8)
                    : ps.lastName;
            out.add(new RankingEntry(ps.playerId, name, metric.applyAsLong(ps), ps.rank()));
        }
        return List.copyOf(out);
    }

    private PlayerStats ensureStats(UUID playerId, String playerName) {
        PlayerStats ps = statsByPlayer.computeIfAbsent(playerId, PlayerStats::new);
        if (playerName != null && !playerName.isBlank()) {
            ps.lastName = playerName;
        }
        return ps;
    }

    private static int minPositive(int current, int candidate) {
        if (candidate <= 0) return current;
        return (current <= 0 || candidate < current) ? candidate : current;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

}
