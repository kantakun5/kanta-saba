package dev.fugu.discord.hub.link;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Adds a player to the vanilla whitelist only after a genuinely new Discord link whose durable
 * persistence is proven, inside one serialized (main-thread) boundary:
 *
 * <ol>
 *   <li>current-generation config enabled, seeded, and subscribed to the current DiscordSRV
 *       generation (manager identity + generation token captured with the event);
 *   <li>the event Discord user id matches the current one-way link and reverse-resolves to the
 *       same UUID (unique current link);
 *   <li>the UUID is in none of the durable observed/pending/auto-added sets;
 *   <li>the AOF snapshot captured on the DiscordSRV event thread (before DiscordSRV appends the
 *       new link row) shows zero target rows under a proven completeness context (append-only
 *       backend, supported version, attach-time baseline still an intact prefix);
 *   <li>the player is not whitelisted yet, and durable state, sequence watermarks, and the
 *       independent operator exclusion list all read cleanly with no exclusion match.
 * </ol>
 *
 * <p>Granted adds use a write-ahead intent: observed+pending are atomically persisted (with
 * read-back verification) before the whitelist is touched, then settings/generation/link/
 * exclusion are re-adjudicated and the exact event (discord, uuid) pair must now appear exactly
 * once as the appended AOF link row. A grant is confirmed into auto-added only when pre/post
 * whitelist snapshots prove this operation caused the addition; otherwise the UUID stays pending
 * (never retried, never removed, never reported as success). Transient mismatches or unknown
 * evidence never terminally record observation. Unlink events only record observation.
 *
 * <p>Durable state ({@code whitelist-auto-add-state.yml}, UUIDs only) requires all three list keys
 * plus a sequence number mirrored in an independent watermark file; missing keys, empty/partial
 * files, directories, or sequence rollback are corrupt and disable auto-add (fail-closed).
 * Operator exclusions ({@code whitelist-exclusions.yml}) must exist explicitly (missing is
 * unknown) and carry a monotonic sequence guarded by its own watermark. Logs carry fixed outcome
 * codes and aggregate counts only — never identifiers or Discord ids.
 */
public final class WhitelistAutoAddService {

    public enum Outcome {
        GRANTED,
        PENDING_UNCONFIRMED,
        SKIPPED_NULL_PLAYER,
        SKIPPED_DISABLED,
        SKIPPED_NOT_SEEDED,
        SKIPPED_NOT_SUBSCRIBED,
        SKIPPED_LINK_MISMATCH,
        SKIPPED_ALREADY_KNOWN,
        SKIPPED_NOT_FIRST_LINK,
        SKIPPED_HISTORY_UNKNOWN,
        SKIPPED_ALREADY_WHITELISTED,
        SKIPPED_EXCLUDED,
        SKIPPED_EXCLUSIONS_UNKNOWN,
        SKIPPED_UNHEALTHY_STATE,
        SKIPPED_INTENT_PERSIST_FAILED,
        /** Internal precheck sentinel; never returned from {@link #onLinked}. */
        GRANTABLE
    }

    /** Live DiscordSRV link authority for the current generation. */
    public interface LinkAuthority {
        Optional<String> discordIdOf(UUID minecraftUuid);

        Optional<UUID> uuidOfDiscord(String discordId);

        boolean isSubscribedToCurrentGeneration();

        /** True when {@code managerToken} is still the current generation's link manager. */
        boolean isCurrentManager(Object managerToken);

        /** Monotonic attach generation of the current subscription. */
        long currentGeneration();
    }

    /** Vanilla whitelist access plus operation snapshots used as grant evidence. */
    public interface WhitelistPort {
        boolean isWhitelisted(UUID minecraftUuid);

        void setWhitelisted(UUID minecraftUuid, boolean whitelisted);

        /** Current whitelist membership snapshot (UUIDs). */
        Set<UUID> snapshotWhitelistedUuids();
    }

    /**
     * AOF evidence port. {@code evaluate} reads the file at call time under the proven
     * completeness context; {@code establishBaseline} records the attach-time baseline once.
     */
    public interface HistoryPort {
        DiscordSrvLinkHistory.Result evaluate(UUID minecraftUuid, String discordId);

        boolean establishBaseline();
    }

    /** One healthy read of the operator exclusion list plus its monotonic sequence. */
    public record ExclusionsRead(Set<UUID> uuids, long sequence) {}

    /**
     * Operator exclusion source. {@code Optional.empty()} means unknown/unreadable/rolled-back
     * (fail-closed); a present read (possibly empty set) means a healthy read.
     */
    public interface ExclusionsPort {
        Optional<ExclusionsRead> readExcluded();
    }

    /**
     * Evidence captured on the DiscordSRV event thread before the event is scheduled onto the
     * main thread: the AOF evaluation at event time (the new link row is not appended yet), the
     * link-manager identity, and the attach generation.
     */
    public record LinkEventSnapshot(
            DiscordSrvLinkHistory.Result history, Object managerToken, long generation) {}

    public static final String STATE_FILE_NAME = "whitelist-auto-add-state.yml";
    public static final String EXCLUSIONS_FILE_NAME = "whitelist-exclusions.yml";
    public static final String BASELINE_FILE_NAME = "whitelist-link-history-baseline.yml";

    private static final String KEY_OBSERVED = "observed-uuids";
    private static final String KEY_PENDING = "pending-add-uuids";
    private static final String KEY_AUTO_ADDED = "auto-added-uuids";
    private static final String KEY_SEQUENCE = "state-sequence";
    private static final String KEY_EXCLUDED = "excluded-uuids";
    private static final String KEY_EXCLUDED_SEQUENCE = "exclusions-sequence";

    private record State(Set<UUID> observed, Set<UUID> pending, Set<UUID> autoAdded, long sequence) {}

    private final Logger logger;
    private final Path stateFile;
    private final Path watermarkFile;
    private final BooleanSupplier enabledSupplier;
    private final LinkAuthority authority;
    private final WhitelistPort whitelist;
    private final HistoryPort history;
    private final ExclusionsPort exclusions;

    private final Object lock = new Object();
    private Set<UUID> observed = new LinkedHashSet<>();
    private Set<UUID> pending = new LinkedHashSet<>();
    private Set<UUID> autoAdded = new LinkedHashSet<>();
    private long sequence;
    private boolean healthy = true;
    private boolean seeded;

    public WhitelistAutoAddService(
            Logger logger,
            Path stateFile,
            BooleanSupplier enabledSupplier,
            LinkAuthority authority,
            WhitelistPort whitelist,
            HistoryPort history,
            ExclusionsPort exclusions) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.stateFile = Objects.requireNonNull(stateFile, "stateFile").toAbsolutePath();
        this.watermarkFile = watermarkPathFor(this.stateFile);
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.authority = Objects.requireNonNull(authority, "authority");
        this.whitelist = Objects.requireNonNull(whitelist, "whitelist");
        this.history = Objects.requireNonNull(history, "history");
        this.exclusions = Objects.requireNonNull(exclusions, "exclusions");
        Optional<State> loaded = parseStateFile(this.stateFile, this.watermarkFile);
        if (loaded.isPresent()) {
            State state = loaded.get();
            this.observed = new LinkedHashSet<>(state.observed());
            this.pending = new LinkedHashSet<>(state.pending());
            this.autoAdded = new LinkedHashSet<>(state.autoAdded());
            this.sequence = state.sequence();
        } else {
            this.healthy = false;
            logger.warning(
                    "whitelist-auto-add state is unreadable, damaged, or rolled back; auto-add disabled (fail-closed)");
        }
    }

    /** Handles a linked event that carries no event-thread snapshot (history stays UNKNOWN). */
    public Outcome onLinked(OfflinePlayer player, String eventDiscordId) {
        return onLinked(player, eventDiscordId, null);
    }

    /**
     * Handles one {@code AccountLinkedEvent} with its event-thread snapshot. Must be called on
     * the main thread; all state transitions are serialized.
     */
    public Outcome onLinked(OfflinePlayer player, String eventDiscordId, LinkEventSnapshot snapshot) {
        UUID uuid = safeUuid(player);
        if (uuid == null) {
            return Outcome.SKIPPED_NULL_PLAYER;
        }
        synchronized (lock) {
            Outcome precheck = precheck(uuid, eventDiscordId, snapshot);
            if (precheck != Outcome.GRANTABLE) {
                if (isTerminalObservation(precheck)) {
                    recordObservedQuietly(uuid);
                }
                logOutcome(precheck);
                return precheck;
            }
            if (!recordIntent(uuid)) {
                logOutcome(Outcome.SKIPPED_INTENT_PERSIST_FAILED);
                return Outcome.SKIPPED_INTENT_PERSIST_FAILED;
            }
            Outcome outcome = grantAfterIntent(uuid, eventDiscordId, snapshot);
            logOutcome(outcome);
            return outcome;
        }
    }

    /** Observation only: records the UUID as seen; never touches the whitelist. */
    public void onUnlinked(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        synchronized (lock) {
            recordObservedQuietly(playerUuid);
        }
    }

    /**
     * Establishes the AOF completeness baseline at source attach time (idempotent; an existing
     * baseline is never silently re-based).
     *
     * @return true when a valid baseline exists afterwards
     */
    public boolean establishLinkBaseline() {
        synchronized (lock) {
            try {
                return history.establishBaseline();
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
        }
    }

    /**
     * Evaluates AOF history evidence for an event-thread snapshot capture. Read-only: touches no
     * whitelist, durable auto-add state, or scheduling, so it is safe on the DiscordSRV thread.
     */
    public DiscordSrvLinkHistory.Result evaluateLinkHistory(UUID uuid, String discordId) {
        return safeHistory(uuid, discordId);
    }

    /**
     * Seeds already-linked UUIDs as observed at source attach time (never grants). An unknown
     * snapshot leaves the service unseeded (auto-add stays off) but retryable on re-attach; a
     * persist failure disables auto-add for the process.
     *
     * @return true when the seed was durably recorded
     */
    public boolean seedObserved(Optional<? extends Collection<UUID>> linkedUuidSnapshot) {
        synchronized (lock) {
            if (linkedUuidSnapshot == null || linkedUuidSnapshot.isEmpty()) {
                logger.warning(
                        "whitelist-auto-add seed snapshot unavailable; auto-add remains off until seeded (fail-closed)");
                return false;
            }
            Set<UUID> candidate = new LinkedHashSet<>(observed);
            for (UUID uuid : linkedUuidSnapshot.get()) {
                if (uuid != null) {
                    candidate.add(uuid);
                }
            }
            long newSequence = persistCandidate(candidate, pending, autoAdded);
            if (newSequence < 0) {
                healthy = false;
                logger.warning(
                        "whitelist-auto-add seed could not be persisted; auto-add disabled (fail-closed)");
                return false;
            }
            observed = candidate;
            sequence = newSequence;
            seeded = true;
            logger.info(
                    "whitelist-auto-add seeded observed=" + observed.size() + " (no whitelist writes)");
            return true;
        }
    }

    public boolean isHealthy() {
        synchronized (lock) {
            return healthy;
        }
    }

    public boolean isSeeded() {
        synchronized (lock) {
            return seeded;
        }
    }

    /**
     * Drops the seeded flag when the DiscordSRV generation switches, so the new generation must
     * be re-seeded (and re-baselined) before any auto-add can happen again.
     */
    public void resetSeededForGeneration() {
        synchronized (lock) {
            seeded = false;
        }
    }

    public int observedCount() {
        synchronized (lock) {
            return observed.size();
        }
    }

    public int pendingCount() {
        synchronized (lock) {
            return pending.size();
        }
    }

    public int autoAddedCount() {
        synchronized (lock) {
            return autoAdded.size();
        }
    }

    boolean isObserved(UUID uuid) {
        synchronized (lock) {
            return uuid != null && observed.contains(uuid);
        }
    }

    boolean isPending(UUID uuid) {
        synchronized (lock) {
            return uuid != null && pending.contains(uuid);
        }
    }

    boolean isAutoAdded(UUID uuid) {
        synchronized (lock) {
            return uuid != null && autoAdded.contains(uuid);
        }
    }

    /**
     * Stage 1 adjudication without mutation, using the event-thread AOF snapshot as history
     * evidence. Returns {@link Outcome#GRANTABLE} only when the write-ahead intent may be
     * recorded.
     */
    Outcome precheck(UUID uuid, String eventDiscordId, LinkEventSnapshot snapshot) {
        synchronized (lock) {
            if (!healthy) {
                return Outcome.SKIPPED_UNHEALTHY_STATE;
            }
            if (!seeded) {
                return Outcome.SKIPPED_NOT_SEEDED;
            }
            if (observed.contains(uuid) || pending.contains(uuid) || autoAdded.contains(uuid)) {
                return Outcome.SKIPPED_ALREADY_KNOWN;
            }
            if (!isEnabledNow()) {
                return Outcome.SKIPPED_DISABLED;
            }
            if (!isSubscribedNow() || !snapshotGenerationCurrent(snapshot)) {
                return Outcome.SKIPPED_NOT_SUBSCRIBED;
            }
            if (!linkMatches(uuid, eventDiscordId)) {
                return Outcome.SKIPPED_LINK_MISMATCH;
            }
            Optional<ExclusionsRead> excluded = readExclusionsNow();
            if (excluded.isEmpty()) {
                return Outcome.SKIPPED_EXCLUSIONS_UNKNOWN;
            }
            if (excluded.get().uuids().contains(uuid)) {
                return Outcome.SKIPPED_EXCLUDED;
            }
            DiscordSrvLinkHistory.Result historyResult =
                    snapshot == null ? null : snapshot.history();
            if (historyResult == null
                    || historyResult.verdict() == DiscordSrvLinkHistory.Verdict.UNKNOWN
                    || !historyResult.completenessProven()
                    || historyResult.malformed()) {
                return Outcome.SKIPPED_HISTORY_UNKNOWN;
            }
            if (!historyResult.isFirstLinkCandidate()) {
                return Outcome.SKIPPED_NOT_FIRST_LINK;
            }
            if (isWhitelistedNow(uuid)) {
                return Outcome.SKIPPED_ALREADY_WHITELISTED;
            }
            return Outcome.GRANTABLE;
        }
    }

    /**
     * Write-ahead intent: durably records observed+pending in one atomic replace (with read-back
     * verification) before the whitelist is touched.
     *
     * @return true when the intent is durable and mirrored in memory
     */
    boolean recordIntent(UUID uuid) {
        synchronized (lock) {
            if (!healthy) {
                return false;
            }
            Set<UUID> candidateObserved = new LinkedHashSet<>(observed);
            candidateObserved.add(uuid);
            Set<UUID> candidatePending = new LinkedHashSet<>(pending);
            candidatePending.add(uuid);
            long newSequence = persistCandidate(candidateObserved, candidatePending, autoAdded);
            if (newSequence < 0) {
                healthy = false;
                logger.warning(
                        "whitelist-auto-add intent could not be persisted; auto-add disabled (fail-closed)");
                return false;
            }
            observed = candidateObserved;
            pending = candidatePending;
            sequence = newSequence;
            return true;
        }
    }

    /**
     * Stage 2 (same serialized boundary as the intent): re-adjudicates current settings,
     * generation/subscription, link authority, and operator exclusions, requires the exact event
     * (discord, uuid) pair to have been appended to the AOF exactly once, then grants only with
     * operation-specific whitelist snapshot evidence. Any failure leaves the UUID pending.
     */
    Outcome grantAfterIntent(UUID uuid, String eventDiscordId, LinkEventSnapshot snapshot) {
        synchronized (lock) {
            if (!pending.contains(uuid)) {
                return Outcome.SKIPPED_ALREADY_KNOWN;
            }
            if (!healthy || !isEnabledNow() || !isSubscribedNow() || !linkMatches(uuid, eventDiscordId)) {
                return Outcome.PENDING_UNCONFIRMED;
            }
            if (!snapshotGenerationCurrent(snapshot)) {
                return Outcome.PENDING_UNCONFIRMED;
            }
            Optional<ExclusionsRead> excluded = readExclusionsNow();
            if (excluded.isEmpty() || excluded.get().uuids().contains(uuid)) {
                return Outcome.PENDING_UNCONFIRMED;
            }
            if (!pairPersistedNow(uuid, eventDiscordId)) {
                return Outcome.PENDING_UNCONFIRMED;
            }
            if (isWhitelistedNow(uuid)) {
                // Current membership alone never proves this operation granted it.
                return Outcome.PENDING_UNCONFIRMED;
            }
            Set<UUID> before = snapshotNow();
            if (before == null || before.contains(uuid)) {
                return Outcome.PENDING_UNCONFIRMED;
            }
            try {
                whitelist.setWhitelisted(uuid, true);
            } catch (RuntimeException | LinkageError ex) {
                logger.fine(
                        "whitelist grant raised "
                                + ex.getClass().getSimpleName()
                                + "; left pending (fail-closed)");
                return Outcome.PENDING_UNCONFIRMED;
            }
            Set<UUID> after = snapshotNow();
            if (after == null || !after.contains(uuid)) {
                // No operation-specific evidence: stay pending, never claim success.
                return Outcome.PENDING_UNCONFIRMED;
            }
            Set<UUID> candidatePending = new LinkedHashSet<>(pending);
            candidatePending.remove(uuid);
            Set<UUID> candidateAutoAdded = new LinkedHashSet<>(autoAdded);
            candidateAutoAdded.add(uuid);
            long newSequence = persistCandidate(observed, candidatePending, candidateAutoAdded);
            if (newSequence < 0) {
                healthy = false;
                logger.warning(
                        "whitelist-auto-add confirmation could not be persisted; left pending (fail-closed)");
                return Outcome.PENDING_UNCONFIRMED;
            }
            pending = candidatePending;
            autoAdded = candidateAutoAdded;
            sequence = newSequence;
            return Outcome.GRANTED;
        }
    }

    private boolean pairPersistedNow(UUID uuid, String eventDiscordId) {
        DiscordSrvLinkHistory.Result now = safeHistory(uuid, eventDiscordId);
        return now != null
                && now.completenessProven()
                && !now.malformed()
                && now.pairLinkRows() == 1
                && now.linkRows() == 1
                && now.unlinkRows() == 0
                && now.pairUnlinkRows() == 0;
    }

    private boolean snapshotGenerationCurrent(LinkEventSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        try {
            return snapshot.generation() == authority.currentGeneration()
                    && authority.isCurrentManager(snapshot.managerToken());
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isTerminalObservation(Outcome outcome) {
        // Definitive outcomes may terminally record observation. Transient failures (link
        // mismatch, unknown history/exclusions, not seeded/subscribed) must not, because the
        // durable link may only become provable moments later.
        return outcome == Outcome.SKIPPED_ALREADY_KNOWN
                || outcome == Outcome.SKIPPED_DISABLED
                || outcome == Outcome.SKIPPED_EXCLUDED
                || outcome == Outcome.SKIPPED_NOT_FIRST_LINK
                || outcome == Outcome.SKIPPED_ALREADY_WHITELISTED;
    }

    private void recordObservedQuietly(UUID uuid) {
        // Caller holds lock. Observation recording must never change the outcome being handled;
        // a persist failure only disables future auto-adds (fail-closed).
        if (observed.contains(uuid)) {
            return;
        }
        Set<UUID> candidate = new LinkedHashSet<>(observed);
        candidate.add(uuid);
        long newSequence = persistCandidate(candidate, pending, autoAdded);
        if (newSequence >= 0) {
            observed = candidate;
            sequence = newSequence;
        } else {
            healthy = false;
        }
    }

    /** @return the persisted sequence number, or -1 when the write/read-back/watermark failed */
    private long persistCandidate(Set<UUID> candidateObserved, Set<UUID> candidatePending,
            Set<UUID> candidateAutoAdded) {
        if (!healthy) {
            return -1;
        }
        long candidateSequence = sequence + 1;
        try {
            Path dir = stateFile.getParent();
            if (dir == null) {
                return -1;
            }
            Files.createDirectories(dir);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.options()
                    .setHeader(
                            List.of(
                                    "B-285 whitelist auto-add durable state. UUIDs only.",
                                    "Written by FuguDiscordHub; do not hand-edit while running."));
            yaml.set(KEY_OBSERVED, sortedUuidStrings(candidateObserved));
            yaml.set(KEY_PENDING, sortedUuidStrings(candidatePending));
            yaml.set(KEY_AUTO_ADDED, sortedUuidStrings(candidateAutoAdded));
            yaml.set(KEY_SEQUENCE, candidateSequence);
            Path tmp = Files.createTempFile(dir, STATE_FILE_NAME + ".", ".tmp");
            try {
                yaml.save(tmp.toFile());
                try {
                    Files.move(
                            tmp,
                            stateFile,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            // The watermark still holds the previous sequence at this point, so read-back is
            // verified against the candidate contents directly instead of the strict loader.
            Optional<State> candidateReadBack = parseStateContents(stateFile);
            if (candidateReadBack.isEmpty()) {
                return -1;
            }
            State read = candidateReadBack.get();
            if (!read.observed().equals(candidateObserved)
                    || !read.pending().equals(candidatePending)
                    || !read.autoAdded().equals(candidateAutoAdded)
                    || read.sequence() != candidateSequence) {
                logger.warning("whitelist-auto-add state read-back mismatch; recorded state unchanged");
                return -1;
            }
            if (!writeWatermark(watermarkFile, candidateSequence)) {
                return -1;
            }
            return candidateSequence;
        } catch (IOException | RuntimeException | LinkageError ex) {
            logger.warning(
                    "whitelist-auto-add state persist failed ("
                            + ex.getClass().getSimpleName()
                            + "); recorded state unchanged");
            return -1;
        }
    }

    private static List<String> sortedUuidStrings(Set<UUID> uuids) {
        return uuids.stream().map(UUID::toString).sorted().toList();
    }

    static Path watermarkPathFor(Path stateFile) {
        return stateFile.resolveSibling(stateFile.getFileName() + ".watermark");
    }

    /**
     * Strict state load. Neither file present = initial empty state; exactly one present, a
     * non-regular file, any missing/ mistyped of the three list keys or the sequence, or a
     * sequence mismatch with the watermark is corrupt (fail-closed). This detects overwrite
     * restores and deletions across restarts.
     */
    private static Optional<State> parseStateFile(Path file, Path watermarkFile) {
        boolean stateExists = Files.exists(file);
        boolean watermarkExists = Files.exists(watermarkFile);
        if (!stateExists && !watermarkExists) {
            return Optional.of(new State(Set.of(), Set.of(), Set.of(), 0L));
        }
        if (stateExists != watermarkExists) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(file) || !Files.isRegularFile(watermarkFile)) {
            return Optional.empty();
        }
        Optional<Long> watermark = readWatermark(watermarkFile);
        Optional<State> contents = parseStateContents(file);
        if (watermark.isEmpty() || contents.isEmpty()) {
            return Optional.empty();
        }
        return contents.get().sequence() == watermark.get() ? contents : Optional.empty();
    }

    private static Optional<State> parseStateContents(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(file.toFile());
            Optional<Set<UUID>> observed = parseRequiredUuidList(yaml, KEY_OBSERVED);
            Optional<Set<UUID>> pending = parseRequiredUuidList(yaml, KEY_PENDING);
            Optional<Set<UUID>> autoAdded = parseRequiredUuidList(yaml, KEY_AUTO_ADDED);
            if (observed.isEmpty() || pending.isEmpty() || autoAdded.isEmpty()) {
                return Optional.empty();
            }
            Object sequenceValue = yaml.get(KEY_SEQUENCE);
            if (!isIntegralNumber(sequenceValue)) {
                return Optional.empty();
            }
            long sequence = ((Number) sequenceValue).longValue();
            if (sequence < 0) {
                return Optional.empty();
            }
            return Optional.of(new State(observed.get(), pending.get(), autoAdded.get(), sequence));
        } catch (IOException | InvalidConfigurationException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static boolean isIntegralNumber(Object value) {
        return value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long;
    }

    private static Optional<Set<UUID>> parseRequiredUuidList(YamlConfiguration yaml, String key) {
        Object value = yaml.get(key);
        if (value == null) {
            return Optional.empty();
        }
        return parseUuidListValue(value);
    }

    private static Optional<Set<UUID>> parseUuidListValue(Object value) {
        if (!(value instanceof List<?> list)) {
            return Optional.empty();
        }
        Set<UUID> uuids = new LinkedHashSet<>();
        for (Object entry : list) {
            if (!(entry instanceof String text) || text.isBlank()) {
                return Optional.empty();
            }
            try {
                uuids.add(UUID.fromString(text.strip()));
            } catch (IllegalArgumentException ex) {
                return Optional.empty();
            }
        }
        return Optional.of(uuids);
    }

    private static Optional<Long> readWatermark(Path watermarkFile) {
        try {
            String text = Files.readString(watermarkFile, StandardCharsets.UTF_8).strip();
            return Optional.of(Long.parseLong(text));
        } catch (IOException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static boolean writeWatermark(Path watermarkFile, long sequence) {
        try {
            Path dir = watermarkFile.getParent();
            if (dir == null) {
                return false;
            }
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, watermarkFile.getFileName() + ".", ".tmp");
            try {
                Files.writeString(tmp, Long.toString(sequence) + "\n", StandardCharsets.UTF_8);
                try {
                    Files.move(
                            tmp,
                            watermarkFile,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, watermarkFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return readWatermark(watermarkFile).map(read -> read == sequence).orElse(false);
        } catch (IOException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * Reads the independent operator exclusion list. The file must exist explicitly (an operator
     * creates it, possibly with an empty list): missing, directory, wrong type, bad entries, or a
     * sequence below the recorded high-water mark are all unknown (fail-closed).
     */
    public static Optional<ExclusionsRead> readExclusions(Path file) {
        if (file == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(file.toFile());
            Object listValue = yaml.get(KEY_EXCLUDED);
            if (listValue == null) {
                return Optional.empty();
            }
            Optional<Set<UUID>> uuids = parseUuidListValue(listValue);
            if (uuids.isEmpty()) {
                return Optional.empty();
            }
            // The sequence is mandatory: an exclusions file without one is unknown (fail-closed),
            // and only integral values are accepted (1.5-style decimals are corrupt).
            Object sequenceValue = yaml.get(KEY_EXCLUDED_SEQUENCE);
            if (!isIntegralNumber(sequenceValue)) {
                return Optional.empty();
            }
            long sequence = ((Number) sequenceValue).longValue();
            if (sequence < 0) {
                return Optional.empty();
            }
            return Optional.of(new ExclusionsRead(uuids.get(), sequence));
        } catch (IOException | InvalidConfigurationException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    /** Convenience view of {@link #readExclusions} returning only the UUID set. */
    public static Optional<Set<UUID>> readExclusionsFile(Path file) {
        return readExclusions(file).map(ExclusionsRead::uuids);
    }

    /**
     * Production exclusions port over a file, guarding the operator sequence with an independent
     * watermark sibling ({@code <exclusions-file>.watermark}). A rolled-back sequence (for
     * example after restoring an old exclusions file) reads as unknown.
     */
    public static ExclusionsPort fileExclusionsPort(Path exclusionsFile) {
        Objects.requireNonNull(exclusionsFile, "exclusionsFile");
        Path absolute = exclusionsFile.toAbsolutePath();
        Path watermark = absolute.resolveSibling(absolute.getFileName() + ".watermark");
        return new ExclusionsPort() {
            private long highWater = -1;
            private boolean watermarkBroken;

            @Override
            public synchronized Optional<ExclusionsRead> readExcluded() {
                if (watermarkBroken) {
                    return Optional.empty();
                }
                if (highWater < 0) {
                    if (Files.exists(watermark)) {
                        Optional<Long> stored = readWatermark(watermark);
                        if (stored.isEmpty()) {
                            watermarkBroken = true;
                            return Optional.empty();
                        }
                        highWater = stored.get();
                    } else {
                        highWater = 0;
                    }
                }
                Optional<ExclusionsRead> read = readExclusions(absolute);
                if (read.isEmpty()) {
                    return Optional.empty();
                }
                long sequence = read.get().sequence();
                if (sequence < highWater) {
                    return Optional.empty();
                }
                if (sequence > highWater) {
                    highWater = sequence;
                    if (!writeWatermark(watermark, sequence)) {
                        // Latch broken: without a durable high-water mark every later read is
                        // unknown until restart, never silently accepted from memory alone.
                        watermarkBroken = true;
                        return Optional.empty();
                    }
                }
                return read;
            }
        };
    }

    /**
     * Reflection-based DiscordSRV authority. The manager object is resolved per call through
     * {@code linkManagerSupplier} (null when DiscordSRV is absent), so this class never links
     * DiscordSRV types. Discord ids are compared in memory only and never logged.
     */
    public static LinkAuthority discordSrvAuthority(
            Supplier<Object> linkManagerSupplier,
            BooleanSupplier subscribedSupplier,
            LongSupplier generationSupplier) {
        Objects.requireNonNull(linkManagerSupplier, "linkManagerSupplier");
        Objects.requireNonNull(subscribedSupplier, "subscribedSupplier");
        Objects.requireNonNull(generationSupplier, "generationSupplier");
        return new LinkAuthority() {
            @Override
            public Optional<String> discordIdOf(UUID minecraftUuid) {
                Object manager = safeManager(linkManagerSupplier);
                if (manager == null || minecraftUuid == null) {
                    return Optional.empty();
                }
                try {
                    Object id =
                            manager.getClass()
                                    .getMethod("getDiscordId", UUID.class)
                                    .invoke(manager, minecraftUuid);
                    if (id == null) {
                        return Optional.empty();
                    }
                    String text = String.valueOf(id).strip();
                    return text.isEmpty() ? Optional.empty() : Optional.of(text);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                    return Optional.empty();
                }
            }

            @Override
            public Optional<UUID> uuidOfDiscord(String discordId) {
                Object manager = safeManager(linkManagerSupplier);
                if (manager == null || discordId == null || discordId.isBlank()) {
                    return Optional.empty();
                }
                try {
                    Object uuid =
                            manager.getClass()
                                    .getMethod("getUuid", String.class)
                                    .invoke(manager, discordId.strip());
                    if (uuid == null) {
                        return Optional.empty();
                    }
                    if (uuid instanceof UUID parsed) {
                        return Optional.of(parsed);
                    }
                    return Optional.of(UUID.fromString(String.valueOf(uuid).strip()));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                    return Optional.empty();
                }
            }

            @Override
            public boolean isSubscribedToCurrentGeneration() {
                try {
                    return subscribedSupplier.getAsBoolean();
                } catch (RuntimeException | LinkageError ex) {
                    return false;
                }
            }

            @Override
            public boolean isCurrentManager(Object managerToken) {
                return managerToken != null && managerToken == safeManager(linkManagerSupplier);
            }

            @Override
            public long currentGeneration() {
                try {
                    return generationSupplier.getAsLong();
                } catch (RuntimeException | LinkageError ex) {
                    return -1L;
                }
            }
        };
    }

    /**
     * Production history port: completeness requires the append-only backend, a supported
     * DiscordSRV version, and the durable attach-time baseline.
     */
    public static HistoryPort discordSrvHistoryPort(
            Supplier<Object> linkManagerSupplier,
            Supplier<String> versionSupplier,
            Supplier<Path> aofPathSupplier,
            Path baselineFile) {
        Objects.requireNonNull(linkManagerSupplier, "linkManagerSupplier");
        Objects.requireNonNull(versionSupplier, "versionSupplier");
        Objects.requireNonNull(aofPathSupplier, "aofPathSupplier");
        Objects.requireNonNull(baselineFile, "baselineFile");
        return new HistoryPort() {
            @Override
            public DiscordSrvLinkHistory.Result evaluate(UUID minecraftUuid, String discordId) {
                Object manager = safeManager(linkManagerSupplier);
                if (manager == null || minecraftUuid == null) {
                    return DiscordSrvLinkHistory.Result.unknown();
                }
                try {
                    Path aof = aofPathSupplier.get();
                    if (aof == null) {
                        return DiscordSrvLinkHistory.Result.unknown();
                    }
                    DiscordSrvLinkHistory.CompletenessContext context =
                            new DiscordSrvLinkHistory.CompletenessContext(
                                    manager.getClass().getSimpleName(),
                                    safeVersion(versionSupplier),
                                    DiscordSrvLinkHistory.loadBaseline(baselineFile));
                    return DiscordSrvLinkHistory.evaluate(aof, minecraftUuid, discordId, context);
                } catch (RuntimeException | LinkageError ex) {
                    return DiscordSrvLinkHistory.Result.unknown();
                }
            }

            @Override
            public boolean establishBaseline() {
                Object manager = safeManager(linkManagerSupplier);
                if (manager == null) {
                    return false;
                }
                try {
                    Path aof = aofPathSupplier.get();
                    if (aof == null) {
                        return false;
                    }
                    return DiscordSrvLinkHistory.establishBaseline(
                            baselineFile,
                            aof,
                            manager.getClass().getSimpleName(),
                            safeVersion(versionSupplier));
                } catch (RuntimeException | LinkageError ex) {
                    return false;
                }
            }
        };
    }

    private static String safeVersion(Supplier<String> versionSupplier) {
        try {
            String version = versionSupplier.get();
            return version == null ? "" : version.strip();
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    /**
     * Reads the full linked-account UUID snapshot from a DiscordSRV account link manager via
     * reflection ({@code getLinkedAccounts} values). Any failure is an unknown snapshot.
     */
    public static Optional<Set<UUID>> linkedUuidsOf(Object linkManager) {
        if (linkManager == null) {
            return Optional.empty();
        }
        try {
            Object accounts = linkManager.getClass().getMethod("getLinkedAccounts").invoke(linkManager);
            if (!(accounts instanceof Map<?, ?> map)) {
                return Optional.empty();
            }
            Set<UUID> uuids = new LinkedHashSet<>();
            for (Object value : map.values()) {
                if (value == null) {
                    return Optional.empty();
                }
                if (value instanceof UUID uuid) {
                    uuids.add(uuid);
                } else {
                    uuids.add(UUID.fromString(String.valueOf(value).strip()));
                }
            }
            return Optional.of(uuids);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private static Object safeManager(Supplier<Object> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private boolean linkMatches(UUID uuid, String eventDiscordId) {
        if (eventDiscordId == null || eventDiscordId.isBlank()) {
            return false;
        }
        String eventId = eventDiscordId.strip();
        Optional<String> current;
        Optional<UUID> reverse;
        try {
            current = authority.discordIdOf(uuid);
            reverse = authority.uuidOfDiscord(eventId);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
        return current != null
                && current.isPresent()
                && current.get().equals(eventId)
                && reverse != null
                && reverse.isPresent()
                && reverse.get().equals(uuid);
    }

    private boolean isEnabledNow() {
        try {
            return enabledSupplier.getAsBoolean();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private boolean isSubscribedNow() {
        try {
            return authority.isSubscribedToCurrentGeneration();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private Optional<ExclusionsRead> readExclusionsNow() {
        try {
            Optional<ExclusionsRead> read = exclusions.readExcluded();
            return read == null ? Optional.empty() : read;
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private DiscordSrvLinkHistory.Result safeHistory(UUID uuid, String discordId) {
        try {
            return history.evaluate(uuid, discordId);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private boolean isWhitelistedNow(UUID uuid) {
        try {
            return whitelist.isWhitelisted(uuid);
        } catch (RuntimeException | LinkageError ex) {
            return true; // unknown membership: treat as already present (never grant blind)
        }
    }

    private Set<UUID> snapshotNow() {
        try {
            Set<UUID> snapshot = whitelist.snapshotWhitelistedUuids();
            return snapshot == null ? null : new LinkedHashSet<>(snapshot);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private void logOutcome(Outcome outcome) {
        String message =
                "whitelist-auto-add outcome="
                        + outcome.name()
                        + " observed="
                        + observed.size()
                        + " pending="
                        + pending.size()
                        + " autoAdded="
                        + autoAdded.size();
        if (outcome == Outcome.GRANTED || outcome == Outcome.PENDING_UNCONFIRMED) {
            logger.info(message);
        } else {
            logger.fine(message);
        }
        if (outcome == Outcome.PENDING_UNCONFIRMED) {
            logger.warning(
                    "whitelist-auto-add left pending without confirmation (never retried, never reported as success)");
        }
    }

    private static UUID safeUuid(OfflinePlayer player) {
        if (player == null) {
            return null;
        }
        try {
            return player.getUniqueId();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }
}
