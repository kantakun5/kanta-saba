package dev.fugu.api.currency;

import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public interface CurrencyService {
    BalanceResult getBalance(BalanceRequest request);

    PostingResult postSourceReward(PostingRequest request);

    /**
     * Non-blocking SOURCE posting for Bridge callers (D-017). Completes after SQLite COMMIT with
     * {@link OperationStatus#COMMITTED}, or with a fail-closed {@link PostingResult#error} code
     * (queue full / stale epoch). Does not block the caller thread waiting on the writer.
     *
     * <p>Default wraps {@link #postSourceReward(PostingRequest)} for test doubles; production Core
     * overrides with the single-writer queue.
     */
    default CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
        return CompletableFuture.completedFuture(postSourceReward(request));
    }

    /**
     * Player pays the server: player debit + {@code system:sink} credit (SINK / burn). Completes
     * after SQLite COMMIT. {@code sinkAccountId} on the request is ignored; Core always uses the
     * system sink account. NSF returns {@link FuguErrorCode#VALIDATION_FAILED}.
     */
    default PostingResult postSinkCharge(PostingRequest request) {
        throw new UnsupportedOperationException("postSinkCharge");
    }

    default CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
        return CompletableFuture.completedFuture(postSinkCharge(request));
    }

    /**
     * Serialized-handoff capability proof version. An implementation returning a non-null version
     * asserts that its async post entry points ({@code postSinkChargeAsync} /
     * {@code postSourceRewardAsync}) complete their irreversible handoff synchronously before
     * returning, so a caller holding its dispatch lock can serialize the handoff start against
     * stop / generation revocation (cancelling the returned future cannot retract the handoff
     * once the call has returned). {@code null} (the default) or an unrecognized version means
     * the serialized handoff is unproven. Bump the returned version whenever that contract
     * changes.
     */
    default String serializedHandoffProofVersion() {
        return null;
    }

    /**
     * B-279 (design §3.6): read-only lookup of a previously submitted sink charge by its
     * {@link IdempotencyKey}. Implementations must not write, change balances, or create a new
     * operation (in particular they must not replay/resubmit the charge). The default is
     * fail-closed {@link ChargeLookupResult.Status#UNSUPPORTED} so existing implementers keep
     * compiling and callers fall back to their frozen/unknown handling.
     */
    default CompletableFuture<ChargeLookupResult> lookupSinkChargeAsync(ChargeLookupRequest request) {
        Objects.requireNonNull(request, "request");
        return CompletableFuture.completedFuture(ChargeLookupResult.unsupported());
    }

    /** Move buyer funds into per-operation escrow; status {@link OperationStatus#HELD}. */
    default PostingResult holdFunds(HoldRequest request) {
        throw new UnsupportedOperationException("holdFunds");
    }

    default CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
        return CompletableFuture.completedFuture(holdFunds(request));
    }

    /** Settle escrow to seller; status {@link OperationStatus#COMMITTED}. No tax legs in S6-0. */
    default PostingResult captureHold(CaptureRequest request) {
        throw new UnsupportedOperationException("captureHold");
    }

    default CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
        return CompletableFuture.completedFuture(captureHold(request));
    }

    /** Return escrow to buyer; status {@link OperationStatus#RELEASED}. */
    default PostingResult releaseHold(ReleaseRequest request) {
        throw new UnsupportedOperationException("releaseHold");
    }

    default CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
        return CompletableFuture.completedFuture(releaseHold(request));
    }

    /** Immediate peer transfer (no hold); status {@link OperationStatus#COMMITTED}. */
    default PostingResult transfer(TransferRequest request) {
        throw new UnsupportedOperationException("transfer");
    }

    default CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
        return CompletableFuture.completedFuture(transfer(request));
    }

    /** Open (HELD) holds for a buyer, newest first. */
    default java.util.List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
        throw new UnsupportedOperationException("listOpenHolds");
    }

    // ---------------------------------------------------------------------------------------------
    // B-238 token-bound async charge/source/grant entry points (design §3.1). Production Core
    // re-verifies the AuthorizedOperationToken scope, epochs, and expected payload hash at TX
    // begin; every default below throws UnsupportedOperationException (fail-closed) so test
    // doubles that only implement the pre-B-238 surface keep compiling unchanged.
    // ---------------------------------------------------------------------------------------------

    /**
     * Token-bound sink charge (player debit + {@code system:sink} credit). Requires a {@code
     * CHARGE_NEW_PURCHASE} token whose expected hash matches this charge; completes after COMMIT.
     */
    default CompletableFuture<PostingResult> chargeCurrencyAsync(ChargeCurrencyRequest request) {
        throw new UnsupportedOperationException("chargeCurrencyAsync");
    }

    /**
     * Token-bound source reward (system mint to player). Requires a token bound to the matching
     * sell/refund contract; completes after COMMIT.
     */
    default CompletableFuture<PostingResult> sourceCurrencyAsync(SourceCurrencyRequest request) {
        throw new UnsupportedOperationException("sourceCurrencyAsync");
    }

    /**
     * Atomic sink charge + AVAILABLE entitlement creation in a single Core TX (the currency-side
     * twin of {@code OperationService.executeSinkEntitlementAsync}). The verified item payload must
     * equal the contract's canonical payload; a token or payload mismatch charges nothing.
     */
    default CompletableFuture<ChargeAndGrantResult> chargeCurrencyAndGrantEntitlementAsync(
            ChargeAndGrantEntitlementRequest request) {
        throw new UnsupportedOperationException("chargeCurrencyAndGrantEntitlementAsync");
    }

    /** Token-bound sink charge request. */
    record ChargeCurrencyRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            Money amount,
            AuthorizedOperationToken authToken,
            ControlContext controlContext,
            String reason) {

        public ChargeCurrencyRequest {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(authToken, "authToken");
            Objects.requireNonNull(controlContext, "controlContext");
            reason = reason == null ? "" : reason;
        }
    }

    /** Token-bound source reward request. */
    record SourceCurrencyRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            Money amount,
            AuthorizedOperationToken authToken,
            ControlContext controlContext,
            String reason) {

        public SourceCurrencyRequest {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(authToken, "authToken");
            Objects.requireNonNull(controlContext, "controlContext");
            reason = reason == null ? "" : reason;
        }
    }

    /** Atomic charge+grant request; {@code verifiedItem} must match the token's expected payload. */
    record ChargeAndGrantEntitlementRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            Money amount,
            VerifiedItemPayload verifiedItem,
            AuthorizedOperationToken authToken,
            ControlContext controlContext) {

        public ChargeAndGrantEntitlementRequest {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(verifiedItem, "verifiedItem");
            Objects.requireNonNull(authToken, "authToken");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /** Charge+grant verdict carrying both the operation id and the created entitlement id. */
    record ChargeAndGrantResult(
            FuguErrorCode errorCode,
            Optional<OperationId> operationId,
            Optional<String> entitlementId,
            boolean replay) {

        public static ChargeAndGrantResult ok(
                OperationId operationId, String entitlementId, boolean replay) {
            return new ChargeAndGrantResult(
                    FuguErrorCode.OK,
                    Optional.of(operationId),
                    Optional.ofNullable(entitlementId),
                    replay);
        }

        public static ChargeAndGrantResult error(FuguErrorCode code) {
            return new ChargeAndGrantResult(code, Optional.empty(), Optional.empty(), false);
        }
    }

    record OpenHold(
            OperationId operationId,
            PlayerId buyerId,
            PlayerId sellerId,
            Money amount,
            String reason) {}

    record BalanceRequest(PlayerId playerId, CurrencyId currencyId, ControlContext controlContext) {}

    record BalanceResult(FuguErrorCode errorCode, Optional<Money> balance) {
        public static BalanceResult ok(Money balance) {
            return new BalanceResult(FuguErrorCode.OK, Optional.of(balance));
        }

        public static BalanceResult error(FuguErrorCode code) {
            return new BalanceResult(code, Optional.empty());
        }
    }

    record PostingRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            AccountId sinkAccountId,
            Money amount,
            ControlContext controlContext,
            String reason) {}

    record HoldRequest(
            IdempotencyKey idempotencyKey,
            PlayerId buyerId,
            PlayerId sellerId,
            Money amount,
            ControlContext controlContext,
            String reason,
            Optional<String> quoteId) {
        public HoldRequest {
            quoteId = quoteId == null ? Optional.empty() : quoteId;
        }

        public HoldRequest(
                IdempotencyKey idempotencyKey,
                PlayerId buyerId,
                PlayerId sellerId,
                Money amount,
                ControlContext controlContext,
                String reason) {
            this(idempotencyKey, buyerId, sellerId, amount, controlContext, reason, Optional.empty());
        }
    }

    record CaptureRequest(
            IdempotencyKey idempotencyKey, OperationId holdOperationId, ControlContext controlContext) {}

    record ReleaseRequest(
            IdempotencyKey idempotencyKey, OperationId holdOperationId, ControlContext controlContext) {}

    record TransferRequest(
            IdempotencyKey idempotencyKey,
            PlayerId fromPlayerId,
            PlayerId toPlayerId,
            Money amount,
            ControlContext controlContext,
            String reason) {}

    /**
     * B-279 read-only sink-charge lookup request (design §3.6 / Fix-5 §4.5). {@code currencyId}
     * is required (non-null, non-blank after trimming; stored trimmed) and is the ledger currency
     * of the original charge (e.g. {@code fugu_coin}); there is no unspecified-currency mode.
     * {@code sinkAccountId} and
     * {@code amountMinor} are payload components an implementation re-hashes, together with the
     * explicit {@code currencyId} only, to verify the stored operation belongs to this charge;
     * {@code reason} is the charge reason. An implementation must confirm the explicit {@code
     * currencyId} matches the lookup target: a different currency (or any other payload mismatch)
     * is fail-closed {@link ChargeLookupResult.Status#PAYLOAD_MISMATCH}, never a currency derived
     * from the stored postings, the sink account, or any fixture currency.
     */
    record ChargeLookupRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            String currencyId,
            String sinkAccountId,
            long amountMinor,
            String reason) {
        public ChargeLookupRequest {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(playerId, "playerId");
            if (currencyId == null) {
                throw new IllegalArgumentException("currencyId is required");
            }
            currencyId = currencyId.trim();
            if (currencyId.isEmpty()) {
                throw new IllegalArgumentException("currencyId is required");
            }
            sinkAccountId = sinkAccountId == null ? "" : sinkAccountId;
            reason = reason == null ? "" : reason;
        }
    }

    /** B-279 read-only sink-charge lookup verdict (design §3.6). */
    record ChargeLookupResult(
            Status status,
            Optional<OperationId> operationId,
            Optional<OperationStatus> operationStatus) {

        public enum Status {
            FOUND,
            NOT_FOUND,
            PAYLOAD_MISMATCH,
            UNSUPPORTED,
            ERROR
        }

        public ChargeLookupResult {
            Objects.requireNonNull(status, "status");
            operationId = operationId == null ? Optional.empty() : operationId;
            operationStatus = operationStatus == null ? Optional.empty() : operationStatus;
        }

        public static ChargeLookupResult found(OperationId operationId, OperationStatus operationStatus) {
            return new ChargeLookupResult(
                    Status.FOUND,
                    Optional.ofNullable(operationId),
                    Optional.ofNullable(operationStatus));
        }

        public static ChargeLookupResult notFound() {
            return new ChargeLookupResult(Status.NOT_FOUND, Optional.empty(), Optional.empty());
        }

        public static ChargeLookupResult payloadMismatch() {
            return new ChargeLookupResult(
                    Status.PAYLOAD_MISMATCH, Optional.empty(), Optional.empty());
        }

        public static ChargeLookupResult unsupported() {
            return new ChargeLookupResult(Status.UNSUPPORTED, Optional.empty(), Optional.empty());
        }

        public static ChargeLookupResult error() {
            return new ChargeLookupResult(Status.ERROR, Optional.empty(), Optional.empty());
        }
    }

    record PostingResult(
            FuguErrorCode errorCode,
            Optional<OperationId> operationId,
            Optional<OperationStatus> status,
            boolean replay) {
        public static PostingResult ok(OperationId operationId, OperationStatus status, boolean replay) {
            return new PostingResult(
                    FuguErrorCode.OK, Optional.of(operationId), Optional.of(status), replay);
        }

        public static PostingResult committed(OperationId operationId, boolean replay) {
            return ok(operationId, OperationStatus.COMMITTED, replay);
        }

        public static PostingResult held(OperationId operationId, boolean replay) {
            return ok(operationId, OperationStatus.HELD, replay);
        }

        public static PostingResult released(OperationId operationId, boolean replay) {
            return ok(operationId, OperationStatus.RELEASED, replay);
        }

        public static PostingResult error(FuguErrorCode code) {
            return new PostingResult(code, Optional.empty(), Optional.empty(), false);
        }
    }
}
