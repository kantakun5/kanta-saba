package dev.fugu.minion;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Upgrade charge/apply state machine (B-302 R6-A/R7-A/R8-A/R9-A). Charge and apply are separated:
 * Core sink-charge COMMITTED is required before any DB write; the apply runs only inside the Ax
 * DataQueue task under the platform apply gate where it re-verifies individual/generation/owner/
 * type/level/actions, CAS-updates exactly one row, reads back, reflectively aligns memory and
 * fsyncs apply evidence before {@code APPLIED_VERIFIED}. Unknown outcomes hold the intent — never
 * re-charged, never auto-refunded, never deleted. {@code setLevel}/{@code markDirty}/
 * {@code saveMinion} are never called.
 */
final class UpgradeService {

    static final String CHARGE_REASON = "minion_upgrade";
    static final AccountId SINK_ACCOUNT = new AccountId("system:sink");
    static final String ROUTE = RestoreCoordinator.ROUTE_UPGRADE;

    record StartRequest(
            UUID playerUUID,
            long companionSessionGeneration,
            long individualId,
            long generation,
            String locKey,
            int locationId,
            String typeId,
            int fromLevel,
            int toLevel,
            long moneyMinor,
            String currencyId,
            int scale,
            long requiredActions,
            long observedActions) {}

    enum StartOutcome {
        STARTED,
        REJECTED_PRECHECK,
        REJECTED_DUPLICATE_ACTIVE,
        REJECTED_FEATURE_OFF
    }

    interface Ports {
        boolean featureEnabled();

        boolean jarOk();

        boolean moneyScheduleOk();

        boolean economyOk();

        boolean pluginEnabled();

        boolean axEnabled();

        ControlContext controlContext();

        boolean playerOnline(UUID playerId);

        boolean hasSellPermission(UUID playerId);

        boolean verifySession(UUID playerId, long generation);

        long currentGeneration(String locKey);

        boolean submitApply(Runnable body);

        boolean submitApply(Runnable body, Runnable onDropped);

        boolean gateOpen();

        long nextApplyTaskSeq();

        CompletableFuture<CurrencyService.PostingResult> postSinkCharge(CurrencyService.PostingRequest request);

        CompletableFuture<CurrencyService.ChargeLookupResult> lookupSinkCharge(
                CurrencyService.ChargeLookupRequest request);

        Optional<AxMinionPlatform.DbRow> selectByLocationId(int locationId) throws Exception;

        int casLevel(int id, int locationId, int fromLevel, int toLevel) throws Exception;

        boolean reflectLiveLevel(int locationId, int level);

        void touchLiveMinion(int locationId);

        /** Current compatible Companion generation for the player, or -1 when none (thread-safe). */
        long currentSessionGeneration(UUID playerId);

        /** Executor for off-main DB probes (never the server main thread). */
        java.util.concurrent.Executor executor();

        void runOnMain(Runnable task);

        void notifyPlayer(UUID playerId, String message);

        ChainedLedger evidenceLedger();

        RestoreCoordinator.Gate restoreGate();

        Logger logger();
    }

    private static final Set<UpgradeIntent.State> TERMINAL_NO_OVERWRITE =
            Set.of(
                    UpgradeIntent.State.APPLIED_VERIFIED,
                    UpgradeIntent.State.FAILED_PRECHECK,
                    UpgradeIntent.State.FAILED_DEFINITE,
                    UpgradeIntent.State.QUARANTINED_MISMATCH,
                    UpgradeIntent.State.QUARANTINED_CORRUPT);

    private final Ports ports;
    private final UpgradeIntentStore store;
    private final String restoreGenerationId;
    private final int scale;
    private final Set<Long> inFlightIndividuals = ConcurrentHashMap.newKeySet();
    private final Set<String> applyInFlight = ConcurrentHashMap.newKeySet();
    private final Map<String, UpgradeIntent> knownById = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();
    private volatile Set<String> corruptIntentFiles = Set.of();
    private volatile boolean recoveryLoaded;

    UpgradeService(Ports ports, UpgradeIntentStore store, String restoreGenerationId, int scale) {
        this.ports = ports;
        this.store = store;
        this.restoreGenerationId = restoreGenerationId;
        this.scale = scale;
    }

    int scale() {
        return scale;
    }

    List<UpgradeIntent> knownIntents() {
        return List.copyOf(knownById.values());
    }

    int activeOrHeldCount() {
        int count = 0;
        for (UpgradeIntent intent : knownById.values()) {
            if (intent.state.active()) {
                count++;
            }
        }
        return count;
    }

    /** Merges a disk-loaded intent without overwriting a newer in-memory state (higher header seq wins). */
    private void mergeKnown(UpgradeIntent loaded) {
        knownById.merge(
                loaded.intentId,
                loaded,
                (current, disk) -> disk.header.seq() >= current.header.seq() ? disk : current);
    }

    /** Anchor digest over immutable intent fields only (identical at PREPARED and CONFIRMED time). */
    static String immutableDigest(UpgradeIntent intent) {
        return Hashes.sha256Hex(
                "minion-upgrade-anchor:v1|"
                        + intent.intentId
                        + "|"
                        + intent.idempotencyKey()
                        + "|"
                        + intent.playerUUID
                        + "|"
                        + intent.individualId
                        + "|"
                        + intent.generation
                        + "|"
                        + intent.locKey
                        + "|"
                        + intent.locationId
                        + "|"
                        + intent.typeId
                        + "|"
                        + intent.fromLevel
                        + "|"
                        + intent.toLevel
                        + "|"
                        + intent.moneyMinor
                        + "|"
                        + intent.currencyId
                        + "|"
                        + intent.scale
                        + "|"
                        + intent.requiredActions
                        + "|"
                        + intent.observedActions);
    }

    private boolean onlyActiveIntent(long individualId, String selfIntentId) {
        for (UpgradeIntent other : knownById.values()) {
            if (other.individualId == individualId
                    && !other.intentId.equals(selfIntentId)
                    && other.state.active()) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------------------------------------
    // Start (main thread): full precheck, durable PREPARED, then charge.
    // ---------------------------------------------------------------------------------------------

    synchronized StartOutcome start(StartRequest request) {
        if (!ports.featureEnabled()) {
            return StartOutcome.REJECTED_FEATURE_OFF;
        }
        if (!recoveryLoaded) {
            ports.logger().warning("minion upgrade start rejected: recovery scan not finished");
            return StartOutcome.REJECTED_PRECHECK;
        }
        if (!corruptIntentFiles.isEmpty()) {
            ports.logger().warning("minion upgrade start rejected: corrupt intent files present " + corruptIntentFiles);
            return StartOutcome.REJECTED_PRECHECK;
        }
        if (request != null && inFlightIndividuals.contains(request.individualId())) {
            return StartOutcome.REJECTED_DUPLICATE_ACTIVE;
        }
        String problem = precheckProblem(request);
        if (problem != null) {
            ports.logger().warning("minion upgrade precheck rejected player=" + request.playerUUID() + " reason=" + problem);
            return StartOutcome.REJECTED_PRECHECK;
        }
        if (!inFlightIndividuals.add(request.individualId())) {
            return StartOutcome.REJECTED_DUPLICATE_ACTIVE;
        }
        // In-memory known set (populated by recoverAll off-main) covers restarts; the per-start
        // full-disk scan was removed (patrol D P3) in favor of the recoveryLoaded gate above.
        for (UpgradeIntent existing : knownById.values()) {
            if (existing.individualId == request.individualId() && existing.state.active()) {
                inFlightIndividuals.remove(request.individualId());
                return StartOutcome.REJECTED_DUPLICATE_ACTIVE;
            }
        }
        UpgradeIntent intent =
                new UpgradeIntent(
                        UUID.randomUUID().toString(),
                        request.playerUUID(),
                        request.companionSessionGeneration(),
                        request.individualId(),
                        request.generation(),
                        request.locKey(),
                        request.locationId(),
                        request.typeId(),
                        request.fromLevel(),
                        request.toLevel(),
                        request.moneyMinor(),
                        request.currencyId(),
                        request.scale(),
                        request.requiredActions(),
                        request.observedActions(),
                        System.currentTimeMillis());
        intent.header = ChainedRecordFile.genesis(restoreGenerationId);
        try {
            store.save(intent);
        } catch (IOException ex) {
            inFlightIndividuals.remove(request.individualId());
            ports.logger().warning("minion upgrade intent save failed; not charging intent=" + intent.intentId);
            return StartOutcome.REJECTED_PRECHECK;
        }
        knownById.put(intent.intentId, intent);
        beginCharge(intent, false);
        return StartOutcome.STARTED;
    }

    private String precheckProblem(StartRequest request) {
        if (request == null || request.playerUUID() == null || request.locKey() == null || request.typeId() == null) {
            return "bad request";
        }
        if (!ports.jarOk()) {
            return "AxMinions JAR verification failed";
        }
        if (!ports.moneyScheduleOk()) {
            return "money schedule mismatch";
        }
        if (!ports.economyOk()) {
            return "fail-closed economy provider is not effective";
        }
        if (!ports.pluginEnabled() || !ports.axEnabled() || !ports.gateOpen()) {
            return "plugin/ax/gate unavailable";
        }
        if (ports.restoreGate().blockReason(ROUTE).isPresent()) {
            return ports.restoreGate().blockReason(ROUTE).get();
        }
        if (!ports.playerOnline(request.playerUUID())) {
            return "player offline";
        }
        if (!ports.hasSellPermission(request.playerUUID())) {
            return "missing fugu.minion.sell";
        }
        if (!ports.verifySession(request.playerUUID(), request.companionSessionGeneration())) {
            return "companion session mismatch";
        }
        if (request.companionSessionGeneration() <= 0L) {
            return "no companion session";
        }
        if (ports.currentGeneration(request.locKey()) != request.generation()) {
            return "placement generation mismatch";
        }
        if (request.fromLevel() < 1 || request.toLevel() != request.fromLevel() + 1 || request.toLevel() > 10) {
            return "bad level transition";
        }
        if (request.moneyMinor() < 1L) {
            return "bad amount";
        }
        if (request.scale() < 0 || request.scale() > 9 || request.scale() != scale) {
            return "bad scale";
        }
        if (request.observedActions() < request.requiredActions()) {
            return "actions requirement not met";
        }
        if (ports.controlContext() == null) {
            return "core control context unavailable";
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // Charge
    // ---------------------------------------------------------------------------------------------

    private synchronized void beginCharge(UpgradeIntent intent, boolean fromRecovery) {
        if (intent.state != UpgradeIntent.State.PREPARED) {
            return;
        }
        // Re-authorize in the same boundary as the send (R9-A3): online, permission, current session.
        // Own anchor PENDING (from an earlier crashed attempt) must not self-block.
        boolean reauthorized =
                corruptIntentFiles.isEmpty()
                        && ports.playerOnline(intent.playerUUID)
                        && ports.hasSellPermission(intent.playerUUID)
                        && ports.verifySession(intent.playerUUID, intent.companionSessionGeneration)
                        && ports.moneyScheduleOk()
                        && ports.economyOk()
                        && ports.jarOk()
                        && ports.pluginEnabled()
                        && ports.axEnabled()
                        && ports.gateOpen()
                        && ports.controlContext() != null
                        && ports.restoreGate()
                                .blockReasonExcluding(ROUTE, "upgrade:" + intent.intentId)
                                .isEmpty();
        if (!reauthorized) {
            if (!fromRecovery) {
                transition(intent, UpgradeIntent.State.FAILED_PRECHECK, "reauthorization failed before charge");
            } else {
                ports.logger().warning("minion upgrade recovery charge deferred intent=" + intent.intentId);
            }
            return;
        }
        // Async DB probe before any charge: the panel snapshot alone never starts money movement.
        String intentId = intent.intentId;
        CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return ports.selectByLocationId(intent.locationId);
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                        },
                        ports.executor())
                .whenComplete(
                        (rowOpt, error) ->
                                ports.runOnMain(
                                        () -> {
                                            UpgradeIntent current = knownById.get(intentId);
                                            if (current == null || current.state != UpgradeIntent.State.PREPARED) {
                                                return;
                                            }
                                            if (error != null || rowOpt == null) {
                                                // Probe unreadable: hold PREPARED for the next recovery cycle.
                                                ports.logger()
                                                        .warning(
                                                                "minion upgrade pre-charge probe failed intent=" + intentId);
                                                return;
                                            }
                                            String mismatch = rowMismatch(current, rowOpt.orElse(null));
                                            if (mismatch != null) {
                                                transition(
                                                        current,
                                                        UpgradeIntent.State.FAILED_PRECHECK,
                                                        "pre-charge probe: " + mismatch);
                                                return;
                                            }
                                            sendCharge(current, fromRecovery);
                                        }));
    }

    private synchronized void sendCharge(UpgradeIntent intent, boolean fromRecovery) {
        String digest = immutableDigest(intent);
        if (!ports.restoreGate().anchorPending("upgrade:" + intent.intentId, ROUTE, digest, "core,ax,fugu,anchor")) {
            ports.logger().warning("minion upgrade anchor PENDING failed intent=" + intent.intentId);
            if (!fromRecovery) {
                transition(intent, UpgradeIntent.State.FAILED_PRECHECK, "anchor pending failed");
            }
            return;
        }
        intent.attemptCount++;
        if (!transition(intent, UpgradeIntent.State.CHARGING, null)) {
            return;
        }
        CurrencyService.PostingRequest chargeRequest = chargeRequest(intent);
        CompletableFuture<CurrencyService.PostingResult> future;
        try {
            future = ports.postSinkCharge(chargeRequest);
        } catch (RuntimeException | LinkageError ex) {
            reconcileByLookup(intent);
            return;
        }
        if (future == null) {
            reconcileByLookup(intent);
            return;
        }
        String intentId = intent.intentId;
        future.whenComplete(
                (result, error) ->
                        ports.runOnMain(
                                () -> {
                                    UpgradeIntent current = knownById.get(intentId);
                                    if (current == null) {
                                        return;
                                    }
                                    handleChargeResult(current, result, error);
                                }));
    }

    /** Definite (never-charged) failure codes; everything else reconciles by lookup only. */
    private static boolean isDefiniteChargeFailure(FuguErrorCode code) {
        return code == FuguErrorCode.VALIDATION_FAILED
                || code == FuguErrorCode.INVALID_ARGUMENT
                || code == FuguErrorCode.NOT_FOUND;
    }

    private CurrencyService.PostingRequest chargeRequest(UpgradeIntent intent) {
        return new CurrencyService.PostingRequest(
                new IdempotencyKey(intent.idempotencyKey()),
                new PlayerId(intent.playerUUID.toString()),
                SINK_ACCOUNT,
                Money.ofMinor(new CurrencyId(intent.currencyId), intent.moneyMinor),
                ports.controlContext(),
                CHARGE_REASON);
    }

    private CurrencyService.ChargeLookupRequest lookupRequest(UpgradeIntent intent) {
        return new CurrencyService.ChargeLookupRequest(
                new IdempotencyKey(intent.idempotencyKey()),
                new PlayerId(intent.playerUUID.toString()),
                intent.currencyId,
                SINK_ACCOUNT.value(),
                intent.moneyMinor,
                CHARGE_REASON);
    }

    private synchronized void handleChargeResult(
            UpgradeIntent intent, CurrencyService.PostingResult result, Throwable error) {
        if (intent.state != UpgradeIntent.State.CHARGING) {
            return;
        }
        if (error == null
                && result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.status().map(s -> s == OperationStatus.COMMITTED).orElse(false)) {
            intent.operationIdOrNull = result.operationId().map(Object::toString).orElse(null);
            if (transition(intent, UpgradeIntent.State.COMMITTED, null)) {
                submitApply(intent);
            }
            return;
        }
        if (error == null && result != null && isDefiniteChargeFailure(result.errorCode())) {
            // Definite failure (e.g. insufficient funds fenced): no charge committed, terminal.
            if (transition(intent, UpgradeIntent.State.FAILED_DEFINITE, "charge definitely failed: " + result.errorCode())) {
                anchorResolve(intent, "failed-definite");
            }
            return;
        }
        // Unknown outcome: hold CHARGING and reconcile by lookup only (never resend).
        reconcileByLookup(intent);
    }

    private synchronized void reconcileByLookup(UpgradeIntent intent) {
        if (intent.state != UpgradeIntent.State.CHARGING) {
            return;
        }
        CompletableFuture<CurrencyService.ChargeLookupResult> future;
        try {
            future = ports.lookupSinkCharge(lookupRequest(intent));
        } catch (RuntimeException | LinkageError ex) {
            ports.logger().warning("minion upgrade lookup failed intent=" + intent.intentId);
            return;
        }
        if (future == null) {
            return;
        }
        String intentId = intent.intentId;
        future.whenComplete(
                (result, error) ->
                        ports.runOnMain(
                                () -> {
                                    UpgradeIntent current = knownById.get(intentId);
                                    if (current == null || error != null || result == null) {
                                        return;
                                    }
                                    switch (result.status()) {
                                        case FOUND -> {
                                            boolean committed =
                                                    result.operationStatus()
                                                            .map(s -> s == OperationStatus.COMMITTED)
                                                            .orElse(false);
                                            if (committed) {
                                                current.operationIdOrNull =
                                                        result.operationId().map(Object::toString).orElse(null);
                                                if (transition(current, UpgradeIntent.State.COMMITTED, null)) {
                                                    submitApply(current);
                                                }
                                            }
                                            // FOUND but not COMMITTED: hold CHARGING.
                                        }
                                        case PAYLOAD_MISMATCH -> {
                                            if (transition(
                                                    current,
                                                    UpgradeIntent.State.QUARANTINED_CORRUPT,
                                                    "charge lookup payload mismatch")) {
                                                anchorResolve(current, "quarantined");
                                            }
                                        }
                                        default -> {
                                            // NOT_FOUND / UNSUPPORTED / ERROR after a submit attempt stays
                                            // held in CHARGING; recovery retries the lookup only.
                                        }
                                    }
                                }));
    }

    // ---------------------------------------------------------------------------------------------
    // Apply (DataQueue task under applyGate)
    // ---------------------------------------------------------------------------------------------

    private void submitApply(UpgradeIntent intent) {
        if (!applyInFlight.add(intent.intentId)) {
            return; // Already submitted and not yet finished/dropped: never double-submit.
        }
        boolean submitted =
                ports.submitApply(
                        () -> {
                            try {
                                applyTask(intent);
                            } catch (Throwable ex) {
                                ports.logger().log(java.util.logging.Level.WARNING, "minion upgrade apply task failed", ex);
                            } finally {
                                applyInFlight.remove(intent.intentId);
                            }
                        },
                        () -> applyInFlight.remove(intent.intentId));
        if (!submitted) {
            applyInFlight.remove(intent.intentId);
            if (!ports.pluginEnabled()) {
                transition(intent, UpgradeIntent.State.STOP_UNRESOLVED, "plugin disabled during apply submit");
            }
            ports.logger().warning("minion upgrade apply submit rejected intent=" + intent.intentId);
        }
    }

    /** Stop-barrier failure path: durably park every non-terminal intent as STOP_UNRESOLVED. */
    synchronized void markAllHeldForStop() {
        for (UpgradeIntent intent : List.copyOf(knownById.values())) {
            if (intent.state.active()
                    && intent.state != UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT
                    && intent.state != UpgradeIntent.State.CHARGED_HELD_AUTH) {
                transition(intent, UpgradeIntent.State.STOP_UNRESOLVED, "stop barrier failed; held for reconciliation");
            }
        }
    }

    private void applyTask(UpgradeIntent intent) {
        long taskSeq = ports.nextApplyTaskSeq();
        // Same-boundary reauthorization inside the apply lock (R9-A3). Session verify is thread-safe;
        // Bukkit online/permission reads are confined to Paper's synchronized permission checks.
        // Thread-safety on Ax's own threads remains V-05-unverified: A stays OFF until isolated proof.
        if (!ports.playerOnline(intent.playerUUID)
                || !ports.hasSellPermission(intent.playerUUID)
                || !ports.verifySession(intent.playerUUID, intent.companionSessionGeneration)) {
            transition(
                    intent,
                    UpgradeIntent.State.CHARGED_HELD_AUTH,
                    "reauthorization failed at apply; charged intent held");
            return;
        }
        if (!ports.pluginEnabled() || !ports.axEnabled() || !ports.gateOpen()) {
            transition(intent, UpgradeIntent.State.STOP_UNRESOLVED, "stopped before apply");
            return;
        }
        if (!ports.moneyScheduleOk() || !ports.jarOk()) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "schedule/jar drift at apply");
            return;
        }
        AxMinionPlatform.DbRow row;
        try {
            Optional<AxMinionPlatform.DbRow> found = ports.selectByLocationId(intent.locationId);
            if (found.isEmpty()) {
                transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "db row absent at apply");
                return;
            }
            row = found.get();
        } catch (Exception ex) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "db read failed at apply: " + ex.getMessage());
            return;
        }
        String mismatch = rowMismatch(intent, row);
        if (mismatch != null) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, mismatch);
            return;
        }
        int updated;
        try {
            updated = ports.casLevel(row.id(), intent.locationId, intent.fromLevel, intent.toLevel);
        } catch (Exception ex) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "cas failed: " + ex.getMessage());
            return;
        }
        if (updated != 1) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "cas updated " + updated + " rows");
            return;
        }
        AxMinionPlatform.DbRow readback;
        try {
            Optional<AxMinionPlatform.DbRow> found = ports.selectByLocationId(intent.locationId);
            if (found.isEmpty()) {
                transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "readback row absent");
                return;
            }
            readback = found.get();
        } catch (Exception ex) {
            transition(intent, UpgradeIntent.State.APPLIED_PENDING_VERIFY, "readback failed: " + ex.getMessage());
            return;
        }
        if (readback.id() != intent.individualId
                || readback.level() != intent.toLevel
                || !intent.playerUUID.toString().equals(readback.ownerId())
                || !intent.typeId.equals(readback.typeId())
                || readback.locationId() != intent.locationId) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "readback mismatch");
            return;
        }
        boolean reflected = ports.reflectLiveLevel(intent.locationId, intent.toLevel);
        String evidencePayload =
                new JsonMini.Obj()
                        .put("type", "APPLY_EVIDENCE")
                        .put("intentId", intent.intentId)
                        .putLong("individualId", intent.individualId)
                        .putLong("taskSeq", taskSeq)
                        .putLong("at", System.currentTimeMillis())
                        .put("dbSha", readback.snapshotSha())
                        .putLong("levelFrom", intent.fromLevel)
                        .putLong("levelTo", intent.toLevel)
                        .putBool("reflected", reflected)
                        .build();
        ChainedLedger.Entry evidence;
        try {
            evidence = ports.evidenceLedger().append(evidencePayload);
        } catch (IOException ex) {
            // DB updated but durable evidence missing: hold unverified, never regenerate from level.
            transition(intent, UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT, "evidence append failed");
            return;
        }
        intent.applyEvidenceHashOrNull = evidence.thisHash();
        if (!reflected) {
            transition(intent, UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT, "reflective level alignment failed");
            return;
        }
        if (!transition(intent, UpgradeIntent.State.APPLIED_VERIFIED, null)) {
            // Intent file write failed after evidence: recovery re-derives from evidence + probe.
            transitionInMemory(intent, UpgradeIntent.State.APPLIED_PENDING_VERIFY);
            return;
        }
        anchorConfirmed(intent, evidence);
        releaseInFlight(intent);
        ports.runOnMain(
                () -> {
                    if (ports.currentGeneration(intent.locKey) == intent.generation) {
                        ports.touchLiveMinion(intent.locationId);
                        ports.notifyPlayer(
                                intent.playerUUID,
                                "ミニオンを Lv" + intent.fromLevel + " から Lv" + intent.toLevel + " に強化しました");
                    } else {
                        ports.logger().warning("minion upgrade applied but live generation changed intent=" + intent.intentId);
                    }
                });
    }

    private String rowMismatch(UpgradeIntent intent, AxMinionPlatform.DbRow row) {
        if (row == null) {
            return "db row absent";
        }
        if (row.id() != intent.individualId) {
            return "db id mismatch";
        }
        if (!intent.playerUUID.toString().equals(row.ownerId())) {
            return "db owner mismatch";
        }
        if (!intent.typeId.equals(row.typeId())) {
            return "db type mismatch";
        }
        if (row.locationId() != intent.locationId) {
            return "db location mismatch";
        }
        if (row.level() != intent.fromLevel) {
            return "db level mismatch";
        }
        if (row.actions() < intent.requiredActions) {
            return "db actions below requirement";
        }
        if (ports.currentGeneration(intent.locKey) != intent.generation) {
            return "placement generation mismatch";
        }
        if (!onlyActiveIntent(intent.individualId, intent.intentId)) {
            return "another active intent exists";
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------
    // Recovery
    // ---------------------------------------------------------------------------------------------

    synchronized void recoverAll() {
        UpgradeIntentStore.LoadAll loaded = store.loadAll();
        corruptIntentFiles = Set.copyOf(loaded.corruptFiles());
        for (String corrupt : loaded.corruptFiles()) {
            ports.logger().warning("minion upgrade intent corrupt (held, not deleted): " + corrupt);
        }
        // Merge, never blindly overwrite newer in-memory state with disk state.
        for (UpgradeIntent intent : loaded.intents()) {
            mergeKnown(intent);
        }
        inFlightIndividuals.clear();
        for (UpgradeIntent intent : knownById.values()) {
            if (intent.state.active()) {
                inFlightIndividuals.add(intent.individualId);
            }
        }
        recoveryLoaded = true;
        recoverActive();
    }

    /** Periodic resume: reconciles held intents with the same intent/key (never re-charges a charged intent). */
    synchronized void recoverActive() {
        // Refresh the corrupt-file set off-main (probe cycle thread); start() reads only the cache.
        UpgradeIntentStore.LoadAll scan = store.loadAll();
        corruptIntentFiles = Set.copyOf(scan.corruptFiles());
        for (UpgradeIntent loaded : scan.intents()) {
            mergeKnown(loaded);
        }
        for (UpgradeIntent intent : List.copyOf(knownById.values())) {
            switch (intent.state) {
                case PREPARED -> beginCharge(intent, true);
                case CHARGING -> reconcileByLookup(intent);
                case COMMITTED -> recoverPendingVerify(intent);
                case CHARGED_HELD_AUTH -> resumeChargedHeldAuth(intent);
                case APPLIED_PENDING_VERIFY -> recoverPendingVerify(intent);
                case STOP_UNRESOLVED -> recoverStopUnresolved(intent);
                default -> {
                    // Terminal/held states need manual resolution per ops doc.
                }
            }
        }
    }

    /**
     * Charged-but-held recovery: rebinding to the player's <em>current</em> session generation is
     * allowed only after re-verifying online + permission + current session + individual/generation/
     * level/actions against the DB. The charge itself is never repeated and never refunded.
     */
    private void resumeChargedHeldAuth(UpgradeIntent intent) {
        if (applyInFlight.contains(intent.intentId)) {
            return;
        }
        long currentGeneration = ports.currentSessionGeneration(intent.playerUUID);
        boolean reauthorized =
                currentGeneration > 0L
                        && ports.playerOnline(intent.playerUUID)
                        && ports.hasSellPermission(intent.playerUUID)
                        && ports.verifySession(intent.playerUUID, currentGeneration)
                        && ports.moneyScheduleOk()
                        && ports.economyOk()
                        && ports.jarOk()
                        && ports.gateOpen()
                        && ports.restoreGate()
                                .blockReasonExcluding(ROUTE, "upgrade:" + intent.intentId)
                                .isEmpty();
        if (!reauthorized) {
            return; // Stay held; a later cycle retries when the player is back with a live session.
        }
        AxMinionPlatform.DbRow row;
        try {
            Optional<AxMinionPlatform.DbRow> found = ports.selectByLocationId(intent.locationId);
            if (found.isEmpty()) {
                return;
            }
            row = found.get();
        } catch (Exception ex) {
            return;
        }
        if (rowMismatch(intent, row) != null) {
            transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "held-auth resume probe mismatch");
            return;
        }
        intent.companionSessionGeneration = currentGeneration;
        if (!transition(intent, UpgradeIntent.State.COMMITTED, null)) {
            return;
        }
        submitApply(intent);
    }

    /**
     * STOP_UNRESOLVED recovery: an intent parked by the stop barrier may never have been charged,
     * so apply is allowed only after Core lookup proves COMMITTED for the same key. Proven-absent
     * charges return to PREPARED (pre-charge probe + reauthorization before any new send).
     */
    private void recoverStopUnresolved(UpgradeIntent intent) {
        if (applyInFlight.contains(intent.intentId)) {
            return;
        }
        // Crash-after-evidence completion first (no re-apply, no new charge).
        try {
            Optional<AxMinionPlatform.DbRow> found = ports.selectByLocationId(intent.locationId);
            if (found.isPresent()) {
                AxMinionPlatform.DbRow row = found.get();
                if (row.id() == intent.individualId
                        && row.level() == intent.toLevel
                        && evidenceExistsFor(intent, row)) {
                    if (transition(intent, UpgradeIntent.State.APPLIED_VERIFIED, null)) {
                        anchorConfirmed(intent, null);
                        releaseInFlight(intent);
                    }
                    return;
                }
            }
        } catch (Exception ex) {
            // Probe unavailable: fall through to the Core lookup decision below.
        }
        CompletableFuture<CurrencyService.ChargeLookupResult> future;
        try {
            future = ports.lookupSinkCharge(lookupRequest(intent));
        } catch (RuntimeException | LinkageError ex) {
            return; // Hold STOP_UNRESOLVED.
        }
        if (future == null) {
            return;
        }
        String intentId = intent.intentId;
        future.whenComplete(
                (result, error) ->
                        ports.runOnMain(
                                () -> {
                                    UpgradeIntent current = knownById.get(intentId);
                                    if (current == null
                                            || current.state != UpgradeIntent.State.STOP_UNRESOLVED
                                            || error != null
                                            || result == null) {
                                        return;
                                    }
                                    switch (result.status()) {
                                        case FOUND -> {
                                            boolean committed =
                                                    result.operationStatus()
                                                            .map(s -> s == OperationStatus.COMMITTED)
                                                            .orElse(false);
                                            if (committed) {
                                                current.operationIdOrNull =
                                                        result.operationId().map(Object::toString).orElse(null);
                                                if (transition(current, UpgradeIntent.State.COMMITTED, null)) {
                                                    submitApply(current);
                                                }
                                            }
                                            // FOUND but not COMMITTED: hold STOP_UNRESOLVED.
                                        }
                                        case NOT_FOUND -> {
                                            if (transition(
                                                    current,
                                                    UpgradeIntent.State.PREPARED,
                                                    "stop recovery: Core lookup proves no charge")) {
                                                beginCharge(current, true);
                                            }
                                        }
                                        case PAYLOAD_MISMATCH -> {
                                            if (transition(
                                                    current,
                                                    UpgradeIntent.State.QUARANTINED_CORRUPT,
                                                    "stop recovery lookup payload mismatch")) {
                                                anchorResolve(current, "quarantined");
                                            }
                                        }
                                        default -> {
                                            // UNSUPPORTED/ERROR: hold STOP_UNRESOLVED for later cycles.
                                        }
                                    }
                                }));
    }

    private void recoverPendingVerify(UpgradeIntent intent) {
        AxMinionPlatform.DbRow row;
        try {
            Optional<AxMinionPlatform.DbRow> found = ports.selectByLocationId(intent.locationId);
            if (found.isEmpty()) {
                transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "recovery probe row absent");
                return;
            }
            row = found.get();
        } catch (Exception ex) {
            return; // Hold; next cycle retries the probe.
        }
        boolean evidenceExists = evidenceExistsFor(intent, row);
        if (row.id() == intent.individualId && row.level() == intent.toLevel) {
            if (evidenceExists) {
                if (transition(intent, UpgradeIntent.State.APPLIED_VERIFIED, null)) {
                    anchorConfirmed(intent, null);
                    releaseInFlight(intent);
                }
            } else {
                transition(intent, UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT, "db at toLevel without apply evidence");
            }
            return;
        }
        if (row.id() == intent.individualId && row.level() == intent.fromLevel) {
            submitApply(intent);
            return;
        }
        transition(intent, UpgradeIntent.State.QUARANTINED_MISMATCH, "recovery probe mismatch");
    }

    /** Full-field evidence match: intentId, individualId, dbSha, reflected=true, taskSeq, readback levels. */
    private boolean evidenceExistsFor(UpgradeIntent intent, AxMinionPlatform.DbRow probedRow) {
        try {
            ChainedLedger.LoadResult loaded = ports.evidenceLedger().verify();
            if (!loaded.ok()) {
                return false;
            }
            for (ChainedLedger.Entry entry : loaded.entries()) {
                String json = entry.payloadJson();
                if (!intent.intentId.equals(JsonMini.extractString(json, "intentId"))) {
                    continue;
                }
                Long individualId = JsonMini.extractLong(json, "individualId");
                Long taskSeq = JsonMini.extractLong(json, "taskSeq");
                Long levelFrom = JsonMini.extractLong(json, "levelFrom");
                Long levelTo = JsonMini.extractLong(json, "levelTo");
                Boolean reflected = JsonMini.extractBool(json, "reflected");
                String dbSha = JsonMini.extractString(json, "dbSha");
                if (individualId != null
                        && individualId.longValue() == intent.individualId
                        && taskSeq != null
                        && taskSeq.longValue() > 0L
                        && levelFrom != null
                        && levelFrom.longValue() == intent.fromLevel
                        && levelTo != null
                        && levelTo.longValue() == intent.toLevel
                        && Boolean.TRUE.equals(reflected)
                        && probedRow.snapshotSha().equals(dbSha)) {
                    return true;
                }
            }
        } catch (RuntimeException ex) {
            return false;
        }
        return false;
    }

    // ---------------------------------------------------------------------------------------------
    // State helpers
    // ---------------------------------------------------------------------------------------------

    private boolean transition(UpgradeIntent intent, UpgradeIntent.State next, String error) {
        synchronized (stateLock) {
            // CAS: terminal states are never overwritten by a racing task/recovery pass.
            if (TERMINAL_NO_OVERWRITE.contains(intent.state) && intent.state != next) {
                ports.logger()
                        .warning(
                                "minion upgrade transition refused (terminal) intent="
                                        + intent.intentId
                                        + " current="
                                        + intent.state
                                        + " next="
                                        + next);
                return false;
            }
            if (intent.state == UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT
                    && next != UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT) {
                ports.logger().warning("minion upgrade transition refused (unverified receipt held) intent=" + intent.intentId);
                return false;
            }
            UpgradeIntent.State previousState = intent.state;
            String previousError = intent.lastErrorOrNull;
            intent.state = next;
            if (error != null) {
                intent.lastErrorOrNull = error;
            }
            try {
                store.save(intent);
            } catch (IOException ex) {
                ports.logger().warning("minion upgrade intent save failed intent=" + intent.intentId + " state=" + next);
                // Memory commits only after a successful durable save — except APPLIED_VERIFIED,
                // which falls back to APPLIED_PENDING_VERIFY for evidence-based recovery.
                if (next == UpgradeIntent.State.APPLIED_VERIFIED) {
                    intent.state = UpgradeIntent.State.APPLIED_PENDING_VERIFY;
                } else {
                    intent.state = previousState;
                    intent.lastErrorOrNull = previousError;
                }
                return false;
            }
            if (!next.active()) {
                releaseInFlight(intent);
            }
            return true;
        }
    }

    private void transitionInMemory(UpgradeIntent intent, UpgradeIntent.State next) {
        intent.state = next;
    }

    private void releaseInFlight(UpgradeIntent intent) {
        boolean stillActive = false;
        for (UpgradeIntent other : knownById.values()) {
            if (other.individualId == intent.individualId && other.state.active()) {
                stillActive = true;
                break;
            }
        }
        if (!stillActive) {
            inFlightIndividuals.remove(intent.individualId);
        }
    }

    private void anchorResolve(UpgradeIntent intent, String outcome) {
        String digest = immutableDigest(intent);
        String detail =
                "outcome=" + outcome + ";coreOp=" + intent.operationIdOrNull + ";restoreGen=" + restoreGenerationId;
        ports.restoreGate()
                .anchorConfirmed("upgrade:" + intent.intentId, ROUTE, digest, null, 0L, null, detail);
    }

    private void anchorConfirmed(UpgradeIntent intent, ChainedLedger.Entry evidence) {
        String digest = immutableDigest(intent);
        String store = "upgrade-evidence";
        long seq = evidence == null ? ports.evidenceLedger().headSeq() : evidence.seq();
        String hash = evidence == null ? ports.evidenceLedger().headHash() : evidence.thisHash();
        String detail =
                "coreOp=" + intent.operationIdOrNull + ";evidenceSeq=" + seq + ";restoreGen=" + restoreGenerationId;
        ports.restoreGate()
                .anchorConfirmed("upgrade:" + intent.intentId, ROUTE, digest, store, seq, hash, detail);
    }

}
