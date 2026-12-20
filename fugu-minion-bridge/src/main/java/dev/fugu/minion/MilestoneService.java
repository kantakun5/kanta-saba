package dev.fugu.minion;

import dev.fugu.api.entitlement.EntitlementDeliveryLookupResult;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupRequest;
import dev.fugu.api.entitlement.RewardKeyLookupRequest;
import dev.fugu.api.entitlement.RewardKeyLookupResult;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.logging.Logger;

/**
 * Milestone reward issuance/confirmation (B-302 R4-B/R5-B/R7-B): the permanent Core key
 * {@code minion-milestone-v1-<owner>-<stage>} is the authority. Local claim files are cache/pending
 * records only — state is rebuilt from {@code lookupRewardByKey} FOUND facts plus
 * {@code lookupDelivery} {@code FULFILLED_PROVEN} proofs, so a rolled-back local file can never
 * re-issue an already-issued stage. Consumption is confirmed only on {@code FULFILLED_PROVEN} with
 * matching operation/entitlement/payload-sha fields.
 *
 * <p>Issuance uses {@code executeRewardGuarded} with expected restore-ledger values from the L0
 * baseline read API; when the baseline is unavailable the claim stays INTENT (never plain-issued).
 */
final class MilestoneService {

    private static final String ROUTE_ISSUE = RestoreCoordinator.ROUTE_MILESTONE_ISSUE;
    private static final String ROUTE_DELIVER = RestoreCoordinator.ROUTE_MILESTONE_DELIVER;

    /** Core restore-ledger baseline expected values for guarded issuance (L0 read API). */
    record Baseline(
            boolean ok,
            long restoreLedgerGeneration,
            long minCoreOperationsCount,
            String checkpointIdOrNull) {}

    record GeneratedItem(byte[] serializedBytes, String pdcType, Integer pdcLevel, Long pdcStatistics, Long pdcCharge) {}

    record PdcInfo(String type, Integer level, Long statistics, Long charge) {}

    record Summary(
            boolean achievementKnown,
            int achievement,
            int deliveredCount,
            int awaitingCount,
            int quarantinedCount,
            int nextStageOrMinusOne) {}

    interface Ports {
        Logger logger();

        Executor executor();

        boolean featureEnabled();

        boolean playerOnline(UUID owner);

        boolean hasSellPermission(UUID owner);

        boolean companionVerified(UUID owner);

        Optional<LifeSkillService.LifeProfileSnapshot> profile(UUID owner);

        ControlContext controlContext();

        String currencyId();

        RewardKeyLookupResult lookupRewardByKey(RewardKeyLookupRequest request);

        OperationService.OperationResult executeRewardGuarded(
                OperationService.GuardedRewardRequest request);

        /** Empty/!ok means guarded issuance is unavailable: hold INTENT, never issue. */
        Optional<Baseline> restoreLedgerBaseline();

        EntitlementDeliveryLookupResult lookupDelivery(EntitlementDeliveryLookupRequest request);

        Optional<GeneratedItem> generateItem(String typeId);

        RestoreCoordinator.Gate restoreGate();
    }

    private final Ports ports;
    private final MilestoneStore store;
    private final String restoreGenerationId;
    private final Map<String, MilestoneClaim> byRewardKey = new ConcurrentHashMap<>();
    private final Set<UUID> inFlightOwners = ConcurrentHashMap.newKeySet();
    private volatile boolean storeCorrupt;

    MilestoneService(Ports ports, MilestoneStore store, String restoreGenerationId) {
        this.ports = ports;
        this.store = store;
        this.restoreGenerationId = restoreGenerationId;
    }

    synchronized void loadAll() {
        MilestoneStore.LoadAll loaded = store.loadAll();
        byRewardKey.clear();
        storeCorrupt = !loaded.corruptFiles().isEmpty();
        for (String corrupt : loaded.corruptFiles()) {
            ports.logger().warning("milestone claim file corrupt (held): " + corrupt);
        }
        for (MilestoneClaim claim : loaded.claims()) {
            byRewardKey.put(claim.rewardKey, claim);
        }
    }

    boolean storeCorrupt() {
        return storeCorrupt;
    }

    // ---------------------------------------------------------------------------------------------
    // Summary / refresh (Core is the authority)
    // ---------------------------------------------------------------------------------------------

    Summary summary(UUID owner) {
        OptionalInt achievement = achievement(owner);
        int delivered = 0;
        int awaiting = 0;
        int quarantined = 0;
        for (MilestoneClaim claim : claimsOf(owner)) {
            switch (claim.state) {
                case DELIVERED_CONFIRMED -> delivered++;
                case ISSUED, INTENT -> awaiting++;
                case QUARANTINED -> quarantined++;
                default -> {}
            }
        }
        int next = -1;
        if (achievement.isPresent()) {
            for (int stage = 1; stage <= achievement.getAsInt(); stage++) {
                MilestoneClaim claim = byRewardKey.get(MilestoneSupport.rewardKey(owner, stage));
                if (claim == null || claim.state == MilestoneClaim.State.INTENT) {
                    next = stage;
                    break;
                }
            }
        }
        return new Summary(
                achievement.isPresent(),
                achievement.orElse(0),
                delivered,
                awaiting,
                quarantined,
                next);
    }

    OptionalInt achievement(UUID owner) {
        Optional<LifeSkillService.LifeProfileSnapshot> profile = ports.profile(owner);
        if (profile.isEmpty()) {
            return OptionalInt.empty();
        }
        return MilestoneSupport.achievementFromProfile(profile.get(), owner);
    }

    private List<MilestoneClaim> claimsOf(UUID owner) {
        ArrayList<MilestoneClaim> out = new ArrayList<>();
        for (MilestoneClaim claim : byRewardKey.values()) {
            if (claim.owner.equals(owner)) {
                out.add(claim);
            }
        }
        out.sort(Comparator.comparingInt(c -> c.stage));
        return out;
    }

    /** Rebuilds local state for one owner from Core. Returns false when any lookup is unavailable. */
    boolean refreshFromCore(UUID owner) {
        ControlContext context = ports.controlContext();
        if (context == null) {
            return false;
        }
        boolean complete = true;
        for (int stage = 1; stage <= 10; stage++) {
            String key = MilestoneSupport.rewardKey(owner, stage);
            RewardKeyLookupResult lookup;
            try {
                lookup =
                        ports.lookupRewardByKey(
                                new RewardKeyLookupRequest(
                                        new PlayerId(owner.toString()), new IdempotencyKey(key), context));
            } catch (RuntimeException | LinkageError ex) {
                complete = false;
                continue;
            }
            if (lookup == null) {
                complete = false;
                continue;
            }
            switch (lookup.status()) {
                case ABSENT -> {
                    // No Core record: keep any local INTENT (not yet sent), drop nothing else.
                }
                case FOUND -> complete &= adoptFound(owner, stage, key, lookup, context);
                case CONTRADICTORY -> {
                    quarantineStage(owner, stage, key, "core lookup contradictory");
                }
                case LOOKUP_UNAVAILABLE -> complete = false;
            }
        }
        return complete;
    }

    private boolean adoptFound(
            UUID owner, int stage, String key, RewardKeyLookupResult lookup, ControlContext context) {
        MilestoneClaim claim = byRewardKey.get(key);
        if (claim == null) {
            claim = new MilestoneClaim(UUID.randomUUID().toString(), owner, stage, System.currentTimeMillis());
            claim.header = ChainedRecordFile.genesis(restoreGenerationId);
        }
        claim.entitlementIdOrNull = lookup.entitlementIdOrNull();
        claim.operationIdOrNull = lookup.operationIdOrNull();
        String storedPayload = lookup.payloadJsonOrNull();
        String storedType = MilestoneSupport.payloadField(storedPayload, "minion_type");
        String storedSha = MilestoneSupport.payloadField(storedPayload, "item_sha256");
        if (storedPayload == null
                || !MilestoneSupport.PAYLOAD_ID.equals(MilestoneSupport.payloadField(storedPayload, "id"))
                || !MilestoneSupport.isAllowedId(storedType)
                || storedSha == null
                || !storedSha.matches("[0-9a-f]{64}")) {
            claim.state = MilestoneClaim.State.QUARANTINED;
            claim.lastErrorOrNull = "stored payload invalid";
            saveQuietly(claim);
            byRewardKey.put(key, claim);
            return true;
        }
        // Quarantined claims never auto-return to ISSUED (quarantine is manual-resolution only).
        if (claim.state == MilestoneClaim.State.QUARANTINED) {
            claim.entitlementIdOrNull = lookup.entitlementIdOrNull();
            claim.operationIdOrNull = lookup.operationIdOrNull();
            byRewardKey.put(key, claim);
            saveQuietly(claim);
            return true;
        }
        // At most one non-terminal claim per player after rebuild: never adopt a second ISSUED.
        if (claim.state != MilestoneClaim.State.DELIVERED_CONFIRMED) {
            for (MilestoneClaim other : claimsOf(owner)) {
                if (!other.rewardKey.equals(key) && other.state.nonTerminal()) {
                    ports.logger()
                            .warning(
                                    "milestone rebuild: skipping adoption of stage "
                                            + stage
                                            + " (another non-terminal claim exists for owner)");
                    return true;
                }
            }
        }
        claim.payloadJson = storedPayload;
        claim.typeId = storedType;
        claim.itemSha256 = storedSha;
        claim.displayName = MilestoneSupport.displayForId(storedType).orElse(null);
        if (claim.state != MilestoneClaim.State.DELIVERED_CONFIRMED) {
            claim.state = MilestoneClaim.State.ISSUED;
        }
        byRewardKey.put(key, claim);
        saveQuietly(claim);
        // Delivery proof decides consumption.
        if (claim.entitlementIdOrNull != null
                && claim.state == MilestoneClaim.State.ISSUED) {
            applyDeliveryLookup(claim, context, true);
        }
        return true;
    }

    private void quarantineStage(UUID owner, int stage, String key, String reason) {
        MilestoneClaim claim = byRewardKey.get(key);
        if (claim == null) {
            claim = new MilestoneClaim(UUID.randomUUID().toString(), owner, stage, System.currentTimeMillis());
            claim.header = ChainedRecordFile.genesis(restoreGenerationId);
        }
        claim.state = MilestoneClaim.State.QUARANTINED;
        claim.lastErrorOrNull = reason;
        byRewardKey.put(key, claim);
        saveQuietly(claim);
    }

    // ---------------------------------------------------------------------------------------------
    // Issue (async; blocking Core calls run on the injected executor, never the main thread)
    // ---------------------------------------------------------------------------------------------

    CompletableFuture<String> issue(UUID owner, String displayName) {
        if (!ports.featureEnabled()) {
            return CompletableFuture.completedFuture("マイルストーン報酬は現在無効です");
        }
        Optional<String> typeIdOpt = MilestoneSupport.idForDisplay(displayName);
        if (typeIdOpt.isEmpty() || !ports.playerOnline(owner) || !ports.hasSellPermission(owner) || !ports.companionVerified(owner)) {
            return CompletableFuture.completedFuture("受取条件を満たしていません（Companion・権限・種類を確認してください）");
        }
        if (!inFlightOwners.add(owner)) {
            return CompletableFuture.completedFuture("処理中です。少し待ってください");
        }
        return CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return issueBlocking(owner, displayName, typeIdOpt.get());
                            } finally {
                                inFlightOwners.remove(owner);
                            }
                        },
                        ports.executor());
    }

    private String issueBlocking(UUID owner, String displayName, String typeId) {
        if (storeCorrupt) {
            return "記録が不正なため停止しています（要確認）";
        }
        Optional<String> blocked = ports.restoreGate().blockReason(ROUTE_ISSUE);
        if (blocked.isPresent()) {
            return blocked.get();
        }
        OptionalInt achievement = achievement(owner);
        if (achievement.isEmpty()) {
            return "生活職レベルが未確認のため停止しています";
        }
        if (!refreshFromCore(owner)) {
            return "Core照会が完了しないため停止しています";
        }
        // Resume an existing non-terminal INTENT for this owner first (fixed type/payload/key).
        for (MilestoneClaim claim : claimsOf(owner)) {
            if (claim.state == MilestoneClaim.State.QUARANTINED) {
                return "保留中の記録があるため停止しています（要確認）";
            }
        }
        for (MilestoneClaim claim : claimsOf(owner)) {
            if (claim.state == MilestoneClaim.State.ISSUED) {
                return "郵便に届いています。`/menu` の郵便から受け取ってください";
            }
            if (claim.state == MilestoneClaim.State.INTENT) {
                return resumeIntent(claim);
            }
        }
        // Operator-initiated resolution: a FAILED_DEFINITE stage is re-proven against Core here
        // (same permanent key); without ABSENT/FOUND proof the stage stays blocked, never auto-issued.
        for (MilestoneClaim claim : claimsOf(owner)) {
            if (claim.state == MilestoneClaim.State.FAILED_DEFINITE) {
                ControlContext context = ports.controlContext();
                if (context != null && resolveFailedDefinite(claim)) {
                    if (claim.state == MilestoneClaim.State.INTENT) {
                        return resumeIntent(claim);
                    }
                    if (claim.state == MilestoneClaim.State.ISSUED) {
                        return "郵便に届いています。`/menu` の郵便から受け取ってください";
                    }
                }
                return "保留中の記録があるため停止しています（要確認）";
            }
        }
        int delivered = 0;
        for (MilestoneClaim claim : claimsOf(owner)) {
            if (claim.state == MilestoneClaim.State.DELIVERED_CONFIRMED) {
                delivered++;
            }
        }
        int stage = delivered + 1;
        if (stage > achievement.getAsInt() || stage > 10) {
            return "受け取れる報酬はありません";
        }
        String key = MilestoneSupport.rewardKey(owner, stage);
        if (byRewardKey.containsKey(key)) {
            return "この段階は処理中です";
        }
        Optional<GeneratedItem> generated = ports.generateItem(typeId);
        if (generated.isEmpty()) {
            return "ミニオン種別の確認に失敗したため停止しています";
        }
        GeneratedItem item = generated.get();
        String itemSha = Hashes.sha256Hex(item.serializedBytes());
        if (!typeId.equals(item.pdcType())
                || !Integer.valueOf(1).equals(item.pdcLevel())
                || !Long.valueOf(0L).equals(item.pdcStatistics())
                || !Long.valueOf(0L).equals(item.pdcCharge())) {
            return "生成アイテムの確認に失敗したため停止しています";
        }
        String itemB64 = Base64.getEncoder().encodeToString(item.serializedBytes());
        String payload = MilestoneSupport.buildPayload(typeId, itemB64, itemSha);
        MilestoneClaim claim = new MilestoneClaim(UUID.randomUUID().toString(), owner, stage, System.currentTimeMillis());
        claim.header = ChainedRecordFile.genesis(restoreGenerationId);
        claim.displayName = displayName;
        claim.typeId = typeId;
        claim.itemSha256 = itemSha;
        claim.payloadJson = payload;
        claim.state = MilestoneClaim.State.INTENT;
        try {
            store.save(claim);
        } catch (IOException ex) {
            return "記録の保存に失敗したため停止しています";
        }
        byRewardKey.put(key, claim);
        return resumeIntent(claim);
    }

    /** Anchor digest over immutable claim fields (identical at PENDING and CONFIRMED time). */
    static String immutableDigest(MilestoneClaim claim, String restoreGenerationId) {
        return Hashes.sha256Hex(
                "milestone-issue:v1|"
                        + claim.rewardKey
                        + "|"
                        + claim.owner
                        + "|"
                        + claim.stage
                        + "|"
                        + claim.typeId
                        + "|"
                        + claim.itemSha256
                        + "|"
                        + Hashes.sha256Hex(claim.payloadJson == null ? "" : claim.payloadJson)
                        + "|"
                        + restoreGenerationId);
    }

    private String resumeIntent(MilestoneClaim claim) {
        ControlContext context = ports.controlContext();
        if (context == null) {
            return "Coreに接続できないため停止しています";
        }
        String digest = immutableDigest(claim, restoreGenerationId);
        if (!ports.restoreGate()
                .anchorPending("milestone:" + claim.rewardKey, ROUTE_ISSUE, digest, "core,fugu,anchor,restore-generation")) {
            return "外部アンカーへの記録に失敗したため停止しています";
        }
        RewardKeyLookupResult lookup;
        try {
            lookup =
                    ports.lookupRewardByKey(
                            new RewardKeyLookupRequest(
                                    new PlayerId(claim.owner.toString()),
                                    new IdempotencyKey(claim.rewardKey),
                                    context));
        } catch (RuntimeException | LinkageError ex) {
            return "Core照会が完了しないため保留しています";
        }
        if (lookup == null) {
            return "Core照会が完了しないため保留しています";
        }
        Optional<Baseline> baseline = ports.restoreLedgerBaseline();
        String baselineDetail =
                baseline.map(b -> "restoreGen=" + b.restoreLedgerGeneration()).orElse("restoreGen=unavailable");
        switch (lookup.status()) {
            case FOUND -> {
                adoptFound(claim.owner, claim.stage, claim.rewardKey, lookup, context);
                String detail =
                        "coreOp="
                                + lookup.operationIdOrNull()
                                + ";ent="
                                + lookup.entitlementIdOrNull()
                                + ";payloadSha="
                                + Hashes.sha256Hex(
                                        lookup.payloadJsonOrNull() == null ? "" : lookup.payloadJsonOrNull())
                                + ";"
                                + baselineDetail;
                ports.restoreGate()
                        .anchorConfirmed("milestone:" + claim.rewardKey, ROUTE_ISSUE, digest, null, 0L, null, detail);
                return "郵便に届いています。`/menu` の郵便から受け取ってください";
            }
            case CONTRADICTORY -> {
                claim.state = MilestoneClaim.State.QUARANTINED;
                claim.lastErrorOrNull = "core contradictory";
                saveQuietly(claim);
                ports.restoreGate()
                        .anchorConfirmed(
                                "milestone:" + claim.rewardKey, ROUTE_ISSUE, digest, null, 0L, null,
                                "outcome=quarantined;" + baselineDetail);
                return "記録に矛盾があるため停止しています（要確認）";
            }
            case LOOKUP_UNAVAILABLE -> {
                return "Core照会が完了しないため保留しています";
            }
            case ABSENT -> {
                // Fall through to guarded issuance with the fixed permanent key and payload.
            }
        }
        if (baseline.isEmpty() || !baseline.get().ok()) {
            // No trustworthy restore baseline: guarded issuance cannot proceed (TX-side check is the
            // authoritative TOCTOU defense, so issuance without expected values is refused).
            return "復元基準が未確認のため保留しています";
        }
        Baseline expected = baseline.get();
        OperationService.OperationResult result;
        try {
            result =
                    ports.executeRewardGuarded(
                            new OperationService.GuardedRewardRequest(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey(claim.rewardKey),
                                            new PlayerId(claim.owner.toString()),
                                            Money.ofMinor(new CurrencyId(ports.currencyId()), 0L),
                                            MilestoneSupport.ENTITLEMENT_TYPE,
                                            claim.payloadJson,
                                            context),
                                    expected.restoreLedgerGeneration(),
                                    expected.minCoreOperationsCount()));
        } catch (RuntimeException | LinkageError ex) {
            return "発行結果が不明なため保留しています";
        }
        String coreHeadDetail =
                "coreOp="
                        + (result == null ? null : result.operationId().map(Object::toString).orElse(null))
                        + ";ent="
                        + (result == null ? null : result.entitlementId().orElse(null))
                        + ";payloadSha="
                        + Hashes.sha256Hex(claim.payloadJson)
                        + ";restoreGen="
                        + expected.restoreLedgerGeneration()
                        + ";checkpoint="
                        + expected.checkpointIdOrNull();
        if (result != null && result.errorCode() == FuguErrorCode.OK && result.operationId().isPresent()) {
            claim.operationIdOrNull = result.operationId().get().toString();
            claim.entitlementIdOrNull = result.entitlementId().orElse(null);
            claim.state = MilestoneClaim.State.ISSUED;
            saveQuietly(claim);
            ports.restoreGate()
                    .anchorConfirmed(
                            "milestone:" + claim.rewardKey, ROUTE_ISSUE, digest, null, 0L, null, coreHeadDetail);
            return "郵便に届いています。`/menu` の郵便から受け取ってください";
        }
        if (result != null && result.errorCode() == FuguErrorCode.IDEMPOTENCY_CONFLICT) {
            claim.state = MilestoneClaim.State.QUARANTINED;
            claim.lastErrorOrNull = "idempotency conflict";
            saveQuietly(claim);
            ports.restoreGate()
                    .anchorConfirmed(
                            "milestone:" + claim.rewardKey, ROUTE_ISSUE, digest, null, 0L, null,
                            "outcome=quarantined;" + coreHeadDetail);
            return "記録に矛盾があるため停止しています（要確認）";
        }
        if (result != null
                && (result.errorCode() == FuguErrorCode.VALIDATION_FAILED
                        || result.errorCode() == FuguErrorCode.INVALID_ARGUMENT)) {
            claim.state = MilestoneClaim.State.FAILED_DEFINITE;
            claim.lastErrorOrNull = "executeRewardGuarded rejected: " + result.errorCode();
            saveQuietly(claim);
            ports.restoreGate()
                    .anchorConfirmed(
                            "milestone:" + claim.rewardKey, ROUTE_ISSUE, digest, null, 0L, null,
                            "outcome=failed-definite;" + coreHeadDetail);
            return "発行できませんでした";
        }
        // STALE_CONTROL_EPOCH / INTERNAL / unknown: hold INTENT (anchor PENDING stays unresolved).
        return "発行結果が不明なため保留しています";
    }

    // ---------------------------------------------------------------------------------------------
    // Delivery confirmation
    // ---------------------------------------------------------------------------------------------

    CompletableFuture<Void> confirmDeliveredAsync(UUID owner) {
        return CompletableFuture.runAsync(
                () -> {
                    if (!ports.featureEnabled()) {
                        return;
                    }
                    ControlContext context = ports.controlContext();
                    if (context == null) {
                        return;
                    }
                    refreshFromCore(owner);
                    for (MilestoneClaim claim : claimsOf(owner)) {
                        if (claim.state == MilestoneClaim.State.ISSUED && claim.entitlementIdOrNull != null) {
                            applyDeliveryLookup(claim, context, false);
                        }
                    }
                },
                ports.executor());
    }

    private void applyDeliveryLookup(MilestoneClaim claim, ControlContext context, boolean fromAdopt) {
        EntitlementDeliveryLookupResult result;
        try {
            result =
                    ports.lookupDelivery(
                            new EntitlementDeliveryLookupRequest(
                                    new EntitlementId(claim.entitlementIdOrNull),
                                    new PlayerId(claim.owner.toString()),
                                    context));
        } catch (RuntimeException | LinkageError ex) {
            return; // Hold ISSUED.
        }
        if (result == null) {
            return;
        }
        OperationInspectionResult.DeliveryProofStatus proof = result.proofStatus();
        switch (proof) {
            case FULFILLED_PROVEN -> {
                // Strict identity (patrol D P1-1): both operation ids present and equal, Core
                // payloadSha == sha256(claim payload), claim itemSha == sha256(decoded item bytes).
                boolean idsMatch =
                        claim.operationIdOrNull != null
                                && claim.operationIdOrNull.equals(result.operationIdOrNull())
                                && result.payloadSha256OrNull() != null
                                && result.payloadSha256OrNull()
                                        .equals(
                                                Hashes.sha256Hex(
                                                        claim.payloadJson == null ? "" : claim.payloadJson))
                                && itemShaMatches(claim)
                                && result.proofStageOrNull() != null;
                if (idsMatch) {
                    // Restore gate is mandatory before consumption (patrol D rerun P2-1): a
                    // generation/anchor block holds ISSUED with no anchor append and no consume.
                    var blocked =
                            ports.restoreGate()
                                    .blockReasonExcluding(
                                            ROUTE_DELIVER, "milestone-deliver:" + claim.rewardKey);
                    if (blocked.isPresent()) {
                        ports.logger()
                                .warning(
                                        "milestone delivery confirm held by restore gate claim="
                                                + claim.claimId
                                                + " reason="
                                                + blocked.get());
                        return;
                    }
                    String digest = immutableDigest(claim, restoreGenerationId);
                    if (!ports.restoreGate()
                            .anchorPending(
                                    "milestone-deliver:" + claim.rewardKey,
                                    ROUTE_DELIVER,
                                    digest,
                                    "core,fugu,anchor,restore-generation")) {
                        return; // Hold ISSUED: anchor unavailable, rights preserved.
                    }
                    claim.state = MilestoneClaim.State.DELIVERED_CONFIRMED;
                    claim.lastErrorOrNull = null;
                    saveQuietly(claim);
                    String detail =
                            "coreOp="
                                    + result.operationIdOrNull()
                                    + ";ent="
                                    + claim.entitlementIdOrNull
                                    + ";payloadSha="
                                    + result.payloadSha256OrNull()
                                    + ";saveGen="
                                    + result.saveGenerationOrNull()
                                    + ";restoreGen="
                                    + restoreGenerationId;
                    ports.restoreGate()
                            .anchorConfirmed(
                                    "milestone-deliver:" + claim.rewardKey,
                                    ROUTE_DELIVER,
                                    digest,
                                    null,
                                    0L,
                                    null,
                                    detail);
                } else {
                    claim.state = MilestoneClaim.State.QUARANTINED;
                    claim.lastErrorOrNull = "delivery proof identity mismatch";
                    saveQuietly(claim);
                }
            }
            case FULFILLED_UNPROVEN_ANOMALY, CLAIM_QUARANTINED, CANCELLED_OR_EXPIRED -> {
                claim.state = MilestoneClaim.State.QUARANTINED;
                claim.lastErrorOrNull = "delivery " + proof;
                saveQuietly(claim);
            }
            default -> {
                // AWAITING_JOURNAL_CONFIRM / CLAIM_IN_PROGRESS / UNCLAIMED_AVAILABLE / NOT_APPLICABLE:
                // hold — the right is not consumed.
            }
        }
        if (fromAdopt) {
            byRewardKey.put(claim.rewardKey, claim);
        }
    }

    private static boolean itemShaMatches(MilestoneClaim claim) {
        try {
            String b64 = MilestoneSupport.payloadField(claim.payloadJson, "item_b64");
            if (b64 == null || claim.itemSha256 == null) {
                return false;
            }
            byte[] bytes = Base64.getDecoder().decode(b64);
            return Hashes.sha256Hex(bytes).equals(claim.itemSha256);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Manual resolution for a FAILED_DEFINITE stage: re-queries Core; ABSENT proof returns the claim
     * to INTENT for a same-key resume (never auto-reissued in the background), FOUND adopts it.
     */
    boolean resolveFailedDefinite(MilestoneClaim claim) {
        if (claim == null || claim.state != MilestoneClaim.State.FAILED_DEFINITE) {
            return false;
        }
        ControlContext context = ports.controlContext();
        if (context == null) {
            return false;
        }
        RewardKeyLookupResult lookup;
        try {
            lookup =
                    ports.lookupRewardByKey(
                            new RewardKeyLookupRequest(
                                    new PlayerId(claim.owner.toString()),
                                    new IdempotencyKey(claim.rewardKey),
                                    context));
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
        if (lookup == null) {
            return false;
        }
        return switch (lookup.status()) {
            case ABSENT -> {
                claim.state = MilestoneClaim.State.INTENT;
                claim.lastErrorOrNull = null;
                saveQuietly(claim);
                yield true;
            }
            case FOUND -> {
                adoptFound(claim.owner, claim.stage, claim.rewardKey, lookup, context);
                yield true;
            }
            default -> false;
        };
    }

    private void saveQuietly(MilestoneClaim claim) {
        try {
            store.save(claim);
        } catch (IOException ex) {
            storeCorrupt = true;
            ports.logger().warning("milestone claim save failed claim=" + claim.claimId);
        }
    }

    Map<String, MilestoneClaim> claimsByRewardKey() {
        return Map.copyOf(byRewardKey);
    }
}
