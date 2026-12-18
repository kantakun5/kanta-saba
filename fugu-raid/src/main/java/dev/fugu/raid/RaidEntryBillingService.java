package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Fail-closed non-blocking high-stakes SINK entry billing and tier cooldown service backed by
 * {@code FuguCore} {@code CurrencyService}, with party preflight, atomic compensation refund on
 * explicit failure or {@code COMMIT_UNKNOWN}/timeout, and idempotent cancellation refunds.
 *
 * <p>B-230 (L2) hardening: every entry charge belongs to a per-player <em>attempt</em> identified by
 * a durable, journaled attempt sequence ({@code raid:entry:<runId>:<playerId>#a<seq>} /
 * {@code raid:entry_refund:<runId>:<playerId>#a<seq>}). The idempotency key never depends on the
 * human-readable reason, so a refunded member can re-join the same run under a fresh attempt id
 * instead of dying on {@code IDEMPOTENCY_CONFLICT}. A new attempt id is issued only after the
 * previous attempt is definitively resolved (refunded, explicitly rejected, cancelled before
 * charge, or entered); unresolved attempts (in-flight / unknown / refund-pending) block new charges
 * for that run+player and keep the original id for reconciliation.
 *
 * <p>Refunds are durable obligations: an obligation is journaled before posting, posted with a
 * single-flight guard and bounded exponential-backoff retries (same idempotency key, so a lost
 * response can never double-credit), and is never deleted or expired merely because posting failed.
 * Only the in-memory <em>completed</em>-refund fast cache is bounded; evicting from it cannot lose
 * an obligation or a completion record because attempt state remains authoritative in the journal.
 */
public final class RaidEntryBillingService implements AutoCloseable {
    /** Max refund posts per retry round before the obligation backs off for a long pause (still retained). */
    public static final int MAX_REFUND_POST_ATTEMPTS_PER_ROUND = 5;
    static final long REFUND_EXHAUSTED_PAUSE_MS = TimeUnit.MINUTES.toMillis(30);
    static final int DEFAULT_COMPLETED_REFUND_CACHE_CAPACITY = 4096;

    private static String sanitize(String value) {
        return value == null ? "" : value.replace('\t', '_').replace('\n', '_').replace('\r', '_');
    }

    private static String b64(String value) {
        if (value == null || value.isEmpty()) return "";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String value) {
        if (value == null || value.isEmpty()) return "";
        try {
            return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return value;
        }
    }

    public enum PostingOutcome {
        COMMITTED,
        EXPLICIT_REJECTED,
        OUTCOME_UNKNOWN
    }

    /** Lifecycle of one entry attempt. Terminal-resolved states allow issuing the next attempt id. */
    public enum AttemptState {
        /** Created (possibly as a cancellation placeholder) but no charge posted yet. */
        NEW,
        /** Charge posted to Core; response not yet received. */
        CHARGING,
        /** Charge definitively committed; player has not entered yet. */
        COMMITTED,
        /** Charge outcome unknown (timeout/lost response); held for reconciliation, never auto-refunded. */
        UNKNOWN,
        /** Refund obligation exists but is not yet confirmed committed by Core. */
        REFUND_PENDING,
        /** Refund confirmed committed by Core. Terminal-resolved. */
        REFUNDED,
        /** Charge definitively rejected by Core (0 minor debited). Terminal-resolved. */
        REJECTED,
        /** Player entered the run. Terminal-resolved. */
        ENTERED,
        /** Cancellation intent resolved before any charge was posted. Terminal-resolved. */
        CANCELLED_NO_CHARGE
    }

    public enum CancellationRegistration {
        /** Intent attached to a live (charging/committed/unknown/refund-pending) attempt. */
        RECORDED_ON_LIVE_ATTEMPT,
        /** No live charge yet; intent recorded so the next charge in this run+player is aborted pre-post. */
        RECORDED_AWAITING_CHARGE
    }

    /** Whether the Core effective minor-per-coin could be matched against raid config. */
    public enum CurrencyUnitStatus {
        MATCH,
        MISMATCH,
        UNVERIFIABLE
    }

    public enum UnknownResolution {
        STILL_UNKNOWN,
        NOW_COMMITTED,
        NOW_REJECTED_NO_CHARGE,
        NO_UNKNOWN_ATTEMPT
    }

    public record ReconcileOutcome(UnknownResolution resolution, String chargeIdempotencyKey) {}

    /** Caller-supplied eligibility re-check used just before actual entry (membership/ready/online/...). */
    @FunctionalInterface
    public interface EntryEligibility {
        boolean isEligible(UUID playerId);
    }

    /**
     * Outcome of {@link #revalidateBeforeEntry}. Only {@code eligibleToEnter} players hold a confirmed
     * committed charge and may enter now; everyone else must not enter under this attempt.
     */
    public record RevalidationResult(
            List<UUID> eligibleToEnter,
            List<UUID> refundEnqueued,
            List<UUID> heldUnknown,
            List<UUID> heldInFlight,
            List<UUID> ineligibleUncharged) {
        public RevalidationResult {
            eligibleToEnter = eligibleToEnter == null ? List.of() : List.copyOf(eligibleToEnter);
            refundEnqueued = refundEnqueued == null ? List.of() : List.copyOf(refundEnqueued);
            heldUnknown = heldUnknown == null ? List.of() : List.copyOf(heldUnknown);
            heldInFlight = heldInFlight == null ? List.of() : List.copyOf(heldInFlight);
            ineligibleUncharged = ineligibleUncharged == null ? List.of() : List.copyOf(ineligibleUncharged);
        }
    }

    public record ChargeResult(boolean ok, String reason) {
        public static ChargeResult success() {
            return new ChargeResult(true, "");
        }

        public static ChargeResult reject(String reason) {
            return new ChargeResult(false, reason);
        }
    }

    /** Mutable attempt record; every field is guarded by {@link #lock}. */
    private static final class AttemptRecord {
        final String runId;
        final UUID playerId;
        final int seq;
        String tierName = "";
        String currencyId = "";
        long minorCost;
        String chargeReason = "";
        String refundReason = "";
        AttemptState state = AttemptState.NEW;
        boolean cancelRequested;
        int refundAttempts;
        long refundNextRetryAtMs;
        boolean refundInFlight;
        boolean reconcileInFlight;
        boolean refundExhausted;

        AttemptRecord(String runId, UUID playerId, int seq) {
            this.runId = runId;
            this.playerId = playerId;
            this.seq = seq;
        }

        String chargeIdem() {
            return "raid:entry:" + runId + ":" + playerId + "#a" + seq;
        }

        String refundIdem() {
            return "raid:entry_refund:" + runId + ":" + playerId + "#a" + seq;
        }

        boolean isTerminalResolved() {
            return state == AttemptState.REFUNDED
                    || state == AttemptState.REJECTED
                    || state == AttemptState.ENTERED
                    || state == AttemptState.CANCELLED_NO_CHARGE;
        }

        boolean isUnresolved() {
            return !isTerminalResolved();
        }
    }

    private record RefundPost(UUID playerId, String currencyId, long minor, String idem, String reason) {}

    private record ChargePost(UUID playerId, String currencyId, long minor, String idem, String reason) {}

    private enum AcquisitionStatus {
        READY,
        ALREADY_COMMITTED,
        IN_FLIGHT,
        UNKNOWN_HOLD,
        REFUND_PENDING_HOLD,
        ENTERED_CONFLICT,
        CANCELLED
    }

    private record Acquisition(AttemptRecord attempt, AcquisitionStatus status) {}

    interface BillingGateway {
        boolean isEconomyActive();

        CompletableFuture<Long> getBalanceMinorAsync(UUID playerId, String currencyId);

        CompletableFuture<PostingOutcome> postSinkChargeAsync(
                UUID playerId,
                String currencyId,
                long minorCost,
                String idempotencyKey,
                String reason);

        CompletableFuture<PostingOutcome> postSourceRefundAsync(
                UUID playerId,
                String currencyId,
                long minorAmount,
                String idempotencyKey,
                String reason);

        /**
         * Authoritative reconciliation of a charge whose original outcome was unknown. Implementations
         * must answer with the already-fixed idempotency key/payload only (never a fresh key):
         * {@code COMMITTED} = the charge is (now) committed exactly once, {@code EXPLICIT_REJECTED} =
         * definitively never charged, {@code OUTCOME_UNKNOWN} = still unresolved. The default is
         * fail-closed (always unknown). The production Core bridge re-posts the identical sink charge,
         * which Core resolves as an idempotent replay.
         */
        default CompletableFuture<PostingOutcome> reconcileChargeAsync(
                UUID playerId,
                String currencyId,
                long minorCost,
                String idempotencyKey,
                String reason) {
            return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
        }

        /**
         * Core effective minor-per-coin probe. {@code <= 0} means unverifiable; a positive value is
         * compared against {@code RaidConfig.minorPerCoin()} for new charges only. The production
         * bridge ({@code CoreBridge}) reads the FuguCore plugin config {@code currency-scale}
         * (the Core {@code CurrencyService} API exposes no scale query).
         */
        default long probeMinorPerCoin() {
            return -1L;
        }
    }

    /**
     * Filesystem seam for the billing journal so tests can inject write/read failures. Production
     * uses {@link NioJournalFileOps}. Any {@link IOException} (or unchecked failure) from these
     * methods flips the service into fail-closed degraded mode (see {@link #isJournalDegraded()}).
     */
    interface JournalFileOps {
        boolean exists(Path path);

        long size(Path path) throws IOException;

        List<String> readAllLines(Path path) throws IOException;

        void append(Path path, String content) throws IOException;

        void writeAtomically(Path path, String content) throws IOException;

        void copy(Path source, Path target) throws IOException;

        /** Last byte of the file, or {@code -1} when missing/empty. */
        int lastByte(Path path) throws IOException;
    }

    static final class NioJournalFileOps implements JournalFileOps {
        @Override
        public boolean exists(Path path) {
            return Files.exists(path);
        }

        @Override
        public long size(Path path) throws IOException {
            return Files.size(path);
        }

        @Override
        public List<String> readAllLines(Path path) throws IOException {
            return Files.readAllLines(path, StandardCharsets.UTF_8);
        }

        @Override
        public void append(Path path, String content) throws IOException {
            Path parent = path.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.writeString(
                    path, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }

        @Override
        public void copy(Path source, Path target) throws IOException {
            Files.copy(source, target);
        }

        @Override
        public int lastByte(Path path) throws IOException {
            if (!Files.exists(path)) return -1;
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(path.toFile(), "r")) {
                long length = raf.length();
                if (length == 0L) return -1;
                raf.seek(length - 1L);
                return raf.read();
            }
        }

        @Override
        public void writeAtomically(Path path, String content) throws IOException {
            Path parent = path.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temp, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private final RaidConfig config;
    private final RaidStatsStore statsStore;
    private final Logger logger;
    private final BillingGateway gateway;
    private final LongSupplier epochMsClock;
    private final Path journalPath;
    private final JournalFileOps journalFileOps;
    private final int completedRefundCacheCapacity;
    /** Fail-closed latch set on any journal IO failure; guarded by {@link #lock}. */
    private boolean journalDegraded;
    /**
     * Set only when the journal could not be <em>read</em> at startup. In-memory state is then
     * incomplete, so appends/compaction must never touch the original file (a fresh instance would
     * otherwise reuse attempt sequences of obligations still recorded in the unread file). Guarded
     * by {@link #lock}; cleared only by constructing a new instance that reads successfully.
     */
    private boolean journalReadFailed;

    private final Object lock = new Object();
    private final Map<String, AttemptRecord> attemptsByKey = new HashMap<>();
    private final Map<String, AttemptRecord> latestByRunPlayer = new HashMap<>();
    /** Bounded fast-path cache of completed refund keys only; never consulted for pending obligations. */
    private final LinkedHashMap<String, Boolean> completedRefundCache =
            new LinkedHashMap<>(16, 0.75f, true);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean currencyUnverifiableWarned = new AtomicBoolean(false);
    private ScheduledExecutorService retryScheduler;

    public RaidEntryBillingService(JavaPlugin plugin, RaidConfig config, RaidStatsStore statsStore) {
        this(
                config,
                statsStore,
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                null,
                System::currentTimeMillis,
                resolveJournalPath(plugin),
                DEFAULT_COMPLETED_REFUND_CACHE_CAPACITY,
                true,
                null);
    }

    private static Path resolveJournalPath(JavaPlugin plugin) {
        try {
            java.io.File folder = plugin.getDataFolder();
            if (folder == null) return null;
            return folder.toPath().resolve("raid-entry-billing-journal.tsv");
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    RaidEntryBillingService(
            RaidConfig config,
            RaidStatsStore statsStore,
            Logger logger,
            BillingGateway gateway,
            LongSupplier epochMsClock) {
        this(
                config,
                statsStore,
                logger,
                gateway,
                epochMsClock,
                null,
                DEFAULT_COMPLETED_REFUND_CACHE_CAPACITY,
                false,
                null);
    }

    RaidEntryBillingService(
            RaidConfig config,
            RaidStatsStore statsStore,
            Logger logger,
            BillingGateway gateway,
            LongSupplier epochMsClock,
            Path journalPath,
            int completedRefundCacheCapacity) {
        this(
                config,
                statsStore,
                logger,
                gateway,
                epochMsClock,
                journalPath,
                completedRefundCacheCapacity,
                false,
                null);
    }

    RaidEntryBillingService(
            RaidConfig config,
            RaidStatsStore statsStore,
            Logger logger,
            BillingGateway gateway,
            LongSupplier epochMsClock,
            Path journalPath,
            int completedRefundCacheCapacity,
            JournalFileOps journalFileOps) {
        this(
                config,
                statsStore,
                logger,
                gateway,
                epochMsClock,
                journalPath,
                completedRefundCacheCapacity,
                false,
                journalFileOps);
    }

    private RaidEntryBillingService(
            RaidConfig config,
            RaidStatsStore statsStore,
            Logger logger,
            BillingGateway gateway,
            LongSupplier epochMsClock,
            Path journalPath,
            int completedRefundCacheCapacity,
            boolean enableScheduler,
            JournalFileOps journalFileOps) {
        this.config = Objects.requireNonNull(config, "config");
        this.statsStore = statsStore;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.gateway = gateway;
        this.epochMsClock = Objects.requireNonNull(epochMsClock, "epochMsClock");
        this.journalPath = journalPath;
        this.journalFileOps = journalFileOps != null ? journalFileOps : new NioJournalFileOps();
        this.completedRefundCacheCapacity = Math.max(16, completedRefundCacheCapacity);
        if (journalPath != null) {
            loadJournal();
        }
        if (enableScheduler && !closed.get()) {
            retryScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "raid-entry-billing-retry");
                thread.setDaemon(true);
                return thread;
            });
            retryScheduler.scheduleWithFixedDelay(
                    () -> {
                        if (closed.get()) return;
                        try {
                            retryPendingRefunds();
                        } catch (RuntimeException ex) {
                            logger.log(Level.WARNING, "Scheduled entry-refund retry failed", ex);
                        }
                        try {
                            reconcileAllUnknownChargesAsync();
                        } catch (RuntimeException ex) {
                            logger.log(Level.WARNING, "Scheduled unknown-charge reconciliation failed", ex);
                        }
                    },
                    10,
                    10,
                    TimeUnit.SECONDS);
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Basic queries / status
    // -------------------------------------------------------------------------------------------------

    public boolean requiresCharge(RaidTier tier) {
        return config.entryChargeEnabled()
                && tier != null
                && tier.entryCostCoins() > 0L
                && config.minorPerCoin() > 0L;
    }

    /** Current attempt state for run+player, if any attempt was ever issued. */
    public Optional<AttemptState> attemptState(String runId, UUID playerId) {
        if (runId == null || playerId == null) return Optional.empty();
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest == null ? Optional.empty() : Optional.of(latest.state);
        }
    }

    /** True while the latest attempt is unresolved (new/charging/committed/unknown/refund-pending). */
    public boolean hasUnresolvedAttempt(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.isUnresolved();
        }
    }

    /** Idempotency key of the unresolved latest attempt (for operator reconciliation messages). */
    public Optional<String> unresolvedChargeIdempotencyKey(String runId, UUID playerId) {
        if (runId == null || playerId == null) return Optional.empty();
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.isUnresolved()
                    ? Optional.of(latest.chargeIdem())
                    : Optional.empty();
        }
    }

    public boolean isCancellationRequested(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.cancelRequested;
        }
    }

    public int pendingRefundCount() {
        synchronized (lock) {
            int count = 0;
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.REFUND_PENDING) count++;
            }
            return count;
        }
    }

    public int pendingUnknownChargeCount() {
        synchronized (lock) {
            int count = 0;
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.UNKNOWN) count++;
            }
            return count;
        }
    }

    /**
     * Compares the Core effective minor-per-coin (when probeable) with {@code config.minorPerCoin()}.
     * Existing attempts/obligations always keep their journaled minor amount; this gate only guards
     * <em>new</em> charges. The production probe reads FuguCore's {@code currency-scale} config
     * (see {@code CoreBridge.probeMinorPerCoin()}). Per the locked audit contract, when the
     * effective unit cannot be verified the status is {@link CurrencyUnitStatus#UNVERIFIABLE} and
     * new charges are stopped fail-closed here as well (only {@link CurrencyUnitStatus#MATCH}
     * proceeds); existing attempts keep their journaled amounts.
     */
    public CurrencyUnitStatus currencyUnitStatus() {
        long probe;
        try {
            probe = gateway != null ? gateway.probeMinorPerCoin() : CoreBridge.probeMinorPerCoin();
        } catch (RuntimeException | LinkageError ex) {
            probe = -1L;
        }
        if (probe <= 0L) {
            if (currencyUnverifiableWarned.compareAndSet(false, true)) {
                logger.warning(
                        "Raid entry currency unit is UNVERIFIABLE (FuguCore currency-scale unavailable); "
                                + "new charges are stopped fail-closed until the unit verifies against "
                                + "RaidConfig.minorPerCoin()="
                                + config.minorPerCoin()
                                + ". Existing attempts keep their journaled amounts.");
            }
            return CurrencyUnitStatus.UNVERIFIABLE;
        }
        return probe == config.minorPerCoin() ? CurrencyUnitStatus.MATCH : CurrencyUnitStatus.MISMATCH;
    }

    /**
     * Fail-closed gate for brand-new charges: requires a verified currency-unit match and a healthy
     * billing journal. {@code UNVERIFIABLE} units and a degraded journal both stop new charges;
     * existing obligations/attempts are unaffected.
     */
    public boolean canStartNewCharge() {
        return !isJournalDegraded() && currencyUnitStatus() == CurrencyUnitStatus.MATCH;
    }

    public CompletableFuture<Long> fetchBalanceMinorAsync(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(-1L);
        }
        if (gateway == null && !isEconomyAvailable()) {
            return CompletableFuture.completedFuture(-1L);
        }
        return queryBalanceMinorAsync(playerId, config.entryCurrencyId());
    }

    public boolean isChargedForRun(String runId, UUID playerId) {
        if (runId == null || playerId == null) {
            return false;
        }
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.state == AttemptState.COMMITTED;
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Cancellation intent (STARTING / during billing) and pre-entry revalidation
    // -------------------------------------------------------------------------------------------------

    /**
     * Records a leave/cancel intent for run+player even while billing is still in flight. Effects by
     * attempt state: {@code NEW} → intent recorded, the charge will be aborted before posting;
     * {@code CHARGING} → intent recorded, a committed outcome is refunded immediately on completion
     * (an unknown outcome stays held for reconciliation); {@code COMMITTED} → a refund obligation is
     * enqueued at once; {@code UNKNOWN} → intent recorded for the reconciliation outcome;
     * {@code REFUND_PENDING} → intent recorded (refund already owed). If no live attempt exists a
     * journaled placeholder attempt carries the intent so a charge racing this call cannot slip in.
     * The run's displayed state (e.g. IDLE after abort) is never conflated with billing resolution:
     * callers must still consult {@link #hasUnresolvedAttempt} / {@link #pendingUnknownChargeCount()}.
     */
    public CancellationRegistration requestCancellation(String runId, UUID playerId) {
        if (runId == null || runId.isBlank() || playerId == null) {
            return CancellationRegistration.RECORDED_ON_LIVE_ATTEMPT;
        }
        AttemptRecord toPump = null;
        CancellationRegistration registration;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null || latest.isTerminalResolved()) {
                int seq = latest == null ? 1 : latest.seq + 1;
                AttemptRecord placeholder = new AttemptRecord(runId, playerId, seq);
                placeholder.cancelRequested = true;
                registerAttemptLocked(placeholder);
                persistLocked(placeholder);
                registration = CancellationRegistration.RECORDED_AWAITING_CHARGE;
            } else {
                latest.cancelRequested = true;
                if (latest.state == AttemptState.COMMITTED) {
                    toPump = enqueueRefundLocked(latest, "raid_entry_cancel_requested");
                }
                persistLocked(latest);
                registration = latest.state == AttemptState.NEW
                        ? CancellationRegistration.RECORDED_AWAITING_CHARGE
                        : CancellationRegistration.RECORDED_ON_LIVE_ATTEMPT;
            }
        }
        if (toPump != null) {
            pumpRefunds(List.of(toPump), true);
        }
        return registration;
    }

    /** Alias for {@link #requestCancellation} expressing the {@code /raid leave} use case. */
    public CancellationRegistration recordLeaveIntent(String runId, UUID playerId) {
        return requestCancellation(runId, playerId);
    }

    /**
     * Must be called by the run service immediately before teleporting/charging entry is finalized:
     * re-checks membership/readiness/online/etc. against live state. Players whose eligibility fails
     * and whose charge already committed get a refund obligation under the same durable refund id;
     * unknown charges are held (never entered, never blind-refunded); in-flight attempts are
     * cancelled and held. Players without a committed charge are never reported as eligible.
     */
    public RevalidationResult revalidateBeforeEntry(
            String runId, RaidTier tier, List<UUID> candidateIds, EntryEligibility eligibility) {
        if (runId == null || runId.isBlank() || candidateIds == null || candidateIds.isEmpty()) {
            return new RevalidationResult(List.of(), List.of(), List.of(), List.of(), List.of());
        }
        List<UUID> eligible = new ArrayList<>();
        List<UUID> refundEnqueued = new ArrayList<>();
        List<UUID> heldUnknown = new ArrayList<>();
        List<UUID> heldInFlight = new ArrayList<>();
        List<UUID> ineligibleUncharged = new ArrayList<>();
        List<AttemptRecord> toPump = new ArrayList<>();
        List<UUID> unique = new ArrayList<>(new LinkedHashSet<>(candidateIds));
        synchronized (lock) {
            for (UUID playerId : unique) {
                if (playerId == null) continue;
                boolean eligibleNow = eligibility == null || eligibility.isEligible(playerId);
                AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
                if (latest == null) {
                    ineligibleUncharged.add(playerId);
                    continue;
                }
                switch (latest.state) {
                    case COMMITTED -> {
                        if (!eligibleNow || latest.cancelRequested) {
                            toPump.add(enqueueRefundLocked(latest, "raid_entry_revalidation_refund"));
                            refundEnqueued.add(playerId);
                        } else {
                            eligible.add(playerId);
                        }
                    }
                    case ENTERED -> {
                        if (eligibleNow && !latest.cancelRequested) {
                            eligible.add(playerId);
                        } else {
                            ineligibleUncharged.add(playerId);
                        }
                    }
                    case CHARGING -> {
                        if (!eligibleNow) latest.cancelRequested = true;
                        persistLocked(latest);
                        heldInFlight.add(playerId);
                    }
                    case UNKNOWN -> {
                        if (!eligibleNow) latest.cancelRequested = true;
                        persistLocked(latest);
                        heldUnknown.add(playerId);
                    }
                    case REFUND_PENDING -> {
                        if (!eligibleNow) latest.cancelRequested = true;
                        persistLocked(latest);
                        refundEnqueued.add(playerId);
                    }
                    case NEW -> {
                        if (latest.cancelRequested) {
                            latest.state = AttemptState.CANCELLED_NO_CHARGE;
                            persistLocked(latest);
                        } else {
                            latest.cancelRequested = !eligibleNow;
                            persistLocked(latest);
                            if (!eligibleNow) latest.state = AttemptState.CANCELLED_NO_CHARGE;
                            persistLocked(latest);
                        }
                        ineligibleUncharged.add(playerId);
                    }
                    case REFUNDED, REJECTED, CANCELLED_NO_CHARGE -> ineligibleUncharged.add(playerId);
                }
            }
        }
        if (!toPump.isEmpty()) {
            pumpRefunds(toPump, true);
        }
        return new RevalidationResult(eligible, refundEnqueued, heldUnknown, heldInFlight, ineligibleUncharged);
    }

    // -------------------------------------------------------------------------------------------------
    // Unknown-charge reconciliation
    // -------------------------------------------------------------------------------------------------

    /**
     * Reconciles the latest {@code UNKNOWN} charge for run+player using the stored idempotency key,
     * payload and reason (never a fresh key). A now-committed charge becomes {@code COMMITTED} (and is
     * immediately refund-obligated when cancellation was requested); a definitively rejected
     * reconciliation resolves the attempt as never-charged, allowing a fresh attempt id afterwards.
     * Still-unknown outcomes keep the hold: no entry and no new charge are permitted meanwhile.
     */
    public CompletableFuture<ReconcileOutcome> reconcileUnknownChargeAsync(String runId, UUID playerId) {
        if (runId == null || runId.isBlank() || playerId == null) {
            return CompletableFuture.completedFuture(new ReconcileOutcome(UnknownResolution.NO_UNKNOWN_ATTEMPT, ""));
        }
        ChargePost post;
        AttemptRecord attempt;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null || latest.state != AttemptState.UNKNOWN) {
                String key = latest != null && latest.isUnresolved() ? latest.chargeIdem() : "";
                return CompletableFuture.completedFuture(
                        new ReconcileOutcome(UnknownResolution.NO_UNKNOWN_ATTEMPT, key));
            }
            if (latest.reconcileInFlight) {
                return CompletableFuture.completedFuture(
                        new ReconcileOutcome(UnknownResolution.STILL_UNKNOWN, latest.chargeIdem()));
            }
            latest.reconcileInFlight = true;
            attempt = latest;
            post = new ChargePost(
                    latest.playerId, latest.currencyId, latest.minorCost, latest.chargeIdem(), latest.chargeReason);
        }
        return executeReconcileChargeSafeAsync(post)
                .thenApply(outcome -> {
                    AttemptRecord toPump = null;
                    UnknownResolution resolution;
                    synchronized (lock) {
                        attempt.reconcileInFlight = false;
                        if (outcome == PostingOutcome.COMMITTED) {
                            attempt.state = AttemptState.COMMITTED;
                            persistLocked(attempt);
                            resolution = UnknownResolution.NOW_COMMITTED;
                            if (attempt.cancelRequested) {
                                toPump = enqueueRefundLocked(attempt, "raid_entry_cancel_unknown_reconciled");
                            }
                        } else if (outcome == PostingOutcome.EXPLICIT_REJECTED) {
                            attempt.state = AttemptState.REJECTED;
                            persistLocked(attempt);
                            resolution = UnknownResolution.NOW_REJECTED_NO_CHARGE;
                        } else {
                            resolution = UnknownResolution.STILL_UNKNOWN;
                        }
                    }
                    if (toPump != null) {
                        pumpRefunds(List.of(toPump), true);
                    }
                    return new ReconcileOutcome(resolution, post.idem());
                });
    }

    /** Reconciles every held unknown charge; completes with how many were definitively resolved. */
    public CompletableFuture<Integer> reconcileAllUnknownChargesAsync() {
        List<AttemptRecord> unknowns = new ArrayList<>();
        synchronized (lock) {
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.UNKNOWN) unknowns.add(attempt);
            }
        }
        CompletableFuture<Integer> result = CompletableFuture.completedFuture(0);
        for (AttemptRecord attempt : unknowns) {
            result = result.thenCompose(count -> reconcileUnknownChargeAsync(attempt.runId, attempt.playerId)
                    .thenApply(outcome -> count
                            + (outcome.resolution() == UnknownResolution.STILL_UNKNOWN
                                            || outcome.resolution() == UnknownResolution.NO_UNKNOWN_ATTEMPT
                                    ? 0
                                    : 1))
                    .exceptionally(err -> count));
        }
        return result;
    }

    // -------------------------------------------------------------------------------------------------
    // Refund retry pumps
    // -------------------------------------------------------------------------------------------------

    /** Posts one bounded retry round for refund obligations whose backoff has elapsed. */
    public void retryPendingRefunds() {
        sweepDeferredRefunds();
        pumpAllPendingRefunds(false);
    }

    /**
     * Forces one bounded retry round now (ignores backoff timers and resets an exhausted round).
     * Obligations are still never dropped: exhausting the round only starts a long pause.
     */
    public void retryPendingRefundsNow() {
        sweepDeferredRefunds();
        pumpAllPendingRefunds(true);
    }

    /**
     * Re-drives refund obligations that were deferred (rolled back to {@code COMMITTED} with
     * {@code cancelRequested=true}) while the journal was degraded. A {@code COMMITTED} attempt with
     * a cancel intent always represents a refund owed (every {@code enqueueRefundLocked} caller
     * intends a refund), so on journal recovery — probe, successful write, periodic retry, or
     * startup load — these are re-enqueued under their durable attempt refund id and pumped exactly
     * once. No-op while still degraded/read-failed.
     */
    private void sweepDeferredRefunds() {
        List<AttemptRecord> deferred = new ArrayList<>();
        synchronized (lock) {
            if (journalDegraded) {
                tryRecoverJournalLocked();
            }
            if (journalDegraded || journalReadFailed) {
                return;
            }
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.COMMITTED && attempt.cancelRequested) {
                    deferred.add(attempt);
                }
            }
            for (AttemptRecord attempt : deferred) {
                enqueueRefundLocked(attempt, "raid_entry_deferred_refund_sweep");
            }
        }
        if (!deferred.isEmpty()) {
            logger.info("Re-driving " + deferred.size() + " deferred refund obligation(s) after journal recovery");
            pumpRefunds(deferred, true);
        }
    }

    private void pumpAllPendingRefunds(boolean force) {
        List<AttemptRecord> pending = new ArrayList<>();
        synchronized (lock) {
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.REFUND_PENDING) pending.add(attempt);
            }
        }
        pumpRefunds(pending, force);
    }

    private long refundBackoffMs(int failures) {
        long backoff = 1_000L << Math.min(Math.max(0, failures - 1), 6);
        return Math.min(backoff, TimeUnit.SECONDS.toMillis(60));
    }

    private void pumpRefunds(List<AttemptRecord> candidates, boolean force) {
        if (candidates == null || candidates.isEmpty()) return;
        List<RefundPost> posts = new ArrayList<>();
        List<AttemptRecord> owners = new ArrayList<>();
        long now = epochMsClock.getAsLong();
        synchronized (lock) {
            for (AttemptRecord attempt : candidates) {
                if (attempt.state != AttemptState.REFUND_PENDING || attempt.refundInFlight) continue;
                if (attempt.refundExhausted) {
                    if (force || now >= attempt.refundNextRetryAtMs) {
                        attempt.refundAttempts = 0;
                        attempt.refundExhausted = false;
                        attempt.refundNextRetryAtMs = now;
                        persistLocked(attempt);
                    } else {
                        continue;
                    }
                }
                if (!force && now < attempt.refundNextRetryAtMs) continue;
                attempt.refundInFlight = true;
                posts.add(new RefundPost(
                        attempt.playerId,
                        attempt.currencyId,
                        attempt.minorCost,
                        attempt.refundIdem(),
                        attempt.refundReason));
                owners.add(attempt);
            }
        }
        for (int i = 0; i < posts.size(); i++) {
            AttemptRecord owner = owners.get(i);
            RefundPost post = posts.get(i);
            executeRefundPostSafeAsync(post).whenComplete((outcome, err) -> {
                PostingOutcome effective = err != null || outcome == null ? PostingOutcome.OUTCOME_UNKNOWN : outcome;
                synchronized (lock) {
                    owner.refundInFlight = false;
                    if (effective == PostingOutcome.COMMITTED) {
                        owner.state = AttemptState.REFUNDED;
                        owner.refundExhausted = false;
                        rememberCompletedRefundLocked(owner.refundIdem());
                        persistLocked(owner);
                    } else if (owner.state == AttemptState.REFUND_PENDING) {
                        owner.refundAttempts++;
                        long failedAt = epochMsClock.getAsLong();
                        if (owner.refundAttempts >= MAX_REFUND_POST_ATTEMPTS_PER_ROUND) {
                            owner.refundExhausted = true;
                            owner.refundNextRetryAtMs = failedAt + REFUND_EXHAUSTED_PAUSE_MS;
                            logger.log(
                                    Level.SEVERE,
                                    "CRITICAL: Entry refund round exhausted; obligation retained for later retry"
                                            + " player=" + owner.playerId
                                            + " key=" + owner.refundIdem()
                                            + " attempts=" + owner.refundAttempts);
                        } else {
                            owner.refundNextRetryAtMs = failedAt + refundBackoffMs(owner.refundAttempts);
                        }
                        persistLocked(owner);
                        logger.log(
                                Level.WARNING,
                                "Entry refund outcome=" + effective
                                        + " (attempt " + owner.refundAttempts + "/" + MAX_REFUND_POST_ATTEMPTS_PER_ROUND
                                        + ", obligation retained)"
                                        + " player=" + owner.playerId
                                        + " key=" + owner.refundIdem()
                                        + " minor=" + owner.minorCost);
                    }
                }
            });
        }
    }

    private void rememberCompletedRefundLocked(String refundKey) {
        completedRefundCache.put(refundKey, Boolean.TRUE);
        while (completedRefundCache.size() > completedRefundCacheCapacity) {
            String eldest = completedRefundCache.keySet().iterator().next();
            completedRefundCache.remove(eldest);
        }
    }

    /** Test/operator visibility: is this refund key in the bounded completed fast cache? */
    boolean isCompletedRefundCached(String refundKey) {
        synchronized (lock) {
            return completedRefundCache.containsKey(refundKey);
        }
    }

    /** Stops the background scheduler and flushes the journal. Pending obligations stay journaled. */
    public void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        if (retryScheduler != null) {
            retryScheduler.shutdownNow();
            retryScheduler = null;
        }
        synchronized (lock) {
            writeCompactJournalLocked();
        }
    }

    @Override
    public void close() {
        shutdown();
    }

    // -------------------------------------------------------------------------------------------------
    // Local checks
    // -------------------------------------------------------------------------------------------------

    /**
     * Validates local tier cooldowns and economy availability without blocking.
     */
    public ChargeResult checkLocalCooldownAndEconomy(RaidTier tier, List<UUID> participantIds) {
        if (tier == null || participantIds == null || participantIds.isEmpty()) {
            return ChargeResult.reject("§c出撃パラメータが無効です。");
        }
        long nowMs = epochMsClock.getAsLong();
        if (config.entryCooldownEnabled() && statsStore != null) {
            for (UUID memberId : participantIds) {
                long remSec = statsStore.cooldownRemainingSeconds(memberId, tier, nowMs);
                if (remSec > 0L) {
                    String name = resolvePlayerName(memberId);
                    return ChargeResult.reject(
                            "§c" + name + " は " + tier.displayName() + " のクールダウン中です（残り " + formatTime(remSec) + "）。");
                }
            }
        }
        if (!config.entryChargeEnabled()) {
            return ChargeResult.success();
        }
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return ChargeResult.reject("§c入場料計算が上限を超えました。");
        }
        if (minorCost > 0L) {
            boolean wasDegraded;
            synchronized (lock) {
                wasDegraded = journalDegraded;
                if (journalDegraded) {
                    tryRecoverJournalLocked();
                }
            }
            if (wasDegraded && !isJournalDegraded()) {
                sweepDeferredRefunds();
            }
            if (isJournalDegraded()) {
                return ChargeResult.reject(
                        "§c課金記録ジャーナルが異常なため新規決済を停止しています（管理者へ連絡してください）。");
            }
            if (currencyUnitStatus() != CurrencyUnitStatus.MATCH) {
                return ChargeResult.reject(
                        "§c通貨単位を Core の実効単位と照合できないため新規決済を停止しています。");
            }
        }
        if (minorCost > 0L && !isEconomyAvailable()) {
            return ChargeResult.reject("§c経済システム（FuguCore）が稼働していないため出撃できません（課金停止）。");
        }
        return ChargeResult.success();
    }

    // -------------------------------------------------------------------------------------------------
    // Charging entry points
    // -------------------------------------------------------------------------------------------------

    /**
     * Non-blocking preflight and sequential SINK charge for party/solo run startup.
     */
    public CompletableFuture<ChargeResult> preflightAndChargeAsync(
            String runId, RaidTier tier, List<UUID> participantIds) {
        if (runId == null || runId.isBlank() || tier == null || participantIds == null || participantIds.isEmpty()) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c出撃パラメータが無効です。"));
        }
        ChargeResult localCheck = checkLocalCooldownAndEconomy(tier, participantIds);
        if (!localCheck.ok()) {
            return CompletableFuture.completedFuture(localCheck);
        }
        if (!config.entryChargeEnabled()) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        String currencyId = config.entryCurrencyId();
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c入場料計算が上限を超えました。"));
        }
        if (minorCost <= 0L) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        List<UUID> members = List.copyOf(new LinkedHashSet<>(participantIds));
        String chargeReason = "raid_entry_" + tier.name().toLowerCase(Locale.ROOT);
        // Pre-scan (no creation): an unresolved attempt for any member blocks the whole start
        // without charging anyone new.
        ChargeResult conflict = preflightConflictCheck(runId, tier, members);
        if (conflict != null) {
            return CompletableFuture.completedFuture(conflict);
        }
        return verifyAllBalancesAsync(members, 0, currencyId, minorCost, tier)
                .thenCompose(balanceCheck -> {
                    if (!balanceCheck.ok()) {
                        return CompletableFuture.completedFuture(balanceCheck);
                    }
                    Map<UUID, AttemptRecord> attempts = new LinkedHashMap<>();
                    List<UUID> alreadyCommitted = new ArrayList<>();
                    synchronized (lock) {
                        for (UUID memberId : members) {
                            Acquisition acquisition = acquireAttemptLocked(
                                    runId, memberId, tier, currencyId, minorCost, chargeReason, true);
                            if (acquisition.status() == AcquisitionStatus.ALREADY_COMMITTED) {
                                attempts.put(memberId, acquisition.attempt());
                                alreadyCommitted.add(memberId);
                            } else if (acquisition.status() == AcquisitionStatus.READY) {
                                attempts.put(memberId, acquisition.attempt());
                            } else {
                                return CompletableFuture.completedFuture(
                                        conflictReject(runId, acquisition, tier));
                            }
                        }
                    }
                    List<UUID> refundCandidates = Collections.synchronizedList(new ArrayList<>(alreadyCommitted));
                    List<AttemptRecord> committedRecords = new ArrayList<>();
                    synchronized (lock) {
                        for (UUID committedId : alreadyCommitted) {
                            committedRecords.add(attempts.get(committedId));
                        }
                    }
                    return chargeMembersSequentiallyAsync(
                            runId,
                            tier,
                            currencyId,
                            minorCost,
                            chargeReason,
                            members,
                            attempts,
                            alreadyCommitted,
                            committedRecords,
                            0,
                            refundCandidates);
                });
    }

    /**
     * Non-blocking cooldown + preflight + SINK charge for mid-run {@code /raid join}.
     * Re-sending while the same attempt is already committed returns success idempotently (no second
     * posting); while unknown or refund-pending it rejects without any new posting so the caller can
     * hold the player out until resolution. After a refund is confirmed, the next call issues a fresh
     * attempt id under the same run.
     */
    public CompletableFuture<ChargeResult> chargeSingleForActiveJoinAsync(
            String runId, RaidTier tier, UUID playerId) {
        if (runId == null || runId.isBlank() || tier == null || playerId == null) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c参加パラメータが無効です。"));
        }
        List<UUID> single = List.of(playerId);
        ChargeResult localCheck = checkLocalCooldownAndEconomy(tier, single);
        if (!localCheck.ok()) {
            return CompletableFuture.completedFuture(localCheck);
        }
        if (!config.entryChargeEnabled()) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        String currencyId = config.entryCurrencyId();
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c入場料計算が上限を超えました。"));
        }
        if (minorCost <= 0L) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        String chargeReason = "raid_join_" + tier.name().toLowerCase(Locale.ROOT);
        Acquisition preScan;
        synchronized (lock) {
            preScan = acquireAttemptLocked(runId, playerId, tier, currencyId, minorCost, chargeReason, false);
        }
        ChargeResult preScanResult = handleAlreadyAcquiredForJoin(runId, tier, preScan);
        if (preScanResult != null) {
            return CompletableFuture.completedFuture(preScanResult);
        }
        return verifyAllBalancesAsync(single, 0, currencyId, minorCost, tier)
                .thenCompose(balanceCheck -> {
                    if (!balanceCheck.ok()) {
                        return CompletableFuture.completedFuture(balanceCheck);
                    }
                    Acquisition acquisition;
                    synchronized (lock) {
                        acquisition = acquireAttemptLocked(
                                runId, playerId, tier, currencyId, minorCost, chargeReason, true);
                    }
                    ChargeResult acquiredResult = handleAlreadyAcquiredForJoin(runId, tier, acquisition);
                    if (acquiredResult != null) {
                        return CompletableFuture.completedFuture(acquiredResult);
                    }
                    AttemptRecord attempt = acquisition.attempt();
                    ChargePost post;
                    synchronized (lock) {
                        if (attempt.cancelRequested) {
                            attempt.state = AttemptState.CANCELLED_NO_CHARGE;
                            persistLocked(attempt);
                            return CompletableFuture.completedFuture(ChargeResult.reject(
                                    "§c参加前にキャンセルが記録されたため参加を中止しました。"));
                        }
                        attempt.state = AttemptState.CHARGING;
                        if (!persistLocked(attempt)) {
                            attempt.state = AttemptState.NEW;
                            return CompletableFuture.completedFuture(ChargeResult.reject(
                                    "§c課金記録ジャーナルが異常なため参加決済を停止しました（管理者へ連絡してください）。"));
                        }
                        // Journaled minor/currency/reason are authoritative from here on.
                        post = new ChargePost(
                                attempt.playerId, attempt.currencyId, attempt.minorCost,
                                attempt.chargeIdem(), attempt.chargeReason);
                    }
                    return executeSinkChargeSafeAsync(post)
                            .thenApply(outcome -> completeSingleJoinCharge(runId, tier, attempt, post, outcome));
                });
    }

    /** Returns a terminal result for pre-acquired states, or null when a fresh charge should proceed. */
    private ChargeResult handleAlreadyAcquiredForJoin(String runId, RaidTier tier, Acquisition acquisition) {
        switch (acquisition.status()) {
            case READY -> {
                return null;
            }
            case ALREADY_COMMITTED -> {
                AttemptRecord attempt = acquisition.attempt();
                AttemptRecord toPump = null;
                boolean cancelled;
                synchronized (lock) {
                    cancelled = attempt.cancelRequested;
                    if (cancelled) {
                        toPump = enqueueRefundLocked(attempt, "raid_join_cancelled_before_entry");
                    }
                }
                if (toPump != null) pumpRefunds(List.of(toPump), true);
                if (cancelled) {
                    return ChargeResult.reject("§c参加前にキャンセルが記録されたため返金処理を行い参加を中止しました。");
                }
                return ChargeResult.success();
            }
            default -> {
                return conflictReject(runId, acquisition, tier);
            }
        }
    }

    private ChargeResult completeSingleJoinCharge(
            String runId, RaidTier tier, AttemptRecord attempt, ChargePost post, PostingOutcome outcome) {
        AttemptRecord toPump = null;
        ChargeResult result;
        synchronized (lock) {
            if (outcome == PostingOutcome.COMMITTED) {
                attempt.state = AttemptState.COMMITTED;
                persistLocked(attempt);
                if (attempt.cancelRequested) {
                    toPump = enqueueRefundLocked(attempt, "raid_join_cancelled_during_billing");
                    result = ChargeResult.reject("§c決済中にキャンセルされたため参加を中止し返金しました。");
                } else {
                    result = ChargeResult.success();
                }
            } else if (outcome == PostingOutcome.OUTCOME_UNKNOWN) {
                attempt.state = AttemptState.UNKNOWN;
                persistLocked(attempt);
                result = unknownJoinReject(attempt);
            } else {
                attempt.state = AttemptState.REJECTED;
                persistLocked(attempt);
                result = ChargeResult.reject("§c参加料の決済に失敗したため参加を中止しました。");
            }
        }
        if (toPump != null) pumpRefunds(List.of(toPump), true);
        return result;
    }

    private ChargeResult unknownJoinReject(AttemptRecord attempt) {
        logger.log(
                Level.WARNING,
                "AUDIT CRITICAL [OUTCOME_UNKNOWN] Active /raid join SINK charge outcome unknown; automatic refund withheld to prevent currency minting."
                        + " player=" + attempt.playerId
                        + " runId=" + attempt.runId
                        + " idem=" + attempt.chargeIdem()
                        + " minor=" + attempt.minorCost);
        return ChargeResult.reject(
                "§c参加決済がタイムアウト・結果不明となったため参加を中止しました（二重返金防止のため自動返金は行いません）。取引ID: §f"
                        + attempt.chargeIdem() + " §cを管理者へお伝えください。");
    }

    private ChargeResult conflictReject(String runId, Acquisition acquisition, RaidTier tier) {
        AttemptRecord attempt = acquisition.attempt();
        String chargeIdem = attempt != null ? attempt.chargeIdem() : "";
        return switch (acquisition.status()) {
            case IN_FLIGHT -> ChargeResult.reject("§e決済を処理中です。完了後に再度お試しください。");
            case UNKNOWN_HOLD -> ChargeResult.reject(
                    "§c前回の決済結果が不明なため、新規決済はできません（照合後に再試行してください）。取引ID: §f"
                            + chargeIdem + " §cを管理者へお伝えください。");
            case REFUND_PENDING_HOLD -> ChargeResult.reject(
                    "§c前回の返金が確定するまで再参加できません。返金取引ID: §f"
                            + (attempt != null ? attempt.refundIdem() : "") + " §cを確認してください。");
            case ENTERED_CONFLICT -> ChargeResult.reject("§cこのレイドランにはすでに入場済みのため再参加できません。");
            case CANCELLED -> ChargeResult.reject("§cキャンセルが記録されたため出撃・参加を中止しました。");
            case READY, ALREADY_COMMITTED -> ChargeResult.reject("§c出撃パラメータが無効です。");
        };
    }

    private ChargeResult preflightConflictCheck(String runId, RaidTier tier, List<UUID> members) {
        synchronized (lock) {
            for (UUID memberId : members) {
                long minorCost = 0L;
                try {
                    minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
                } catch (ArithmeticException ignored) {
                    // checkLocalCooldownAndEconomy already rejected overflow before this point.
                }
                Acquisition acquisition = acquireAttemptLocked(
                        runId,
                        memberId,
                        tier,
                        config.entryCurrencyId(),
                        minorCost,
                        "raid_entry_" + tier.name().toLowerCase(Locale.ROOT),
                        false);
                if (acquisition.status() != AcquisitionStatus.READY
                        && acquisition.status() != AcquisitionStatus.ALREADY_COMMITTED) {
                    return conflictReject(runId, acquisition, tier);
                }
            }
        }
        return null;
    }

    private CompletableFuture<ChargeResult> verifyAllBalancesAsync(
            List<UUID> members, int index, String currencyId, long minorCost, RaidTier tier) {
        if (index >= members.size()) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        UUID memberId = members.get(index);
        return queryBalanceMinorAsync(memberId, currencyId)
                .thenCompose(bal -> {
                    if (bal < 0L) {
                        return CompletableFuture.completedFuture(
                                ChargeResult.reject("§c残高確認に失敗したため出撃を中断しました: " + resolvePlayerName(memberId)));
                    }
                    if (bal < minorCost) {
                        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
                        return CompletableFuture.completedFuture(
                                ChargeResult.reject(
                                        "§c" + resolvePlayerName(memberId) + " の所持金が不足しています（必要: ¥"
                                                + nf.format(tier.entryCostCoins()) + "）。"));
                    }
                    return verifyAllBalancesAsync(members, index + 1, currencyId, minorCost, tier);
                });
    }

    private CompletableFuture<ChargeResult> chargeMembersSequentiallyAsync(
            String runId,
            RaidTier tier,
            String currencyId,
            long minorCost,
            String chargeReason,
            List<UUID> members,
            Map<UUID, AttemptRecord> attempts,
            List<UUID> alreadyCommitted,
            List<AttemptRecord> committedRecords,
            int index,
            List<UUID> refundCandidates) {
        if (index >= members.size()) {
            // Final cancel scan: a leave recorded after the last commit but before the caller
            // enqueues starters must still abort (the caller revalidates again before entry).
            List<AttemptRecord> toRefund = new ArrayList<>();
            boolean anyCancelled = false;
            synchronized (lock) {
                for (AttemptRecord attempt : attempts.values()) {
                    if (attempt.cancelRequested && attempt.state == AttemptState.COMMITTED) {
                        anyCancelled = true;
                        toRefund.add(enqueueRefundLocked(attempt, "raid_entry_cancelled_before_start"));
                    }
                }
            }
            if (anyCancelled) {
                pumpRefunds(toRefund, true);
                return CompletableFuture.completedFuture(ChargeResult.reject(
                        "§c決済中にキャンセルされたメンバーがいるため出撃を中止し返金しました。"));
            }
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        UUID memberId = members.get(index);
        if (alreadyCommitted.contains(memberId)) {
            return chargeMembersSequentiallyAsync(
                    runId, tier, currencyId, minorCost, chargeReason, members, attempts,
                    alreadyCommitted, committedRecords, index + 1, refundCandidates);
        }
        AttemptRecord attempt = attempts.get(memberId);
        ChargePost post;
        synchronized (lock) {
            if (attempt.cancelRequested) {
                attempt.state = AttemptState.CANCELLED_NO_CHARGE;
                persistLocked(attempt);
                List<AttemptRecord> toRefund = new ArrayList<>(committedRecords);
                for (AttemptRecord committed : toRefund) {
                    enqueueRefundLocked(committed, "raid_entry_abort_refund");
                }
                pumpRefunds(toRefund, true);
                return CompletableFuture.completedFuture(ChargeResult.reject(
                        "§c" + resolvePlayerName(memberId) + " は決済中にキャンセルが記録されたため出撃を中止しました。"));
            }
            attempt.state = AttemptState.CHARGING;
            if (!persistLocked(attempt)) {
                attempt.state = AttemptState.NEW;
                List<AttemptRecord> toRefund = new ArrayList<>(committedRecords);
                for (AttemptRecord committed : toRefund) {
                    enqueueRefundLocked(committed, "raid_entry_abort_refund");
                }
                pumpRefunds(toRefund, true);
                return CompletableFuture.completedFuture(ChargeResult.reject(
                        "§c課金記録ジャーナルが異常なため出撃決済を停止しました（管理者へ連絡してください）。"));
            }
            post = new ChargePost(
                    attempt.playerId, attempt.currencyId, attempt.minorCost,
                    attempt.chargeIdem(), attempt.chargeReason);
        }
        return executeSinkChargeSafeAsync(post)
                .thenCompose(outcome -> {
                    if (outcome == PostingOutcome.COMMITTED) {
                        boolean cancelledNow;
                        synchronized (lock) {
                            attempt.state = AttemptState.COMMITTED;
                            persistLocked(attempt);
                            cancelledNow = attempt.cancelRequested;
                        }
                        synchronized (refundCandidates) {
                            refundCandidates.add(memberId);
                        }
                        committedRecords.add(attempt);
                        if (cancelledNow) {
                            List<AttemptRecord> toRefund = new ArrayList<>(committedRecords);
                            synchronized (lock) {
                                for (AttemptRecord committed : toRefund) {
                                    enqueueRefundLocked(committed, "raid_entry_cancelled_during_billing");
                                }
                            }
                            pumpRefunds(toRefund, true);
                            return CompletableFuture.completedFuture(ChargeResult.reject(
                                    "§c" + resolvePlayerName(memberId)
                                            + " は決済中にキャンセルが記録されたため出撃を中止し返金しました。"));
                        }
                        return chargeMembersSequentiallyAsync(
                                runId, tier, currencyId, minorCost, chargeReason, members, attempts,
                                alreadyCommitted, committedRecords, index + 1, refundCandidates);
                    }
                    boolean unknown = outcome == PostingOutcome.OUTCOME_UNKNOWN;
                    List<AttemptRecord> priors;
                    synchronized (refundCandidates) {
                        priors = new ArrayList<>(committedRecords);
                    }
                    synchronized (lock) {
                        attempt.state = unknown ? AttemptState.UNKNOWN : AttemptState.REJECTED;
                        persistLocked(attempt);
                        for (AttemptRecord prior : priors) {
                            enqueueRefundLocked(
                                    prior,
                                    unknown
                                            ? "raid_entry_prior_committed_refund"
                                            : "raid_entry_abort_refund");
                        }
                    }
                    pumpRefunds(priors, true);
                    if (unknown) {
                        logger.log(
                                Level.WARNING,
                                "AUDIT CRITICAL [OUTCOME_UNKNOWN] Party raid entry SINK charge outcome unknown; automatic refund withheld for unknown member (prior committed refunded="
                                        + priors.size() + ")."
                                        + " member=" + memberId
                                        + " runId=" + runId
                                        + " idem=" + post.idem()
                                        + " minor=" + post.minor());
                        if (Bukkit.getServer() != null) {
                            Player unknownPlayer = Bukkit.getPlayer(memberId);
                            if (unknownPlayer != null && unknownPlayer.isOnline()) {
                                unknownPlayer.sendMessage(
                                        "§e[重要] 入場料決済の結果が不明（タイムアウト等）のため、二重返金防止として自動返金は行われていません。取引ID: §f"
                                                + post.idem() + " §eを管理者へお伝えください。");
                            }
                        }
                        return CompletableFuture.completedFuture(
                                ChargeResult.reject(
                                        "§c" + resolvePlayerName(memberId) + " の入場決済が結果不明となったため出撃を中止しました（決済完了済みメンバーのみ返金済み・取引ID: §f"
                                                + post.idem() + "§c）。"));
                    }
                    return CompletableFuture.completedFuture(
                            ChargeResult.reject("§c入場料の決済に失敗したため決済済みメンバーへ自動返金し、出撃を中止しました。"));
                });
    }

    // -------------------------------------------------------------------------------------------------
    // Legacy-compatible refund entry points (now attempt-aware and mint-proof)
    // -------------------------------------------------------------------------------------------------

    /** Idempotently refunds all confirmed charges for {@code runId} (safe on shutdown/end/build-abort). */
    public void refundRun(String runId, String reason) {
        if (runId == null || runId.isBlank()) return;
        List<AttemptRecord> toPump = new ArrayList<>();
        synchronized (lock) {
            for (AttemptRecord attempt : attemptsForRunLocked(runId)) {
                switch (attempt.state) {
                    case COMMITTED -> toPump.add(enqueueRefundLocked(attempt, reason));
                    case CHARGING, UNKNOWN -> {
                        attempt.cancelRequested = true;
                        persistLocked(attempt);
                    }
                    case NEW -> {
                        attempt.cancelRequested = true;
                        attempt.state = AttemptState.CANCELLED_NO_CHARGE;
                        persistLocked(attempt);
                    }
                    default -> {
                        // REFUND_PENDING keeps its durable obligation; terminal states need nothing.
                    }
                }
            }
            // Also force one immediate round for pre-existing pending obligations of this run.
            for (AttemptRecord attempt : attemptsForRunLocked(runId)) {
                if (attempt.state == AttemptState.REFUND_PENDING && !toPump.contains(attempt)) {
                    toPump.add(attempt);
                }
            }
        }
        pumpRefunds(toPump, true);
    }

    /** Refunds one specific pending starter before build completion (e.g. /raid leave while STARTING). */
    public void refundPendingStarter(String runId, UUID uuid) {
        if (runId == null || uuid == null) return;
        requestCancellation(runId, uuid);
    }

    /**
     * Refunds a single player whose charge is <em>confirmed committed</em> for this run. Unknown or
     * in-flight charges are never blind-refunded (that would mint on a lost-response commit); instead
     * a cancellation intent is recorded and the refund follows authoritative reconciliation. Calls
     * without a committed attempt are no-ops, including when entry charging is disabled.
     */
    public void refundDirect(String runId, UUID uuid, RaidTier tier, String reason) {
        if (runId == null || runId.isBlank() || uuid == null) {
            return;
        }
        AttemptRecord toPump = null;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, uuid));
            if (latest == null) return;
            switch (latest.state) {
                case COMMITTED -> toPump = enqueueRefundLocked(latest, reason);
                case CHARGING, UNKNOWN -> {
                    latest.cancelRequested = true;
                    persistLocked(latest);
                }
                default -> {
                    // No confirmed charge to refund; never mint.
                }
            }
        }
        if (toPump != null) pumpRefunds(List.of(toPump), true);
    }

    /**
     * Finalizes billing when participants actually enter: records cooldowns/starts in a single batch
     * save and refunds any absent charged starter. Absent unknown charges stay held for reconciliation.
     */
    public void confirmEnteredAndRefundAbsent(
            String runId, RaidTier tier, List<UUID> enteredIds) {
        if (runId == null) return;
        long nowMs = epochMsClock.getAsLong();
        Set<UUID> enteredSet = enteredIds == null ? Set.of() : Set.copyOf(enteredIds);
        List<AttemptRecord> toPump = new ArrayList<>();
        synchronized (lock) {
            for (AttemptRecord attempt : attemptsForRunLocked(runId)) {
                switch (attempt.state) {
                    case COMMITTED -> {
                        if (enteredSet.contains(attempt.playerId)) {
                            attempt.state = AttemptState.ENTERED;
                            persistLocked(attempt);
                        } else {
                            toPump.add(enqueueRefundLocked(attempt, "raid_entry_not_entered"));
                        }
                    }
                    case CHARGING -> {
                        if (!enteredSet.contains(attempt.playerId)) {
                            attempt.cancelRequested = true;
                            persistLocked(attempt);
                        }
                    }
                    case UNKNOWN -> {
                        if (!enteredSet.contains(attempt.playerId)) {
                            // Absent at entry confirmation counts as cancellation: persist the intent
                            // so a later NOW_COMMITTED reconciliation auto-enqueues the refund under
                            // the same attempt id instead of leaving a charged-but-never-entered attempt.
                            attempt.cancelRequested = true;
                            persistLocked(attempt);
                            logger.log(
                                    Level.WARNING,
                                    "Entry charge still UNKNOWN at entry confirmation; cancel intent persisted"
                                            + " and held for reconciliation"
                                            + " player=" + attempt.playerId
                                            + " runId=" + runId
                                            + " idem=" + attempt.chargeIdem());
                        }
                    }
                    case NEW -> {
                        if (!enteredSet.contains(attempt.playerId)) {
                            attempt.state = AttemptState.CANCELLED_NO_CHARGE;
                            persistLocked(attempt);
                        }
                    }
                    default -> {
                        // REFUND_PENDING/terminal: nothing to finalize.
                    }
                }
            }
        }
        pumpRefunds(toPump, true);
        if (statsStore != null && !enteredSet.isEmpty()) {
            Map<UUID, String> names = new LinkedHashMap<>(enteredSet.size());
            for (UUID id : enteredSet) {
                names.put(id, resolvePlayerName(id));
            }
            statsStore.recordEnteredBatch(names, tier, nowMs, config.entryCooldownEnabled());
        }
    }

    /** Records cooldown and run start in 1 save for a late {@code /raid join} entrant. */
    public void recordJoinedPlayerEntered(UUID playerId, String playerName, RaidTier tier) {
        if (playerId == null) {
            return;
        }
        synchronized (lock) {
            // Mark the settled committed attempt for the (single) active run of this player, if any.
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.playerId.equals(playerId) && attempt.state == AttemptState.COMMITTED) {
                    attempt.state = AttemptState.ENTERED;
                    persistLocked(attempt);
                }
            }
        }
        if (statsStore == null) {
            return;
        }
        statsStore.recordRunStartedWithCooldown(
                playerId, playerName, tier, epochMsClock.getAsLong(), config.entryCooldownEnabled());
    }

    // -------------------------------------------------------------------------------------------------
    // Attempt acquisition / refund enqueue (lock held by caller)
    // -------------------------------------------------------------------------------------------------

    private String runPlayerKey(String runId, UUID playerId) {
        return runId + "|" + playerId;
    }

    private String attemptKey(String runId, UUID playerId, int seq) {
        return runId + "|" + playerId + "|" + seq;
    }

    private List<AttemptRecord> attemptsForRunLocked(String runId) {
        List<AttemptRecord> result = new ArrayList<>();
        for (AttemptRecord attempt : attemptsByKey.values()) {
            if (attempt.runId.equals(runId)) result.add(attempt);
        }
        result.sort((a, b) -> Integer.compare(a.seq, b.seq));
        return result;
    }

    private void registerAttemptLocked(AttemptRecord attempt) {
        attemptsByKey.put(attemptKey(attempt.runId, attempt.playerId, attempt.seq), attempt);
        String key = runPlayerKey(attempt.runId, attempt.playerId);
        AttemptRecord current = latestByRunPlayer.get(key);
        if (current == null || attempt.seq >= current.seq) {
            latestByRunPlayer.put(key, attempt);
        }
    }

    private AttemptRecord newAttemptLocked(
            String runId, UUID playerId, RaidTier tier, String currencyId, long minorCost, String chargeReason) {
        AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
        int seq = latest == null ? 1 : latest.seq + 1;
        AttemptRecord attempt = new AttemptRecord(runId, playerId, seq);
        attempt.tierName = tier != null ? tier.name() : "";
        attempt.currencyId = currencyId != null ? currencyId : "";
        attempt.minorCost = minorCost;
        attempt.chargeReason = chargeReason != null ? chargeReason : "";
        registerAttemptLocked(attempt);
        persistLocked(attempt);
        return attempt;
    }

    private Acquisition acquireAttemptLocked(
            String runId,
            UUID playerId,
            RaidTier tier,
            String currencyId,
            long minorCost,
            String chargeReason,
            boolean create) {
        AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
        if (latest == null) {
            if (!create) return new Acquisition(null, AcquisitionStatus.READY);
            return new Acquisition(
                    newAttemptLocked(runId, playerId, tier, currencyId, minorCost, chargeReason),
                    AcquisitionStatus.READY);
        }
        return switch (latest.state) {
            case NEW -> {
                if (latest.cancelRequested) {
                    latest.state = AttemptState.CANCELLED_NO_CHARGE;
                    persistLocked(latest);
                    yield new Acquisition(latest, AcquisitionStatus.CANCELLED);
                }
                if (create) {
                    // Fill authoritative payload (a cancellation placeholder may carry none yet).
                    if (latest.currencyId == null || latest.currencyId.isBlank()) {
                        latest.currencyId = currencyId != null ? currencyId : "";
                    }
                    if (latest.minorCost <= 0L) latest.minorCost = minorCost;
                    if (latest.chargeReason == null || latest.chargeReason.isBlank()) {
                        latest.chargeReason = chargeReason != null ? chargeReason : "";
                    }
                    if (tier != null && (latest.tierName == null || latest.tierName.isBlank())) {
                        latest.tierName = tier.name();
                    }
                    persistLocked(latest);
                }
                yield new Acquisition(latest, AcquisitionStatus.READY);
            }
            case CHARGING -> new Acquisition(latest, AcquisitionStatus.IN_FLIGHT);
            case UNKNOWN -> new Acquisition(latest, AcquisitionStatus.UNKNOWN_HOLD);
            case REFUND_PENDING -> new Acquisition(latest, AcquisitionStatus.REFUND_PENDING_HOLD);
            case COMMITTED -> new Acquisition(latest, AcquisitionStatus.ALREADY_COMMITTED);
            case ENTERED -> new Acquisition(latest, AcquisitionStatus.ENTERED_CONFLICT);
            case REFUNDED, REJECTED, CANCELLED_NO_CHARGE -> {
                if (!create) {
                    yield new Acquisition(null, AcquisitionStatus.READY);
                }
                yield new Acquisition(
                        newAttemptLocked(runId, playerId, tier, currencyId, minorCost, chargeReason),
                        AcquisitionStatus.READY);
            }
        };
    }

    /**
     * Creates (or keeps) the durable refund obligation for a committed attempt. The first refund
     * reason wins forever for this attempt so every retry posts the identical Core fingerprint.
     * Caller must hold {@link #lock}; the returned record must be pumped after releasing it.
     */
    private AttemptRecord enqueueRefundLocked(AttemptRecord attempt, String reason) {
        if (attempt.state != AttemptState.COMMITTED) {
            return attempt;
        }
        // Every enqueue caller intends "refund instead of entry": mark the cancel intent FIRST,
        // before any degraded early return, so a deferred attempt is always recognizable as a
        // refund owed by the recovery sweep (COMMITTED + cancelRequested) instead of a normal
        // awaiting-entry charge. Setting it before the probe persist below also means a successful
        // probe journals COMMITTED+cancelRequested durably. (If the journal stays unwritable
        // through shutdown, that intent remains memory-only — the documented degraded limit;
        // within a running process the recovery sweep re-drives it.)
        attempt.cancelRequested = true;
        // Fail-closed while the journal is degraded: probe recovery with the current snapshot and
        // defer the obligation (attempt stays COMMITTED, cancel intent retained) if the journal is
        // still unwritable, so no refund obligation is ever created without a durable record.
        if (journalDegraded && !persistLocked(attempt)) {
            return attempt;
        }
        String previousRefundReason = attempt.refundReason;
        attempt.state = AttemptState.REFUND_PENDING;
        attempt.refundReason = reason != null && !reason.isBlank() ? reason : "raid_entry_refund";
        attempt.refundAttempts = 0;
        attempt.refundExhausted = false;
        attempt.refundNextRetryAtMs = epochMsClock.getAsLong();
        if (!persistLocked(attempt)) {
            // Roll back to the journaled COMMITTED state; a later call retries once recovered.
            attempt.state = AttemptState.COMMITTED;
            attempt.refundReason = previousRefundReason;
            attempt.refundAttempts = 0;
            attempt.refundExhausted = false;
        }
        return attempt;
    }

    // -------------------------------------------------------------------------------------------------
    // Gateway execution helpers (never call the gateway while holding lock)
    // -------------------------------------------------------------------------------------------------

    private CompletableFuture<PostingOutcome> executeSinkChargeSafeAsync(ChargePost post) {
        CompletableFuture<PostingOutcome> raw =
                executeSinkChargeAsync(post.playerId(), post.currencyId(), post.minor(), post.idem(), post.reason());
        return raw.handle((outcome, err) ->
                err != null || outcome == null ? PostingOutcome.OUTCOME_UNKNOWN : outcome);
    }

    private CompletableFuture<PostingOutcome> executeReconcileChargeSafeAsync(ChargePost post) {
        CompletableFuture<PostingOutcome> raw;
        if (gateway != null) {
            try {
                CompletableFuture<PostingOutcome> fut = gateway.reconcileChargeAsync(
                        post.playerId(), post.currencyId(), post.minor(), post.idem(), post.reason());
                raw = fut != null ? fut : CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            } catch (RuntimeException | LinkageError ex) {
                raw = CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        } else {
            try {
                raw = CoreBridge.reconcileChargeAsync(
                        post.playerId(), post.currencyId(), post.minor(), post.idem(), post.reason(), logger);
            } catch (LinkageError | RuntimeException ex) {
                logger.log(Level.WARNING, "FuguCore charge reconciliation failed player=" + post.playerId(), ex);
                raw = CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        }
        return raw.handle((outcome, err) ->
                err != null || outcome == null ? PostingOutcome.OUTCOME_UNKNOWN : outcome);
    }

    private CompletableFuture<PostingOutcome> executeRefundPostSafeAsync(RefundPost post) {
        CompletableFuture<PostingOutcome> raw;
        if (gateway != null) {
            try {
                CompletableFuture<PostingOutcome> fut = gateway.postSourceRefundAsync(
                        post.playerId(), post.currencyId(), post.minor(), post.idem(), post.reason());
                raw = fut != null ? fut : CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            } catch (RuntimeException | LinkageError ex) {
                raw = CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        } else {
            try {
                raw = CoreBridge.postRefundAsync(
                        post.playerId(), post.currencyId(), post.minor(), post.idem(), post.reason(), logger);
            } catch (LinkageError | RuntimeException ex) {
                logger.log(
                        Level.SEVERE,
                        "FuguCore entry refund failed player=" + post.playerId() + " idem=" + post.idem(), ex);
                raw = CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        }
        return raw.handle((outcome, err) ->
                err != null || outcome == null ? PostingOutcome.OUTCOME_UNKNOWN : outcome);
    }

    private String resolvePlayerName(UUID uuid) {
        if (Bukkit.getServer() != null) {
            Player p = Bukkit.getPlayer(uuid);
            if (p != null) return p.getName();
        }
        return RaidLobbyService.resolvePlayerName(uuid);
    }

    private static String formatTime(long totalSec) {
        long m = totalSec / 60L;
        long s = totalSec % 60L;
        return m > 0 ? m + "分" + s + "秒" : s + "秒";
    }

    private boolean isEconomyAvailable() {
        if (gateway != null) { return gateway.isEconomyActive(); }
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) return false;
        Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
        if (core == null || !core.isEnabled()) return false;
        try {
            return CoreBridge.isActive();
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    private CompletableFuture<Long> queryBalanceMinorAsync(UUID uuid, String currencyId) {
        if (gateway != null) {
            try {
                CompletableFuture<Long> fut = gateway.getBalanceMinorAsync(uuid, currencyId);
                return fut != null ? fut : CompletableFuture.completedFuture(-1L);
            } catch (RuntimeException | LinkageError ex) {
                return CompletableFuture.completedFuture(-1L);
            }
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return CoreBridge.getBalanceMinor(uuid, currencyId);
            } catch (LinkageError | RuntimeException ex) {
                logger.log(Level.WARNING, "FuguCore balance query failed player=" + uuid, ex);
                return -1L;
            }
        });
    }

    private CompletableFuture<PostingOutcome> executeSinkChargeAsync(
            UUID uuid, String currencyId, long minor, String idem, String reason) {
        if (gateway != null) {
            try {
                CompletableFuture<PostingOutcome> fut =
                        gateway.postSinkChargeAsync(uuid, currencyId, minor, idem, reason);
                return fut != null ? fut : CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            } catch (RuntimeException | LinkageError ex) {
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        }
        try {
            return CoreBridge.postSinkAsync(uuid, currencyId, minor, idem, reason, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(Level.WARNING, "FuguCore sink charge failed player=" + uuid, ex);
            return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Durable append-only journal (raid-entry-billing-journal.tsv)
    // -------------------------------------------------------------------------------------------------

    private String journalLine(AttemptRecord attempt) {
        StringBuilder sb = new StringBuilder("A");
        sb.append('\t').append(sanitize(attempt.runId));
        sb.append('\t').append(attempt.playerId);
        sb.append('\t').append(attempt.seq);
        sb.append('\t').append(attempt.state.name());
        sb.append('\t').append(attempt.cancelRequested ? '1' : '0');
        sb.append('\t').append(b64(attempt.tierName));
        sb.append('\t').append(b64(attempt.currencyId));
        sb.append('\t').append(attempt.minorCost);
        sb.append('\t').append(b64(attempt.chargeReason));
        sb.append('\t').append(b64(attempt.refundReason));
        sb.append('\t').append(attempt.refundAttempts);
        sb.append('\t').append(attempt.refundNextRetryAtMs);
        sb.append('\t').append(attempt.refundExhausted ? '1' : '0');
        return sb.toString();
    }

    /**
     * Appends the attempt snapshot to the journal. On any IO failure the service latches into
     * fail-closed degraded mode instead of silently continuing in memory: new charges are rejected
     * and new refund obligations are deferred (rolled back) until a later write succeeds, so a
     * restart can never lose an obligation or reuse an attempt sequence. Caller must hold {@link #lock}.
     *
     * @return true when the snapshot is durable (or no journal is configured)
     */
    private boolean persistLocked(AttemptRecord attempt) {
        if (journalPath == null) return true;
        if (journalReadFailed) {
            // Never append to a journal we failed to read: its obligations are unknown here and a
            // fresh sequence could collide with them. Stay degraded until a readable restart.
            return false;
        }
        try {
            boolean headerNeeded = !journalFileOps.exists(journalPath) || journalFileOps.size(journalPath) == 0L;
            // A torn final line (crash mid-append) must be terminated first, otherwise this
            // snapshot would be concatenated onto the partial line and both would be lost.
            String separator = !headerNeeded && journalFileOps.lastByte(journalPath) != '\n' ? "\n" : "";
            String content = (headerNeeded ? "FUBJ1\n" : separator) + journalLine(attempt) + "\n";
            journalFileOps.append(journalPath, content);
            if (journalDegraded) {
                journalDegraded = false;
                logger.info("Raid entry billing journal recovered; degraded mode cleared");
            }
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            journalDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: Failed to persist raid entry billing journal for " + attempt.chargeIdem()
                            + "; entering fail-closed degraded mode (new charges/refund obligations stopped"
                            + " until the journal is writable again)",
                    ex);
            return false;
        }
    }

    /** True while the journal is unwritable/unreadable and new money movement is fail-closed stopped. */
    public boolean isJournalDegraded() {
        synchronized (lock) {
            return journalDegraded;
        }
    }

    /** Probes journal writability to clear degraded mode. Caller must hold {@link #lock}. */
    private boolean tryRecoverJournalLocked() {
        if (journalReadFailed) return false;
        if (!journalDegraded) return true;
        if (journalPath == null) {
            journalDegraded = false;
            return true;
        }
        try {
            String separator = journalFileOps.exists(journalPath)
                    && journalFileOps.size(journalPath) > 0L
                    && journalFileOps.lastByte(journalPath) != '\n' ? "\n" : "";
            journalFileOps.append(journalPath, separator + "#probe\n");
            journalDegraded = false;
            logger.info("Raid entry billing journal recovered (probe succeeded); degraded mode cleared");
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "Raid entry billing journal still unwritable; remaining degraded", ex);
            return false;
        }
    }

    private void loadJournal() {
        List<String> lines;
        try {
            if (!journalFileOps.exists(journalPath)) return;
            lines = journalFileOps.readAllLines(journalPath);
        } catch (IOException | RuntimeException | LinkageError ex) {
            // Preserve the original file untouched and stay degraded/fail-closed: starting empty
            // would lose refund obligations and could reuse attempt sequences after a restart.
            synchronized (lock) {
                journalDegraded = true;
                journalReadFailed = true;
            }
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: Failed to load raid entry billing journal; original preserved and service"
                            + " degraded fail-closed (new charges/refund obligations stopped)",
                    ex);
            return;
        }
        int loaded = 0;
        int malformed = 0;
        for (String line : lines) {
            if (line.isBlank() || line.startsWith("FUBJ1") || line.startsWith("#probe")) continue;
            AttemptRecord attempt = parseJournalLine(line);
            if (attempt == null) {
                malformed++;
                continue;
            }
            synchronized (lock) {
                registerAttemptLocked(attempt);
            }
            loaded++;
        }
        if (malformed > 0) {
            // Corruption is fail-closed: preserve the original before any save is allowed.
            // Only after a successful .corrupt-* backup copy may compaction/saving proceed, and
            // only when at least one valid record was recovered. An all-corrupt journal must never
            // resume charges from an empty in-memory state (attempt sequences/obligations unknown).
            synchronized (lock) {
                journalDegraded = true;
            }
            Path backup = backupCorruptJournal();
            if (backup != null && loaded > 0) {
                synchronized (lock) {
                    journalDegraded = false;
                }
                logger.log(
                        Level.SEVERE,
                        "Raid entry billing journal contained " + malformed + " malformed line(s); original"
                                + " preserved at " + backup + "; recovered " + loaded
                                + " valid record(s) and resumed fail-closed journaling");
            } else {
                synchronized (lock) {
                    journalDegraded = true;
                    journalReadFailed = true;
                }
                logger.log(
                        Level.SEVERE,
                        "CRITICAL: Raid entry billing journal contained " + malformed
                                + " malformed line(s) (valid=" + loaded + ", backup="
                                + (backup != null ? backup : "FAILED")
                                + "); staying degraded fail-closed with original preserved");
            }
        }
        synchronized (lock) {
            long now = epochMsClock.getAsLong();
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.CHARGING) {
                    // Response was lost to the restart: the charge may or may not be committed.
                    attempt.state = AttemptState.UNKNOWN;
                }
                if (attempt.state == AttemptState.REFUND_PENDING && attempt.refundNextRetryAtMs > now) {
                    attempt.refundNextRetryAtMs = now;
                }
            }
            if (loaded > 0) {
                writeCompactJournalLocked();
            }
        }
        if (loaded > 0) {
            logger.info("Loaded " + loaded + " raid entry billing journal record(s) from " + journalPath);
            // Startup sweep: refund obligations deferred in a previous degraded period were
            // journaled as COMMITTED + cancelRequested; re-drive them exactly once now.
            sweepDeferredRefunds();
        }
    }

    /** Copies the current journal to a sibling {@code .corrupt-*} backup; null on any failure. */
    private Path backupCorruptJournal() {
        if (journalPath == null) return null;
        String base = journalPath.getFileName() + ".corrupt-" + epochMsClock.getAsLong();
        for (int suffix = 0; suffix < 100; suffix++) {
            Path target = journalPath.resolveSibling(suffix == 0 ? base : base + "-" + suffix);
            try {
                journalFileOps.copy(journalPath, target);
                return target;
            } catch (IOException | RuntimeException | LinkageError ex) {
                if (Files.exists(target)) {
                    continue;
                }
                logger.log(Level.SEVERE, "Failed to back up corrupt raid entry billing journal to " + target, ex);
                return null;
            }
        }
        return null;
    }

    private AttemptRecord parseJournalLine(String line) {
        try {
            String[] parts = line.split("\t", -1);
            if (parts.length < 14 || !"A".equals(parts[0])) return null;
            String runId = parts[1];
            UUID playerId = UUID.fromString(parts[2]);
            int seq = Integer.parseInt(parts[3]);
            AttemptRecord attempt = new AttemptRecord(runId, playerId, seq);
            attempt.state = AttemptState.valueOf(parts[4]);
            attempt.cancelRequested = "1".equals(parts[5]);
            attempt.tierName = unb64(parts[6]);
            attempt.currencyId = unb64(parts[7]);
            attempt.minorCost = Long.parseLong(parts[8]);
            attempt.chargeReason = unb64(parts[9]);
            attempt.refundReason = unb64(parts[10]);
            attempt.refundAttempts = Integer.parseInt(parts[11]);
            attempt.refundNextRetryAtMs = Long.parseLong(parts[12]);
            attempt.refundExhausted = "1".equals(parts[13]);
            return attempt;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Skipping malformed raid entry billing journal line", ex);
            return null;
        }
    }

    /**
     * Rewrites the journal with the latest snapshot per attempt. For each run+player only the newest
     * terminal attempt is retained (preserving the sequence high-water mark); every non-terminal
     * attempt and every refund obligation is always retained.
     */
    private void writeCompactJournalLocked() {
        if (journalPath == null) return;
        if (journalReadFailed) {
            // Compaction would overwrite the unread original with incomplete in-memory state.
            logger.log(Level.SEVERE, "Skipping journal compaction: original preserved (read-failed journal)");
            return;
        }
        try {
            Map<String, AttemptRecord> newestTerminalByRunPlayer = new HashMap<>();
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (!attempt.isTerminalResolved()) continue;
                String key = runPlayerKey(attempt.runId, attempt.playerId);
                AttemptRecord current = newestTerminalByRunPlayer.get(key);
                if (current == null || attempt.seq > current.seq) {
                    newestTerminalByRunPlayer.put(key, attempt);
                }
            }
            StringBuilder sb = new StringBuilder("FUBJ1\n");
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.isTerminalResolved()) {
                    AttemptRecord newest = newestTerminalByRunPlayer.get(
                            runPlayerKey(attempt.runId, attempt.playerId));
                    if (newest == null || newest.seq != attempt.seq) continue;
                }
                sb.append(journalLine(attempt)).append('\n');
            }
            journalFileOps.writeAtomically(journalPath, sb.toString());
        } catch (IOException | RuntimeException | LinkageError ex) {
            journalDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "Failed to compact raid entry billing journal; entering fail-closed degraded mode",
                    ex);
        }
    }

    void flushJournalForTest() {
        synchronized (lock) {
            writeCompactJournalLocked();
        }
    }

    private static final class CoreBridge {
        private CoreBridge() {}

        static boolean isActive() {
            RegisteredServiceProvider<dev.fugu.api.control.ControlPlaneService> ctlRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            if (ctlRsp == null || curRsp == null) return false;
            var status = ctlRsp.getProvider().status();
            return status.errorCode() == dev.fugu.contracts.error.FuguErrorCode.OK
                    && status.localState() == dev.fugu.contracts.state.CoreLocalState.ACTIVE
                    && status.adoptedContext().isPresent();
        }

        private static Optional<dev.fugu.contracts.control.ControlContext> ctx() {
            RegisteredServiceProvider<dev.fugu.api.control.ControlPlaneService> ctlRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            if (ctlRsp == null) return Optional.empty();
            var status = ctlRsp.getProvider().status();
            if (status.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK
                    || status.localState() != dev.fugu.contracts.state.CoreLocalState.ACTIVE) return Optional.empty();
            return status.adoptedContext();
        }

        static long getBalanceMinor(UUID uuid, String currencyId) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) return -1L;
            var res = curRsp.getProvider().getBalance(
                    new dev.fugu.api.currency.CurrencyService.BalanceRequest(
                            new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                            new dev.fugu.contracts.ids.CurrencyId(currencyId),
                            context.get()));
            if (res == null || res.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK || res.balance().isEmpty()) {
                return -1L;
            }
            return res.balance().get().amountMinor();
        }

        static CompletableFuture<PostingOutcome> postSinkAsync(
                UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("system:sink"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    context.get(),
                    reason);
            return curRsp.getProvider()
                    .postSinkChargeAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> classifyOutcome(res != null ? res.errorCode() : null, ex, uuid, logger));
        }

        static CompletableFuture<PostingOutcome> postRefundAsync(
                UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("unused:source"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    context.get(),
                    reason);
            return curRsp.getProvider()
                    .postSourceRewardAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> classifyOutcome(res != null ? res.errorCode() : null, ex, uuid, logger));
        }

        /**
         * Reconciliation for legacy raid sink keys. The B-238 two-axis inspection API is bound to
         * token/contract operations and does not cover these plain sink keys, so reconciliation
         * re-posts the identical charge (same key, player, money and reason fingerprint): Core
         * resolves a prior commit as an idempotent replay and commits an unsubmitted charge exactly
         * once. Unreachable Core or a stale epoch stay {@code OUTCOME_UNKNOWN} — never a definitive
         * "not charged" — because the original submission may already have committed.
         */
        static CompletableFuture<PostingOutcome> reconcileChargeAsync(
                UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("system:sink"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    context.get(),
                    reason);
            return curRsp.getProvider()
                    .postSinkChargeAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> classifyReconcileOutcome(
                            res != null ? res.errorCode() : null, ex, uuid, logger));
        }

        /**
         * Production minor-per-coin probe: reads the top-level {@code currency-scale} key from the
         * FuguCore plugin config (the Core {@code CurrencyService} API exposes no scale query) and
         * converts it via {@code 10^scale}. Plugin missing/disabled, key unset, value out of the
         * supported {@code 0..6} range, or any lookup failure yields {@code -1} (UNVERIFIABLE) —
         * never a guessed unit.
         */
        static long probeMinorPerCoin() {
            return probeMinorPerCoinFromLookup(
                    () -> {
                        var pluginManager = Bukkit.getPluginManager();
                        if (pluginManager == null) {
                            return null;
                        }
                        Plugin core = pluginManager.getPlugin("FuguCore");
                        if (core == null || !core.isEnabled()) {
                            return null;
                        }
                        var coreConfig = core.getConfig();
                        if (coreConfig == null || !coreConfig.isSet("currency-scale")) {
                            return null;
                        }
                        return coreConfig.get("currency-scale");
                    });
        }

        /** Testable conversion: raw config value -> minor per coin, or {@code -1} if unverifiable. */
        static long probeMinorPerCoinFromConfigValue(Object rawScale) {
            Integer scale = parseCoreCurrencyScale(rawScale);
            if (scale == null) {
                return -1L;
            }
            return RaidConfig.minorPerCoinForScale(scale);
        }

        /** Testable lookup wrapper: any lookup failure is UNVERIFIABLE ({@code -1}), never guessed. */
        static long probeMinorPerCoinFromLookup(java.util.function.Supplier<Object> lookup) {
            try {
                Object raw = lookup == null ? null : lookup.get();
                return probeMinorPerCoinFromConfigValue(raw);
            } catch (RuntimeException | LinkageError ex) {
                return -1L;
            }
        }

        private static Integer parseCoreCurrencyScale(Object rawScale) {
            if (rawScale instanceof Number number) {
                double value = number.doubleValue();
                if (!Double.isFinite(value) || value != Math.floor(value)) {
                    return null;
                }
                int scale = (int) value;
                return scale >= 0 && scale <= 6 ? scale : null;
            }
            if (rawScale instanceof String text) {
                try {
                    int scale = Integer.parseInt(text.trim());
                    return scale >= 0 && scale <= 6 ? scale : null;
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            return null;
        }

        private static PostingOutcome classifyOutcome(
                dev.fugu.contracts.error.FuguErrorCode code, Throwable ex, UUID uuid, Logger logger) {
            if (ex != null) {
                logger.log(Level.WARNING, "Currency async posting exception/timeout player=" + uuid, ex);
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            if (code == null) {
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
                return PostingOutcome.COMMITTED;
            }
            if (code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN
                    || code == dev.fugu.contracts.error.FuguErrorCode.INTERNAL) {
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            // STALE_CONTROL_EPOCH is a definitive pre-commit reject for a first submission:
            // CurrencyCore.postSinkChargeTx/postSourceRewardTx call
            // ControlPlane.fenceStaleOrThrow as the very first TX statement (CurrencyCore.java:654
            // and :689), before replay lookup and before any operation insert, so a stale epoch
            // means this submission wrote nothing (0 minor moved). This matches the exchange/mail
            // classifiers, which already treat STALE_CONTROL_EPOCH as EXPLICIT_REJECTED.
            return PostingOutcome.EXPLICIT_REJECTED;
        }

        private static PostingOutcome classifyReconcileOutcome(
                dev.fugu.contracts.error.FuguErrorCode code, Throwable ex, UUID uuid, Logger logger) {
            if (ex != null) {
                logger.log(Level.WARNING, "Currency reconciliation exception/timeout player=" + uuid, ex);
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            if (code == null) {
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
                return PostingOutcome.COMMITTED;
            }
            if (code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN
                    || code == dev.fugu.contracts.error.FuguErrorCode.INTERNAL
                    || code == dev.fugu.contracts.error.FuguErrorCode.STALE_CONTROL_EPOCH) {
                // Reconciliation re-posts the identical charge, but Core fences on epoch BEFORE
                // the idempotent replay lookup (CurrencyCore.java:689 fenceStaleOrThrow precedes
                // replayIfPresent at :708-712). A STALE response therefore only proves this
                // re-post did not run; it cannot confirm the original submission (made under a
                // still-valid epoch) is uncommitted. Keep holding as OUTCOME_UNKNOWN until a
                // fenced re-post definitively replays (COMMITTED) or rejects pre-commit.
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            return PostingOutcome.EXPLICIT_REJECTED;
        }
    }

    static PostingOutcome classifyOutcome(
            dev.fugu.contracts.error.FuguErrorCode code, Throwable ex, UUID uuid, Logger logger) {
        return CoreBridge.classifyOutcome(code, ex, uuid, logger);
    }

    /** Test seam for the production FuguCore-config probe conversion (B-230 L6 follow-up). */
    static long probeMinorPerCoinFromCoreConfigValue(Object rawScale) {
        return CoreBridge.probeMinorPerCoinFromConfigValue(rawScale);
    }

    /** Test seam for the production FuguCore-config probe lookup (B-230 L6 follow-up). */
    static long probeMinorPerCoinFromLookup(java.util.function.Supplier<Object> lookup) {
        return CoreBridge.probeMinorPerCoinFromLookup(lookup);
    }
}
