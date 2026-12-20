package dev.fugu.paper.claim;

import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementClaimGuard;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.core.migration.MigrationRunner;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * {@code /fugu claim} execution pipeline (B-238 design §3.4): the six-step async protocol over
 * {@link DeliveryService} — reservation with live-receipt partial-restore defense → expected
 * before/after image fixed in V15 ({@code FIXED}) on a side-effect-free virtual copy → start
 * grant ({@code START_GRANTED}) → physical placement + {@code fugu:claim_receipts} +
 * {@code saveData()} → four-condition {@code .dat} read-back staged to {@code claim-proofs.db}
 * as {@code PROVEN_PENDING_CORE} and sealed into a {@link ClaimProofToken} → Core completion →
 * {@code CORE_CONFIRMED} → receipt prune proven by a second {@code .dat} read-back.
 *
 * <p>Batch claims run strictly one entitlement per main tick (each placement is a single main
 * hop; batches wait one tick between entitlements), capped at 64 entries / 30s overall and 10s
 * per entitlement. Inventory-full is detected <em>before</em> reservation so a full bag never
 * burns an attempt. Disconnects only set the registry's logical flag: this runner is the single
 * terminal actor — {@code FIXED} attempts are cancelled pre-start, everything at or past the
 * start grant is quarantined proof-less, and {@code restoreAndSave} compensation is never used
 * after the grant. Resumes never re-place items: state A (journal original + continuity),
 * state A-abnormal, state B (first-generation image only), and state C are classified exactly
 * per design §3.4.5.
 *
 * <p>Orchestration runs on a dedicated worker (never the main thread, never the claim-io
 * {@code .dat} worker, never the journal thread); every inventory/PDC/save operation is hopped
 * onto the main thread through {@link MainExecutor}. Core calls are the async six APIs; waiting
 * happens only on this worker via future {@code get} with timeouts.
 */
public final class MailboxClaimRunner<T> {

    public static final int MAX_BATCH_ENTRIES = 64;
    public static final long PER_ENTITLEMENT_TIMEOUT_MS = 10_000L;
    public static final long BATCH_BUDGET_MS = 30_000L;
    public static final int MAX_LIVE_EVIDENCE_IDS = 256;

    public enum ClaimStep {
        EMPTY,
        OK,
        SKIP,
        STOP
    }

    public record BatchOutcome(
            int claimed,
            boolean empty,
            boolean inventoryFull,
            String stopReason) {
        public BatchOutcome {
            stopReason = stopReason == null ? "" : stopReason;
        }
    }

    private record StepDetail(ClaimStep step, boolean inventoryFull, String stopReason) {
        static StepDetail ok() {
            return new StepDetail(ClaimStep.OK, false, "");
        }

        static StepDetail skip() {
            return new StepDetail(ClaimStep.SKIP, false, "");
        }

        static StepDetail stop(boolean inventoryFull, String stopReason) {
            return new StepDetail(
                    ClaimStep.STOP, inventoryFull, stopReason == null ? "" : stopReason);
        }
    }

    /** Main-thread hop + tick scheduling (Bukkit scheduler in production, direct in tests). */
    public interface MainExecutor {
        boolean isMainThread();

        void executeOnMain(Runnable task);

        CompletableFuture<Void> afterNextTick();
    }

    /** Live partial-restore evidence sampled from the player PDC / held items on the main thread. */
    public record LiveEvidence(
            Set<String> receiptEntitlementIds,
            Set<String> receiptAttemptIds,
            Set<String> inventoryAttemptIds) {
        public LiveEvidence {
            receiptEntitlementIds =
                    receiptEntitlementIds == null ? Set.of() : Set.copyOf(receiptEntitlementIds);
            receiptAttemptIds = receiptAttemptIds == null ? Set.of() : Set.copyOf(receiptAttemptIds);
            inventoryAttemptIds =
                    inventoryAttemptIds == null ? Set.of() : Set.copyOf(inventoryAttemptIds);
        }
    }

    /** Operation binding for one entitlement (payload SHA is computed by the runner). */
    public record EntitlementInfo(String operationId) {
        public EntitlementInfo {
            Objects.requireNonNull(operationId, "operationId");
        }
    }

    /**
     * Per-player claim session. All methods except {@link #readAuthoritativeAsync} and {@link
     * #entitlementInfo} are invoked on the main thread by the runner. Production implementation
     * lives in {@code FuguCorePlugin}; tests use an in-memory fake with identical semantics.
     */
    public interface Session<T> {
        PlayerId playerId();

        boolean isSessionActive();

        long connectionEpoch();

        LiveEvidence liveEvidence();

        long claimSaveGen();

        Optional<List<T>> resolveGifts(String payloadJson, Consumer<String> errorSink);

        boolean canFitAll(List<T> gifts);

        T[] snapshotStorage();

        Map<Integer, String> slotFingerprints(T[] snapshot);

        int totalItemCount(T[] snapshot);

        int giftAmountTotal(List<T> gifts);

        /**
         * Simulates stamping {@code gifts} with {@code attemptId} and placing them into {@code
         * copy} (mutated). Returns the copy, or {@code null} when the gifts do not fit.
         */
        @Nullable T[] simulatePlacement(T[] copy, List<T> gifts, String attemptId);

        /** Physically places gifts stamped with {@code attemptId}; {@code false} when not all fit. */
        boolean placeItems(List<T> gifts, String attemptId);

        /** Appends the receipt tuple (no eviction) and sets {@code fugu:claim_save_gen}. */
        void writeClaimReceipt(PlayerdataNbtInspector.ClaimReceipt receipt, long expectedSaveGen);

        /** Removes one receipt tuple and sets {@code fugu:claim_save_gen} to {@code pruneSaveGen}. */
        boolean removeClaimReceipt(String attemptId, long pruneSaveGen);

        void saveData();

        CompletableFuture<PlayerdataNbtInspector.Inspection> readAuthoritativeAsync();

        Optional<EntitlementInfo> entitlementInfo(EntitlementId entitlementId);
    }

    @FunctionalInterface
    public interface EvidenceSink {
        void write(
                DeliveryService.ClaimResult result,
                boolean saveObserved,
                boolean physicalDelivered,
                boolean forceNosave);
    }

    private enum Phase {
        PRE_RESERVE,
        RESERVED,
        INTENT_FIXED,
        START_GRANTED,
        PLACED_SAVED
    }

    private static final class AttemptContext {
        final EntitlementService.MailboxEntry entry;
        final Session<?> session;
        ClaimReservationToken token;
        ClaimAttemptId attemptId;
        ClaimAttemptIntent intent;
        long connectionEpoch;
        Phase phase = Phase.PRE_RESERVE;
        long deadlineNanos;

        AttemptContext(EntitlementService.MailboxEntry entry, Session<?> session) {
            this.entry = entry;
            this.session = session;
        }
    }

    private static final Pattern ITEM_B64_FIELD_PATTERN =
            Pattern.compile("\"item_b64\"\\s*:\\s*\"[^\"]*\"");

    private final MailboxClaimOrchestrator mailbox;
    private final DeliveryService delivery;
    private final OperationAuthorizationService authorization;
    private final PrincipalHandle corePrincipal;
    private final ClaimReceiptJournal journal;
    private final ControlContext controlContext;
    private final MainExecutor mainExecutor;
    private final ExecutorService worker;
    private final EvidenceSink evidenceSink;
    private final Logger logger;
    /**
     * Per-entitlement deadline (nanoTime) of the claim currently executing on this thread. Every
     * {@code awaitFuture} inside one entitlement is bounded by the <em>remaining</em> budget to
     * this deadline, so the total per-entitlement time stays {@code <= PER_ENTITLEMENT_TIMEOUT_MS}
     * instead of allowing a fresh 10s per step. {@code null} outside a claim (e.g. prune scans)
     * falls back to the plain per-step bound.
     */
    private final ThreadLocal<Long> activeDeadlineNanos = new ThreadLocal<>();
    /**
     * B-302 {@code minion_reward} pre-delivery guard. {@code null} (unregistered) fails closed
     * for {@code minion_reward} only; all other entitlement types never consult the guard.
     */
    private volatile EntitlementClaimGuard entitlementClaimGuard;

    public MailboxClaimRunner(
            MailboxClaimOrchestrator mailbox,
            DeliveryService delivery,
            OperationAuthorizationService authorization,
            PrincipalHandle corePrincipal,
            ClaimReceiptJournal journal,
            ControlContext controlContext,
            MainExecutor mainExecutor,
            ExecutorService worker,
            EvidenceSink evidenceSink,
            Logger logger) {
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.corePrincipal = Objects.requireNonNull(corePrincipal, "corePrincipal");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.controlContext = Objects.requireNonNull(controlContext, "controlContext");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        this.worker = Objects.requireNonNull(worker, "worker");
        this.evidenceSink = evidenceSink;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** Registers (or clears, with {@code null}) the B-302 {@code minion_reward} claim guard. */
    public void setEntitlementClaimGuard(EntitlementClaimGuard guard) {
        this.entitlementClaimGuard = guard;
    }

    public EntitlementClaimGuard entitlementClaimGuard() {
        return entitlementClaimGuard;
    }

    private static boolean isMinionReward(EntitlementService.MailboxEntry entry) {
        return entry != null && EntitlementClaimGuard.isMinionRewardType(entry.entitlementType());
    }

    /**
     * Evaluates the guard for one request. Must be called on the main thread (the runner hops
     * via {@link #callOnMain}). Unregistered guard, a {@code null} decision, and guard failures
     * (runtime exceptions and errors alike) all deny (fail-closed); non-{@code minion_reward}
     * types are allowed without consulting the guard so general mailbox behaviour is unchanged.
     */
    private EntitlementClaimGuard.GuardDecision checkClaimGuard(EntitlementClaimGuard.GuardRequest request) {
        if (!EntitlementClaimGuard.isMinionRewardType(request.entitlementType())) {
            return EntitlementClaimGuard.GuardDecision.allow();
        }
        EntitlementClaimGuard guard = entitlementClaimGuard;
        if (guard == null) {
            return EntitlementClaimGuard.GuardDecision.deny("entitlement claim guard is not registered");
        }
        try {
            EntitlementClaimGuard.GuardDecision decision = guard.check(request);
            if (decision == null) {
                return EntitlementClaimGuard.GuardDecision.deny("entitlement claim guard returned no decision");
            }
            return decision.allowed()
                    ? decision
                    : EntitlementClaimGuard.GuardDecision.deny(decision.reasonOrNull());
        } catch (RuntimeException | Error ex) {
            logger.log(
                    Level.WARNING,
                    "entitlement claim guard failed entitlement=" + request.entitlementId().value()
                            + " stage=" + request.stage(),
                    ex);
            return EntitlementClaimGuard.GuardDecision.deny("entitlement claim guard failed");
        }
    }

    private DeliveryService.CancelAttemptResult cancelPreStart(
            AttemptContext ctx, String sdh, String checkpointId, String datasetFp) {
        return awaitFuture(delivery.cancelUnstartedAttemptAsync(new DeliveryService.CancelUnstartedAttemptRequest(
                ctx.session.playerId(), ctx.entry.entitlementId(), ctx.attemptId, sdh, checkpointId, datasetFp,
                ctx.token, controlContext)));
    }

    /** Starts a sequential batch claim (max 64, one entitlement per main tick). */
    public CompletableFuture<BatchOutcome> claimBatchAsync(
            Session<T> session, Consumer<String> messageSink) {
        Objects.requireNonNull(session, "session");
        Consumer<String> sink = messageSink == null ? msg -> {} : messageSink;
        return CompletableFuture.supplyAsync(() -> claimBatchBlocking(session, sink), worker);
    }

    /** Prunes every {@code CORE_CONFIRMED} journal original of this player (join-time trigger). */
    public CompletableFuture<Integer> pruneConfirmedAsync(Session<T> session) {
        Objects.requireNonNull(session, "session");
        return CompletableFuture.supplyAsync(() -> pruneConfirmedBlocking(session), worker);
    }

    /** Phase-A nosave evidence path: reserve then quarantine without placement or save. */
    public CompletableFuture<Boolean> claimFirstNosaveAsync(
            Session<T> session, Consumer<String> messageSink) {
        Objects.requireNonNull(session, "session");
        Consumer<String> sink = messageSink == null ? msg -> {} : messageSink;
        return CompletableFuture.supplyAsync(() -> claimFirstNosaveBlocking(session, sink), worker);
    }

    // -------------------------------------------------------------------------------------------------
    // Batch driver (worker thread)
    // -------------------------------------------------------------------------------------------------

    private BatchOutcome claimBatchBlocking(Session<T> session, Consumer<String> sink) {
        PlayerId playerId = session.playerId();
        List<EntitlementService.MailboxEntry> entries;
        try {
            entries = mailbox.listAvailable(playerId, controlContext);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "mailbox listing failed for claim batch", ex);
            return new BatchOutcome(0, false, false, "郵便の一覧取得に失敗しました");
        }
        if (entries.isEmpty()) {
            return new BatchOutcome(0, true, false, "");
        }
        int claimed = 0;
        Set<String> skipped = new HashSet<>();
        long batchDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BATCH_BUDGET_MS);
        StepDetail last = StepDetail.ok();
        int limit = Math.min(entries.size(), MAX_BATCH_ENTRIES);
        for (int i = 0; i < limit; i++) {
            EntitlementService.MailboxEntry entry = entries.get(i);
            if (System.nanoTime() > batchDeadline) {
                return new BatchOutcome(claimed, false, false, "受け取り処理が時間上限に達しました");
            }
            last = claimOneBlocking(session, entry, sink);
            if (last.step() == ClaimStep.OK) {
                claimed++;
                awaitNextTick();
                continue;
            }
            if (last.step() == ClaimStep.SKIP) {
                skipped.add(entry.entitlementId().value());
                continue;
            }
            return new BatchOutcome(claimed, false, last.inventoryFull(), last.stopReason());
        }
        if (claimed == 0 && !skipped.isEmpty() && skipped.size() >= limit) {
            return new BatchOutcome(
                    0, true, false,
                    "受け取れる郵便はありません（破損・隔離済み " + skipped.size() + " 件をスキップ）");
        }
        boolean empty;
        try {
            empty = mailbox.listAvailable(playerId, controlContext).isEmpty();
        } catch (RuntimeException ex) {
            empty = false;
        }
        return new BatchOutcome(claimed, empty, false, last.stopReason());
    }

    private int pruneConfirmedBlocking(Session<T> session) {
        int pruned = 0;
        List<ClaimProofJournalReader.ClaimProofRecord> records;
        try {
            records = journal.findByPlayer(session.playerId().value());
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "prune scan failed", ex);
            return 0;
        }
        for (ClaimProofJournalReader.ClaimProofRecord record : records) {
            if (!record.isCoreConfirmed() || record.isPruned()) {
                continue;
            }
            if (pruneOne(session, record.claimAttemptId().value())) {
                pruned++;
            }
        }
        return pruned;
    }

    private boolean claimFirstNosaveBlocking(Session<T> session, Consumer<String> sink) {
        List<EntitlementService.MailboxEntry> entries = mailbox.listAvailable(session.playerId(), controlContext);
        if (entries.isEmpty()) {
            sink.accept("mailbox empty");
            return false;
        }
        EntitlementService.MailboxEntry entry = entries.get(0);
        AttemptContext ctx = new AttemptContext(entry, session);
        ctx.deadlineNanos = deadline();
        activeDeadlineNanos.set(ctx.deadlineNanos);
        try {
            // B-302 (a) applies to the nosave evidence path too: minion_reward entries are
            // denied before reservation when the guard is missing/denying/throwing.
            if (isMinionReward(entry)) {
                EntitlementClaimGuard.GuardDecision entryDecision = callOnMain(() -> checkClaimGuard(
                        new EntitlementClaimGuard.GuardRequest(
                                entry.entitlementId(),
                                entry.entitlementType(),
                                entry.payloadJson() == null ? "" : entry.payloadJson(),
                                session.playerId(),
                                null,
                                null,
                                EntitlementClaimGuard.GuardStage.PRE_RESERVE)));
                if (!entryDecision.allowed()) {
                    sink.accept(
                            "claim skipped: minion_reward guard denied (pre-reserve): "
                                    + entryDecision.reasonOrNull());
                    return false;
                }
            }
            DeliveryService.StartClaimResult started = reserveOnWorker(ctx);
            if (started == null) {
                return false;
            }
            if (started.outcome() == DeliveryService.DeliveryClaimOutcome.QUARANTINED_ENTITLEMENT
                    || started.outcome() == DeliveryService.DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED) {
                sink.accept("claim start failed: " + started.outcome());
                return false;
            }
            ctx.attemptId = started.attemptIdOrNull();
            DeliveryService.ClaimResult quarantined = quarantine(ctx, "NOSAVE_EVIDENCE");
            writeEvidence(quarantined, false, false, true);
            sink.accept(
                    "claim claimStatus=" + quarantined.claimStatus().orElse(null)
                            + " entitlementStatus=" + quarantined.entitlementStatus().orElse(null)
                            + " saveObserved=false physicalDelivered=false attempt="
                            + quarantined.claimAttemptId().map(ClaimAttemptId::value).orElse("?"));
            return true;
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "nosave claim failed entitlement=" + entry.entitlementId().value(), ex);
            return false;
        } finally {
            activeDeadlineNanos.remove();
        }
    }

    // -------------------------------------------------------------------------------------------------
    // One entitlement
    // -------------------------------------------------------------------------------------------------

    private StepDetail claimOneBlocking(
            Session<T> session, EntitlementService.MailboxEntry entry, Consumer<String> sink) {
        AttemptContext ctx = new AttemptContext(entry, session);
        ctx.deadlineNanos = deadline();
        activeDeadlineNanos.set(ctx.deadlineNanos);
        try {
            return claimOneInner(session, entry, ctx, sink);
        } catch (RuntimeException ex) {
            Throwable cause = unwrap(ex);
            logger.log(
                    Level.SEVERE,
                    "claim failed entitlement=" + entry.entitlementId().value() + " phase=" + ctx.phase,
                    cause);
            return handlePhaseFailure(ctx, session, cause);
        } finally {
            activeDeadlineNanos.remove();
        }
    }

    private StepDetail claimOneInner(
            Session<T> session, EntitlementService.MailboxEntry entry, AttemptContext ctx,
            Consumer<String> sink) {
        PlayerId playerId = session.playerId();
        EntitlementId entitlementId = entry.entitlementId();

        // Fail-closed ledger gate before any reservation is burned.
        Optional<ClaimProofJournalReader.RestoreLedgerVerification> verification =
                journal.cachedVerification(controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION);
        if (verification.isEmpty()) {
            return StepDetail.stop(false, "郵便受け取りは停止しています（復元台帳を確認してください）");
        }
        String checkpointId = verification.get().restoreCheckpointIdOrNull();
        String datasetFp = journal
                .currentDatasetFingerprint(
                        controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION)
                .orElse(null);
        if (checkpointId == null || datasetFp == null) {
            return StepDetail.stop(false, "郵便受け取りは停止しています（復元台帳を確認してください）");
        }

        // Main-thread precheck: session/epoch, live evidence bounds, payload + capacity.
        Precheck<T> precheck = callOnMain(() -> {
            if (!session.isSessionActive()) {
                return Precheck.inactivePrecheck();
            }
            long epoch = session.connectionEpoch();
            if (epoch <= 0L) {
                return Precheck.inactivePrecheck();
            }
            LiveEvidence live = session.liveEvidence();
            if (live.receiptEntitlementIds().size() > MAX_LIVE_EVIDENCE_IDS
                    || live.receiptAttemptIds().size() > MAX_LIVE_EVIDENCE_IDS
                    || live.inventoryAttemptIds().size() > MAX_LIVE_EVIDENCE_IDS) {
                return Precheck.partialPrecheck();
            }
            StringBuilder error = new StringBuilder();
            Optional<List<T>> gifts = session.resolveGifts(entry.payloadJson(), error::append);
            boolean corrupt = gifts.isEmpty() || gifts.get().isEmpty();
            boolean fits = !corrupt && session.canFitAll(gifts.get());
            return new Precheck<>(
                    epoch, live, corrupt, fits, error.toString(), false, false,
                    corrupt ? List.of() : gifts.get());
        });
        if (precheck.inactive()) {
            return StepDetail.stop(false, "切断のため受け取りを中断しました");
        }
        if (precheck.partial()) {
            sink.accept("claim aborted: partial restore suspected (live evidence bound)");
            return StepDetail.stop(false, "データの不整合が疑われるため受け取りを停止しました");
        }
        ctx.connectionEpoch = precheck.connectionEpoch();
        // A resumed attempt may already hold the placed items, so the fresh-placement capacity
        // gate would wrongly block it; live receipts / a journal original mark that case (the
        // reservation outcome still decides fresh vs resume authoritatively inside Core).
        boolean possiblyResumed = precheck.live().receiptEntitlementIds().contains(entitlementId.value())
                || !journal.findByEntitlement(entitlementId.value()).isEmpty();
        if (!precheck.corrupt() && !precheck.fits() && !possiblyResumed) {
            // Capacity is proven before reservation so a full bag never burns an attempt.
            sink.accept("claim aborted: inventory full");
            return StepDetail.stop(true, "カバンがいっぱいです");
        }

        // B-302 (a): minion_reward-only entry guard before any reservation is created. A denial
        // burns no attempt and leaves the entitlement AVAILABLE (SKIP to the next entry).
        if (isMinionReward(entry)) {
            EntitlementClaimGuard.GuardDecision entryDecision = callOnMain(() -> checkClaimGuard(
                    new EntitlementClaimGuard.GuardRequest(
                            entitlementId,
                            entry.entitlementType(),
                            entry.payloadJson() == null ? "" : entry.payloadJson(),
                            playerId,
                            null,
                            null,
                            EntitlementClaimGuard.GuardStage.PRE_RESERVE)));
            if (!entryDecision.allowed()) {
                sink.accept(
                        "claim skipped: minion_reward guard denied (pre-reserve): " + entryDecision.reasonOrNull());
                return StepDetail.skip();
            }
        }

        Optional<EntitlementInfo> info = session.entitlementInfo(entitlementId);
        if (info.isEmpty()) {
            return StepDetail.stop(false, "郵便情報の取得に失敗しました");
        }
        String operationId = info.get().operationId();
        String payloadSha = Sha256.hexOfUtf8(entry.payloadJson() == null ? "" : entry.payloadJson());

        DeliveryService.StartClaimResult started = reserveOnWorker(ctx, precheck.live());
        if (started == null) {
            return StepDetail.stop(false, "郵便の受け取りを開始できませんでした");
        }
        switch (started.outcome()) {
            case STARTED -> {
                ctx.attemptId = started.attemptIdOrNull();
                ctx.phase = Phase.RESERVED;
                if (precheck.corrupt()) {
                    // Corrupted payload: quarantine the fresh attempt and skip to the next entry.
                    quarantine(ctx, "INVALID_PAYLOAD");
                    sink.accept("claim skipped: " + precheck.payloadError());
                    return StepDetail.skip();
                }
                sink.accept(
                        "claim delivering type=" + entry.entitlementType()
                                + " payload=" + summarizePayloadForChat(entry.payloadJson()));
                return claimFresh(session, ctx, precheck.gifts(), operationId, payloadSha, checkpointId, datasetFp, sink);
            }
            case RESUMED_EXISTING -> {
                ctx.attemptId = started.attemptIdOrNull();
                ctx.intent = started.existingIntentOrNull();
                return claimResume(session, ctx, sink);
            }
            case QUARANTINED_ENTITLEMENT, VALIDATION_FAILED -> {
                return StepDetail.skip();
            }
            case PARTIAL_RESTORE_SUSPECTED -> {
                sink.accept("claim aborted: partial restore suspected");
                return StepDetail.stop(false, "データの不整合が疑われるため受け取りを停止しました");
            }
            default -> {
                return StepDetail.stop(false, "郵便の受け取りを開始できませんでした (" + started.outcome() + ")");
            }
        }
    }

    private StepDetail claimFresh(
            Session<T> session,
            AttemptContext ctx,
            List<T> gifts,
            String operationId,
            String payloadSha,
            String checkpointId,
            String datasetFp,
            Consumer<String> sink) {
        EntitlementId entitlementId = ctx.entry.entitlementId();
        PlayerId playerId = session.playerId();
        String attemptValue = ctx.attemptId.value();

        // Virtual-copy simulation (main thread, side-effect free) with the real attempt stamp.
        Simulation sim = callOnMain(() -> {
            if (!session.isSessionActive() || session.connectionEpoch() != ctx.connectionEpoch) {
                return null;
            }
            T[] before = session.snapshotStorage();
            Map<Integer, String> beforeFp = session.slotFingerprints(before);
            long beforeGen = session.claimSaveGen();
            int beforeCount = session.totalItemCount(before);
            T[] simulated = session.simulatePlacement(session.snapshotStorage(), gifts, attemptValue);
            if (simulated == null) {
                return Simulation.noFit();
            }
            Map<Integer, String> afterFp = session.slotFingerprints(simulated);
            return new Simulation(beforeFp, afterFp, beforeGen, beforeCount);
        });
        if (sim == null) {
            // Disconnected before fixation: no intent exists yet, so the reserved attempt can
            // only be quarantined (cancellation requires a FIXED intent).
            quarantine(ctx, "DISCONNECTED_PRE_FIX");
            return StepDetail.stop(false, "切断のため受け取りを中断しました");
        }
        if (sim.cannotFit()) {
            quarantine(ctx, "SIMULATION_NO_SPACE");
            sink.accept("claim aborted: inventory full");
            return StepDetail.stop(true, "カバンがいっぱいです");
        }
        long beforeGen = sim.beforeGen();
        long expectedGen = beforeGen + 1L;
        long beforeCount = sim.beforeCount();
        long deltaCount = callOnMain(() -> session.giftAmountTotal(gifts));
        long minAfter = beforeCount + deltaCount;
        String deltasJson = CanonicalSlotFingerprint.deltasJson(sim.beforeFp(), sim.afterFp());
        String sdh = CanonicalSlotFingerprint.deltasSha256(deltasJson);
        ClaimAttemptIntent intent = new ClaimAttemptIntent(
                ctx.attemptId, entitlementId, playerId, operationId, payloadSha,
                beforeGen, expectedGen, beforeCount, deltaCount, minAfter,
                deltasJson, sdh, checkpointId, datasetFp, ClaimAttemptIntent.IntentPhase.FIXED);
        ctx.intent = intent;

        DeliveryService.ClaimIntentResult fixed = awaitFuture(
                delivery.recordClaimIntentAsync(
                        new DeliveryService.RecordClaimIntentRequest(ctx.attemptId, ctx.token, intent, controlContext)));
        if (fixed.outcome() != DeliveryService.DeliveryClaimOutcome.INTENT_FIXED) {
            return StepDetail.stop(false, "予定情報の固定に失敗しました (" + fixed.outcome() + ")");
        }
        // The intent is durably FIXED at this point: record the real phase BEFORE the deadline
        // gate so a timeout here takes the pre-start cancel path in handlePhaseFailure instead
        // of quarantining an attempt that is still safely cancellable.
        ctx.phase = Phase.INTENT_FIXED;
        checkDeadline(ctx);

        // Post-fixation recheck: unchanged session/epoch/fingerprints/generation, else cancel.
        boolean unchanged = callOnMain(() -> session.isSessionActive()
                && session.connectionEpoch() == ctx.connectionEpoch
                && session.claimSaveGen() == beforeGen
                && session.slotFingerprints(session.snapshotStorage()).equals(sim.beforeFp()));
        if (!unchanged) {
            DeliveryService.CancelAttemptResult cancelled = cancelPreStart(ctx, sdh, checkpointId, datasetFp);
            if (cancelled != null
                    && cancelled.outcome() == DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START) {
                return StepDetail.stop(false, "受け取り条件が変化したため安全に中断しました");
            }
            // The 1-row cancel CAS did not land: the attempt is no longer safely cancellable,
            // so quarantine it terminally instead of leaving it CLAIMING/FIXED behind.
            quarantine(ctx, "CANCEL_FAILED");
            return StepDetail.stop(false, "受け取りの中断処理が失敗したため隔離しました");
        }

        // B-302 (b): minion_reward-only guard re-check on the main thread, after FIXED fixation
        // and immediately before the start grant. A denial cancels pre-start (attempt row
        // deleted, entitlement stays AVAILABLE, inventory untouched) — the same safe transition
        // as the unchanged-session path above.
        if (isMinionReward(ctx.entry)) {
            EntitlementClaimGuard.GuardDecision grantDecision = callOnMain(() -> checkClaimGuard(
                    new EntitlementClaimGuard.GuardRequest(
                            entitlementId,
                            ctx.entry.entitlementType(),
                            ctx.entry.payloadJson() == null ? "" : ctx.entry.payloadJson(),
                            playerId,
                            ctx.attemptId,
                            operationId,
                            EntitlementClaimGuard.GuardStage.PRE_GRANT)));
            if (!grantDecision.allowed()) {
                DeliveryService.CancelAttemptResult cancelled = cancelPreStart(ctx, sdh, checkpointId, datasetFp);
                if (cancelled != null
                        && cancelled.outcome() == DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START) {
                    // B-302 patrol A P2-4: a clean pre-start cancel is a skip (like PRE_RESERVE),
                    // so later general-mail entries in this batch still process. Only a failed
                    // cancel (quarantine path below) stops the batch.
                    sink.accept(
                            "claim skipped: minion_reward guard denied (pre-grant): "
                                    + grantDecision.reasonOrNull());
                    return StepDetail.skip();
                }
                quarantine(ctx, "CANCEL_FAILED");
                return StepDetail.stop(false, "受け取りの中断処理が失敗したため隔離しました");
            }
        }

        DeliveryService.ClaimStartGrantResult grant = awaitFuture(
                delivery.grantClaimStartAsync(new DeliveryService.GrantClaimStartRequest(
                        playerId, entitlementId, ctx.attemptId, sdh, checkpointId, datasetFp,
                        ctx.token, controlContext)));
        if (grant.outcome() != DeliveryService.DeliveryClaimOutcome.START_GRANTED) {
            return StepDetail.stop(false, "投入開始の許可に失敗しました (" + grant.outcome() + ")");
        }
        // Past the start grant there is no compensation: record the real phase BEFORE the
        // deadline gate so a timeout from here on quarantines (never cancels) in
        // handlePhaseFailure, exactly like every other post-grant failure.
        ctx.phase = Phase.START_GRANTED;
        checkDeadline(ctx);

        PlayerdataNbtInspector.ClaimReceipt receipt = new PlayerdataNbtInspector.ClaimReceipt(
                attemptValue, entitlementId.value(), operationId, playerId.value(), payloadSha,
                beforeGen, expectedGen, beforeCount, deltaCount, minAfter, sdh);

        // B-302 note: the claim guard is intentionally NOT re-checked between the start grant
        // and physical placement. Denying there has no safe Core transition today (it would
        // need a new approved transition proving non-placement before a cancel/quarantine that
        // preserves the AVAILABLE entitlement), so placement relies on the PRE_RESERVE and
        // PRE_GRANT checks above. If a post-grant guard stage is ever approved, it must fail
        // closed by not placing items; until then B-302 reward delivery stays disabled.
        // Physical placement + receipt write + save. From here on there is no compensation:
        // any mismatch quarantines with evidence preserved.
        boolean placed = callOnMain(() -> {
            if (!session.isSessionActive() || session.connectionEpoch() != ctx.connectionEpoch) {
                return false;
            }
            if (!session.slotFingerprints(session.snapshotStorage()).equals(sim.beforeFp())) {
                return false;
            }
            if (!session.placeItems(gifts, attemptValue)) {
                return false;
            }
            if (!session.slotFingerprints(session.snapshotStorage()).equals(sim.afterFp())) {
                return false;
            }
            session.writeClaimReceipt(receipt, expectedGen);
            return true;
        });
        if (!placed) {
            quarantine(ctx, "PLACEMENT_MISMATCH");
            return StepDetail.stop(false, "カバンがいっぱいです");
        }
        ctx.phase = Phase.PLACED_SAVED;
        callOnMain(() -> {
            session.saveData();
            return null;
        });

        PlayerdataNbtInspector.Inspection inspection = awaitFuture(session.readAuthoritativeAsync());
        checkDeadline(ctx);
        if (!verifyReadback(inspection, playerId, receipt, expectedGen, deltasJson, sim.afterFp(), minAfter, true)) {
            quarantine(ctx, "READBACK_MISMATCH");
            return StepDetail.stop(false, "プレイヤーデータの保存確認に失敗しました");
        }
        String savedDatSha = inspection.savedDatSha256OrNull();
        ClaimProofJournalReader.ClaimProofRecord record = new ClaimProofJournalReader.ClaimProofRecord(
                ctx.attemptId, entitlementId, operationId, playerId.value(), payloadSha,
                expectedGen, savedDatSha, ClaimReceiptJournal.STAGE_PROVEN_PENDING_CORE,
                checkpointId, datasetFp);
        if (!journal.stageProvenPendingCore(record)) {
            return StepDetail.stop(false, "受け取り証跡の保存に失敗しました");
        }
        return completeStaged(session, ctx, record, sink);
    }

    private StepDetail claimResume(
            Session<T> session, AttemptContext ctx, Consumer<String> sink) {
        EntitlementId entitlementId = ctx.entry.entitlementId();
        PlayerId playerId = session.playerId();
        ClaimAttemptIntent intent = ctx.intent;
        if (intent == null) {
            quarantine(ctx, "RESUME_NO_INTENT");
            return StepDetail.stop(false, "再開できない受け取りを隔離しました");
        }
        // B-302: the PRE_RESERVE guard already ran in claimOneInner before this resume was
        // reserved; the PRE_GRANT guard only covers the fresh FIXED -> START_GRANTED transition
        // in claimFresh. A resumed START_GRANTED attempt passed PRE_GRANT in its original run,
        // and a resumed FIXED attempt has no safe pre-grant cancel point here (state B/C
        // classification below must not re-place), so no additional guard stage runs on resume.
        ctx.phase = intent.intentPhase() == ClaimAttemptIntent.IntentPhase.START_GRANTED
                ? Phase.START_GRANTED
                : Phase.INTENT_FIXED;
        String checkpointId = journal
                .currentRestoreCheckpointId(
                        controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION)
                .orElse(null);
        String datasetFp = journal
                .currentDatasetFingerprint(
                        controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION)
                .orElse(null);
        boolean lineageCurrent = checkpointId != null && datasetFp != null
                && checkpointId.equals(intent.restoreCheckpointId())
                && datasetFp.equals(intent.datasetFingerprintSha256());

        Optional<ClaimProofJournalReader.ClaimProofRecord> journalRecord;
        try {
            journalRecord = awaitFuture(journal.lookupProofAsync(ctx.attemptId));
        } catch (RuntimeException ex) {
            return StepDetail.stop(false, "受け取り証跡の確認に失敗しました");
        }
        PlayerdataNbtInspector.Inspection inspection = awaitFuture(session.readAuthoritativeAsync());
        PlayerdataNbtInspector.ClaimReceipt expectedReceipt = receiptFromIntent(intent, playerId);

        if (journalRecord.isPresent()) {
            ClaimProofJournalReader.ClaimProofRecord record = journalRecord.get();
            boolean recordMatches = record.entitlementId().equals(entitlementId)
                    && record.operationId().equals(intent.operationId())
                    && record.payloadSha256().equals(intent.payloadSha256())
                    && record.saveGeneration() == intent.expectedSaveGen()
                    && Objects.equals(record.restoreCheckpointIdOrNull(), intent.restoreCheckpointId())
                    && Objects.equals(record.datasetFingerprintSha256OrNull(), intent.datasetFingerprintSha256());
            boolean continuity = inspection.isReadable()
                    && inspection.claimSaveGen() >= intent.expectedSaveGen()
                    && expectedReceipt.equals(inspection.receiptForAttempt(intent.claimAttemptId().value()))
                    && slotDeltasMatch(inspection, intent)
                    && inspection.totalStorageItemCount() >= intent.minAfterCount()
                    && lineageCurrent;
            if (!recordMatches || !continuity) {
                // State A abnormal: original exists but the live image no longer agrees.
                quarantine(ctx, "RESUME_STATE_A_ANOMALY");
                return StepDetail.stop(false, "受け取りデータの不整合を検出したため隔離しました");
            }
            if (!record.isProvenPendingCore()) {
                // CORE_CONFIRMED/PRUNED with a still-claiming Core attempt: hold for 追認,
                // never quarantine a proven original and never re-place.
                return StepDetail.stop(false, "受け取りの追認待ちです");
            }
            // State A normal: complete from the preserved original hash.
            return completeStaged(session, ctx, record, sink);
        }
        if (isStateB(intent, inspection, lineageCurrent, playerId)) {
            // State B: first-generation image still intact; stage it as the original.
            String savedDatSha = inspection.savedDatSha256OrNull();
            ClaimProofJournalReader.ClaimProofRecord record = new ClaimProofJournalReader.ClaimProofRecord(
                    ctx.attemptId, entitlementId, intent.operationId(), playerId.value(),
                    intent.payloadSha256(), intent.expectedSaveGen(), savedDatSha,
                    ClaimReceiptJournal.STAGE_PROVEN_PENDING_CORE,
                    intent.restoreCheckpointId(), intent.datasetFingerprintSha256());
            if (!journal.stageProvenPendingCore(record)) {
                return StepDetail.stop(false, "受け取り証跡の保存に失敗しました");
            }
            return completeStaged(session, ctx, record, sink);
        }
        // State C: no original and no intact first-generation image. Never re-place.
        quarantine(ctx, "RESUME_STATE_C");
        return StepDetail.stop(false, "再開できない受け取りを隔離しました");
    }

    private boolean isStateB(
            ClaimAttemptIntent intent, PlayerdataNbtInspector.Inspection inspection,
            boolean lineageCurrent, PlayerId playerId) {
        return lineageCurrent
                && intent.intentPhase() == ClaimAttemptIntent.IntentPhase.START_GRANTED
                && inspection.isReadable()
                && inspection.playerUuid() != null
                && inspection.playerUuid().toString().equals(playerId.value())
                && inspection.claimSaveGen() == intent.expectedSaveGen()
                && receiptFromIntent(intent, playerId)
                        .equals(inspection.receiptForAttempt(intent.claimAttemptId().value()))
                && slotDeltasMatch(inspection, intent)
                && inspection.totalStorageItemCount() >= intent.minAfterCount();
    }

    /** Steps after a {@code PROVEN_PENDING_CORE} original exists: proof token → complete → promote → prune. */
    private StepDetail completeStaged(
            Session<T> session, AttemptContext ctx, ClaimProofJournalReader.ClaimProofRecord record,
            Consumer<String> sink) {
        EntitlementId entitlementId = ctx.entry.entitlementId();
        PlayerId playerId = session.playerId();
        ClaimProofToken proof;
        try {
            proof = authorization.issueClaimProofToken(
                    corePrincipal,
                    new ClaimProofToken.ProofRequest(
                            record.playerUuid(), entitlementId, ctx.attemptId, record.operationId(),
                            record.payloadSha256(), record.saveGeneration(), record.savedDatSha256(),
                            record.restoreCheckpointIdOrNull(), record.datasetFingerprintSha256OrNull(),
                            controlContext));
        } catch (RuntimeException ex) {
            // Original is durable; hold (resume completes it later) instead of quarantining.
            logger.log(Level.WARNING, "claim proof issuance failed attempt=" + ctx.attemptId.value(), ex);
            return StepDetail.stop(false, "受け取りの確定準備に失敗しました");
        }
        checkDeadline(ctx);
        DeliveryService.ClaimResult completed = awaitFuture(
                delivery.completeClaimAsync(new DeliveryService.CompleteClaimRequest(
                        playerId, entitlementId, ctx.attemptId, controlContext, proof)));
        boolean delivered = completed.errorCode() == FuguErrorCode.OK
                && completed.claimStatus().orElse(null) == ClaimStatus.CLAIMED;
        if (!delivered) {
            return StepDetail.stop(false, "受け取りの完了確定に失敗しました");
        }
        writeEvidence(completed, true, true, false);
        boolean promoted = journal.promoteCoreConfirmed(ctx.attemptId.value(), record.savedDatSha256());
        if (!promoted) {
            // The Core claim itself is confirmed, but without the CORE_CONFIRMED journal
            // promotion the receipt prune must not run: the .dat receipt is the only live
            // evidence until the journal original is confirmed. Promotion/prune retry on the
            // startup/join scans.
            logger.warning("claim journal promote failed attempt=" + ctx.attemptId.value()
                    + "; receipt prune deferred until CORE_CONFIRMED");
            sink.accept("claim claimStatus=CLAIMED saveObserved=true physicalDelivered=true attempt="
                    + ctx.attemptId.value());
            return StepDetail.ok();
        }
        boolean pruned = pruneOne(session, ctx.attemptId.value());
        if (!pruned) {
            // Claim itself is confirmed; prune retries on join/startup scan.
            logger.warning("claim receipt prune deferred attempt=" + ctx.attemptId.value());
            sink.accept("claim claimStatus=CLAIMED saveObserved=true physicalDelivered=true attempt="
                    + ctx.attemptId.value());
        }
        return StepDetail.ok();
    }

    /** Receipt-removal prune proven by {@code .dat} read-back. Returns true only when PRUNED. */
    private boolean pruneOne(Session<T> session, String attemptId) {
        // Entry guard: the journal's current stage for this attempt must be CORE_CONFIRMED
        // before any .dat receipt deletion, save, or markPruned may happen. A stale caller
        // snapshot (or a failed promotion) can therefore never prune an unconfirmed original.
        Optional<ClaimProofJournalReader.ClaimProofRecord> current;
        try {
            current = journal.findByAttempt(attemptId);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "prune stage check failed attempt=" + attemptId, ex);
            return false;
        }
        if (current.isEmpty() || !ClaimReceiptJournal.STAGE_CORE_CONFIRMED.equals(current.get().stage())) {
            return false;
        }
        // Lineage guard: the original's restore checkpoint / dataset fingerprint must still match
        // the current anchor snapshot and the cached restore-ledger verification. After a
        // register-restore / re-initialization the generations moved on, and pruning a stale
        // original's receipt would destroy the only live evidence of the old generation.
        var verification =
                journal.cachedVerification(
                        controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION);
        if (verification.isEmpty()) {
            return false;
        }
        String currentCheckpoint =
                journal.currentRestoreCheckpointId(
                                controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION)
                        .orElse(null);
        String currentFingerprint =
                journal.currentDatasetFingerprint(
                                controlContext.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION)
                        .orElse(null);
        ClaimProofJournalReader.ClaimProofRecord original = current.get();
        if (currentCheckpoint == null
                || currentFingerprint == null
                || !currentCheckpoint.equals(verification.get().restoreCheckpointIdOrNull())
                || !Objects.equals(original.restoreCheckpointIdOrNull(), currentCheckpoint)
                || !Objects.equals(original.datasetFingerprintSha256OrNull(), currentFingerprint)) {
            logger.log(
                    Level.WARNING,
                    "prune deferred: journal original lineage mismatch attempt=" + attemptId);
            return false;
        }
        long pruneGen;
        try {
            Long gen = callOnMain(() -> {
                if (!session.isSessionActive()) {
                    return -1L;
                }
                long gen0 = session.claimSaveGen() + 1L;
                session.removeClaimReceipt(attemptId, gen0);
                session.saveData();
                return gen0;
            });
            if (gen == null || gen < 0L) {
                return false;
            }
            pruneGen = gen;
        } catch (RuntimeException ex) {
            return false;
        }
        PlayerdataNbtInspector.Inspection inspection;
        try {
            inspection = awaitFuture(session.readAuthoritativeAsync());
        } catch (RuntimeException ex) {
            return false;
        }
        boolean ok = inspection.isReadable()
                && inspection.playerUuid() != null
                && inspection.playerUuid().toString().equals(session.playerId().value())
                && inspection.receiptForAttempt(attemptId) == null
                && inspection.claimSaveGen() >= pruneGen
                && inspection.savedDatSha256OrNull() != null;
        if (!ok) {
            return false;
        }
        return journal.markPruned(attemptId, inspection.savedDatSha256OrNull());
    }

    // -------------------------------------------------------------------------------------------------
    // Reservation / quarantine / cancel helpers (worker thread)
    // -------------------------------------------------------------------------------------------------

    private DeliveryService.StartClaimResult reserveOnWorker(AttemptContext ctx) {
        Session<T> typed = (Session<T>) ctx.session;
        LiveEvidence live = callOnMain(typed::liveEvidence);
        long epoch = callOnMain(typed::connectionEpoch);
        if (epoch <= 0L) {
            return null;
        }
        ctx.connectionEpoch = epoch;
        return reserveOnWorker(ctx, live);
    }

    private DeliveryService.StartClaimResult reserveOnWorker(AttemptContext ctx, LiveEvidence live) {
        Session<?> session = ctx.session;
        ctx.token = authorization.issueClaimReservationToken(
                corePrincipal, session.playerId(), ctx.entry.entitlementId(), ctx.connectionEpoch, controlContext);
        return awaitFuture(delivery.startClaimAsync(new DeliveryService.StartClaimRequest(
                session.playerId(), ctx.entry.entitlementId(), controlContext, ctx.token,
                live.receiptEntitlementIds(), live.receiptAttemptIds(), live.inventoryAttemptIds())));
    }

    private DeliveryService.ClaimResult quarantine(AttemptContext ctx, String reasonCode) {
        if (ctx.attemptId == null || ctx.token == null) {
            return DeliveryService.ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        Session<?> session = ctx.session;
        return awaitFuture(delivery.quarantineClaimAsync(new DeliveryService.QuarantineClaimRequest(
                session.playerId(), ctx.entry.entitlementId(), ctx.attemptId, reasonCode,
                ctx.token, controlContext)));
    }

    private StepDetail handlePhaseFailure(AttemptContext ctx, Session<?> session, Throwable cause) {
        if (ctx.attemptId != null && ctx.token != null) {
            try {
                // Branch on the attempt's real phase at failure time (ctx.phase is advanced
                // before every deadline gate): only a still-FIXED attempt may cancel pre-start.
                if (ctx.phase == Phase.INTENT_FIXED && ctx.intent != null) {
                    DeliveryService.CancelAttemptResult cancelled;
                    try {
                        cancelled = awaitFuture(delivery.cancelUnstartedAttemptAsync(
                                new DeliveryService.CancelUnstartedAttemptRequest(
                                        session.playerId(), ctx.entry.entitlementId(), ctx.attemptId,
                                        ctx.intent.expectedSlotDeltasSha256(), ctx.intent.restoreCheckpointId(),
                                        ctx.intent.datasetFingerprintSha256(), ctx.token, controlContext)));
                    } catch (RuntimeException cancelEx) {
                        logger.log(
                                Level.WARNING,
                                "pre-start cancel failed; quarantining attempt=" + ctx.attemptId.value(),
                                cancelEx);
                        quarantine(ctx, "CANCEL_FAILED");
                        return StepDetail.stop(false, "受け取りを隔離しました");
                    }
                    if (cancelled != null
                            && cancelled.outcome() == DeliveryService.DeliveryClaimOutcome.CANCELLED_PRE_START) {
                        // The 1-row cancel CAS landed: safe pre-start interruption only.
                        return StepDetail.stop(false, "受け取りを安全に中断しました");
                    }
                    // Cancel CAS did not land (0 rows / conflict): the attempt may already be
                    // past pre-start, so fall through to terminal quarantine instead of
                    // reporting a safe interruption that never happened.
                    quarantine(ctx, "CANCEL_FAILED");
                    return StepDetail.stop(
                            false,
                            "受け取りの中断処理が失敗したため隔離しました (" + cause.getClass().getSimpleName() + ")");
                }
                quarantine(ctx, "UNEXPECTED_FAILURE");
            } catch (RuntimeException nested) {
                logger.log(Level.SEVERE, "claim terminal handling also failed", nested);
            }
        }
        return StepDetail.stop(false, "受け取り処理でエラーが発生しました (" + cause.getClass().getSimpleName() + ")");
    }

    // -------------------------------------------------------------------------------------------------
    // Read-back verification
    // -------------------------------------------------------------------------------------------------

    private boolean verifyReadback(
            PlayerdataNbtInspector.Inspection inspection,
            PlayerId playerId,
            PlayerdataNbtInspector.ClaimReceipt receipt,
            long expectedGen,
            String deltasJson,
            Map<Integer, String> afterFp,
            long minAfterCount,
            boolean requireExactGen) {
        if (inspection == null || !inspection.isReadable()) {
            return false;
        }
        if (inspection.playerUuid() == null || !inspection.playerUuid().toString().equals(playerId.value())) {
            return false;
        }
        if (requireExactGen
                ? inspection.claimSaveGen() != expectedGen
                : inspection.claimSaveGen() < expectedGen) {
            return false;
        }
        if (!receipt.equals(inspection.receiptForAttempt(receipt.a()))) {
            return false;
        }
        for (Integer slot : CanonicalSlotFingerprint.parseDeltasAfter(deltasJson).keySet()) {
            String expected = afterFp.get(slot);
            String actual = inspection.slotFingerprintOrNull(slot);
            if (actual == null) {
                actual = CanonicalSlotFingerprint.emptyFingerprint(slot);
            }
            if (expected != null && !expected.equals(actual)) {
                return false;
            }
        }
        if (inspection.totalStorageItemCount() < minAfterCount) {
            return false;
        }
        String sha = inspection.savedDatSha256OrNull();
        return sha != null && sha.matches("[0-9a-f]{64}");
    }

    private boolean slotDeltasMatch(
            PlayerdataNbtInspector.Inspection inspection, ClaimAttemptIntent intent) {
        Map<Integer, String> after = CanonicalSlotFingerprint.parseDeltasAfter(intent.expectedSlotDeltasJson());
        for (Map.Entry<Integer, String> e : after.entrySet()) {
            String actual = inspection.slotFingerprintOrNull(e.getKey());
            if (actual == null) {
                actual = CanonicalSlotFingerprint.emptyFingerprint(e.getKey());
            }
            if (!e.getValue().equals(actual)) {
                return false;
            }
        }
        return true;
    }

    private static PlayerdataNbtInspector.ClaimReceipt receiptFromIntent(
            ClaimAttemptIntent intent, PlayerId playerId) {
        return new PlayerdataNbtInspector.ClaimReceipt(
                intent.claimAttemptId().value(), intent.entitlementId().value(), intent.operationId(),
                playerId.value(), intent.payloadSha256(), intent.beforeSaveGen(), intent.expectedSaveGen(),
                intent.beforeCount(), intent.deltaCount(), intent.minAfterCount(),
                intent.expectedSlotDeltasSha256());
    }

    // -------------------------------------------------------------------------------------------------
    // Threading helpers
    // -------------------------------------------------------------------------------------------------

    private <R> R callOnMain(Supplier<R> supplier) {
        if (mainExecutor.isMainThread()) {
            return supplier.get();
        }
        CompletableFuture<R> future = new CompletableFuture<>();
        mainExecutor.executeOnMain(() -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable ex) {
                future.completeExceptionally(ex);
            }
        });
        return awaitFuture(future);
    }

    private void awaitNextTick() {
        try {
            awaitFuture(mainExecutor.afterNextTick());
        } catch (RuntimeException ignored) {
            // Tick scheduling is a pacing concern only; never fail a claim over it.
        }
    }

    /**
     * Bounded wait honouring the per-entitlement total budget: inside a claim the timeout is the
     * remaining time to the entitlement deadline (so one entitlement never exceeds {@code
     * PER_ENTITLEMENT_TIMEOUT_MS} across all steps), outside a claim (prune scans) it is the
     * plain per-step bound. An exhausted budget still returns immediately for already-completed
     * futures and times out at once otherwise.
     */
    private <R> R awaitFuture(CompletableFuture<R> future) {
        return awaitFuture(future, remainingBudgetMillis());
    }

    private long remainingBudgetMillis() {
        Long deadlineNanos = activeDeadlineNanos.get();
        if (deadlineNanos == null) {
            return PER_ENTITLEMENT_TIMEOUT_MS;
        }
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        return Math.max(1L, remainingMs);
    }

    private static <R> R awaitFuture(CompletableFuture<R> future, long timeoutMillis) {
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            throw new IllegalStateException("claim step timed out", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("claim step interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("claim step failed", cause);
        }
    }

    private static long deadline() {
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PER_ENTITLEMENT_TIMEOUT_MS);
    }

    private static void checkDeadline(AttemptContext ctx) {
        if (System.nanoTime() > ctx.deadlineNanos) {
            throw new IllegalStateException("claim entitlement timed out");
        }
    }

    private static Throwable unwrap(Throwable ex) {
        Throwable cause = ex;
        while ((cause instanceof ExecutionException || cause instanceof java.util.concurrent.CompletionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private void writeEvidence(
            DeliveryService.ClaimResult result, boolean saveObserved, boolean physicalDelivered,
            boolean forceNosave) {
        if (evidenceSink != null) {
            evidenceSink.write(result, saveObserved, physicalDelivered, forceNosave);
        }
    }

    private record Precheck<T>(
            long connectionEpoch,
            LiveEvidence live,
            boolean corrupt,
            boolean fits,
            String payloadError,
            boolean inactive,
            boolean partial,
            List<T> gifts) {
        static <T> Precheck<T> inactivePrecheck() {
            return new Precheck<>(0L, new LiveEvidence(Set.of(), Set.of(), Set.of()), false, false, "", true, false, List.of());
        }

        static <T> Precheck<T> partialPrecheck() {
            return new Precheck<>(0L, new LiveEvidence(Set.of(), Set.of(), Set.of()), false, false, "", false, true, List.of());
        }
    }

    private record Simulation(
            Map<Integer, String> beforeFp, Map<Integer, String> afterFp, long beforeGen,
            int beforeCount, boolean cannotFit) {
        Simulation(Map<Integer, String> beforeFp, Map<Integer, String> afterFp, long beforeGen, int beforeCount) {
            this(beforeFp, afterFp, beforeGen, beforeCount, false);
        }

        static Simulation noFit() {
            return new Simulation(Map.of(), Map.of(), 0L, 0, true);
        }
    }

    public static String summarizePayloadForChat(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return "";
        }
        String trimmed = payloadJson.trim();
        Optional<EntitlementItemPayload.Parsed> parsed = EntitlementItemPayload.parse(trimmed);
        if (parsed.isPresent() && parsed.get().itemB64() != null) {
            EntitlementItemPayload.Parsed p = parsed.get();
            return "id=" + p.materialKey() + " count=" + p.count() + " [item_b64 omitted]";
        }
        String sanitized =
                ITEM_B64_FIELD_PATTERN.matcher(trimmed).replaceAll("\"item_b64\":\"[omitted]\"");
        if (sanitized.length() > 240) {
            return sanitized.substring(0, 239) + "…";
        }
        return sanitized;
    }
}
