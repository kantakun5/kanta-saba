package dev.fugu.core.currency;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.economy.ItemTradeLogCore;
import dev.fugu.core.entitlement.EntitlementCore;
import dev.fugu.core.operation.CoreOperationControlRegistry;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class CurrencyCore implements CurrencyService {
    public static final AccountId SYSTEM_SOURCE = new AccountId("system:source");
    public static final AccountId SYSTEM_SINK = new AccountId("system:sink");
    public static final CurrencyId FIXTURE_CURRENCY = new CurrencyId("fugu_coin");
    public static final String SYSTEM_TREASURY_PLAYER_ID = "00000000-0000-0000-0000-000000000001";
    public static final String SYSTEM_MARKET_ESCROW_PLAYER_ID = "00000000-0000-0000-0000-000000000002";

    public static boolean isSystemPseudoPlayer(String playerId) {
        return SYSTEM_TREASURY_PLAYER_ID.equals(playerId)
                || SYSTEM_MARKET_ESCROW_PLAYER_ID.equals(playerId);
    }

    private final SingleWriterSqliteEngine engine;
    private final ControlPlane controlPlane;
    private final CoreOperationControlRegistry registry;
    private EntitlementCore entitlementCore;
    private final CopyOnWriteArrayList<Consumer<PlayerId>> commitListeners = new CopyOnWriteArrayList<>();

    public CurrencyCore(SingleWriterSqliteEngine engine, ControlPlane controlPlane) {
        this(engine, controlPlane, new CoreOperationControlRegistry(), null);
    }

    public CurrencyCore(
            SingleWriterSqliteEngine engine,
            ControlPlane controlPlane,
            CoreOperationControlRegistry registry) {
        this(engine, controlPlane, registry, null);
    }

    public CurrencyCore(
            SingleWriterSqliteEngine engine,
            ControlPlane controlPlane,
            CoreOperationControlRegistry registry,
            EntitlementCore entitlementCore) {
        this.engine = engine;
        this.controlPlane = controlPlane;
        this.registry = registry == null ? new CoreOperationControlRegistry() : registry;
        this.entitlementCore = entitlementCore;
    }

    public CoreOperationControlRegistry registry() {
        return registry;
    }

    public void setEntitlementCore(EntitlementCore entitlementCore) {
        this.entitlementCore = entitlementCore;
    }

    /**
     * Shares the boot-scoped {@code VerifiedItemPayload} seal secret (stored on the shared
     * registry). Once wired, {@link #chargeAndGrantTx} re-verifies the item seal at TX begin.
     */
    public void setItemPayloadSealSecret(byte[] secret) {
        registry.setItemPayloadSealSecret(secret);
    }

    /** Test-only opt-in (default false): accept unsealed payloads when no secret is wired. */
    public void setAllowUnsealedItemPayloadForTesting(boolean allow) {
        registry.setAllowUnsealedItemPayloadForTesting(allow);
    }

    private EntitlementCore entitlementCore() {
        EntitlementCore core = entitlementCore;
        if (core == null) {
            core = new EntitlementCore(engine, controlPlane);
            entitlementCore = core;
        }
        return core;
    }

    /** Balance inside the current writer TX (account ensured first). Used by {@code OperationCoordinator}. */
    public long balanceMinorLocked(PlayerId playerId, CurrencyId currencyId) throws SQLException {
        AccountId account = ensurePlayerAccount(playerId, currencyId);
        return readBalance(account, currencyId);
    }

    /** Inserts a canonical REJECTED tombstone operation in the current writer TX. */
    public void insertRejectedOperation(
            OperationId operationId, String idempotencyKey, String payloadHash, ControlContext ctx, String playerId)
            throws SQLException {
        insertOperation(operationId, idempotencyKey, payloadHash, OperationStatus.REJECTED, ctx, playerId);
    }

    /**
     * Invoked on the SQLite writer thread after a balance-changing COMMIT is about to complete.
     * Listeners must not call back into {@link CurrencyService} on this thread.
     */
    public void addCommitListener(Consumer<PlayerId> listener) {
        commitListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void ensureFixtureCurrencyAndAccounts() {
        engine.submitAndJoin(() -> {
            try (PreparedStatement cur =
                    engine.connection()
                            .prepareStatement(
                                    "INSERT OR IGNORE INTO currencies(currency_id, scale, amount_contract_version) VALUES (?, 2, 1)")) {
                cur.setString(1, FIXTURE_CURRENCY.value());
                cur.executeUpdate();
            }
            upsertAccount(SYSTEM_SOURCE, null, "SOURCE", FIXTURE_CURRENCY);
            upsertAccount(SYSTEM_SINK, null, "SINK", FIXTURE_CURRENCY);
            try (PreparedStatement normalize =
                    engine.connection()
                            .prepareStatement(
                                    "UPDATE accounts SET account_kind = 'SYSTEM' WHERE player_id IN (?, ?) AND account_kind != 'SYSTEM'")) {
                normalize.setString(1, SYSTEM_TREASURY_PLAYER_ID);
                normalize.setString(2, SYSTEM_MARKET_ESCROW_PLAYER_ID);
                normalize.executeUpdate();
            }
            return null;
        });
    }

    private static AccountId playerAccountId(PlayerId playerId, CurrencyId currencyId) {
        return new AccountId("player:" + playerId.value() + ":" + currencyId.value());
    }

    public AccountId ensurePlayerAccount(PlayerId playerId, CurrencyId currencyId) throws SQLException {
        AccountId accountId = playerAccountId(playerId, currencyId);
        String kind = isSystemPseudoPlayer(playerId.value()) ? "SYSTEM" : "PLAYER";
        upsertAccount(accountId, playerId.value(), kind, currencyId);
        return accountId;
    }

    @Override
    public BalanceResult getBalance(BalanceRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            return engine.submitAndJoin(() -> {
                controlPlane.fenceStaleOrThrow(request.controlContext());
                AccountId accountId = playerAccountId(request.playerId(), request.currencyId());
                long balance = readBalance(accountId, request.currencyId());
                return BalanceResult.ok(new Money(request.currencyId(), balance));
            });
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return BalanceResult.error(FuguErrorCode.QUEUE_FULL);
        } catch (ControlPlane.StaleEpochException ex) {
            return BalanceResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        } catch (RuntimeException ex) {
            if (ex.getCause() instanceof SingleWriterSqliteEngine.QueueFullException) {
                return BalanceResult.error(FuguErrorCode.QUEUE_FULL);
            }
            if (ex.getCause() instanceof ControlPlane.StaleEpochException) {
                return BalanceResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
            }
            throw ex;
        }
    }

    @Override
    public PostingResult postSourceReward(PostingRequest request) {
        return runSync(() -> postSourceRewardTx(request));
    }

    @Override
    public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> postSourceRewardTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public PostingResult postSinkCharge(PostingRequest request) {
        return runSync(() -> postSinkChargeTx(request));
    }

    @Override
    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> postSinkChargeTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    /**
     * B-279 (design §3.6): read-only sink-charge lookup by idempotency key. Runs a SELECT-only
     * task on the serialized writer and never writes, creates an operation, calls {@code
     * replayIfPresent}/{@code applySinkChargeLegs}, or moves a balance. Unlike {@code
     * mapAsyncFailure} (which rethrows), every engine/lookup failure here is fail-closed {@link
     * ChargeLookupResult.Status#ERROR} so callers keep their frozen/unknown handling instead of
     * receiving an exceptional future.
     */
    @Override
    public CompletableFuture<ChargeLookupResult> lookupSinkChargeAsync(ChargeLookupRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.amountMinor() <= 0) {
            return CompletableFuture.completedFuture(ChargeLookupResult.error());
        }
        return engine.submit(() -> lookupSinkChargeTx(request)).handle((result, error) -> {
            if (error == null && result != null) {
                return result;
            }
            return ChargeLookupResult.error();
        });
    }

    /**
     * Read-only lookup inside the current writer TX (B-279 §3.6). The payload hash is recomputed
     * with exactly the {@link #postSinkChargeTx} formula {@code
     * "sink"|key|playerId|currencyId|amountMinor|reason} (SHA-256 via {@code Sha256.hexOfUtf8})
     * and compared to the stored {@code operations.payload_hash}; {@code FOUND} is returned only
     * on an exact match. When {@code ChargeLookupRequest.currencyId()} is non-empty it is used
     * directly as the single currency candidate; when empty, the currency component is recovered
     * read-only from the stored operation's postings (then the request {@code sinkAccountId} and
     * {@link #FIXTURE_CURRENCY} as further candidates). A candidate counts only when it reproduces
     * the stored hash exactly. {@code sinkAccountId} itself is otherwise ignored here, mirroring
     * {@code postSinkChargeTx} which always charges {@code system:sink}.
     */
    private ChargeLookupResult lookupSinkChargeTx(ChargeLookupRequest request) throws SQLException {
        String reason = request.reason() == null ? "" : request.reason();
        String operationId;
        String statusText;
        String storedHash;
        String storedPlayerId;
        try (PreparedStatement ps = engine.connection()
                .prepareStatement(
                        "SELECT operation_id, status, payload_hash, player_id FROM operations"
                                + " WHERE idempotency_key = ?")) {
            ps.setString(1, request.idempotencyKey().value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return ChargeLookupResult.notFound();
                }
                operationId = rs.getString("operation_id");
                statusText = rs.getString("status");
                storedHash = rs.getString("payload_hash");
                storedPlayerId = rs.getString("player_id");
            }
        }
        if (storedPlayerId != null && !storedPlayerId.equals(request.playerId().value())) {
            return ChargeLookupResult.payloadMismatch();
        }
        for (String currencyId : sinkChargeCurrencyCandidates(request, operationId)) {
            String recomputed =
                    Sha256.hexOfUtf8(
                            "sink|"
                                    + request.idempotencyKey().value()
                                    + "|"
                                    + request.playerId().value()
                                    + "|"
                                    + currencyId
                                    + "|"
                                    + request.amountMinor()
                                    + "|"
                                    + reason);
            if (recomputed.equals(storedHash)) {
                OperationStatus status;
                try {
                    status = OperationStatus.valueOf(statusText);
                } catch (RuntimeException ex) {
                    return ChargeLookupResult.error();
                }
                return ChargeLookupResult.found(new OperationId(operationId), status);
            }
        }
        return ChargeLookupResult.payloadMismatch();
    }

    /**
     * Candidate currency ids for hash recomputation. A non-empty explicit {@code
     * request.currencyId()} is the single candidate; otherwise fall back to the stored postings
     * (then the request {@code sinkAccountId} and {@link #FIXTURE_CURRENCY}).
     */
    private List<String> sinkChargeCurrencyCandidates(ChargeLookupRequest request, String operationId)
            throws SQLException {
        String explicitCurrencyId = request.currencyId();
        if (explicitCurrencyId != null && !explicitCurrencyId.isBlank()) {
            return List.of(explicitCurrencyId);
        }
        List<String> candidates = new ArrayList<>();
        if (operationId != null) {
            try (PreparedStatement ps = engine.connection()
                    .prepareStatement("SELECT DISTINCT currency_id FROM postings WHERE operation_id = ?")) {
                ps.setString(1, operationId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        addCurrencyCandidate(candidates, rs.getString(1));
                    }
                }
            }
        }
        addCurrencyCandidate(candidates, request.sinkAccountId());
        addCurrencyCandidate(candidates, FIXTURE_CURRENCY.value());
        return candidates;
    }

    private static void addCurrencyCandidate(List<String> candidates, String currencyId) {
        if (currencyId != null && !currencyId.isBlank() && !candidates.contains(currencyId)) {
            candidates.add(currencyId);
        }
    }

    @Override
    public PostingResult holdFunds(HoldRequest request) {
        return runSync(() -> holdFundsTx(request));
    }

    @Override
    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> holdFundsTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public PostingResult captureHold(CaptureRequest request) {
        return runSync(() -> captureHoldTx(request));
    }

    @Override
    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> captureHoldTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public PostingResult releaseHold(ReleaseRequest request) {
        return runSync(() -> releaseHoldTx(request));
    }

    @Override
    public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> releaseHoldTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public PostingResult transfer(TransferRequest request) {
        return runSync(() -> transferTx(request));
    }

    @Override
    public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> transferTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public java.util.List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
        return engine.submitAndJoin(() -> {
            controlPlane.fenceStaleOrThrow(controlContext);
            java.util.ArrayList<OpenHold> out = new java.util.ArrayList<>();
            try (PreparedStatement ps =
                    engine.connection()
                            .prepareStatement(
                                    """
                                    SELECT operation_id, buyer_player_id, seller_player_id, currency_id, amount_minor, reason
                                    FROM holds
                                    WHERE buyer_player_id = ? AND status = 'HELD'
                                    ORDER BY created_at_utc DESC
                                    """)) {
                ps.setString(1, buyerId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(
                                new OpenHold(
                                        new OperationId(rs.getString("operation_id")),
                                        new PlayerId(rs.getString("buyer_player_id")),
                                        new PlayerId(rs.getString("seller_player_id")),
                                        Money.ofMinor(
                                                new CurrencyId(rs.getString("currency_id")),
                                                rs.getLong("amount_minor")),
                                        rs.getString("reason")));
                    }
                }
            }
            return out;
        });
    }

    // ---------------------------------------------------------------------------------------------
    // B-238 token-bound async methods (design §3.1). The token's server-side issued record binds
    // key/player/amount/currency (and, for charge+grant, the verified item), so a substituted
    // amount or payload can never ride on a legitimately sealed token.
    // ---------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<PostingResult> chargeCurrencyAsync(ChargeCurrencyRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> chargeCurrencyTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public CompletableFuture<PostingResult> sourceCurrencyAsync(SourceCurrencyRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> sourceCurrencyTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            return mapAsyncFailure(error);
        });
    }

    @Override
    public CompletableFuture<ChargeAndGrantResult> chargeCurrencyAndGrantEntitlementAsync(
            ChargeAndGrantEntitlementRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> chargeAndGrantTx(request)).handle((result, error) -> {
            if (error == null) {
                return result;
            }
            Throwable cause = error;
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
                return ChargeAndGrantResult.error(FuguErrorCode.QUEUE_FULL);
            }
            if (cause instanceof ControlPlane.StaleEpochException) {
                return ChargeAndGrantResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new CompletionException(cause);
        });
    }

    public PostingResult chargeCurrencyTx(ChargeCurrencyRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        CoreOperationControlRegistry.IssuedOperationToken issued =
                verifyIssuedChargeToken(request.authToken(), request.idempotencyKey().value(),
                        request.playerId().value(), request.amount(), request.reason());
        if (issued == null
                || (issued.contract().kind() != ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT
                        && issued.contract().kind() != ExpectedOperationContract.Kind.LEGACY_LOUNGE_SINK)) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        ExpectedOperationContract contract = issued.contract();
        PostingResult existing = replayTokenOperation(contract, true);
        if (existing != null) {
            return existing;
        }
        AccountId playerAccount = ensurePlayerAccount(request.playerId(), request.amount().currencyId());
        if (readBalance(playerAccount, request.amount().currencyId()) < request.amount().amountMinor()) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        insertOperation(operationId, contract.idempotencyKey(), contract.expectedPayloadHash(),
                OperationStatus.COMMITTED, request.controlContext(), contract.playerId());
        applySinkChargeLegs(operationId, request.playerId(), request.amount());
        scheduleBalanceCommitNotification(request.playerId());
        return PostingResult.committed(operationId, false);
    }

    public PostingResult sourceCurrencyTx(SourceCurrencyRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        CoreOperationControlRegistry.IssuedOperationToken issued =
                verifyIssuedChargeToken(request.authToken(), request.idempotencyKey().value(),
                        request.playerId().value(), request.amount(), request.reason());
        if (issued == null
                || (issued.contract().kind() != ExpectedOperationContract.Kind.LEGACY_SOURCE_REFUND
                        && issued.contract().kind() != ExpectedOperationContract.Kind.TRADER_SELL_SOURCE
                        && issued.contract().kind() != ExpectedOperationContract.Kind.MINION_SELL_SOURCE)) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        ExpectedOperationContract contract = issued.contract();
        PostingResult existing = replayTokenOperation(contract, false);
        if (existing != null) {
            return existing;
        }
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        insertOperation(operationId, contract.idempotencyKey(), contract.expectedPayloadHash(),
                OperationStatus.COMMITTED, request.controlContext(), contract.playerId());
        applySourceRewardLegs(operationId, request.playerId(), request.amount());
        scheduleBalanceCommitNotification(request.playerId());
        return PostingResult.committed(operationId, false);
    }

    public ChargeAndGrantResult chargeAndGrantTx(ChargeAndGrantEntitlementRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return ChargeAndGrantResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        CoreOperationControlRegistry.IssuedOperationToken issued =
                verifyIssuedChargeToken(request.authToken(), request.idempotencyKey().value(),
                        request.playerId().value(), request.amount(), null);
        if (!registry.verifyVerifiedItemSealGate(request.verifiedItem())) {
            return ChargeAndGrantResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        if (issued == null
                || issued.contract().kind() != ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT
                || !request.verifiedItem().canonicalPayloadJson()
                        .equals(issued.contract().canonicalPayloadJsonOrNull())
                || !request.verifiedItem().payloadSha256().equals(issued.contract().payloadSha256OrNull())
                || !request.verifiedItem().equipmentKey().equals(issued.contract().equipmentKeyOrNull())
                || !request.verifiedItem().optionArg().equals(issued.contract().optionArgOrNull())) {
            return ChargeAndGrantResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        ExpectedOperationContract contract = issued.contract();
        ExistingOperation existing = loadOperationByKey(contract.idempotencyKey());
        if (existing != null) {
            if (!contract.playerId().equals(existing.playerId())) {
                return ChargeAndGrantResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
            }
            if ("COMMITTED".equals(existing.status())) {
                if (!contract.expectedPayloadHash().equals(existing.payloadHash())
                        || !tokenLegsMatch(existing.operationId(), contract, true)) {
                    return ChargeAndGrantResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
                }
                List<EntitlementCore.LoadedEntitlement> ents =
                        entitlementCore().listByOperationId(existing.operationId());
                if (ents.size() != 1
                        || !ents.get(0).playerId().equals(contract.playerId())
                        || !contract.canonicalPayloadJsonOrNull().equals(ents.get(0).payloadJson())) {
                    return ChargeAndGrantResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
                }
                return ChargeAndGrantResult.ok(
                        new OperationId(existing.operationId()), ents.get(0).entitlementId(), true);
            }
            if ("REJECTED".equals(existing.status())
                    && contract.expectedAbortHash().equals(existing.payloadHash())) {
                return ChargeAndGrantResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            return ChargeAndGrantResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
        }
        AccountId playerAccount = ensurePlayerAccount(request.playerId(), request.amount().currencyId());
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        if (readBalance(playerAccount, request.amount().currencyId()) < request.amount().amountMinor()) {
            // Canonical tombstone in the same TX (design §3.1 step 5): zero legs, zero entitlements.
            insertRejectedOperation(operationId, contract.idempotencyKey(), contract.expectedAbortHash(),
                    request.controlContext(), contract.playerId());
            return new ChargeAndGrantResult(
                    FuguErrorCode.VALIDATION_FAILED, Optional.of(operationId), Optional.empty(), false);
        }
        insertOperation(operationId, contract.idempotencyKey(), contract.expectedPayloadHash(),
                OperationStatus.COMMITTED, request.controlContext(), contract.playerId());
        applySinkChargeLegs(operationId, request.playerId(), request.amount());
        scheduleBalanceCommitNotification(request.playerId());
        var entitlementId = entitlementCore().createAvailable(
                operationId, request.playerId(), contract.entitlementTypeOrNull(),
                contract.canonicalPayloadJsonOrNull());
        return ChargeAndGrantResult.ok(operationId, entitlementId.value(), false);
    }

    /**
     * Verifies a CHARGE token against the registry's issued record and, for equipment contracts, the
     * TX-begin control state (global switch / provider / epochs). Returns {@code null} on any mismatch.
     */
    private CoreOperationControlRegistry.IssuedOperationToken verifyIssuedChargeToken(
            AuthorizedOperationToken token, String idempotencyKey, String playerId, Money amount, String reasonOrNull) {
        if (token == null || token.scope() != OperationAuthScope.CHARGE_NEW_PURCHASE) {
            return null;
        }
        Optional<CoreOperationControlRegistry.IssuedOperationToken> issuedOpt = registry.issuedOperationToken(token);
        if (issuedOpt.isEmpty() || !registry.verifyAuthorizedSeal(token)) {
            return null;
        }
        CoreOperationControlRegistry.IssuedOperationToken issued = issuedOpt.get();
        ExpectedOperationContract contract = issued.contract();
        if (!contract.idempotencyKey().equals(idempotencyKey)
                || !contract.playerId().equals(playerId)
                || contract.amountMinor() != amount.amountMinor()
                || !Objects.equals(contract.currencyIdOrNull(), amount.currencyId().value())) {
            return null;
        }
        if (contract.reasonOrNull() != null && reasonOrNull != null
                && !contract.reasonOrNull().equals(reasonOrNull)) {
            return null;
        }
        if (contract.kind() == ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT) {
            if (!registry.isGlobalEquipmentPurchasesEnabled()
                    || token.expectedCoreControlEpoch() != registry.coreControlEpoch()) {
                return null;
            }
            if (token.providerIdOrNull() != null
                    && !registry.isProviderActive(token.providerIdOrNull(), token.expectedProviderEpoch())) {
                return null;
            }
        }
        return issued;
    }

    private PostingResult replayTokenOperation(ExpectedOperationContract contract, boolean sink) throws SQLException {
        ExistingOperation existing = loadOperationByKey(contract.idempotencyKey());
        if (existing == null) {
            return null;
        }
        OperationId operationId = new OperationId(existing.operationId());
        if (!contract.playerId().equals(existing.playerId())) {
            return PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
        }
        if ("COMMITTED".equals(existing.status())) {
            if (!contract.expectedPayloadHash().equals(existing.payloadHash())
                    || !tokenLegsMatch(existing.operationId(), contract, sink)) {
                return PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
            }
            return PostingResult.ok(operationId, OperationStatus.COMMITTED, true);
        }
        if ("REJECTED".equals(existing.status())
                && contract.expectedAbortHash().equals(existing.payloadHash())) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        return PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
    }

    private boolean tokenLegsMatch(String operationId, ExpectedOperationContract contract, boolean sink)
            throws SQLException {
        List<String[]> rows = new ArrayList<>();
        try (PreparedStatement ps = engine.connection()
                .prepareStatement(
                        """
                        SELECT p.account_id, p.currency_id, p.amount_minor, p.leg_kind, a.currency_id
                        FROM postings p LEFT JOIN accounts a ON a.account_id = p.account_id
                        WHERE p.operation_id = ?
                        """)) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(1) == null || rs.getString(5) == null) {
                        return false;
                    }
                    rows.add(new String[] {
                        rs.getString(1), rs.getString(2), String.valueOf(rs.getLong(3)), rs.getString(4), rs.getString(5)
                    });
                }
            }
        }
        String currency = contract.currencyIdOrNull();
        String playerAccount = "player:" + contract.playerId() + ":" + currency;
        List<String[]> expected = sink
                ? List.of(
                        new String[] {playerAccount, currency, String.valueOf(-contract.amountMinor()), "SINK", currency},
                        new String[] {"system:sink", currency, String.valueOf(contract.amountMinor()), "SINK", currency})
                : List.of(
                        new String[] {"system:source", currency, String.valueOf(-contract.amountMinor()), "SOURCE", currency},
                        new String[] {playerAccount, currency, String.valueOf(contract.amountMinor()), "SINK", currency});
        if (rows.size() != expected.size()) {
            return false;
        }
        for (String[] exp : expected) {
            boolean found = false;
            for (String[] row : rows) {
                if (java.util.Arrays.equals(row, exp)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private ExistingOperation loadOperationByKey(String idempotencyKey) throws SQLException {
        try (PreparedStatement ps = engine.connection()
                .prepareStatement(
                        "SELECT operation_id, status, payload_hash, player_id FROM operations WHERE idempotency_key = ?")) {
            ps.setString(1, idempotencyKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ExistingOperation(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4));
            }
        }
    }

    private record ExistingOperation(String operationId, String status, String payloadHash, String playerId) {}

    private PostingResult runSync(SqlCallable<PostingResult> action) {
        try {
            return engine.submitAndJoin(action::call);
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return PostingResult.error(FuguErrorCode.QUEUE_FULL);
        } catch (ControlPlane.StaleEpochException ex) {
            return PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        } catch (RuntimeException ex) {
            if (ex instanceof SingleWriterSqliteEngine.QueueFullException
                    || ex.getCause() instanceof SingleWriterSqliteEngine.QueueFullException) {
                return PostingResult.error(FuguErrorCode.QUEUE_FULL);
            }
            if (ex instanceof ControlPlane.StaleEpochException
                    || ex.getCause() instanceof ControlPlane.StaleEpochException) {
                return PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
            }
            throw ex;
        }
    }

    private static PostingResult mapAsyncFailure(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return PostingResult.error(FuguErrorCode.QUEUE_FULL);
        }
        if (cause instanceof ControlPlane.StaleEpochException) {
            return PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    public PostingResult postSourceRewardTx(PostingRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        String reason = request.reason() == null ? "" : request.reason();
        String payloadHash = Sha256.hexOfUtf8(
                request.idempotencyKey().value()
                        + "|"
                        + request.playerId().value()
                        + "|"
                        + request.amount().currencyId().value()
                        + "|"
                        + request.amount().amountMinor()
                        + "|"
                        + reason);

        PostingResult existing = replayIfPresent(request.idempotencyKey().value(), payloadHash, OperationStatus.COMMITTED);
        if (existing != null) {
            return existing;
        }

        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        insertOperation(
                operationId,
                request.idempotencyKey().value(),
                payloadHash,
                OperationStatus.COMMITTED,
                request.controlContext(),
                request.playerId().value());
        applySourceRewardLegs(operationId, request.playerId(), request.amount());
        scheduleBalanceCommitNotification(request.playerId());
        return PostingResult.committed(operationId, false);
    }

    public PostingResult postSinkChargeTx(PostingRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        upsertAccount(SYSTEM_SINK, null, "SINK", request.amount().currencyId());
        String reason = request.reason() == null ? "" : request.reason();
        String payloadHash =
                Sha256.hexOfUtf8(
                        "sink|"
                                + request.idempotencyKey().value()
                                + "|"
                                + request.playerId().value()
                                + "|"
                                + request.amount().currencyId().value()
                                + "|"
                                + request.amount().amountMinor()
                                + "|"
                                + reason);

        PostingResult existing =
                replayIfPresent(request.idempotencyKey().value(), payloadHash, OperationStatus.COMMITTED);
        if (existing != null) {
            return existing;
        }

        AccountId playerAccount = ensurePlayerAccount(request.playerId(), request.amount().currencyId());
        long balance = readBalance(playerAccount, request.amount().currencyId());
        if (balance < request.amount().amountMinor()) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        insertOperation(
                operationId,
                request.idempotencyKey().value(),
                payloadHash,
                OperationStatus.COMMITTED,
                request.controlContext(),
                request.playerId().value());
        applySinkChargeLegs(operationId, request.playerId(), request.amount());
        scheduleBalanceCommitNotification(request.playerId());
        return PostingResult.committed(operationId, false);
    }

    public PostingResult holdFundsTx(HoldRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        if (request.buyerId().value().equals(request.sellerId().value())) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        String reason = request.reason() == null ? "" : request.reason();
        String quote = request.quoteId().orElse("");
        String payloadHash = Sha256.hexOfUtf8(
                "hold|"
                        + request.idempotencyKey().value()
                        + "|"
                        + request.buyerId().value()
                        + "|"
                        + request.sellerId().value()
                        + "|"
                        + request.amount().currencyId().value()
                        + "|"
                        + request.amount().amountMinor()
                        + "|"
                        + reason
                        + "|"
                        + quote);

        PostingResult existing = replayIfPresent(request.idempotencyKey().value(), payloadHash, OperationStatus.HELD);
        if (existing != null) {
            return existing;
        }

        CurrencyId currencyId = request.amount().currencyId();
        AccountId buyerAccount = ensurePlayerAccount(request.buyerId(), currencyId);
        AccountId sellerAccount = ensurePlayerAccount(request.sellerId(), currencyId);
        long buyerBalance = readBalance(buyerAccount, currencyId);
        if (buyerBalance < request.amount().amountMinor()) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        // V1 CHECK has no ESCROW kind; identify escrow by account_id prefix (see V2 migration note).
        AccountId escrowAccount = new AccountId("escrow:" + operationId.value());
        upsertAccount(escrowAccount, null, "SYSTEM", currencyId);

        insertOperation(
                operationId,
                request.idempotencyKey().value(),
                payloadHash,
                OperationStatus.HELD,
                request.controlContext(),
                request.buyerId().value());

        long amount = request.amount().amountMinor();
        insertPosting(operationId, buyerAccount, currencyId, -amount, "TRANSFER");
        insertPosting(operationId, escrowAccount, currencyId, amount, "TRANSFER");
        applyDelta(buyerAccount, currencyId, -amount);
        applyDelta(escrowAccount, currencyId, amount);

        String now = ItemTradeLogCore.formatUtcMillis(Instant.now());
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO holds(
                                  operation_id, buyer_player_id, seller_player_id,
                                  buyer_account_id, seller_account_id, escrow_account_id,
                                  currency_id, amount_minor, status, quote_id, reason,
                                  settlement_idempotency_key, created_at_utc, updated_at_utc)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'HELD', ?, ?, NULL, ?, ?)
                                """)) {
            ps.setString(1, operationId.value());
            ps.setString(2, request.buyerId().value());
            ps.setString(3, request.sellerId().value());
            ps.setString(4, buyerAccount.value());
            ps.setString(5, sellerAccount.value());
            ps.setString(6, escrowAccount.value());
            ps.setString(7, currencyId.value());
            ps.setLong(8, amount);
            ps.setString(9, request.quoteId().orElse(null));
            ps.setString(10, reason);
            ps.setString(11, now);
            ps.setString(12, now);
            ps.executeUpdate();
        }
        scheduleBalanceCommitNotification(request.buyerId());
        return PostingResult.held(operationId, false);
    }

    public PostingResult captureHoldTx(CaptureRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        HoldRow hold = readHold(request.holdOperationId());
        if (hold == null) {
            return PostingResult.error(FuguErrorCode.NOT_FOUND);
        }
        if ("CAPTURED".equals(hold.status())) {
            if (request.idempotencyKey().value().equals(hold.settlementIdempotencyKey())) {
                return PostingResult.committed(request.holdOperationId(), true);
            }
            return PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
        }
        if (!"HELD".equals(hold.status())) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        CurrencyId currencyId = new CurrencyId(hold.currencyId());
        AccountId escrow = new AccountId(hold.escrowAccountId());
        AccountId seller = new AccountId(hold.sellerAccountId());
        long amount = hold.amountMinor();
        long escrowBalance = readBalance(escrow, currencyId);
        if (escrowBalance < amount) {
            return PostingResult.error(FuguErrorCode.INVARIANT_VIOLATION);
        }

        insertPosting(request.holdOperationId(), escrow, currencyId, -amount, "TRANSFER");
        insertPosting(request.holdOperationId(), seller, currencyId, amount, "TRANSFER");
        applyDelta(escrow, currencyId, -amount);
        applyDelta(seller, currencyId, amount);
        updateOperationStatus(request.holdOperationId(), OperationStatus.COMMITTED);
        updateHoldSettled(request.holdOperationId(), "CAPTURED", request.idempotencyKey().value());
        scheduleBalanceCommitNotification(new PlayerId(hold.sellerPlayerId()));
        return PostingResult.committed(request.holdOperationId(), false);
    }

    public PostingResult releaseHoldTx(ReleaseRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        HoldRow hold = readHold(request.holdOperationId());
        if (hold == null) {
            return PostingResult.error(FuguErrorCode.NOT_FOUND);
        }
        if ("RELEASED".equals(hold.status())) {
            if (request.idempotencyKey().value().equals(hold.settlementIdempotencyKey())) {
                return PostingResult.released(request.holdOperationId(), true);
            }
            return PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
        }
        if (!"HELD".equals(hold.status())) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        CurrencyId currencyId = new CurrencyId(hold.currencyId());
        AccountId escrow = new AccountId(hold.escrowAccountId());
        AccountId buyer = new AccountId(hold.buyerAccountId());
        long amount = hold.amountMinor();
        long escrowBalance = readBalance(escrow, currencyId);
        if (escrowBalance < amount) {
            return PostingResult.error(FuguErrorCode.INVARIANT_VIOLATION);
        }

        insertPosting(request.holdOperationId(), escrow, currencyId, -amount, "TRANSFER");
        insertPosting(request.holdOperationId(), buyer, currencyId, amount, "TRANSFER");
        applyDelta(escrow, currencyId, -amount);
        applyDelta(buyer, currencyId, amount);
        updateOperationStatus(request.holdOperationId(), OperationStatus.RELEASED);
        updateHoldSettled(request.holdOperationId(), "RELEASED", request.idempotencyKey().value());
        scheduleBalanceCommitNotification(new PlayerId(hold.buyerPlayerId()));
        return PostingResult.released(request.holdOperationId(), false);
    }

    public PostingResult transferTx(TransferRequest request) throws SQLException {
        controlPlane.fenceStaleOrThrow(request.controlContext());
        if (!request.amount().isPositive()) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        if (request.fromPlayerId().value().equals(request.toPlayerId().value())) {
            return PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        String reason = request.reason() == null ? "" : request.reason();
        String payloadHash = Sha256.hexOfUtf8(
                "transfer|"
                        + request.idempotencyKey().value()
                        + "|"
                        + request.fromPlayerId().value()
                        + "|"
                        + request.toPlayerId().value()
                        + "|"
                        + request.amount().currencyId().value()
                        + "|"
                        + request.amount().amountMinor()
                        + "|"
                        + reason);

        PostingResult existing =
                replayIfPresent(request.idempotencyKey().value(), payloadHash, OperationStatus.COMMITTED);
        if (existing != null) {
            return existing;
        }

        CurrencyId currencyId = request.amount().currencyId();
        AccountId from = ensurePlayerAccount(request.fromPlayerId(), currencyId);
        AccountId to = ensurePlayerAccount(request.toPlayerId(), currencyId);
        long amount = request.amount().amountMinor();
        if (readBalance(from, currencyId) < amount) {
            return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        }

        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        insertOperation(
                operationId,
                request.idempotencyKey().value(),
                payloadHash,
                OperationStatus.COMMITTED,
                request.controlContext(),
                request.fromPlayerId().value());
        insertPosting(operationId, from, currencyId, -amount, "TRANSFER");
        insertPosting(operationId, to, currencyId, amount, "TRANSFER");
        applyDelta(from, currencyId, -amount);
        applyDelta(to, currencyId, amount);
        scheduleBalanceCommitNotification(request.fromPlayerId());
        scheduleBalanceCommitNotification(request.toPlayerId());
        return PostingResult.committed(operationId, false);
    }

    public void scheduleBalanceCommitNotification(PlayerId playerId) {
        Objects.requireNonNull(playerId, "playerId");
        engine.afterCommit(() -> notifyBalanceCommitted(playerId));
    }

    private void notifyBalanceCommitted(PlayerId playerId) {
        for (Consumer<PlayerId> listener : commitListeners) {
            try {
                listener.accept(playerId);
            } catch (RuntimeException ignored) {
                // Posting already succeeded; HUD/listeners must not fail the writer TX.
            }
        }
    }

    /**
     * Applies balanced SOURCE/SINK postings for an operation already inserted in the current writer TX.
     */
    public void applySourceRewardLegs(OperationId operationId, PlayerId playerId, Money amount)
            throws SQLException {
        AccountId playerAccount = ensurePlayerAccount(playerId, amount.currencyId());
        upsertAccount(SYSTEM_SOURCE, null, "SOURCE", amount.currencyId());
        insertPosting(operationId, SYSTEM_SOURCE, amount.currencyId(), -amount.amountMinor(), "SOURCE");
        insertPosting(operationId, playerAccount, amount.currencyId(), amount.amountMinor(), "SINK");
        applyDelta(SYSTEM_SOURCE, amount.currencyId(), -amount.amountMinor());
        applyDelta(playerAccount, amount.currencyId(), amount.amountMinor());
    }

    /**
     * Player debit + system:sink credit. Both legs are SINK; mint/burn volume is read from system
     * accounts, not SUM(leg_kind).
     */
    public void applySinkChargeLegs(OperationId operationId, PlayerId playerId, Money amount)
            throws SQLException {
        AccountId playerAccount = ensurePlayerAccount(playerId, amount.currencyId());
        upsertAccount(SYSTEM_SINK, null, "SINK", amount.currencyId());
        insertPosting(operationId, playerAccount, amount.currencyId(), -amount.amountMinor(), "SINK");
        insertPosting(operationId, SYSTEM_SINK, amount.currencyId(), amount.amountMinor(), "SINK");
        applyDelta(playerAccount, amount.currencyId(), -amount.amountMinor());
        applyDelta(SYSTEM_SINK, amount.currencyId(), amount.amountMinor());
    }

    public void insertCommittedOperation(
            OperationId operationId,
            String idempotencyKey,
            String payloadHash,
            ControlContext ctx,
            String playerId)
            throws SQLException {
        insertOperation(operationId, idempotencyKey, payloadHash, OperationStatus.COMMITTED, ctx, playerId);
    }

    private PostingResult replayIfPresent(String idempotencyKey, String payloadHash, OperationStatus expected)
            throws SQLException {
        try (PreparedStatement existing =
                engine.connection()
                        .prepareStatement(
                                "SELECT operation_id, status, payload_hash FROM operations WHERE idempotency_key = ?")) {
            existing.setString(1, idempotencyKey);
            try (ResultSet rs = existing.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                if (!payloadHash.equals(rs.getString("payload_hash"))) {
                    return PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
                }
                OperationStatus status = OperationStatus.valueOf(rs.getString("status"));
                OperationId operationId = new OperationId(rs.getString("operation_id"));
                if (status != expected) {
                    return PostingResult.ok(operationId, status, true);
                }
                return PostingResult.ok(operationId, status, true);
            }
        }
    }

    private HoldRow readHold(OperationId operationId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT buyer_player_id, seller_player_id,
                                       buyer_account_id, seller_account_id, escrow_account_id,
                                       currency_id, amount_minor, status, settlement_idempotency_key
                                FROM holds WHERE operation_id = ?
                                """)) {
            ps.setString(1, operationId.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new HoldRow(
                        rs.getString("buyer_player_id"),
                        rs.getString("seller_player_id"),
                        rs.getString("buyer_account_id"),
                        rs.getString("seller_account_id"),
                        rs.getString("escrow_account_id"),
                        rs.getString("currency_id"),
                        rs.getLong("amount_minor"),
                        rs.getString("status"),
                        rs.getString("settlement_idempotency_key"));
            }
        }
    }

    private void updateOperationStatus(OperationId operationId, OperationStatus status) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement("UPDATE operations SET status = ? WHERE operation_id = ?")) {
            ps.setString(1, status.name());
            ps.setString(2, operationId.value());
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("operation missing: " + operationId);
            }
        }
    }

    private void updateHoldSettled(OperationId operationId, String status, String settlementKey)
            throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                UPDATE holds
                                SET status = ?, settlement_idempotency_key = ?, updated_at_utc = ?
                                WHERE operation_id = ?
                                """)) {
            ps.setString(1, status);
            ps.setString(2, settlementKey);
            ps.setString(3, ItemTradeLogCore.formatUtcMillis(Instant.now()));
            ps.setString(4, operationId.value());
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("hold missing: " + operationId);
            }
        }
    }

    private void upsertAccount(AccountId accountId, String playerId, String kind, CurrencyId currencyId)
            throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO accounts(account_id, player_id, account_kind, currency_id)
                                VALUES (?, ?, ?, ?)
                                ON CONFLICT(account_id) DO NOTHING
                                """)) {
            ps.setString(1, accountId.value());
            ps.setString(2, playerId);
            ps.setString(3, kind);
            ps.setString(4, currencyId.value());
            ps.executeUpdate();
        }
        try (PreparedStatement bal =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO balance_projections(account_id, currency_id, balance_minor)
                                VALUES (?, ?, 0)
                                ON CONFLICT(account_id, currency_id) DO NOTHING
                                """)) {
            bal.setString(1, accountId.value());
            bal.setString(2, currencyId.value());
            bal.executeUpdate();
        }
    }

    private long readBalance(AccountId accountId, CurrencyId currencyId) throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                "SELECT balance_minor FROM balance_projections WHERE account_id = ? AND currency_id = ?")) {
            ps.setString(1, accountId.value());
            ps.setString(2, currencyId.value());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return 0L;
                }
                return rs.getLong(1);
            }
        }
    }

    private void applyDelta(AccountId accountId, CurrencyId currencyId, long delta) throws SQLException {
        long current;
        try (PreparedStatement select =
                engine.connection()
                        .prepareStatement(
                                "SELECT balance_minor FROM balance_projections WHERE account_id = ? AND currency_id = ?")) {
            select.setString(1, accountId.value());
            select.setString(2, currencyId.value());
            try (ResultSet rs = select.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("balance projection missing for " + accountId);
                }
                current = rs.getLong(1);
            }
        }
        long updated;
        try {
            updated = Math.addExact(current, delta);
        } catch (ArithmeticException ex) {
            throw new IllegalStateException(
                    "balance overflow for " + accountId + " current=" + current + " delta=" + delta, ex);
        }
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                UPDATE balance_projections
                                SET balance_minor = ?
                                WHERE account_id = ? AND currency_id = ?
                                """)) {
            ps.setLong(1, updated);
            ps.setString(2, accountId.value());
            ps.setString(3, currencyId.value());
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("balance projection missing for " + accountId);
            }
        }
    }

    private void insertOperation(
            OperationId operationId,
            String idempotencyKey,
            String payloadHash,
            OperationStatus status,
            ControlContext ctx,
            String playerId)
            throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO operations(
                                  operation_id, idempotency_key, payload_hash, status,
                                  deployment_id, control_epoch, player_id, created_at_utc)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                                """)) {
            ps.setString(1, operationId.value());
            ps.setString(2, idempotencyKey);
            ps.setString(3, payloadHash);
            ps.setString(4, status.name());
            ps.setString(5, ctx.deploymentId().value());
            ps.setLong(6, ctx.controlEpoch());
            ps.setString(7, playerId);
            ps.setString(8, ItemTradeLogCore.formatUtcMillis(Instant.now()));
            ps.executeUpdate();
        }
    }

    private void insertPosting(
            OperationId operationId,
            AccountId accountId,
            CurrencyId currencyId,
            long amountMinor,
            String legKind)
            throws SQLException {
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                INSERT INTO postings(operation_id, account_id, currency_id, amount_minor, leg_kind)
                                VALUES (?, ?, ?, ?, ?)
                                """)) {
            ps.setString(1, operationId.value());
            ps.setString(2, accountId.value());
            ps.setString(3, currencyId.value());
            ps.setLong(4, amountMinor);
            ps.setString(5, legKind);
            ps.executeUpdate();
        }
    }

    private record HoldRow(
            String buyerPlayerId,
            String sellerPlayerId,
            String buyerAccountId,
            String sellerAccountId,
            String escrowAccountId,
            String currencyId,
            long amountMinor,
            String status,
            String settlementIdempotencyKey) {}

    @FunctionalInterface
    private interface SqlCallable<T> {
        T call() throws SQLException;
    }
}
