package dev.fugu.api.currency;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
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
