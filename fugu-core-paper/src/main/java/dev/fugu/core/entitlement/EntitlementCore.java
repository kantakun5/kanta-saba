package dev.fugu.core.entitlement;

import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupRequest;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupResult;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.entitlement.RewardKeyLookupRequest;
import dev.fugu.api.entitlement.RestoreLedgerBaselineRequest;
import dev.fugu.api.entitlement.RestoreLedgerBaselineResult;
import dev.fugu.api.entitlement.RewardKeyLookupResult;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.migration.MigrationRunner;
import dev.fugu.core.operation.DeliveryProofComposer;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class EntitlementCore implements EntitlementService {
    /** Permanent B-302 milestone reward key prefix: {@code <prefix><ownerUUID>-<stage 1..10>}. */
    static final String MINION_REWARD_KEY_PREFIX = "minion-milestone-v1-";

    private static final long DELIVERY_COMPOSE_TIMEOUT_SECONDS = 10L;

    private final SingleWriterSqliteEngine engine;
    private final ControlPlane controlPlane;
    private volatile ClaimProofJournalReader claimProofJournalReader;

    public EntitlementCore(SingleWriterSqliteEngine engine, ControlPlane controlPlane) {
        this.engine = engine;
        this.controlPlane = controlPlane;
    }

    /**
     * Wires the claim-proof journal reader used by {@link #lookupDelivery} axis-2 composition
     * (mirrors the {@code OperationCoordinator} injection; production wiring is performed by
     * {@code FuguCorePlugin} alongside {@code FuguCore.setClaimProofJournalReader}).
     */
    public void setClaimProofJournalReader(ClaimProofJournalReader reader) {
        this.claimProofJournalReader = reader;
    }

    public ClaimProofJournalReader claimProofJournalReader() {
        return claimProofJournalReader;
    }

    public EntitlementId createAvailable(
            OperationId operationId, PlayerId playerId, String type, String payloadJson) throws SQLException {
        EntitlementId id = new EntitlementId(UUID.randomUUID().toString());
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO entitlements(
                                  entitlement_id, operation_id, player_id, entitlement_type, payload_json, status, created_at_utc)
                                VALUES (?, ?, ?, ?, ?, ?, ?)
                                """)) {
            ps.setString(1, id.value());
            ps.setString(2, operationId.value());
            ps.setString(3, playerId.value());
            ps.setString(4, type);
            ps.setString(5, payloadJson);
            ps.setString(6, EntitlementStatus.AVAILABLE.name());
            ps.setString(7, Instant.now().toString());
            ps.executeUpdate();
        }
        return id;
    }

    @Override
    public MailboxResult listMailbox(MailboxRequest request) {
        return engine.submitAndJoin(() -> {
            controlPlane.fenceStaleOrThrow(request.controlContext());
            List<MailboxEntry> entries = new ArrayList<>();
            try (PreparedStatement ps =
                    engine.connection()
                            .prepareStatement(
                                    """
                                    SELECT entitlement_id, status, entitlement_type, payload_json
                                    FROM entitlements
                                    WHERE player_id = ? AND status = ?
                                    ORDER BY created_at_utc
                                    """)) {
                ps.setString(1, request.playerId().value());
                ps.setString(2, EntitlementStatus.AVAILABLE.name());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        entries.add(
                                new MailboxEntry(
                                        new EntitlementId(rs.getString(1)),
                                        EntitlementStatus.parseExact(
                                                EntitlementStatus.NAMESPACE, 1, rs.getString(2)),
                                        rs.getString(3),
                                        rs.getString(4)));
                    }
                }
            }
            return MailboxResult.ok(entries);
        });
    }

    public void markFulfilled(EntitlementId entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                "UPDATE entitlements SET status = ? WHERE entitlement_id = ? AND status = ?")) {
            ps.setString(1, EntitlementStatus.FULFILLED.name());
            ps.setString(2, entitlementId.value());
            ps.setString(3, EntitlementStatus.AVAILABLE.name());
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("entitlement not AVAILABLE: " + entitlementId);
            }
        }
    }

    public EntitlementStatus readStatus(EntitlementId entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement("SELECT status FROM entitlements WHERE entitlement_id = ?")) {
            ps.setString(1, entitlementId.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("entitlement not found");
                }
                return EntitlementStatus.parseExact(EntitlementStatus.NAMESPACE, 1, rs.getString(1));
            }
        }
    }

    /** Full entitlement row as loaded inside the current writer TX (B-238 axis-1 / claim checks). */
    public record LoadedEntitlement(
            String entitlementId,
            String operationId,
            String playerId,
            String entitlementType,
            String payloadJson,
            EntitlementStatus status) {}

    public Optional<LoadedEntitlement> loadById(String entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT entitlement_id, operation_id, player_id, entitlement_type, payload_json, status
                                FROM entitlements WHERE entitlement_id = ?
                                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new LoadedEntitlement(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        EntitlementStatus.parseExact(EntitlementStatus.NAMESPACE, 1, rs.getString(6))));
            }
        }
    }

    public List<LoadedEntitlement> listByOperationId(String operationId) throws SQLException {
        List<LoadedEntitlement> out = new ArrayList<>();
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT entitlement_id, operation_id, player_id, entitlement_type, payload_json, status
                                FROM entitlements WHERE operation_id = ?
                                ORDER BY created_at_utc, entitlement_id
                                """)) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new LoadedEntitlement(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3),
                            rs.getString(4),
                            rs.getString(5),
                            EntitlementStatus.parseExact(EntitlementStatus.NAMESPACE, 1, rs.getString(6))));
                }
            }
        }
        return out;
    }

    public PlayerId readPlayer(EntitlementId entitlementId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement("SELECT player_id FROM entitlements WHERE entitlement_id = ?")) {
            ps.setString(1, entitlementId.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("entitlement not found");
                }
                return new PlayerId(rs.getString(1));
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // B-302: minion_reward read-only lookups (lookupRewardByKey / lookupDelivery)
    // -------------------------------------------------------------------------------------------------

    @Override
    public RewardKeyLookupResult lookupRewardByKey(RewardKeyLookupRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            return engine.submitAndJoin(() -> rewardKeySnapshotLocked(request));
        } catch (ControlPlane.StaleEpochException ex) {
            return RewardKeyLookupResult.lookupUnavailable(FuguErrorCode.STALE_CONTROL_EPOCH, "stale control epoch");
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return RewardKeyLookupResult.lookupUnavailable(FuguErrorCode.QUEUE_FULL, "core queue full");
        } catch (RuntimeException ex) {
            if (hasCause(ex, SQLException.class)) {
                return RewardKeyLookupResult.lookupUnavailable(FuguErrorCode.INTERNAL, "core lookup unavailable");
            }
            if (hasCause(ex, SingleWriterSqliteEngine.QueueFullException.class)) {
                return RewardKeyLookupResult.lookupUnavailable(FuguErrorCode.QUEUE_FULL, "core queue full");
            }
            if (hasCause(ex, ControlPlane.StaleEpochException.class)) {
                return RewardKeyLookupResult.lookupUnavailable(FuguErrorCode.STALE_CONTROL_EPOCH, "stale control epoch");
            }
            // Any other runtime failure (e.g. parseExact on a corrupt stored status) fails
            // closed as lookup-unavailable instead of propagating (B-302 patrol A P2-3).
            return RewardKeyLookupResult.lookupUnavailable(FuguErrorCode.INTERNAL, "core lookup unavailable");
        }
    }

    private RewardKeyLookupResult rewardKeySnapshotLocked(RewardKeyLookupRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        String key = request.idempotencyKey().value();
        String owner = request.ownerPlayerId().value();
        Optional<String> embedded = embeddedRewardOwner(key);
        if (embedded.isEmpty()) {
            return RewardKeyLookupResult.contradictory("idempotency key does not embed a valid owner/stage");
        }
        if (!embedded.get().equals(owner)) {
            return RewardKeyLookupResult.contradictory("idempotency key owner does not match request owner");
        }
        OperationRowData op = loadOperationByKey(key);
        if (op == null) {
            return RewardKeyLookupResult.absent("no operation for idempotency key");
        }
        List<LoadedEntitlement> ents = listByOperationId(op.operationId());
        if (ents.size() != 1) {
            return RewardKeyLookupResult.contradictory("expected exactly one entitlement for operation");
        }
        LoadedEntitlement ent = ents.get(0);
        if (!owner.equals(ent.playerId())) {
            return RewardKeyLookupResult.contradictory("entitlement player does not match request owner");
        }
        String contradiction = rewardAxis1Contradiction(owner, op, ent);
        if (contradiction != null) {
            return RewardKeyLookupResult.contradictory(contradiction);
        }
        return RewardKeyLookupResult.found(
                op.operationId(), ent.entitlementId(), ent.entitlementType(), ent.payloadJson(), ent.status());
    }

    @Override
    public EntitlementDeliveryLookupResult lookupDelivery(EntitlementDeliveryLookupRequest request) {
        Objects.requireNonNull(request, "request");
        DeliverySnapshot snapshot;
        try {
            snapshot = engine.submitAndJoin(() -> deliverySnapshotLocked(request));
        } catch (ControlPlane.StaleEpochException ex) {
            return new EntitlementDeliveryLookupResult(
                    OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                    FuguErrorCode.STALE_CONTROL_EPOCH,
                    null, null, null, null, null, null, null,
                    "stale control epoch");
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return new EntitlementDeliveryLookupResult(
                    OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                    FuguErrorCode.QUEUE_FULL,
                    null, null, null, null, null, null, null,
                    "core queue full");
        } catch (RuntimeException ex) {
            if (hasCause(ex, SQLException.class)) {
                return EntitlementDeliveryLookupResult.lookupUnavailable("core lookup unavailable");
            }
            if (hasCause(ex, SingleWriterSqliteEngine.QueueFullException.class)) {
                return new EntitlementDeliveryLookupResult(
                        OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                        OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                        FuguErrorCode.QUEUE_FULL,
                        null, null, null, null, null, null, null,
                        "core queue full");
            }
            if (hasCause(ex, ControlPlane.StaleEpochException.class)) {
                return new EntitlementDeliveryLookupResult(
                        OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                        OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                        FuguErrorCode.STALE_CONTROL_EPOCH,
                        null, null, null, null, null, null, null,
                        "stale control epoch");
            }
            // Any other runtime failure (e.g. parseExact on a corrupt stored status) fails
            // closed as lookup-unavailable instead of propagating (B-302 patrol A P2-3).
            return EntitlementDeliveryLookupResult.lookupUnavailable("core lookup unavailable");
        }
        if (snapshot.ledgerStatus() != OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED) {
            return new EntitlementDeliveryLookupResult(
                    snapshot.ledgerStatus(),
                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                    snapshot.errorCode(),
                    snapshot.entitlement() == null ? null : snapshot.entitlement().status(),
                    null,
                    // Owner-mismatch snapshots carry no loaded operation, so nothing leaks there;
                    // verified-owner contradictions still identify the operation for quarantine.
                    snapshot.operation() == null ? null : snapshot.operation().operationId(),
                    null,
                    null,
                    null,
                    null,
                    snapshot.detailOrNull());
        }
        LoadedEntitlement ent = snapshot.entitlement();
        DeliveryProofComposer.Outcome outcome;
        try {
            outcome = DeliveryProofComposer.compose(
                            request.ownerPlayerId().value(),
                            snapshot.payloadSha256(),
                            snapshot.operation().operationId(),
                            ent.entitlementId(),
                            ent.status(),
                            snapshot.attempts(),
                            snapshot.intents(),
                            snapshot.operationsCount(),
                            request.controlContext().deploymentId().value(),
                            claimProofJournalReader)
                    .get(DELIVERY_COMPOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new EntitlementDeliveryLookupResult(
                    OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED,
                    OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                    FuguErrorCode.INTERNAL,
                    ent.status(),
                    null,
                    snapshot.operation().operationId(),
                    snapshot.payloadSha256(),
                    null,
                    null,
                    null,
                    "delivery proof composition unavailable");
        }
        ClaimProofJournalReader.ClaimProofRecord record = outcome.journalRecordOrNull();
        EntitlementDeliveryLookupResult.ProofStage proofStage = null;
        if (record != null) {
            if (record.isPruned()) {
                proofStage = EntitlementDeliveryLookupResult.ProofStage.PRUNED;
            } else if ("CORE_CONFIRMED".equals(record.stage())) {
                proofStage = EntitlementDeliveryLookupResult.ProofStage.CORE_CONFIRMED;
            }
        }
        FuguErrorCode errorCode =
                outcome.status() == OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE
                        ? FuguErrorCode.INTERNAL
                        : FuguErrorCode.OK;
        return new EntitlementDeliveryLookupResult(
                OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED,
                outcome.status(),
                errorCode,
                ent.status(),
                outcome.claimAttemptIdOrNull(),
                snapshot.operation().operationId(),
                snapshot.payloadSha256(),
                record == null ? null : record.savedDatSha256(),
                record == null ? null : record.saveGeneration(),
                proofStage,
                outcome.detailOrNull());
    }

    /**
     * B-302 patrol A: verified restore-ledger baseline read inside the writer TX (the injected
     * reader answers from its startup-verified cached snapshot, never disk, on this path).
     * Unwired reader, failed verification, stale epoch, and any runtime failure all fail closed
     * as {@code ok == false} without propagating exceptions.
     */
    @Override
    public RestoreLedgerBaselineResult restoreLedgerBaseline(RestoreLedgerBaselineRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            return engine.submitAndJoin(() -> {
                controlPlane.fenceStaleOrThrow(request.controlContext());
                ClaimProofJournalReader reader = claimProofJournalReader;
                if (reader == null) {
                    return RestoreLedgerBaselineResult.error(
                            FuguErrorCode.INTERNAL, "claim-proof journal reader is not wired");
                }
                long opsCount;
                try (ResultSet rs = engine.connection().createStatement()
                        .executeQuery("SELECT COUNT(*) FROM operations")) {
                    rs.next();
                    opsCount = rs.getLong(1);
                }
                ClaimProofJournalReader.RestoreLedgerVerification verification;
                try {
                    verification = reader.verifyRestoreLedgerForClaim(
                            request.controlContext().deploymentId().value(),
                            MigrationRunner.MAX_SCHEMA_VERSION,
                            opsCount);
                } catch (RuntimeException ex) {
                    return RestoreLedgerBaselineResult.error(FuguErrorCode.INTERNAL, "restore verification failed");
                }
                if (verification == null || !verification.ok()) {
                    return RestoreLedgerBaselineResult.error(
                            FuguErrorCode.INTERNAL, "restore ledger verification failed closed");
                }
                return RestoreLedgerBaselineResult.ok(
                        verification.restoreLedgerGeneration(),
                        verification.minCoreOperationsCount(),
                        verification.restoreCheckpointIdOrNull());
            });
        } catch (ControlPlane.StaleEpochException ex) {
            return RestoreLedgerBaselineResult.error(FuguErrorCode.STALE_CONTROL_EPOCH, "stale control epoch");
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return RestoreLedgerBaselineResult.error(FuguErrorCode.QUEUE_FULL, "core queue full");
        } catch (RuntimeException ex) {
            if (hasCause(ex, ControlPlane.StaleEpochException.class)) {
                return RestoreLedgerBaselineResult.error(FuguErrorCode.STALE_CONTROL_EPOCH, "stale control epoch");
            }
            if (hasCause(ex, SingleWriterSqliteEngine.QueueFullException.class)) {
                return RestoreLedgerBaselineResult.error(FuguErrorCode.QUEUE_FULL, "core queue full");
            }
            return RestoreLedgerBaselineResult.error(FuguErrorCode.INTERNAL, "restore baseline unavailable");
        }
    }

    private DeliverySnapshot deliverySnapshotLocked(EntitlementDeliveryLookupRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        String owner = request.ownerPlayerId().value();
        Optional<LoadedEntitlement> loaded = loadById(request.entitlementId().value());
        if (loaded.isEmpty()) {
            return DeliverySnapshot.absent(owner);
        }
        LoadedEntitlement ent = loaded.get();
        if (!owner.equals(ent.playerId())) {
            // Do not expose the entitlement row (including its status) to a non-owner caller.
            return new DeliverySnapshot(
                    OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.PERMISSION_DENIED,
                    "entitlement owner does not match request owner",
                    null, null, null, List.of(), List.of(), 0L);
        }
        OperationRowData op = loadOperationById(ent.operationId());
        if (op == null) {
            return new DeliverySnapshot(
                    OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT,
                    "entitlement operation row is missing",
                    ent, null, null, List.of(), List.of(), 0L);
        }
        String contradiction = rewardAxis1Contradiction(owner, op, ent);
        if (contradiction != null) {
            return new DeliverySnapshot(
                    OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT,
                    contradiction,
                    ent, op, null, List.of(), List.of(), 0L);
        }
        String payloadSha = Sha256.hexOfUtf8(ent.payloadJson());
        List<DeliveryProofComposer.AttemptSnapshot> attempts = loadAttempts(ent.entitlementId());
        List<DeliveryProofComposer.IntentSnapshot> intents = new ArrayList<>();
        for (DeliveryProofComposer.AttemptSnapshot attempt : attempts) {
            DeliveryProofComposer.IntentSnapshot intent = loadIntent(attempt.claimAttemptId());
            if (intent != null) {
                intents.add(intent);
            }
        }
        long opsCount;
        try (ResultSet rs = engine.connection().createStatement().executeQuery("SELECT COUNT(*) FROM operations")) {
            rs.next();
            opsCount = rs.getLong(1);
        }
        return new DeliverySnapshot(
                OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED,
                FuguErrorCode.OK,
                null,
                ent, op, payloadSha, attempts, intents, opsCount);
    }

    /**
     * Reward axis-1 checks shared by both lookups (B-302 R5-B3): COMMITTED, zero legs
     * (source amount 0), owner/type binding, exactly one entitlement, payload-hash match.
     * Returns a contradiction detail, or {@code null} when the stored facts verify.
     */
    private String rewardAxis1Contradiction(String owner, OperationRowData op, LoadedEntitlement ent)
            throws SQLException {
        if (!owner.equals(op.playerId())) {
            return "operation player does not match request owner";
        }
        if (!"COMMITTED".equals(op.status())) {
            return "operation is not COMMITTED";
        }
        if (!MINION_REWARD_ENTITLEMENT_TYPE.equals(ent.entitlementType())) {
            return "entitlement type is not minion_reward";
        }
        List<LoadedEntitlement> ents = listByOperationId(op.operationId());
        if (ents.size() != 1 || !ents.get(0).entitlementId().equals(ent.entitlementId())) {
            return "expected exactly one entitlement for operation";
        }
        if (countPostings(op.operationId()) != 0) {
            return "minion_reward operation must have zero legs";
        }
        if (!rewardPayloadHashMatches(op.idempotencyKey(), owner, op.payloadHash(), ent.payloadJson())) {
            return "payload hash does not match stored reward facts";
        }
        return null;
    }

    /**
     * Recomputes the legacy {@code executeReward} hash for amount 0 over every registered
     * currency (the operations table stores no currency column) and compares it to the stored
     * payload hash. Legitimate {@code minion_reward} issuances use the configured Core currency,
     * which is registered in {@code currencies}. An issuance whose hash was computed with an
     * unregistered currency string therefore fails closed as contradictory (patrol A P3 note).
     */
    private boolean rewardPayloadHashMatches(String idempotencyKey, String playerId, String payloadHash, String payloadJson)
            throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement("SELECT currency_id FROM currencies");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String currencyId = rs.getString(1);
                String computed = CanonicalJson.encodeAndHashHex(Map.of(
                        "amount_minor", 0L,
                        "currency_id", currencyId,
                        "entitlement_payload", payloadJson,
                        "entitlement_type", MINION_REWARD_ENTITLEMENT_TYPE,
                        "idempotency_key", idempotencyKey,
                        "player_id", playerId));
                if (computed.equals(payloadHash)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Parses the owner UUID embedded in a permanent milestone reward key, validating the stage.
     * Shared with the guarded-reward TX check in {@code OperationCoordinator}.
     */
    public static Optional<String> embeddedRewardOwner(String idempotencyKey) {
        if (idempotencyKey == null || !idempotencyKey.startsWith(MINION_REWARD_KEY_PREFIX)) {
            return Optional.empty();
        }
        String rest = idempotencyKey.substring(MINION_REWARD_KEY_PREFIX.length());
        int lastDash = rest.lastIndexOf('-');
        if (lastDash <= 0 || lastDash == rest.length() - 1) {
            return Optional.empty();
        }
        String uuidPart = rest.substring(0, lastDash);
        String stagePart = rest.substring(lastDash + 1);
        if (stagePart.isEmpty() || stagePart.length() > 2 || !stagePart.chars().allMatch(Character::isDigit)) {
            return Optional.empty();
        }
        if (stagePart.length() == 2 && stagePart.charAt(0) == '0') {
            return Optional.empty();
        }
        int stage;
        try {
            stage = Integer.parseInt(stagePart);
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        if (stage < 1 || stage > 10) {
            return Optional.empty();
        }
        try {
            return UUID.fromString(uuidPart).toString().equals(uuidPart)
                    ? Optional.of(uuidPart)
                    : Optional.empty();
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private OperationRowData loadOperationByKey(String idempotencyKey) throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT operation_id, status, payload_hash, player_id, idempotency_key
                FROM operations WHERE idempotency_key = ?
                """)) {
            ps.setString(1, idempotencyKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new OperationRowData(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5));
            }
        }
    }

    private OperationRowData loadOperationById(String operationId) throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT operation_id, status, payload_hash, player_id, idempotency_key
                FROM operations WHERE operation_id = ?
                """)) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new OperationRowData(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5));
            }
        }
    }

    private int countPostings(String operationId) throws SQLException {
        try (PreparedStatement ps = engine.connection()
                .prepareStatement("SELECT COUNT(*) FROM postings WHERE operation_id = ?")) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private List<DeliveryProofComposer.AttemptSnapshot> loadAttempts(String entitlementId) throws SQLException {
        List<DeliveryProofComposer.AttemptSnapshot> out = new ArrayList<>();
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT claim_attempt_id, entitlement_id, player_id, status FROM claim_attempts
                WHERE entitlement_id = ? ORDER BY created_at_utc
                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new DeliveryProofComposer.AttemptSnapshot(
                            rs.getString(1), rs.getString(2), rs.getString(3), ClaimStatus.parseExact(rs.getString(4))));
                }
            }
        }
        return out;
    }

    private DeliveryProofComposer.IntentSnapshot loadIntent(String claimAttemptId) throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT claim_attempt_id, expected_save_gen, restore_checkpoint_id,
                       dataset_fingerprint_sha256, payload_sha256
                FROM claim_attempt_intents WHERE claim_attempt_id = ?
                """)) {
            ps.setString(1, claimAttemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new DeliveryProofComposer.IntentSnapshot(
                        rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5));
            }
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable cause = error;
        while (cause != null) {
            if (type.isInstance(cause)) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private record OperationRowData(
            String operationId, String status, String payloadHash, String playerId, String idempotencyKey) {}

    private record DeliverySnapshot(
            OperationInspectionResult.OperationLedgerStatus ledgerStatus,
            FuguErrorCode errorCode,
            String detailOrNull,
            LoadedEntitlement entitlement,
            OperationRowData operation,
            String payloadSha256,
            List<DeliveryProofComposer.AttemptSnapshot> attempts,
            List<DeliveryProofComposer.IntentSnapshot> intents,
            long operationsCount) {

        static DeliverySnapshot absent(String owner) {
            return new DeliverySnapshot(
                    OperationInspectionResult.OperationLedgerStatus.ABSENT_STILL_POSSIBLE,
                    FuguErrorCode.NOT_FOUND,
                    "entitlement not found",
                    null, null, null, List.of(), List.of(), 0L);
        }
    }
}
