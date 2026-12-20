package dev.fugu.raid;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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
import java.util.function.BooleanSupplier;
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
        /**
         * B-271 §8.4 (revised, §8.1 mapping): {@code ENTERING} is the <em>intent</em>
         * ({@code ACCEPTED}) stage of the parent entry op (attempt = run+participant+seq).
         * It alone never authorizes the teleport external effect: the caller must first durably
         * record this stage's {@code PROCESSING} marker ({@code teleportDispatchRecorded},
         * journal field 18, via {@link #beginTeleportDispatch}) and win the handover adjudication
         * ({@link #tryHandoverTeleport}) in the same serial boundary as stop/generation checks.
         * Once dispatch is recorded, entry may already have happened, so the attempt is held like
         * {@link #UNKNOWN} — never blind-refunded and never auto-re-teleported. Only a
         * definitively-failed teleport (never attempted, or returned false) rolls back to
         * {@link #COMMITTED} (see {@link #abortEntering}).
         */
        ENTERING,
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

    /**
     * B-271 §8.4 (revised): durable sub-state of a {@code REFUND_PENDING} compensation op.
     * {@link #NOT_SENT_CONFIRMED} = the obligation is journaled but was verifiably never
     * dispatched (safe to dispatch exactly once under the fixed refund key);
     * {@link #DISPATCHED_UNRESOLVED} = a dispatch was journaled <em>before</em> posting and
     * its outcome is not (or not durably) confirmed — the obligation stays held and is never
     * reissued under a new key/op (only an identical-key replay may reconcile it).
     */
    public enum RefundDispatchState {
        NOT_SENT_CONFIRMED,
        DISPATCHED_UNRESOLVED
    }

    /**
     * B-271 §8.1/§8.4 (revised): token for one parent entry op's teleport stage. The parent op is
     * the billing attempt identified by run+participant+{@code attemptSeq} (its fixed charge key);
     * stage order is intent {@code ENTERING} -&gt; dispatch {@code PROCESSING} (field 18) -&gt;
     * effect {@code ENTERED} (WAL) -&gt; stats confirmation ({@code statsRecorded}, field 16) -&gt;
     * parent confirmation ({@link #isEntryParentConfirmed}). A token from a superseded attempt
     * (different seq) is stale and must never hand over or confirm the current attempt.
     */
    public record TeleportDispatch(String runId, UUID playerId, int attemptSeq) {}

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
        /**
         * B-271 §8.4 (revised): true once the refund was durably marked dispatched before
         * posting. Persisted in journal field 15; absence in legacy lines means not sent.
         */
        boolean refundDispatched;
        /**
         * B-271 §8.4 (revised): true once the entered-stats/CD save for this attempt is
         * durably confirmed. Set (and journaled) before the {@code ENTERED} transition so a
         * retry of entry confirmation never re-records stats. Journal field 16.
         */
        boolean statsRecorded;
        /**
         * B-271 §8.4 P2-1: outcome-unknown hold set when the entered-stats save succeeded but
         * its {@code statsRecorded} marker could not be journaled (one-sided save). The durable
         * marker stays {@code false}; this hold (journal field 19, established by a later
         * persist/compaction once the journal is writable again) bars any re-recording of stats
         * and any entry-success confirmation on retry — the attempt stays
         * {@code ENTERING}/{@code UNKNOWN} held for manual reconciliation (§8.4 "never
         * re-record stats"). Legacy lines without field 19 default to false.
         */
        boolean statsOutcomeUnknownHeld;
        /**
         * B-271 §8.4 (442df3e2 revision): durable authoritative non-entry proof for THIS
         * attempt (definite teleport failure rolled back via {@link #abortEntering}, or an
         * explicit never-teleported boundary recorded via
         * {@link #recordAuthoritativeNonEntry}). Absence from a teleport-result list,
         * timeout, offline-at-read-time, or another participant's success never sets this.
         * Journal field 17; legacy lines default to false (fail-closed: held, no refund).
         */
        boolean nonEntryProven;
        /**
         * B-271 §8.1/§8.4 (revised): durable {@code PROCESSING} marker for this attempt's teleport
         * stage. Set and journaled (field 18, appended + forced + read back by the journal ops)
         * <em>before</em> the teleport handover; legacy lines without field 18 default to false
         * (fail-closed: no dispatch, no parent confirmation). Cleared only by a definitive
         * rollback in {@link #abortEntering} (the append-only history retains the PROCESSING line).
         */
        boolean teleportDispatchRecorded;
        /**
         * B-271 §8.1 (revised): in-memory-only handover adjudication result for this process.
         * Set by {@link #tryHandoverTeleport} when stop/generation checks and the teleport handover
         * were serialized; never persisted — after a restart the durable field-18 PROCESSING line
         * is the hold basis.
         */
        boolean teleportHandedOver;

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
        ENTERING_HOLD,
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
    /**
     * B-271 P2: strict tri-state file presence. Only {@link NoSuchFileException} from a
     * no-follow attribute probe proves {@link #ABSENT}; any other {@link IOException}
     * (permission, I/O error, security refusal) is {@link #UNKNOWN} and must degrade /
     * refuse journal creation — never be collapsed into absent by {@code Files.exists}.
     */
    enum Presence {
        PRESENT,
        ABSENT,
        UNKNOWN
    }

    interface JournalFileOps {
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

        long size(Path path) throws IOException;

        List<String> readAllLines(Path path) throws IOException;

        /**
         * Exclusive first creation (Savant P2): opens a brand-new file with {@code CREATE_NEW}
         * only — never {@code CREATE} — writes the header plus first record on that single
         * handle, forces it, and reads it back before returning. If any file already exists at
         * open time (including one created by a competing process after the ABSENT probe) this
         * throws {@link FileAlreadyExistsException} without writing a byte. Only for the
         * verified genuine first initialization; appends to an established journal use
         * {@link #appendExisting}.
         */
        void append(Path path, String content) throws IOException;

        /**
         * Append to an already-established journal without {@code CREATE}: a missing/replaced
         * file must fail instead of being silently recreated. Default is NIO; test doubles that
         * inject append failures must override this together with {@link #append}.
         */
        default void appendExisting(Path path, String content) throws IOException {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel =
                    FileChannel.open(path, StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            byte[] all = Files.readAllBytes(path);
            if (all.length < bytes.length) {
                throw new IOException("billing journal read-back shorter than appended record");
            }
            int offset = all.length - bytes.length;
            for (int i = 0; i < bytes.length; i++) {
                if (all[offset + i] != bytes[i]) {
                    throw new IOException("billing journal read-back mismatch after append");
                }
            }
        }

        /** Runtime-integrity seam (B-271): symlink checks never follow the link. */
        default boolean isSymbolicLink(Path path) {
            return Files.isSymbolicLink(path);
        }

        /** Runtime-integrity seam (B-271): regular-file check without following links. */
        default boolean isRegularFileNoFollow(Path path) {
            return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
        }

        /** Raw bytes for size/SHA-256 integrity verification (B-271). */
        default byte[] readAllBytes(Path path) throws IOException {
            return Files.readAllBytes(path);
        }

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
            // B-271 Savant P2: genuine first creation is exclusive. CREATE_NEW (never CREATE /
            // APPEND) fails with FileAlreadyExistsException — writing nothing — when a competing
            // process created the file after the ABSENT probe, so this instance can never append
            // onto or corrupt that process's journal. The header plus first record are written,
            // forced and read back on the single channel opened here; any mismatch throws so
            // persistLocked latches degraded mode instead of claiming durability.
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel =
                    FileChannel.open(
                            path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                            StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
                ByteBuffer readBack = ByteBuffer.allocate(bytes.length);
                long position = 0L;
                while (readBack.hasRemaining()) {
                    int read = channel.read(readBack, position);
                    if (read < 0) break;
                    position += read;
                }
                readBack.flip();
                byte[] actual = new byte[readBack.remaining()];
                readBack.get(actual);
                if (!Arrays.equals(bytes, actual)) {
                    throw new IOException("billing journal create-new read-back mismatch");
                }
            }
        }

        @Override
        public void copy(Path source, Path target) throws IOException {
            Files.copy(source, target);
        }

        @Override
        public int lastByte(Path path) throws IOException {
            // B-271 P2 tri-state: only NoSuchFileException (genuinely ABSENT) yields -1;
            // permission/other I/O failures propagate instead of masquerading as missing.
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(path.toFile(), "r")) {
                long length = raf.length();
                if (length == 0L) return -1;
                raf.seek(length - 1L);
                return raf.read();
            } catch (NoSuchFileException ex) {
                return -1;
            }
        }

        @Override
        public void writeAtomically(Path path, String content) throws IOException {
            Path parent = path.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            // B-271 Savant P3: a pre-existing compaction temp is never truncated/overwritten.
            // Tri-state probe first: PRESENT (stale partial snapshot or a competing process's
            // in-flight temp) or UNKNOWN (unverifiable) refuses fail-closed — the IOException
            // latches journalDegraded in the caller and both the journal and the temp stay
            // exactly as found. Only a proven ABSENT temp proceeds, opened CREATE_NEW below so
            // a file appearing after the probe likewise refuses instead of being truncated.
            Presence tempPresence = probePresence(temp);
            if (tempPresence != Presence.ABSENT) {
                throw new IOException(
                        "billing journal compaction temp refused presence=" + tempPresence);
            }
            // B-271 §8.1: force the replacement snapshot before the atomic move.
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel =
                    FileChannel.open(
                            temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            // B-271 P2-5: verify the forced temp snapshot by read-back BEFORE replacing the
            // journal, then move atomically only (no non-atomic fallback on
            // AtomicMoveNotSupportedException or any move failure — the IOException
            // propagates, the caller latches journalDegraded, and the original file stays
            // untouched), and verify the replaced file by read-back afterwards.
            if (!Arrays.equals(bytes, Files.readAllBytes(temp))) {
                throw new IOException("billing journal compaction read-back mismatch before replace");
            }
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!Arrays.equals(bytes, Files.readAllBytes(path))) {
                throw new IOException("billing journal compaction read-back mismatch after replace");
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
    /**
     * B-271 runtime integrity: the last verified durable journal size + SHA-256, updated only
     * after a successful load/append/compaction. Before any established-journal write the file
     * must still be a non-symlink regular file with exactly this size and hash; any
     * deletion/truncation/replacement latches {@link #journalDegraded} and nothing is written.
     * Guarded by {@link #lock}.
     */
    private long knownJournalSize = -1L;
    private byte[] knownJournalSha256;
    /** True once a durable journal generation has been verified in this instance. */
    private boolean journalEstablished;

    static final String JOURNAL_INTEGRITY_MISMATCH = "JOURNAL_INTEGRITY_MISMATCH";
    static final String JOURNAL_PERSIST_FAILED = "JOURNAL_PERSIST_FAILED";
    static final String JOURNAL_PERSIST_REFUSED_DEGRADED = "JOURNAL_PERSIST_REFUSED_DEGRADED";
    static final String JOURNAL_MISSING_UNPROVEN = "JOURNAL_MISSING_UNPROVEN";
    static final String JOURNAL_EMPTY_UNPROVEN = "JOURNAL_EMPTY_UNPROVEN";
    static final String JOURNAL_NOT_REGULAR = "JOURNAL_NOT_REGULAR";
    static final String JOURNAL_LOAD_FAILED = "JOURNAL_LOAD_FAILED";
    static final String JOURNAL_MALFORMED = "JOURNAL_MALFORMED";
    static final String JOURNAL_BACKUP_VERIFY_FAILED = "JOURNAL_BACKUP_VERIFY_FAILED";
    static final String JOURNAL_RECOVERED_OPERATOR = "JOURNAL_RECOVERED_OPERATOR";
    static final String JOURNAL_COMPACTION_SKIPPED = "JOURNAL_COMPACTION_SKIPPED";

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
        this(plugin, config, statsStore, true);
    }

    /**
     * B-271 §8.1 / §8.7-2 P1-1: production plugin startup constructs billing with the retry
     * scheduler deferred ({@code enableRetryScheduler=false}) so the billing journal load
     * finishes (read-only: no sweep, refund dispatch, or scheduler start in any constructor)
     * and {@link #isPublicationReady()} can hold publication before any ledger-dependent
     * processing (retained refund sweep / unknown-charge reconciliation) begins;
     * {@link #startRetryScheduler()} opens it — first sweep included — only after the gate
     * passes. The flag is retained for call-site compatibility and no longer starts anything.
     */
    RaidEntryBillingService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidStatsStore statsStore,
            boolean enableRetryScheduler) {
        this(
                config,
                statsStore,
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                null,
                System::currentTimeMillis,
                resolveJournalPath(plugin),
                DEFAULT_COMPLETED_REFUND_CACHE_CAPACITY,
                enableRetryScheduler,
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
        // B-271 §8.1/§8.7-2 P1-1: construction is read-only. loadJournal() never sweeps or
        // dispatches refunds and no constructor starts the retry scheduler (the legacy
        // enableScheduler flag is intentionally not honored here); the first sweep and the
        // periodic scheduler begin only in startRetryScheduler(), after the plugin's
        // pre-publication gate passes.
        if (journalPath != null) {
            loadJournal();
        }
    }

    /**
     * B-271 §8.1 / §8.7-2 P1-1: starts the deferred-refund / unknown-charge retry scheduler
     * and performs the first {@link #sweepDeferredRefunds()} of obligations retained from a
     * previous process. Plugin startup calls this only after {@link #isPublicationReady()}
     * passes, so no periodic ledger-dependent processing (or retained-obligation sweep) runs
     * before the pre-publication gate. Idempotent; a no-op once closed or already started,
     * and a safety-guarded no-op (no sweep, no dispatch, scheduler not opened) while closed
     * or while either ledger is degraded — a later call after recovery may still start it.
     */
    public void startRetryScheduler() {
        synchronized (lock) {
            if (closed.get() || retryScheduler != null) {
                return;
            }
            if (journalReadFailed || journalDegraded || isStatsDegraded()) {
                logger.log(
                        Level.SEVERE,
                        "Raid entry billing retry scheduler start withheld while a ledger is"
                                + " degraded/read-failed; no refund sweep or dispatch before"
                                + " publication (B-271 §8.1/§8.7-2)");
                return;
            }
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
        // First retained-obligation sweep: only now, after the gate passed and the periodic
        // scheduler above is open. sweepDeferredRefunds re-checks degradation (including a
        // stats ledger degraded since the guard above), so this cannot dispatch while degraded.
        try {
            sweepDeferredRefunds();
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Initial deferred entry-refund sweep failed; the periodic retry will re-drive",
                    ex);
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

    /**
     * Held outcome-unknown attempts awaiting reconciliation/manual handling. B-271 §8.4:
     * {@code ENTERING} counts here too — entry may have happened and, like {@code UNKNOWN},
     * it is never blind-refunded.
     */
    public int pendingUnknownChargeCount() {
        synchronized (lock) {
            int count = 0;
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.UNKNOWN || attempt.state == AttemptState.ENTERING) {
                    count++;
                }
            }
            return count;
        }
    }

    /**
     * B-271 §8.4 (revised): distinguishes a {@code REFUND_PENDING} obligation that was
     * durably confirmed never-dispatched from one already dispatched with an unresolved
     * outcome. Empty when no refund obligation is pending for run+player.
     */
    public Optional<RefundDispatchState> refundDispatchState(String runId, UUID playerId) {
        if (runId == null || playerId == null) return Optional.empty();
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null || latest.state != AttemptState.REFUND_PENDING) {
                return Optional.empty();
            }
            return Optional.of(
                    latest.refundDispatched
                            ? RefundDispatchState.DISPATCHED_UNRESOLVED
                            : RefundDispatchState.NOT_SENT_CONFIRMED);
        }
    }

    /**
     * B-271 §8.4 (revised): true when this attempt's entered-stats/CD save was durably
     * confirmed (journal field 16). Entry confirmation retries use it to avoid re-recording.
     */
    public boolean isEntryStatsRecorded(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.statsRecorded;
        }
    }

    /**
     * B-271 §8.4 P2-1: true while this attempt is held outcome-unknown because its
     * entered-stats save succeeded but the {@code statsRecorded} marker could not be
     * journaled (one-sided save). Such an attempt stays {@code ENTERING}/{@code UNKNOWN}
     * held for manual reconciliation: retries neither re-record its stats nor report entry
     * success, and it is never blind-refunded.
     */
    public boolean isEntryStatsOutcomeHeld(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.statsOutcomeUnknownHeld;
        }
    }

    /**
     * B-271 §8.1/§8.4 (revised): true when this attempt's teleport {@code PROCESSING} marker is
     * durably journaled (field 18). {@code ENTERING} (intent) alone never sets this.
     */
    public boolean isTeleportDispatchRecorded(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.teleportDispatchRecorded;
        }
    }

    /**
     * B-271 §8.1/§8.4 (revised): parent entry-op confirmation. The parent op is this attempt
     * (run+participant+seq); it is confirmed only when the actual-move/WAL effect stage
     * ({@code ENTERED}), the stats confirmation ({@code statsRecorded}) <em>and</em> this
     * attempt's durable teleport-dispatch {@code PROCESSING} marker all match the same attempt.
     * {@code ENTERED} alone (e.g. a legacy journal line without field 18, or stats never
     * recorded) is never a success notification basis.
     */
    public boolean isEntryParentConfirmed(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null
                    && latest.state == AttemptState.ENTERED
                    && latest.statsRecorded
                    && latest.teleportDispatchRecorded;
        }
    }

    /**
     * B-271 §8.1/§8.7-2 (revised): pre-publication gate over both ledgers. True only when this
     * service is open, the billing journal was read completely and is not degraded, and the
     * stats ledger does not refuse writes. Plugin startup must evaluate this (and the run
     * service's entry gate) <em>before</em> registering ledger-dependent listeners, periodic
     * tasks, queues or commands; when false, no dependent surface is published and no empty
     * journal is recreated (a journal missing beside positively-loaded stats latches
     * {@code journalReadFailed} at load). Genuine first run (no stats rows, no journal) is ready.
     */
    public boolean isPublicationReady() {
        synchronized (lock) {
            return !closed.get() && !journalReadFailed && !journalDegraded && !isStatsDegraded();
        }
    }

    /**
     * B-271 §8.4 (442df3e2 revision): true when this attempt carries durable authoritative
     * non-entry proof (journal field 17). Only such attempts — or {@code COMMITTED} attempts
     * with a durable pre-entry cancel/ineligibility intent — may become compensation
     * candidates through {@link #confirmEnteredAndRefundAbsent}; absence from the entered
     * list alone never qualifies.
     */
    public boolean isNonEntryProven(String runId, UUID playerId) {
        if (runId == null || playerId == null) return false;
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            return latest != null && latest.nonEntryProven;
        }
    }

    /**
     * Records durable authoritative non-entry proof for this attempt. The caller must have
     * observed at this boundary that teleport was definitely never attempted for this
     * participant in this entry op (e.g. offline/gate-closed/ENTERING-persist-failed before
     * the teleport call). Timeout, absence, another participant's result, or a late result
     * for someone else must never call this. Returns true only when the proof is durable
     * (or no journal is configured); on failure the in-memory flag is rolled back so no
     * compensation is inferred later.
     */
    public boolean recordAuthoritativeNonEntry(String runId, UUID playerId) {
        if (runId == null || playerId == null) {
            return false;
        }
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null || latest.state != AttemptState.COMMITTED) {
                return false;
            }
            if (latest.nonEntryProven) {
                return true;
            }
            latest.nonEntryProven = true;
            if (!persistLocked(latest)) {
                latest.nonEntryProven = false;
                logger.log(
                        Level.SEVERE,
                        "Authoritative non-entry record could not be journaled; compensation"
                                + " withheld while the journal is degraded");
                return false;
            }
            return true;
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
        return !isJournalDegraded()
                && !isStatsDegraded()
                && currencyUnitStatus() == CurrencyUnitStatus.MATCH;
    }

    /**
     * B-271 (CB210) / §8.4: true while the raid-stats ledger refuses writes (unreadable or
     * incomplete load, or a latched write hold after a failed save). Entry, billing, and
     * entry confirmation that depend on recording stats are refused before any charge or
     * success is produced; existing journaled refund obligations are unaffected.
     */
    boolean isStatsDegraded() {
        return statsStore != null && statsStore.isDegraded();
    }

    /**
     * B-271 §8.4: journal writability for entry gates. A degraded/read-failed journal is
     * <em>never</em> auto-probed or auto-cleared in this instance (the former {@code #probe}
     * recovery is abolished): it stays fail-closed until the operator repairs it and calls
     * {@link #recoverJournalAfterOperatorRepair()}, or the process restarts and loads the
     * journal successfully. Caller must not hold {@link #lock}.
     */
    public boolean isJournalWritable() {
        synchronized (lock) {
            return !journalReadFailed && !journalDegraded;
        }
    }

    static final String STATS_DEGRADED_REJECT_REASON =
            "§c戦績ストアが異常なため入場できません（管理者へ連絡してください）。";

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
                // §8.4: on failure persistLocked has latched journalDegraded, which blocks every
                // new charge; the placeholder stays NEW (no state advanced) and its intent is
                // memory-only until a writable journal re-drives it. No charge can slip in.
                boolean placeholderPersisted = persistLocked(placeholder);
                if (!placeholderPersisted) {
                    logger.log(
                            Level.SEVERE,
                            "Cancellation placeholder could not be journaled; new charges stay stopped"
                                    + " while the journal is degraded");
                }
                registration = CancellationRegistration.RECORDED_AWAITING_CHARGE;
            } else {
                latest.cancelRequested = true;
                if (latest.state == AttemptState.COMMITTED) {
                    toPump = enqueueRefundLocked(latest, "raid_entry_cancel_requested");
                }
                // §8.4: cancel intent only (state itself does not advance here). On failure the
                // intent is retained in memory for the recovery sweep/reconciliation while the
                // degraded latch blocks new charges and refund posts.
                boolean intentPersisted = persistLocked(latest);
                if (!intentPersisted) {
                    logger.log(
                            Level.SEVERE,
                            "Cancellation intent could not be journaled; retained in memory while"
                                    + " the journal is degraded");
                }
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
        // B-271 (CB210): a degraded stats ledger makes nobody eligible to enter. Committed
        // charges are still refund-obligated below (existing WAL/refund path is preserved);
        // held unknown/in-flight charges stay held for reconciliation.
        boolean statsDegraded = isStatsDegraded();
        synchronized (lock) {
            for (UUID playerId : unique) {
                if (playerId == null) continue;
                boolean eligibleNow =
                        !statsDegraded && (eligibility == null || eligibility.isEligible(playerId));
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
                    case ENTERING -> {
                        // §8.4: entry may already have happened. Never eligible again through
                        // revalidation and never a refund target; held like UNKNOWN.
                        if (!eligibleNow) latest.cancelRequested = true;
                        boolean enteringIntentPersisted = persistLocked(latest);
                        if (!enteringIntentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "ENTERING cancel intent could not be journaled; attempt stays held");
                        }
                        heldUnknown.add(playerId);
                    }
                    case CHARGING -> {
                        if (!eligibleNow) latest.cancelRequested = true;
                        boolean chargingIntentPersisted = persistLocked(latest);
                        if (!chargingIntentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "CHARGING cancel intent could not be journaled; attempt stays held"
                                            + " while the journal is degraded");
                        }
                        heldInFlight.add(playerId);
                    }
                    case UNKNOWN -> {
                        if (!eligibleNow) latest.cancelRequested = true;
                        boolean unknownIntentPersisted = persistLocked(latest);
                        if (!unknownIntentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "UNKNOWN cancel intent could not be journaled; attempt stays held"
                                            + " while the journal is degraded");
                        }
                        heldUnknown.add(playerId);
                    }
                    case REFUND_PENDING -> {
                        if (!eligibleNow) latest.cancelRequested = true;
                        boolean refundIntentPersisted = persistLocked(latest);
                        if (!refundIntentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "REFUND_PENDING cancel intent could not be journaled; the durable"
                                            + " refund obligation is unchanged");
                        }
                        refundEnqueued.add(playerId);
                    }
                    case NEW -> {
                        if (latest.cancelRequested) {
                            // §8.4: only advance when the transition is durable.
                            persistStateLocked(latest, AttemptState.CANCELLED_NO_CHARGE);
                        } else {
                            latest.cancelRequested = !eligibleNow;
                            boolean newIntentPersisted = persistLocked(latest);
                            if (!newIntentPersisted) {
                                logger.log(
                                        Level.SEVERE,
                                        "NEW cancel intent could not be journaled; attempt is not advanced");
                            } else if (!eligibleNow) {
                                persistStateLocked(latest, AttemptState.CANCELLED_NO_CHARGE);
                            }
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
                            // §8.4: a reconciliation result is confirmed only once durable;
                            // on persist failure the attempt stays UNKNOWN for a later retry.
                            if (persistStateLocked(attempt, AttemptState.COMMITTED)) {
                                resolution = UnknownResolution.NOW_COMMITTED;
                                if (attempt.cancelRequested) {
                                    toPump = enqueueRefundLocked(
                                            attempt, "raid_entry_cancel_unknown_reconciled");
                                }
                            } else {
                                resolution = UnknownResolution.STILL_UNKNOWN;
                            }
                        } else if (outcome == PostingOutcome.EXPLICIT_REJECTED) {
                            if (persistStateLocked(attempt, AttemptState.REJECTED)) {
                                resolution = UnknownResolution.NOW_REJECTED_NO_CHARGE;
                            } else {
                                resolution = UnknownResolution.STILL_UNKNOWN;
                            }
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
     * intends a refund), so after explicit operator recovery or a successful restart load, a periodic/startup
     * retry via {@link #startRetryScheduler()} — these are re-enqueued under their durable attempt
     * refund id and pumped exactly once. No-op while the stats ledger is degraded or the journal is
     * still degraded/read-failed (§8.1/§8.7-2 P1-1: no sweep — hence no
     * dispatch — before the pre-publication gate passes; in particular {@link #loadJournal()}
     * never calls this).
     */
    private void sweepDeferredRefunds() {
        List<AttemptRecord> deferred = new ArrayList<>();
        synchronized (lock) {
            if (isStatsDegraded()) {
                return;
            }
            // B-271: no probe/auto-recovery here. A degraded journal stays degraded in this
            // instance until explicit operator recovery or a successful restart load.
            if (journalDegraded || journalReadFailed || isStatsDegraded()) {
                return;
            }
            for (AttemptRecord attempt : attemptsByKey.values()) {
                if (attempt.state == AttemptState.COMMITTED
                        && attempt.cancelRequested
                        && attempt.minorCost > 0L) {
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
                if (attempt.state != AttemptState.REFUND_PENDING
                        || attempt.refundInFlight
                        || attempt.minorCost <= 0L) {
                    continue;
                }
                if (attempt.refundExhausted) {
                    if (force || now >= attempt.refundNextRetryAtMs) {
                        attempt.refundAttempts = 0;
                        attempt.refundExhausted = false;
                        attempt.refundNextRetryAtMs = now;
                        // §8.4: retry bookkeeping only. The REFUND_PENDING obligation itself is
                        // already durable, and re-posting uses the same fixed refund key, so a
                        // failed bookkeeping persist (journalDegraded latched) must not drop or
                        // alter the obligation; a restart restores the journaled bookkeeping.
                        boolean resetPersisted = persistLocked(attempt);
                        if (!resetPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "Refund retry bookkeeping could not be journaled; the durable"
                                            + " REFUND_PENDING obligation is retained unchanged");
                        }
                    } else {
                        continue;
                    }
                }
                if (!force && now < attempt.refundNextRetryAtMs) continue;
                // B-271 §8.4 (revised): durable dispatched marker BEFORE the single
                // dispatch under the fixed refund key. If the marker cannot be journaled,
                // do not dispatch this round (the journaled NOT_SENT line remains the hold
                // basis); a crash during posting restarts as DISPATCHED_UNRESOLVED, never
                // as never-sent, and never under a fresh key.
                boolean wasDispatched = attempt.refundDispatched;
                attempt.refundDispatched = true;
                if (!persistLocked(attempt)) {
                    attempt.refundDispatched = wasDispatched;
                    logger.log(
                            Level.SEVERE,
                            "Refund dispatch marker could not be journaled; dispatch withheld"
                                    + " while the journal is degraded");
                    continue;
                }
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
                        // §8.4: REFUNDED is confirmed (and cached) only once durable. On persist
                        // failure the attempt rolls back to the journaled REFUND_PENDING state;
                        // a later retry re-posts the same fixed refund key (Core replay cannot
                        // double-credit), and no "refunded" completion is reported meanwhile.
                        owner.state = AttemptState.REFUNDED;
                        owner.refundExhausted = false;
                        if (persistLocked(owner)) {
                            rememberCompletedRefundLocked(owner.refundIdem());
                        } else {
                            owner.state = AttemptState.REFUND_PENDING;
                            logger.log(
                                    Level.SEVERE,
                                    "Entry refund committed by Core but the REFUNDED record could not"
                                            + " be journaled; obligation kept REFUND_PENDING for a"
                                            + " same-key retry");
                        }
                    } else if (owner.state == AttemptState.REFUND_PENDING) {
                        int previousAttempts = owner.refundAttempts;
                        boolean previousExhausted = owner.refundExhausted;
                        long previousNextRetryAtMs = owner.refundNextRetryAtMs;
                        // B-271 §8.4 (revised): an explicit rejection is a definitive
                        // 0-minor outcome, so the dispatch is confirmed not-sent and the
                        // obligation returns to NOT_SENT_CONFIRMED for a later retry. An
                        // OUTCOME_UNKNOWN keeps DISPATCHED_UNRESOLVED (durable marker from
                        // before posting): held, never reissued under a new key; only a
                        // same-key replay may reconcile it, and no completion is reported.
                        if (effective == PostingOutcome.EXPLICIT_REJECTED) {
                            owner.refundDispatched = false;
                        }
                        owner.refundAttempts++;
                        long failedAt = epochMsClock.getAsLong();
                        if (owner.refundAttempts >= MAX_REFUND_POST_ATTEMPTS_PER_ROUND) {
                            owner.refundExhausted = true;
                            owner.refundNextRetryAtMs = failedAt + REFUND_EXHAUSTED_PAUSE_MS;
                            logger.log(
                                    Level.SEVERE,
                                    "CRITICAL: Entry refund round exhausted; obligation retained for later retry"
                                            + " attempts=" + owner.refundAttempts);
                        } else {
                            owner.refundNextRetryAtMs = failedAt + refundBackoffMs(owner.refundAttempts);
                        }
                        if (!persistLocked(owner)) {
                            // Bookkeeping only: restore the journaled retry counters. The
                            // REFUND_PENDING obligation (state + fixed key) is durable already.
                            // The last durable line is the pre-dispatch DISPATCHED marker, so
                            // restore dispatched=true in memory (never rewrite it as not-sent).
                            owner.refundAttempts = previousAttempts;
                            owner.refundExhausted = previousExhausted;
                            owner.refundNextRetryAtMs = previousNextRetryAtMs;
                            owner.refundDispatched = true;
                            logger.log(
                                    Level.SEVERE,
                                    "Refund failure bookkeeping could not be journaled; durable"
                                            + " REFUND_PENDING obligation retained");
                        }
                        logger.log(
                                Level.WARNING,
                                "Entry refund outcome=" + effective
                                        + " (attempt " + owner.refundAttempts + "/" + MAX_REFUND_POST_ATTEMPTS_PER_ROUND
                                        + ", obligation retained)");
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
        // B-271 (CB210): refuse before cooldown/billing/entry work when the stats ledger is
        // degraded, so no BillingGateway charge, entry confirmation, or success result occurs.
        if (isStatsDegraded()) {
            return ChargeResult.reject(STATS_DEGRADED_REJECT_REASON);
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
            // B-271: no probe/auto-recovery. A degraded journal rejects new charges until
            // explicit operator recovery or a successful restart load.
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
                            persistStateLocked(attempt, AttemptState.CANCELLED_NO_CHARGE);
                            return CompletableFuture.completedFuture(ChargeResult.reject(
                                    "§c参加前にキャンセルが記録されたため参加を中止しました。"));
                        }
                        if (!persistStateLocked(attempt, AttemptState.CHARGING)) {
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
                    // §8.4 (442df3e2): the compensation op is only enqueued/dispatched here;
                    // never announce a completed refund before its durable CONFIRMED.
                    return ChargeResult.reject("§c参加前にキャンセルが記録されたため参加を中止しました。返金手続き中です。");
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
                if (!persistStateLocked(attempt, AttemptState.COMMITTED)) {
                    // §8.4: the charge posted, but its confirmation is not durable. Hold as
                    // UNKNOWN (journal still shows CHARGING, which a restart maps to UNKNOWN)
                    // and never report success; reconciliation uses the same fixed key.
                    attempt.state = AttemptState.UNKNOWN;
                    boolean unknownSnapshotPersisted = persistLocked(attempt);
                    if (!unknownSnapshotPersisted) {
                        logger.log(
                                Level.SEVERE,
                                "UNKNOWN snapshot could not be journaled; the durable CHARGING"
                                        + " record maps to UNKNOWN on restart");
                    }
                    result = unknownJoinReject(attempt);
                } else if (attempt.cancelRequested) {
                    toPump = enqueueRefundLocked(attempt, "raid_join_cancelled_during_billing");
                    result = ChargeResult.reject(
                            "§c決済中にキャンセルされたため参加を中止しました。返金手続き中です。");
                } else {
                    result = ChargeResult.success();
                }
            } else if (outcome == PostingOutcome.OUTCOME_UNKNOWN) {
                attempt.state = AttemptState.UNKNOWN;
                boolean unknownPersisted = persistLocked(attempt);
                if (!unknownPersisted) {
                    logger.log(
                            Level.SEVERE,
                            "UNKNOWN join outcome could not be journaled; attempt held in memory"
                                    + " (restart maps CHARGING to UNKNOWN)");
                }
                result = unknownJoinReject(attempt);
            } else {
                attempt.state = AttemptState.REJECTED;
                boolean rejectedPersisted = persistLocked(attempt);
                if (!rejectedPersisted) {
                    logger.log(
                            Level.SEVERE,
                            "REJECTED join outcome could not be journaled; journal remains degraded"
                                    + " and the attempt is treated as resolved only in memory");
                }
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
            case ENTERING_HOLD -> ChargeResult.reject(
                    "§e前回の入場処理が保留中のため、新規決済はできません（確定後に再試行してください）。取引ID: §f"
                            + chargeIdem + " §eを確認してください。");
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
                        "§c決済中にキャンセルされたメンバーがいるため出撃を中止しました。返金手続き中です。"));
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
                persistStateLocked(attempt, AttemptState.CANCELLED_NO_CHARGE);
                List<AttemptRecord> toRefund = new ArrayList<>(committedRecords);
                for (AttemptRecord committed : toRefund) {
                    enqueueRefundLocked(committed, "raid_entry_abort_refund");
                }
                pumpRefunds(toRefund, true);
                return CompletableFuture.completedFuture(ChargeResult.reject(
                        "§c" + resolvePlayerName(memberId) + " は決済中にキャンセルが記録されたため出撃を中止しました。"));
            }
            if (!persistStateLocked(attempt, AttemptState.CHARGING)) {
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
                    boolean treatAsUnknown = false;
                    if (outcome == PostingOutcome.COMMITTED) {
                        boolean cancelledNow;
                        boolean committedPersisted;
                        synchronized (lock) {
                            committedPersisted = persistStateLocked(attempt, AttemptState.COMMITTED);
                            if (!committedPersisted) {
                                // §8.4: charge posted but confirmation not durable. Hold as
                                // UNKNOWN (journal shows CHARGING; a restart maps it to
                                // UNKNOWN) and fall through to the unknown handling below —
                                // never report success and never blind-refund this member.
                                attempt.state = AttemptState.UNKNOWN;
                                boolean unknownSnapshotPersisted = persistLocked(attempt);
                                if (!unknownSnapshotPersisted) {
                                    logger.log(
                                            Level.SEVERE,
                                            "UNKNOWN snapshot could not be journaled; the durable"
                                                    + " CHARGING record maps to UNKNOWN on restart");
                                }
                            }
                            cancelledNow = attempt.cancelRequested;
                        }
                        if (committedPersisted) {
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
                                                + " は決済中にキャンセルが記録されたため出撃を中止しました。返金手続き中です。"));
                            }
                            return chargeMembersSequentiallyAsync(
                                    runId, tier, currencyId, minorCost, chargeReason, members, attempts,
                                    alreadyCommitted, committedRecords, index + 1, refundCandidates);
                        }
                        treatAsUnknown = true;
                    }
                    boolean unknown = treatAsUnknown || outcome == PostingOutcome.OUTCOME_UNKNOWN;
                    List<AttemptRecord> priors;
                    synchronized (refundCandidates) {
                        priors = new ArrayList<>(committedRecords);
                    }
                    synchronized (lock) {
                        attempt.state = unknown ? AttemptState.UNKNOWN : AttemptState.REJECTED;
                        boolean outcomePersisted = persistLocked(attempt);
                        if (!outcomePersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "Entry charge outcome could not be journaled; attempt held while"
                                            + " the journal is degraded (restart maps CHARGING to UNKNOWN)");
                        }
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
                                        "§c" + resolvePlayerName(memberId) + " の入場決済が結果不明となったため出撃を中止しました（決済完了済みメンバーは返金手続き中・取引ID: §f"
                                                + post.idem() + "§c）。"));
                    }
                    return CompletableFuture.completedFuture(
                            ChargeResult.reject("§c入場料の決済に失敗したため決済済みメンバーへの返金手続きを行い、出撃を中止しました。"));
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
                        boolean intentPersisted = persistLocked(attempt);
                        if (!intentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "Cancel intent could not be journaled in refundRun; retained in"
                                            + " memory while the journal is degraded");
                        }
                    }
                    case ENTERING -> {
                        // §8.4: entry may have happened; never blind-refund an ENTERING attempt.
                        // Record the intent for manual reconciliation and hold it.
                        attempt.cancelRequested = true;
                        boolean enteringIntentPersisted = persistLocked(attempt);
                        if (!enteringIntentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "ENTERING cancel intent could not be journaled; attempt stays held");
                        }
                    }
                    case NEW -> {
                        attempt.cancelRequested = true;
                        persistStateLocked(attempt, AttemptState.CANCELLED_NO_CHARGE);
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
     *
     * <p>§8.4 (442df3e2): callers must invoke this only at a boundary where this participant
     * definitively did not enter in this op (gate closed before teleport, ENTERING persist
     * failure, definite teleport failure already rolled back, pre-entry cancel/ineligibility)
     * — never inferred from absence, a deadline, another participant's result, or a late
     * result. The refund is the separate compensation op ({@link #enqueueRefundLocked});
     * completion is signalled only by its durable {@code REFUNDED} state, never by enqueue.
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
                    boolean intentPersisted = persistLocked(latest);
                    if (!intentPersisted) {
                        logger.log(
                                Level.SEVERE,
                                "Cancel intent could not be journaled in refundDirect; retained in"
                                        + " memory while the journal is degraded");
                    }
                }
                case ENTERING -> {
                    // §8.4: entry may have happened — never blind-refund; held for reconciliation.
                }
                default -> {
                    // No confirmed charge to refund; never mint.
                }
            }
        }
        if (toPump != null) pumpRefunds(List.of(toPump), true);
    }

    /**
     * B-271 §8.4: journals {@code ENTERING} immediately before the teleport external side
     * effect. Returns true only when the transition is durable (or no journal is configured);
     * on failure the attempt stays {@code COMMITTED} (journalDegraded latched), so the caller
     * must not teleport and may refund through the existing WAL path exactly once. An attempt
     * already {@code ENTERING} is held: this returns false so no second teleport is issued.
     */
    public boolean beginEntering(String runId, UUID playerId) {
        if (runId == null || playerId == null) {
            return false;
        }
        synchronized (lock) {
            if (isStatsDegraded()) {
                return false;
            }
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null || latest.cancelRequested) {
                return false;
            }
            // Paid: durable COMMITTED. Free: a registered 0-minor NEW intent (see
            // {@link #beginFreeEntry}) may likewise advance to ENTERING exactly once.
            boolean paidReady = latest.state == AttemptState.COMMITTED;
            boolean freeReady = latest.minorCost <= 0L && latest.state == AttemptState.NEW;
            if (!paidReady && !freeReady) {
                return false;
            }
            return persistStateLocked(latest, AttemptState.ENTERING);
        }
    }

    /**
     * B-271 §8.4 (revised): records the durable per-participant entry intent for a
     * <em>free</em> entry (charging disabled or a zero-cost tier) and returns true only
     * when the intent is journaled as {@code ENTERING} — before any teleport for this
     * participant. The intent is non-aggregating: it records no stats/cooldown and is
     * excluded from entered aggregates until the post-teleport confirmation
     * ({@link #confirmEnteredAndRefundAbsent} / {@link #recordJoinedPlayerEntered})
     * advances the same attempt to {@code ENTERED}. Re-calling while already
     * {@code ENTERING} is idempotent (the durable intent already exists). A fresh attempt
     * id is issued only after a previous attempt is terminal-resolved, mirroring paid
     * rejoin semantics; a cancelled or unresolved attempt never authorizes entry.
     * No money moves: the attempt carries 0 minor and never creates a refund obligation.
     */
    public boolean beginFreeEntry(String runId, RaidTier tier, UUID playerId) {
        if (runId == null || runId.isBlank() || playerId == null) {
            return false;
        }
        synchronized (lock) {
            if (isStatsDegraded()) {
                return false;
            }
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest != null && !latest.isTerminalResolved()) {
                if (latest.minorCost > 0L || latest.cancelRequested) {
                    return false;
                }
                if (latest.state == AttemptState.ENTERING) {
                    return true;
                }
                if (latest.state != AttemptState.NEW && latest.state != AttemptState.COMMITTED) {
                    return false;
                }
                fillFreeEntryPayloadLocked(latest, tier);
                return persistStateLocked(latest, AttemptState.ENTERING);
            }
            int seq = latest == null ? 1 : latest.seq + 1;
            AttemptRecord attempt = new AttemptRecord(runId, playerId, seq);
            fillFreeEntryPayloadLocked(attempt, tier);
            registerAttemptLocked(attempt);
            attempt.state = AttemptState.ENTERING;
            if (persistLocked(attempt)) {
                return true;
            }
            // Intent could not be journaled: last durable state stays NEW (or absent) and
            // journalDegraded is latched; the caller must not teleport.
            attempt.state = AttemptState.NEW;
            logger.log(
                    Level.SEVERE,
                    "Free-entry ENTERING intent could not be journaled; entry withheld"
                            + " while the journal is degraded");
            return false;
        }
    }

    private void fillFreeEntryPayloadLocked(AttemptRecord attempt, RaidTier tier) {
        if (attempt.tierName == null || attempt.tierName.isBlank()) {
            attempt.tierName = tier != null ? tier.name() : "";
        }
        if (attempt.currencyId == null || attempt.currencyId.isBlank()) {
            attempt.currencyId = config.entryCurrencyId();
        }
        attempt.minorCost = 0L;
        if (attempt.chargeReason == null || attempt.chargeReason.isBlank()) {
            attempt.chargeReason = "raid_free_entry";
        }
    }

    /**
     * B-271 §8.4: rolls a definitively-failed teleport back from {@code ENTERING} to
     * {@code COMMITTED} so the existing absent-refund path applies exactly once. Returns true
     * only when the rollback is durable; on failure the attempt stays {@code ENTERING} held
     * (entry outcome unknown) and must not be refunded. A durable paid rollback also records
     * this attempt's authoritative non-entry proof (journal field 17, same snapshot), which
     * is what later makes it a compensation candidate — never mere absence from a list.
     * Callers must invoke this only for a definite teleport failure
     * ({@code teleported == false}), never for an exception/late/unknown result.
     *
     * <p>§8.1 (revised): also usable when the teleport was definitively <em>never attempted</em>
     * (dispatch could not be journaled, or the handover gate closed before the teleport call);
     * the rollback clears this attempt's dispatch marker in the same snapshot (the append-only
     * PROCESSING line remains in journal history).
     */
    public boolean abortEntering(String runId, UUID playerId) {
        if (runId == null || playerId == null) {
            return false;
        }
        synchronized (lock) {
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null || latest.state != AttemptState.ENTERING) {
                return false;
            }
            // Paid: roll back to COMMITTED (+ non-entry proof) so the compensation path
            // applies exactly once. Free (0-minor): resolve as cancelled-without-charge so
            // the participant may retry entry under a fresh attempt id; no refund obligation
            // can arise.
            AttemptState previousState = latest.state;
            boolean previousProven = latest.nonEntryProven;
            boolean previousDispatch = latest.teleportDispatchRecorded;
            boolean previousHandedOver = latest.teleportHandedOver;
            latest.state =
                    latest.minorCost <= 0L
                            ? AttemptState.CANCELLED_NO_CHARGE
                            : AttemptState.COMMITTED;
            if (latest.minorCost > 0L) {
                latest.nonEntryProven = true;
            }
            latest.teleportDispatchRecorded = false;
            latest.teleportHandedOver = false;
            if (persistLocked(latest)) {
                return true;
            }
            latest.state = previousState;
            latest.nonEntryProven = previousProven;
            latest.teleportDispatchRecorded = previousDispatch;
            latest.teleportHandedOver = previousHandedOver;
            return false;
        }
    }

    /**
     * B-271 §8.1/§8.4 (revised): durably records this attempt's teleport-stage {@code PROCESSING}
     * marker (journal field 18; append + force + read-back inside the journal ops) and returns
     * its dispatch token. This is the step between the {@code ENTERING} intent and any teleport
     * handover: when the marker cannot be journaled the in-memory flag is rolled back, the
     * journal is degraded, and the caller must not teleport (a definite never-attempted boundary
     * for {@link #abortEntering}). Exactly one dispatch per attempt: a second call returns empty
     * so an outcome-unknown teleport is never re-dispatched.
     */
    public Optional<TeleportDispatch> beginTeleportDispatch(String runId, UUID playerId) {
        if (runId == null || playerId == null) {
            return Optional.empty();
        }
        synchronized (lock) {
            if (isStatsDegraded()) {
                return Optional.empty();
            }
            AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (latest == null
                    || latest.state != AttemptState.ENTERING
                    || latest.cancelRequested
                    || latest.teleportDispatchRecorded) {
                return Optional.empty();
            }
            latest.teleportDispatchRecorded = true;
            if (!persistLocked(latest)) {
                latest.teleportDispatchRecorded = false;
                return Optional.empty();
            }
            return Optional.of(new TeleportDispatch(runId, playerId, latest.seq));
        }
    }

    /**
     * B-271 §8.1 (revised): serial handover adjudication for the teleport external effect.
     * Under the billing lock, revalidates that {@code dispatch} still identifies the latest
     * attempt ({@code ENTERING} intent + durable {@code PROCESSING} marker, not cancelled,
     * stats ledger writable) and that the caller's stop/generation {@code gateOpen} still holds;
     * only then marks the handover and returns true. The caller must invoke the actual teleport
     * immediately after this returns true (the run service additionally serializes gate +
     * teleport under its handover lock and sets shutdown under the same lock). A stale token
     * from a superseded attempt, a missing dispatch marker, or a closed gate returns false and
     * the teleport must not be attempted by this op.
     */
    public boolean tryHandoverTeleport(TeleportDispatch dispatch, BooleanSupplier gateOpen) {
        if (dispatch == null || dispatch.runId() == null || dispatch.playerId() == null) {
            return false;
        }
        synchronized (lock) {
            AttemptRecord latest =
                    latestByRunPlayer.get(runPlayerKey(dispatch.runId(), dispatch.playerId()));
            if (latest == null
                    || latest.seq != dispatch.attemptSeq()
                    || latest.state != AttemptState.ENTERING
                    || !latest.teleportDispatchRecorded
                    || latest.cancelRequested
                    || isStatsDegraded()) {
                return false;
            }
            boolean gate;
            try {
                gate = gateOpen == null || gateOpen.getAsBoolean();
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Teleport handover gate evaluation failed; handover refused", ex);
                return false;
            }
            if (!gate) {
                return false;
            }
            latest.teleportHandedOver = true;
            return true;
        }
    }

    /** B-271 §8.1 (revised): true while {@code dispatch} still identifies the current {@code ENTERING}+dispatched attempt. */
    public boolean isTeleportDispatchCurrent(TeleportDispatch dispatch) {
        if (dispatch == null || dispatch.runId() == null || dispatch.playerId() == null) {
            return false;
        }
        synchronized (lock) {
            AttemptRecord latest =
                    latestByRunPlayer.get(runPlayerKey(dispatch.runId(), dispatch.playerId()));
            return latest != null
                    && latest.seq == dispatch.attemptSeq()
                    && latest.state == AttemptState.ENTERING
                    && latest.teleportDispatchRecorded
                    && !latest.cancelRequested;
        }
    }

    /**
     * B-271 §8.4: {@code COMMITTED}/{@code ENTERING} -&gt; {@code ENTERED}, advancing only when
     * durable. Caller must hold {@link #lock} and have checked the stats gate.
     */
    private boolean transitionToEnteredLocked(AttemptRecord attempt) {
        return persistStateLocked(attempt, AttemptState.ENTERED);
    }

    /**
     * Finalizes billing when participants actually enter (contract of the {@code try*} boundary
     * below; the public void delegate discards its result). {@code enteredIds} is the caller's
     * teleport-result list for this op and is authoritative only for the listed participants:
     * absence from it proves nothing about anyone else (deadline, absence, another
     * participant's success, or a late result must never determine a non-listed participant).
     *
     * <p>B-271 §8.4 (revised, 442df3e2): per participant, the entered-stats/CD batch save is
     * confirmed <em>before</em> the same attempt's {@code ENTERED} transition, and
     * {@code ENTERED} is journaled only after that save (and its durable
     * {@code statsRecorded} marker). Returns true only when every entered participant is
     * confirmed that way; callers must not show entry success otherwise, and one
     * participant's held state never confirms or refunds another. Failures are held per
     * participant ({@code ENTERING}/{@code COMMITTED} with durable stats marker where
     * applicable; a stats save whose marker could not be journaled is held outcome-unknown
     * for manual reconciliation, P2-1) and retries never re-record stats, re-teleport, or
     * blind-refund. Absent
     * {@code ENTERING}/{@code UNKNOWN} starters stay held for reconciliation; absent
     * {@code COMMITTED} starters become compensation candidates only with durable
     * authoritative non-entry proof for their own attempt ({@code nonEntryProven} via
     * definite-failure rollback or an explicit never-teleported record) or a durable
     * pre-entry cancel/ineligibility intent — otherwise they stay held
     * {@code COMMITTED} without refund, including while the stats ledger is degraded.
     */
    /**
     * HEAD-compatible void entry point (discards the confirmation result); approved callers use
     * {@link #tryConfirmEnteredAndRefundAbsent} and must not report success unless it returns true
     * (and, for a parent-confirmed notice, {@link #isEntryParentConfirmed} also holds).
     */
    public void confirmEnteredAndRefundAbsent(String runId, RaidTier tier, List<UUID> enteredIds) {
        tryConfirmEnteredAndRefundAbsent(runId, tier, enteredIds);
    }

    /** §8.4 internal result boundary: the former boolean body of {@code confirmEnteredAndRefundAbsent}. */
    boolean tryConfirmEnteredAndRefundAbsent(
            String runId, RaidTier tier, List<UUID> enteredIds) {
        if (runId == null) return false;
        long nowMs = epochMsClock.getAsLong();
        boolean statsDegraded = isStatsDegraded();
        LinkedHashSet<UUID> enteredSet =
                enteredIds == null ? new LinkedHashSet<>() : new LinkedHashSet<>(enteredIds);
        enteredSet.remove(null);
        List<AttemptRecord> toPump = new ArrayList<>();

        // Phase 1 (lock): classify each entered participant by its latest attempt.
        Map<UUID, AttemptRecord> enteredAttempts = new LinkedHashMap<>();
        List<AttemptRecord> statsPendingAttempts = new ArrayList<>();
        boolean anyEnteredUnconfirmable = false;
        synchronized (lock) {
            for (UUID playerId : enteredSet) {
                AttemptRecord latest = latestByRunPlayer.get(runPlayerKey(runId, playerId));
                if (latest == null) {
                    // B-271 P3-8: no attempt for this run+player — stats-only confirmation
                    // is refused (no authoritative entry evidence to confirm against).
                    // RunService paths always journal an attempt (paid charge or free
                    // ENTERING intent) before teleporting, so this only rejects direct
                    // public-API calls without a journaled entry.
                    anyEnteredUnconfirmable = true;
                    continue;
                }
                switch (latest.state) {
                    case COMMITTED, ENTERING, ENTERED -> {
                        enteredAttempts.put(playerId, latest);
                        if (latest.statsOutcomeUnknownHeld) {
                            // §8.4 P2-1: one-sided stats save (stats durable, marker not
                            // journaled) — held for manual reconciliation. Never re-record
                            // its stats and never confirm entry success on any retry.
                            anyEnteredUnconfirmable = true;
                        } else if (!latest.statsRecorded) {
                            statsPendingAttempts.add(latest);
                        }
                    }
                    case NEW -> {
                        if (latest.minorCost <= 0L && !latest.cancelRequested) {
                            enteredAttempts.put(playerId, latest);
                            if (latest.statsOutcomeUnknownHeld) {
                                anyEnteredUnconfirmable = true;
                            } else if (!latest.statsRecorded) {
                                statsPendingAttempts.add(latest);
                            }
                        } else {
                            anyEnteredUnconfirmable = true;
                        }
                    }
                    default -> anyEnteredUnconfirmable = true;
                }
            }
        }

        // Phase 2 (no lock held): one atomic stats batch for participants whose entered
        // stats are not yet durably recorded. A failed save rolls every row back in the
        // stats store, so a retry may re-attempt the batch safely.
        boolean statsConfirmed = statsStore == null;
        boolean statsNeeded = !statsPendingAttempts.isEmpty();
        if (statsNeeded && !statsDegraded && statsStore != null) {
            Map<UUID, String> names = new LinkedHashMap<>();
            for (AttemptRecord pending : statsPendingAttempts) {
                names.put(pending.playerId, resolvePlayerName(pending.playerId));
            }
            statsConfirmed =
                    statsStore.tryRecordEnteredBatch(
                            names, tier, nowMs, config.entryCooldownEnabled());
        }
        if (statsNeeded && statsDegraded) {
            logger.log(
                    Level.SEVERE,
                    "Entry confirmation held while raid-stats store is degraded;"
                            + " entered attempts stay unconfirmed for reconciliation");
        }

        // Phase 3 (lock): durably mark stats-recorded per attempt, then transition each
        // confirmed participant to ENTERED. A participant whose marker or ENTERED line
        // could not be journaled stays held individually. While the durable marker is
        // known, retries never re-record its stats. §8.4 P2-1: when the stats save itself
        // succeeded but the marker persist failed, the save is one-sided (outcome unknown)
        // — the attempt is held ENTERING/UNKNOWN for manual reconciliation instead of
        // rolling the marker back for a re-recording retry (§8.4 "never re-record stats"):
        // no ENTERED transition, no success result, no auto re-record on retry or restart.
        boolean allEnteredConfirmed = !anyEnteredUnconfirmable;
        Set<AttemptRecord> statsMarkerHeld = new HashSet<>();
        // Establish the durable field-19 hold for already-held attempts on any retry once
        // the journal may be writable again (a failed persist keeps the in-memory hold and
        // the degraded latch; shutdown compaction likewise persists it). This never records
        // stats and never confirms entry.
        synchronized (lock) {
            for (AttemptRecord held : enteredAttempts.values()) {
                if (held.statsOutcomeUnknownHeld && !held.statsRecorded) {
                    persistLocked(held);
                }
            }
        }
        if (statsConfirmed && !statsPendingAttempts.isEmpty()) {
            synchronized (lock) {
                for (AttemptRecord pending : statsPendingAttempts) {
                    pending.statsRecorded = true;
                    if (!persistLocked(pending)) {
                        // B-271 §8.4 P2-1: the durable marker stays false (never claim
                        // durability the journal does not have), but the in-memory marker
                        // rollback must NOT license a re-recording retry. When a real stats
                        // save just succeeded (statsStore != null), latch the
                        // outcome-unknown hold, notify as held for manual reconciliation,
                        // and do not advance to ENTERED. (With no stats store no stats row
                        // exists, so a marker-only retry remains safe and unheld.)
                        pending.statsRecorded = false;
                        if (statsStore != null) {
                            pending.statsOutcomeUnknownHeld = true;
                            logger.log(
                                    Level.SEVERE,
                                    "Entered stats saved but the statsRecorded marker could not"
                                            + " be journaled (one-sided save, outcome unknown) for "
                                            + pending.chargeIdem()
                                            + "; attempt held ENTERING for manual reconciliation"
                                            + " — stats will not be re-recorded and entry will not"
                                            + " be confirmed on retry");
                        }
                        statsMarkerHeld.add(pending);
                        allEnteredConfirmed = false;
                    }
                }
            }
        } else if (statsNeeded && !statsConfirmed) {
            allEnteredConfirmed = false;
        }
        synchronized (lock) {
            for (Map.Entry<UUID, AttemptRecord> entry : enteredAttempts.entrySet()) {
                AttemptRecord attempt = entry.getValue();
                if (!attempt.statsRecorded || statsMarkerHeld.contains(attempt)) {
                    allEnteredConfirmed = false;
                    continue;
                }
                if (attempt.state == AttemptState.ENTERED) {
                    continue;
                }
                if (!transitionToEnteredLocked(attempt)) {
                    // Held ENTERING/COMMITTED with stats already durable: mismatch held
                    // for reconciliation — never auto-re-teleported or auto-refunded.
                    allEnteredConfirmed = false;
                }
            }
        }
        // Phase 4 (lock): absent participants. §8.4 (442df3e2): absence from enteredIds
        // alone (timeout/absent/partial success/late result) never proves non-entry for
        // anyone. An absent COMMITTED attempt is a compensation candidate only with its
        // own durable authoritative non-entry proof, or a durable pre-entry cancel intent
        // recorded before entry existed; otherwise it stays held, untouched by the entered
        // participants' outcomes above.
        synchronized (lock) {
            for (AttemptRecord attempt : attemptsForRunLocked(runId)) {
                if (enteredSet.contains(attempt.playerId)) {
                    continue;
                }
                switch (attempt.state) {
                    case COMMITTED -> {
                        if (attempt.nonEntryProven || attempt.cancelRequested) {
                            toPump.add(enqueueRefundLocked(attempt, "raid_entry_not_entered"));
                        } else {
                            logger.log(
                                    Level.WARNING,
                                    "Committed attempt absent at entry confirmation without"
                                            + " authoritative non-entry proof; held without refund");
                        }
                    }
                    case ENTERING ->
                        // §8.4: absent ENTERING may have entered — never blind-refund.
                        logger.log(
                                Level.WARNING,
                                "ENTERING attempt absent at entry confirmation; held without"
                                        + " refund for reconciliation");
                    case CHARGING -> {
                        attempt.cancelRequested = true;
                        boolean intentPersisted = persistLocked(attempt);
                        if (!intentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "CHARGING cancel intent could not be journaled; held while"
                                            + " the journal is degraded");
                        }
                    }
                    case UNKNOWN -> {
                        // Absent at entry confirmation counts as cancellation: persist the intent
                        // so a later NOW_COMMITTED reconciliation auto-enqueues the refund under
                        // the same attempt id instead of leaving a charged-but-never-entered attempt.
                        attempt.cancelRequested = true;
                        boolean intentPersisted = persistLocked(attempt);
                        if (!intentPersisted) {
                            logger.log(
                                    Level.SEVERE,
                                    "UNKNOWN cancel intent could not be journaled; held while"
                                            + " the journal is degraded");
                        }
                        logger.log(
                                Level.WARNING,
                                "Entry charge still UNKNOWN at entry confirmation; cancel intent persisted"
                                        + " and held for reconciliation");
                    }
                    case NEW -> persistStateLocked(attempt, AttemptState.CANCELLED_NO_CHARGE);
                    default -> {
                        // ENTERED/REFUND_PENDING/terminal: nothing to finalize.
                    }
                }
            }
        }
        pumpRefunds(toPump, true);
        return allEnteredConfirmed;
    }

    /**
     * Records cooldown and run start in 1 save for a late {@code /raid join} entrant.
     *
     * <p>B-271 §8.4 (revised) + P1-1: run-scoped. Only the latest attempt of the given
     * {@code runId} is ever targeted — attempts of other runs (held {@code ENTERING} or
     * deferred-refund {@code COMMITTED} from an earlier run) are left untouched, so a new
     * run's entry can never erase an old run's refund obligation or double/miss its stats.
     * The entered-stats save is confirmed first, its durable {@code statsRecorded} marker
     * is journaled for that single attempt, and only then does it transition to
     * {@code ENTERED}; returns true only when both are confirmed (an already
     * {@code ENTERED}+marked attempt is an idempotent success). On any failure the call
     * returns false and the caller must not report entry success, re-teleport, or refund:
     * the attempt stays {@code ENTERING}/{@code COMMITTED} held. §8.4 P2-1: when the stats
     * save succeeded but its marker persist failed (one-sided save, outcome unknown), the
     * durable marker stays false and the attempt is latched held for manual reconciliation
     * — retries neither re-record its stats nor report success (the durable field-19 hold
     * survives restart once journaled by a later persist/compaction). No attempt, a
     * {@code cancelRequested} attempt, a terminal attempt other than the
     * already-{@code ENTERED} idempotent case, or any other state is refused outright
     * (P3-8: no stats-only confirmation without an attempt). Retries never re-record stats
     * for a durably marked or outcome-held attempt; a single attempt is processed, so there
     * is no cross-attempt partial transition.
     */
    /** §8.4 internal result boundary (new run-scoped overload; no HEAD signature existed). */
    boolean tryRecordJoinedPlayerEntered(
            String runId, UUID playerId, String playerName, RaidTier tier) {
        if (runId == null || runId.isBlank() || playerId == null) {
            return false;
        }
        // B-271 (CB210): refuse entry confirmation + stats recording while degraded.
        if (isStatsDegraded()) {
            logger.log(
                    Level.SEVERE,
                    "Refusing joined-entry recording while raid-stats store is degraded");
            return false;
        }
        AttemptRecord target;
        boolean markerRecorded;
        boolean outcomeHeld;
        synchronized (lock) {
            target = latestByRunPlayer.get(runPlayerKey(runId, playerId));
            if (target == null || target.cancelRequested || !isJoinedEntryTargetLocked(target)) {
                return false;
            }
            markerRecorded = target.statsRecorded;
            outcomeHeld = target.statsOutcomeUnknownHeld;
        }
        // §8.4 P2-1: an outcome-held attempt must never re-record stats or succeed on retry.
        if (!markerRecorded
                && !outcomeHeld
                && statsStore != null
                && !statsStore.tryRecordRunStartedWithCooldown(
                        playerId, playerName, tier, epochMsClock.getAsLong(),
                        config.entryCooldownEnabled())) {
            return false;
        }
        synchronized (lock) {
            // Re-validate under the lock: still this run's latest attempt and still eligible.
            if (latestByRunPlayer.get(runPlayerKey(runId, playerId)) != target
                    || target.cancelRequested
                    || !isJoinedEntryTargetLocked(target)) {
                return false;
            }
            if (target.statsOutcomeUnknownHeld) {
                // Establish the durable field-19 hold if the journal recovered; the
                // in-memory hold stands either way. Never confirm, never re-record.
                persistLocked(target);
                return false;
            }
            if (!target.statsRecorded) {
                target.statsRecorded = true;
                if (!persistLocked(target)) {
                    // §8.4 P2-1: durable marker stays false (never claim durability the
                    // journal lacks), but rollback must not license a re-recording retry:
                    // a real stats save just succeeded above, so latch the outcome-unknown
                    // hold and keep the attempt ENTERING/COMMITTED held for manual
                    // reconciliation, with no success result. (No stats store => no stats
                    // row was saved, so a marker-only retry remains safe.)
                    target.statsRecorded = false;
                    if (statsStore != null) {
                        target.statsOutcomeUnknownHeld = true;
                        logger.log(
                                Level.SEVERE,
                                "Joined-entry stats saved but the statsRecorded marker could not"
                                        + " be journaled (one-sided save, outcome unknown) for "
                                        + target.chargeIdem()
                                        + "; attempt held for manual reconciliation — stats will"
                                        + " not be re-recorded and entry will not be confirmed on"
                                        + " retry");
                    }
                    return false;
                }
            }
            if (target.state != AttemptState.ENTERED && !transitionToEnteredLocked(target)) {
                return false;
            }
            return true;
        }
    }

    /** Caller holds {@link #lock}. Eligible joined-entry targets: not terminal-resolved non-entry. */
    private boolean isJoinedEntryTargetLocked(AttemptRecord attempt) {
        return attempt.state == AttemptState.COMMITTED
                || attempt.state == AttemptState.ENTERING
                || attempt.state == AttemptState.ENTERED;
    }

    /**
     * Compatibility overload without a run id. B-271 P1-1: delegates only when the target
     * is uniquely identifiable (exactly one eligible latest attempt for this player across
     * all runs); with zero or multiple candidates it refuses without recording stats or
     * transitioning anything. New callers must use the run-scoped overload.
     */
    /**
     * HEAD-compatible void entry point (discards the confirmation result); approved callers use
     * {@link #tryRecordJoinedPlayerEntered(UUID, String, RaidTier)}.
     */
    public void recordJoinedPlayerEntered(UUID playerId, String playerName, RaidTier tier) {
        tryRecordJoinedPlayerEntered(playerId, playerName, tier);
    }

    /** §8.4 internal result boundary: the former boolean body of the run-id-less entry point. */
    boolean tryRecordJoinedPlayerEntered(UUID playerId, String playerName, RaidTier tier) {
        if (playerId == null) {
            return false;
        }
        String uniqueRunId = null;
        synchronized (lock) {
            for (AttemptRecord attempt : latestByRunPlayer.values()) {
                if (attempt.playerId.equals(playerId)
                        && !attempt.cancelRequested
                        && isJoinedEntryTargetLocked(attempt)) {
                    if (uniqueRunId != null) {
                        return false;
                    }
                    uniqueRunId = attempt.runId;
                }
            }
        }
        if (uniqueRunId == null) {
            return false;
        }
        return tryRecordJoinedPlayerEntered(uniqueRunId, playerId, playerName, tier);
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
        // §8.4: the NEW snapshot persist is checked by its caller path — a failure latches
        // journalDegraded, and the mandatory CHARGING persist before any gateway post then
        // fails closed, so no charge is ever posted for an unjournaled attempt sequence.
        boolean attemptPersisted = persistLocked(attempt);
        if (!attemptPersisted) {
            logger.log(
                    Level.SEVERE,
                    "New attempt record could not be journaled; charges stay stopped while degraded");
        }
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
                    persistStateLocked(latest, AttemptState.CANCELLED_NO_CHARGE);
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
                    // §8.4: payload snapshot only — the CHARGING persist before posting is
                    // the gate; a failure here latches journalDegraded and stops the post.
                    boolean payloadPersisted = persistLocked(latest);
                    if (!payloadPersisted) {
                        logger.log(
                                Level.SEVERE,
                                "Attempt payload could not be journaled; charges stay stopped"
                                        + " while degraded");
                    }
                }
                yield new Acquisition(latest, AcquisitionStatus.READY);
            }
            case CHARGING -> new Acquisition(latest, AcquisitionStatus.IN_FLIGHT);
            case ENTERING -> new Acquisition(latest, AcquisitionStatus.ENTERING_HOLD);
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
     *
     * <p>B-271 §8.4 (revised, 442df3e2): this is the §8.1 compensation op — a separate child
     * obligation under the attempt's fixed refund key, journaled as {@code REFUND_PENDING}
     * (its durable PROCESSING/NOT_SENT line, with the pre-dispatch marker re-read by
     * {@code pumpRefunds}) before any dispatch, and {@code REFUNDED} (the only refunded
     * completion signal) is journaled only after Core commits that op. Callers may invoke it
     * only with authoritative non-entry proof for this attempt: the durable {@code COMMITTED}
     * stage plus a caller-side fact that this entry op never teleported the player
     * (pre-teleport cancellation/revalidation, a definite teleport failure rolled back from
     * {@code ENTERING} with {@code nonEntryProven} recorded, an explicit never-teleported
     * record, or a build that never became ready). Mere absence from a teleport-result list,
     * a deadline, or another participant's outcome is never such proof.
     * {@code ENTERING}/{@code UNKNOWN} attempts never reach here, and free (0-minor) attempts
     * never create a money obligation.
     */
    private AttemptRecord enqueueRefundLocked(AttemptRecord attempt, String reason) {
        if (attempt.state != AttemptState.COMMITTED) {
            return attempt;
        }
        if (attempt.minorCost <= 0L) {
            // Free entry: no consideration was taken, so there is nothing to compensate.
            attempt.cancelRequested = true;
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
        // Fail-closed while the journal is degraded: defer the obligation (attempt stays
        // COMMITTED, cancel intent retained) without any probe/write, so no refund obligation
        // is ever created without a durable record. No auto-recovery in this instance.
        if (journalDegraded && !persistLocked(attempt)) {
            return attempt;
        }
        String previousRefundReason = attempt.refundReason;
        attempt.state = AttemptState.REFUND_PENDING;
        // Fresh compensation obligation: confirmed not yet dispatched (§8.4 revised).
        attempt.refundDispatched = false;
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
            CompletableFuture<PostingOutcome> fut =
                    CoreBridge.postSinkAsync(uuid, currencyId, minor, idem, reason, logger);
            // A synchronous failure/null after dispatch has begun is outcome-unknown, never a
            // definitive rejection (which would license minting compensation for a charge that
            // may have committed). Pre-send service/context absence stays EXPLICIT_REJECTED
            // inside CoreBridge.postSinkAsync.
            return fut != null ? fut : CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "core-post-sync-failure reason=CORE_POST_SYNC_FAILED type=" + ex.getClass().getSimpleName());
            return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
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
        // B-271 §8.4 (revised) fields 15/16, plus 17 (442df3e2 non-entry proof), plus 18
        // (teleport PROCESSING marker). Legacy 14-field lines remain readable (defaults below)
        // and older readers ignore trailing fields (they require >= 14).
        sb.append('\t').append(attempt.refundDispatched ? '1' : '0');
        sb.append('\t').append(attempt.statsRecorded ? '1' : '0');
        sb.append('\t').append(attempt.nonEntryProven ? '1' : '0');
        sb.append('\t').append(attempt.teleportDispatchRecorded ? '1' : '0');
        // Field 19 (B-271 §8.4 P2-1): stats outcome-unknown hold. Legacy lines without it
        // parse as not held (fail-closed only in that no stats were re-recorded for them yet).
        sb.append('\t').append(attempt.statsOutcomeUnknownHeld ? '1' : '0');
        return sb.toString();
    }

    /**
     * B-271 §8.4: transitions {@code attempt} to {@code newState} and persists; the in-memory
     * state advances only when the journal append succeeds (on failure the previous durable
     * state is restored and {@code journalDegraded} is latched by {@link #persistLocked}).
     * Caller must hold {@link #lock}.
     */
    private boolean persistStateLocked(AttemptRecord attempt, AttemptState newState) {
        AttemptState previous = attempt.state;
        attempt.state = newState;
        if (persistLocked(attempt)) {
            return true;
        }
        attempt.state = previous;
        return false;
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
            journalDegraded = true;
            return false;
        }
        if (journalDegraded) {
            // B-271: degraded mode is never auto-cleared in this instance and no probe/append
            // is attempted. Only explicit operator recovery (after the file again matches the
            // verified durable size/SHA-256) or a restart that loads successfully resumes.
            logger.log(Level.WARNING, "raid-entry-billing-journal persist refused reason=" + JOURNAL_PERSIST_REFUSED_DEGRADED);
            return false;
        }
        try {
            if (!journalEstablished) {
                // Exclusive CREATE_NEW creation is permitted only for genuine first
                // initialization: healthy empty stats, no sibling traces, regular
                // non-symlink target.
                if (!canInitializeFreshJournalLocked()) {
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal persist refused reason=" + JOURNAL_MISSING_UNPROVEN);
                    return false;
                }
                // B-271 P2 tri-state: PRESENT is proven by the no-follow probe; UNKNOWN
                // (permission/I/O) must refuse creation before any append can touch the file.
                Presence presence = journalFileOps.probePresence(journalPath);
                if (presence == Presence.UNKNOWN) {
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal persist refused reason=" + JOURNAL_INTEGRITY_MISMATCH + " presence=UNKNOWN");
                    return false;
                }
                if (presence == Presence.PRESENT
                        && (journalFileOps.isSymbolicLink(journalPath)
                                || !journalFileOps.isRegularFileNoFollow(journalPath))) {
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal persist refused reason=" + JOURNAL_NOT_REGULAR);
                    return false;
                }
                if (presence == Presence.PRESENT && journalFileOps.size(journalPath) > 0L) {
                    // An unloaded non-empty journal was never established by loadJournal.
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal persist refused reason=" + JOURNAL_INTEGRITY_MISMATCH);
                    return false;
                }
                // B-271 Savant P2: ABSENT (or a proven 0-byte PRESENT) falls through to the
                // exclusive CREATE_NEW open in append(). A file that already exists at open
                // time — pre-existing 0-byte, or created by a competing process after the
                // ABSENT probe above — raises FileAlreadyExistsException before any byte is
                // written: degrade fail-closed and never append onto that file. Appends to an
                // already-established journal keep the CREATE-less verified path below.
                String content = "FUBJ1\n" + journalLine(attempt) + "\n";
                byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
                try {
                    journalFileOps.append(journalPath, content);
                } catch (FileAlreadyExistsException ex) {
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal persist refused reason=" + JOURNAL_INTEGRITY_MISMATCH + " detail=create-new-exists");
                    return false;
                }
                byte[] after = journalFileOps.readAllBytes(journalPath);
                if (!Arrays.equals(after, contentBytes)) {
                    journalDegraded = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal persist failed reason=" + JOURNAL_INTEGRITY_MISMATCH);
                    return false;
                }
                establishKnownLocked(after);
                return true;
            }
            // Established journal: verify regular/non-symlink, exact size and SHA-256 before
            // writing anything. Deletion/truncation/same-size replacement degrades fail-closed
            // and the file is left exactly as found (never recreated by an append).
            byte[] before = readVerifiedEstablishedBytesLocked();
            if (before == null) {
                journalDegraded = true;
                logger.log(Level.SEVERE, "raid-entry-billing-journal persist refused reason=" + JOURNAL_INTEGRITY_MISMATCH);
                return false;
            }
            // A torn final line (crash mid-append) must be terminated first, otherwise this
            // snapshot would be concatenated onto the partial line and both would be lost.
            String separator = before.length > 0 && before[before.length - 1] != (byte) '\n' ? "\n" : "";
            String content = separator + journalLine(attempt) + "\n";
            byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
            journalFileOps.appendExisting(journalPath, content);
            byte[] after = journalFileOps.readAllBytes(journalPath);
            if (after.length != before.length + contentBytes.length
                    || !MessageDigest.isEqual(sha256(Arrays.copyOf(after, before.length)), knownJournalSha256)
                    || !Arrays.equals(Arrays.copyOfRange(after, before.length, after.length), contentBytes)) {
                journalDegraded = true;
                logger.log(Level.SEVERE, "raid-entry-billing-journal persist failed reason=" + JOURNAL_INTEGRITY_MISMATCH);
                return false;
            }
            establishKnownLocked(after);
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            journalDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "raid-entry-billing-journal persist failed reason=" + JOURNAL_PERSIST_FAILED
                            + " type=" + ex.getClass().getSimpleName());
            return false;
        }
    }

    /** True while the journal is unwritable/unreadable and new money movement is fail-closed stopped. */
    public boolean isJournalDegraded() {
        synchronized (lock) {
            return journalDegraded;
        }
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Updates the verified durable generation after load/append/compaction. Caller holds lock. */
    private void establishKnownLocked(byte[] durableBytes) {
        knownJournalSize = durableBytes.length;
        knownJournalSha256 = sha256(durableBytes);
        journalEstablished = true;
    }

    /**
     * Returns the current journal bytes only when the file is a non-symlink regular file whose
     * size and SHA-256 exactly match the established generation; otherwise {@code null} (the
     * caller latches degraded mode and writes nothing). Caller must hold {@link #lock}.
     */
    private byte[] readVerifiedEstablishedBytesLocked() {
        if (!journalEstablished || knownJournalSha256 == null) {
            return null;
        }
        try {
            if (journalFileOps.isSymbolicLink(journalPath)) {
                return null;
            }
            // B-271 P2 tri-state: only a proven PRESENT regular file can match the
            // established generation; ABSENT/UNKNOWN both fail closed (null -> degrade).
            if (journalFileOps.probePresence(journalPath) != Presence.PRESENT
                    || !journalFileOps.isRegularFileNoFollow(journalPath)) {
                return null;
            }
            byte[] current = journalFileOps.readAllBytes(journalPath);
            if (current.length != knownJournalSize || current.length != journalFileOps.size(journalPath)) {
                return null;
            }
            if (!MessageDigest.isEqual(sha256(current), knownJournalSha256)) {
                return null;
            }
            return current;
        } catch (IOException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private boolean verifyEstablishedIntegrityLocked() {
        return readVerifiedEstablishedBytesLocked() != null;
    }

    /** Sibling evidence ({@code .corrupt-*} / {@code .tmp}) that a journal generation existed. */
    private boolean hasSiblingTraces(Path file) {
        if (file == null) {
            return false;
        }
        try {
            Path parent = file.getParent();
            if (parent == null || !Files.isDirectory(parent)) {
                return false;
            }
            String base = file.getFileName().toString();
            try (var stream = Files.list(parent)) {
                return stream.anyMatch(p -> {
                    String name = p.getFileName().toString();
                    return name.startsWith(base + ".corrupt-")
                            || name.equals(base + ".tmp")
                            || name.startsWith(base + ".tmp-");
                });
            }
        } catch (IOException | RuntimeException ex) {
            return true;
        }
    }

    /**
     * Genuine first run only: stats ledger present, healthy and empty (no accepted/rejected
     * rows), and no journal/stats sibling traces. Any doubt is unproven (fail-closed).
     * Caller must hold {@link #lock} where applicable.
     */
    private boolean canInitializeFreshJournalLocked() {
        if (journalPath == null) {
            return false;
        }
        if (hasSiblingTraces(journalPath)) {
            return false;
        }
        if (statsStore == null) {
            return false;
        }
        if (statsStore.isDegraded()) {
            return false;
        }
        if (hasSiblingTraces(statsStore.storeFile())) {
            return false;
        }
        RaidStatsStore.LoadReport report = statsStore.lastLoadReport();
        return report != null
                && report.acceptedCount() == 0
                && report.rejectedCount() == 0
                && !report.degraded();
    }

    /**
     * Explicit operator recovery — never called automatically. Clears degraded mode only when
     * the journal on disk again byte-matches the verified durable generation (or, before any
     * generation was established, a genuine first initialization is still provable). A
     * read-failed/malformed generation can never be cleared this way; it requires repair plus
     * a restart load. Returns whether the journal is usable afterwards.
     */
    public boolean recoverJournalAfterOperatorRepair() {
        synchronized (lock) {
            if (journalPath == null) {
                return true;
            }
            if (journalReadFailed) {
                logger.log(Level.WARNING, "raid-entry-billing-journal operator recovery refused reason=" + JOURNAL_MISSING_UNPROVEN);
                return false;
            }
            if (!journalDegraded) {
                if (journalEstablished && !verifyEstablishedIntegrityLocked()) {
                    journalDegraded = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal integrity failed reason=" + JOURNAL_INTEGRITY_MISMATCH);
                    return false;
                }
                return true;
            }
            if (journalEstablished) {
                if (!verifyEstablishedIntegrityLocked()) {
                    logger.log(Level.WARNING, "raid-entry-billing-journal operator recovery refused reason=" + JOURNAL_INTEGRITY_MISMATCH);
                    return false;
                }
            } else if (!canInitializeFreshJournalLocked()) {
                logger.log(Level.WARNING, "raid-entry-billing-journal operator recovery refused reason=" + JOURNAL_MISSING_UNPROVEN);
                return false;
            }
            journalDegraded = false;
            logger.log(Level.INFO, "raid-entry-billing-journal reason=" + JOURNAL_RECOVERED_OPERATOR);
            return true;
        }
    }

    private void loadJournal() {
        byte[] raw = new byte[0];
        try {
            synchronized (lock) {
                // B-271 P2 tri-state: only a proven ABSENT (NoSuchFileException) may enter
                // the genuine-first-run check below. UNKNOWN (permission/I/O on the probe)
                // is an unreadable journal: latch read-failed/degraded and create nothing —
                // never treat a stat failure as a missing file.
                Presence presence = journalFileOps.probePresence(journalPath);
                if (presence == Presence.UNKNOWN) {
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal load refused reason=" + JOURNAL_LOAD_FAILED + " presence=UNKNOWN");
                    return;
                }
                if (presence == Presence.ABSENT) {
                    // B-271 startup missing-journal check: recreation is allowed only for a
                    // genuine first run (healthy empty stats, no traces). Loaded stats rows, a
                    // degraded/unknown stats ledger, or any .corrupt-*/.tmp sibling evidence
                    // make the loss unproven: latch read-failed/degraded and create nothing.
                    if (canInitializeFreshJournalLocked()) {
                        return;
                    }
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal load refused reason=" + JOURNAL_MISSING_UNPROVEN);
                    return;
                }
                if (journalFileOps.isSymbolicLink(journalPath) || !journalFileOps.isRegularFileNoFollow(journalPath)) {
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal load refused reason=" + JOURNAL_NOT_REGULAR);
                    return;
                }
                raw = journalFileOps.readAllBytes(journalPath);
                if (raw.length == 0) {
                    if (canInitializeFreshJournalLocked()) {
                        return;
                    }
                    journalDegraded = true;
                    journalReadFailed = true;
                    logger.log(Level.SEVERE, "raid-entry-billing-journal load refused reason=" + JOURNAL_EMPTY_UNPROVEN);
                    return;
                }
                // Establish the verified durable generation before parsing/compaction.
                establishKnownLocked(raw);
            }
        } catch (IOException | RuntimeException | LinkageError ex) {
            // Preserve the original file untouched and stay degraded/fail-closed: starting empty
            // would lose refund obligations and could reuse attempt sequences after a restart.
            synchronized (lock) {
                journalDegraded = true;
                journalReadFailed = true;
            }
            logger.log(
                    Level.SEVERE,
                    "raid-entry-billing-journal load failed reason=" + JOURNAL_LOAD_FAILED
                            + " type=" + ex.getClass().getSimpleName());
            return;
        }
        List<String> lines = new ArrayList<>();
        for (String line : new String(raw, StandardCharsets.UTF_8).split("\\R", -1)) {
            lines.add(line);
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
        boolean malformedPresent = malformed > 0;
        if (malformedPresent) {
            // Corruption is fail-closed for this whole generation: a verified preservation
            // copy is attempted, but degraded/read-failed is maintained regardless — never
            // auto-cleared (and no compaction) even when the backup verifies. Recovery needs
            // operator repair plus a restart that loads a clean journal.
            Path backup = backupCorruptJournal();
            synchronized (lock) {
                journalDegraded = true;
                journalReadFailed = true;
            }
            logger.log(
                    Level.SEVERE,
                    "raid-entry-billing-journal reason=" + JOURNAL_MALFORMED
                            + " malformed=" + malformed + " valid=" + loaded
                            + " backupVerified=" + (backup != null));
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
            if (!malformedPresent && loaded > 0) {
                writeCompactJournalLocked();
            }
        }
        if (loaded > 0) {
            logger.info("Loaded " + loaded + " raid entry billing journal record(s) from " + journalPath);
            // B-271 §8.1/§8.7-2 P1-1: loading is read-only with respect to effects. Refund
            // obligations deferred in a previous degraded period (journaled COMMITTED +
            // cancelRequested) are NOT swept or dispatched here — the plugin must first
            // evaluate the pre-publication gate over both ledgers; startRetryScheduler()
            // (called only after the gate passes) performs the first sweep exactly once.
        }
    }

    /**
     * Copies the current journal to a sibling {@code .corrupt-*} backup and returns it only
     * when the copy is verified: pre-copy source, post-copy source and copy must all match in
     * size, SHA-256 and bytes. Any mismatch/incomplete copy is a failure (null), never a
     * successful backup. Logs carry a fixed reason + exception type only.
     */
    private Path backupCorruptJournal() {
        if (journalPath == null) return null;
        try {
            byte[] before = journalFileOps.readAllBytes(journalPath);
            String base = journalPath.getFileName() + ".corrupt-" + epochMsClock.getAsLong();
            Path target = null;
            for (int suffix = 0; suffix < 100; suffix++) {
                Path candidate = journalPath.resolveSibling(suffix == 0 ? base : base + "-" + suffix);
                // B-271 P2 tri-state: only a proven ABSENT name may be selected. UNKNOWN
                // (permission/I/O) must never be treated as a free backup target.
                Presence candidatePresence = journalFileOps.probePresence(candidate);
                if (candidatePresence == Presence.ABSENT) {
                    target = candidate;
                    break;
                }
                if (candidatePresence == Presence.UNKNOWN) {
                    break;
                }
            }
            if (target == null) {
                logger.log(Level.SEVERE, "raid-entry-billing-journal backup failed reason=" + JOURNAL_BACKUP_VERIFY_FAILED);
                return null;
            }
            journalFileOps.copy(journalPath, target);
            byte[] copied = journalFileOps.readAllBytes(target);
            byte[] after = journalFileOps.readAllBytes(journalPath);
            if (copied.length != before.length
                    || after.length != before.length
                    || !Arrays.equals(before, copied)
                    || !Arrays.equals(before, after)
                    || !MessageDigest.isEqual(sha256(before), sha256(copied))
                    || !MessageDigest.isEqual(sha256(before), sha256(after))) {
                logger.log(Level.SEVERE, "raid-entry-billing-journal backup failed reason=" + JOURNAL_BACKUP_VERIFY_FAILED);
                return null;
            }
            return target;
        } catch (IOException | RuntimeException | LinkageError ex) {
            logger.log(
                    Level.SEVERE,
                    "raid-entry-billing-journal backup failed reason=" + JOURNAL_BACKUP_VERIFY_FAILED
                            + " type=" + ex.getClass().getSimpleName());
            return null;
        }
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
            // B-271 §8.4 (revised): optional trailing fields; legacy lines default to
            // NOT_SENT_CONFIRMED / stats-not-recorded / non-entry-unproven, which is
            // fail-closed for all three.
            if (parts.length > 14) {
                attempt.refundDispatched = "1".equals(parts[14]);
            }
            if (parts.length > 15) {
                attempt.statsRecorded = "1".equals(parts[15]);
            }
            if (parts.length > 16) {
                attempt.nonEntryProven = "1".equals(parts[16]);
            }
            if (parts.length > 17) {
                attempt.teleportDispatchRecorded = "1".equals(parts[17]);
            }
            if (parts.length > 18) {
                attempt.statsOutcomeUnknownHeld = "1".equals(parts[18]);
            }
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
        if (journalReadFailed || journalDegraded) {
            // Compaction would overwrite the unread/degraded original; preserve it untouched.
            // (A healthy load-time compaction is the only compaction that runs established.)
            logger.log(Level.SEVERE, "raid-entry-billing-journal compaction skipped reason=" + JOURNAL_COMPACTION_SKIPPED);
            return;
        }
        if (journalEstablished && !verifyEstablishedIntegrityLocked()) {
            journalDegraded = true;
            logger.log(Level.SEVERE, "raid-entry-billing-journal compaction refused reason=" + JOURNAL_INTEGRITY_MISMATCH);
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
            String compacted = sb.toString();
            journalFileOps.writeAtomically(journalPath, compacted);
            // B-271 P2-3: the post-compaction read-back must byte-match the expected
            // compacted content exactly. On any mismatch the established generation is
            // NOT updated and the journal degrades fail-closed (the on-disk file is left
            // as found; a later restart load re-verifies it from scratch).
            byte[] readBack = journalFileOps.readAllBytes(journalPath);
            if (!Arrays.equals(compacted.getBytes(StandardCharsets.UTF_8), readBack)) {
                journalDegraded = true;
                logger.log(Level.SEVERE, "raid-entry-billing-journal compaction failed reason=" + JOURNAL_INTEGRITY_MISMATCH + " detail=readback-mismatch");
                return;
            }
            establishKnownLocked(readBack);
        } catch (IOException | RuntimeException | LinkageError ex) {
            journalDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "raid-entry-billing-journal compaction failed reason=" + JOURNAL_PERSIST_FAILED
                            + " type=" + ex.getClass().getSimpleName());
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
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp;
            Optional<dev.fugu.contracts.control.ControlContext> context;
            try {
                curRsp = Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
                context = ctx();
            } catch (RuntimeException | LinkageError ex) {
                // Pre-send acquisition failure: nothing was submitted, safe-side rejected.
                logger.log(
                        Level.WARNING,
                        "core-post-presend-failure reason=CORE_POST_PRESEND_FAILED type=" + ex.getClass().getSimpleName());
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            try {
                var provider = curRsp.getProvider();
                if (provider == null) {
                    return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
                }
                var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                        new dev.fugu.contracts.ids.IdempotencyKey(idem),
                        new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                        new dev.fugu.contracts.ids.AccountId("system:sink"),
                        dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                        context.get(),
                        reason);
                CompletableFuture<dev.fugu.api.currency.CurrencyService.PostingResult> fut =
                        provider.postSinkChargeAsync(req);
                if (fut == null) {
                    logger.log(Level.WARNING, "core-post-sync-failure reason=CORE_POST_NULL_FUTURE");
                    return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
                }
                return fut.orTimeout(5, TimeUnit.SECONDS)
                        .handle((res, ex) -> classifyOutcome(res != null ? res.errorCode() : null, ex, uuid, logger));
            } catch (RuntimeException | LinkageError ex) {
                // Synchronous throw after dispatch began (or while building the request):
                // the posting may have been handed off, so the outcome is unknown.
                logger.log(
                        Level.WARNING,
                        "core-post-sync-failure reason=CORE_POST_SYNC_FAILED type=" + ex.getClass().getSimpleName());
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        }

        static CompletableFuture<PostingOutcome> postRefundAsync(
                UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp;
            Optional<dev.fugu.contracts.control.ControlContext> context;
            try {
                curRsp = Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
                context = ctx();
            } catch (RuntimeException | LinkageError ex) {
                logger.log(
                        Level.WARNING,
                        "core-post-presend-failure reason=CORE_POST_PRESEND_FAILED type=" + ex.getClass().getSimpleName());
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            try {
                var provider = curRsp.getProvider();
                if (provider == null) {
                    return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
                }
                var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                        new dev.fugu.contracts.ids.IdempotencyKey(idem),
                        new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                        new dev.fugu.contracts.ids.AccountId("unused:source"),
                        dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                        context.get(),
                        reason);
                CompletableFuture<dev.fugu.api.currency.CurrencyService.PostingResult> fut =
                        provider.postSourceRewardAsync(req);
                if (fut == null) {
                    logger.log(Level.WARNING, "core-post-sync-failure reason=CORE_POST_NULL_FUTURE");
                    return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
                }
                return fut.orTimeout(5, TimeUnit.SECONDS)
                        .handle((res, ex) -> classifyOutcome(res != null ? res.errorCode() : null, ex, uuid, logger));
            } catch (RuntimeException | LinkageError ex) {
                logger.log(
                        Level.WARNING,
                        "core-post-sync-failure reason=CORE_POST_SYNC_FAILED type=" + ex.getClass().getSimpleName());
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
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
            try {
                var provider = curRsp.getProvider();
                if (provider == null) {
                    return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
                }
                var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                        new dev.fugu.contracts.ids.IdempotencyKey(idem),
                        new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                        new dev.fugu.contracts.ids.AccountId("system:sink"),
                        dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                        context.get(),
                        reason);
                CompletableFuture<dev.fugu.api.currency.CurrencyService.PostingResult> fut =
                        provider.postSinkChargeAsync(req);
                if (fut == null) {
                    return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
                }
                return fut.orTimeout(5, TimeUnit.SECONDS)
                        .handle((res, ex) -> classifyReconcileOutcome(
                                res != null ? res.errorCode() : null, ex, uuid, logger));
            } catch (RuntimeException | LinkageError ex) {
                logger.log(
                        Level.WARNING,
                        "core-post-sync-failure reason=CORE_POST_SYNC_FAILED type=" + ex.getClass().getSimpleName());
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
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

    /** Test seam for the production CoreBridge sink dispatch (synchronous-failure classification). */
    static CompletableFuture<PostingOutcome> postSinkViaCoreBridgeForTest(
            UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
        return CoreBridge.postSinkAsync(uuid, currencyId, minor, idem, reason, logger);
    }

    /** Test seam for the production CoreBridge refund dispatch (synchronous-failure classification). */
    static CompletableFuture<PostingOutcome> postRefundViaCoreBridgeForTest(
            UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
        return CoreBridge.postRefundAsync(uuid, currencyId, minor, idem, reason, logger);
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
