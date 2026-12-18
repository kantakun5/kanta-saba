package dev.fugu.life.plugin;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.life.payout.LifePayoutDispatcher;

/**
 * Core currency payouts for {@link LifePayoutDispatcher} (B-245b Slice 1;
 * Slice 2A adds the treasury leg): the outbox net amount goes to the player
 * through the async Source posting entry point under
 * {@code fugu-life:<idempotencyKey>} (reason {@code fugu_life_payout:<kind>}),
 * and a positive treasury amount additionally goes to the treasury account
 * under {@code fugu-life:<idempotencyKey>:treasury} (reason
 * {@code fugu_life_tax_treasury}). Each leg maps like Slice 1: only a
 * committed OK result confirms that leg, an explicit invalid-argument error
 * is a permanent rejection, every other outcome (not ready, unknown commit,
 * maintenance, nulls, exceptions) stays retryable-unknown. Legs combine as:
 * any permanent rejection dominates (with the rejecting leg's operation id),
 * all legs committed confirms (player leg's operation id preferred), anything
 * else stays retryable-unknown so the dispatcher re-inquires with the same
 * keys. This gateway never throws out of {@link #sendReward}.
 */
public final class BukkitLifeCurrencyGateway implements LifePayoutDispatcher.PayoutGateway {

    // Same treasury account as Jobs DEFAULT_TREASURY and
    // CurrencyCore.SYSTEM_TREASURY_PLAYER_ID; referenced by value only.
    private static final String TREASURY_PLAYER_ID = "00000000-0000-0000-0000-000000000001";
    private static final String TREASURY_REASON = "fugu_life_tax_treasury";

    /** Test seam for the two Core services this gateway needs. */
    interface LedgerGateway {
        Optional<CurrencyService> currencyService();

        Optional<ControlContext> activeControlContext();
    }

    private final JavaPlugin plugin;
    private final String currencyId;
    private final LedgerGateway ledgerGateway;

    /** Production gateway resolving Core services through Bukkit per call. */
    public BukkitLifeCurrencyGateway(JavaPlugin plugin, String currencyId) {
        this(plugin, currencyId, new LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                RegisteredServiceProvider<CurrencyService> rsp =
                        Bukkit.getServicesManager().getRegistration(CurrencyService.class);
                if (rsp == null) {
                    return Optional.empty();
                }
                return Optional.ofNullable(rsp.getProvider());
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                RegisteredServiceProvider<ControlPlaneService> rsp =
                        Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
                if (rsp == null) {
                    return Optional.empty();
                }
                ControlPlaneService provider = rsp.getProvider();
                if (provider == null) {
                    return Optional.empty();
                }
                ControlPlaneService.StatusResult status = provider.status();
                if (status == null || status.errorCode() != FuguErrorCode.OK
                        || status.localState() != CoreLocalState.ACTIVE
                        || status.adoptedContext() == null
                        || status.adoptedContext().isEmpty()) {
                    return Optional.empty();
                }
                return status.adoptedContext();
            }
        });
    }

    BukkitLifeCurrencyGateway(JavaPlugin plugin, String currencyId, LedgerGateway ledgerGateway) {
        this.plugin = plugin;
        this.currencyId = currencyId == null || currencyId.isBlank()
                ? LifePluginSettings.DEFAULT_CURRENCY_ID : currencyId.trim();
        this.ledgerGateway = Objects.requireNonNull(ledgerGateway, "ledgerGateway");
    }

    @Override
    public boolean isReady() {
        try {
            Optional<CurrencyService> currency = ledgerGateway.currencyService();
            Optional<ControlContext> context = ledgerGateway.activeControlContext();
            return currency != null && currency.isPresent()
                    && context != null && context.isPresent();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    @Override
    public CompletableFuture<LifePayoutDispatcher.GatewayReply> sendReward(
            String idempotencyKey, UUID playerId, long netMinor, long treasuryMinor,
            String payoutKind, String businessId) {
        try {
            if (idempotencyKey == null || idempotencyKey.isBlank()
                    || netMinor < 0L || treasuryMinor < 0L
                    || (netMinor > 0L && playerId == null)) {
                return retryable();
            }
            if (netMinor == 0L && treasuryMinor == 0L) {
                return completed(LifePayoutDispatcher.GatewayOutcome.COMMITTED, null);
            }
            if (!isReady()) {
                return retryable();
            }
            Optional<CurrencyService> currency = ledgerGateway.currencyService();
            Optional<ControlContext> context = ledgerGateway.activeControlContext();
            if (currency == null || currency.isEmpty() || context == null || context.isEmpty()) {
                return retryable();
            }
            CurrencyService service = currency.get();
            ControlContext controlContext = context.get();
            // Each leg issues in its own guard so one leg's synchronous failure
            // never blocks the other leg.
            CompletableFuture<LifePayoutDispatcher.GatewayReply> playerLeg = null;
            if (netMinor > 0L) {
                playerLeg = issueLeg(service, () -> new CurrencyService.PostingRequest(
                        new IdempotencyKey("fugu-life:" + idempotencyKey),
                        new PlayerId(playerId.toString()),
                        new AccountId("unused:sink"),
                        Money.ofMinor(new CurrencyId(currencyId), netMinor),
                        controlContext,
                        "fugu_life_payout:" + payoutKind));
            }
            CompletableFuture<LifePayoutDispatcher.GatewayReply> treasuryLeg = null;
            if (treasuryMinor > 0L) {
                treasuryLeg = issueLeg(service, () -> new CurrencyService.PostingRequest(
                        new IdempotencyKey("fugu-life:" + idempotencyKey + ":treasury"),
                        new PlayerId(TREASURY_PLAYER_ID),
                        new AccountId("unused:sink"),
                        Money.ofMinor(new CurrencyId(currencyId), treasuryMinor),
                        controlContext,
                        TREASURY_REASON));
            }
            if (playerLeg == null) {
                return treasuryLeg;
            }
            if (treasuryLeg == null) {
                return playerLeg;
            }
            return playerLeg.thenCombine(treasuryLeg, BukkitLifeCurrencyGateway::combineLegs);
        } catch (RuntimeException ex) {
            return retryable();
        }
    }

    /**
     * Issues one posting leg; synchronous failures, a null future and failed
     * futures all degrade to a completed retryable reply so the leg future
     * itself never completes exceptionally.
     */
    private static CompletableFuture<LifePayoutDispatcher.GatewayReply> issueLeg(
            CurrencyService currency,
            Supplier<CurrencyService.PostingRequest> requestSupplier) {
        CompletableFuture<CurrencyService.PostingResult> future;
        try {
            future = currency.postSourceRewardAsync(requestSupplier.get());
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(retryReply());
        }
        if (future == null) {
            return CompletableFuture.completedFuture(retryReply());
        }
        return future.handle((res, err) -> mapLeg(res, err))
                .exceptionally(err -> retryReply());
    }

    /** Slice 1 per-leg mapping; never throws inside the handle callback. */
    private static LifePayoutDispatcher.GatewayReply mapLeg(
            CurrencyService.PostingResult res, Throwable err) {
        try {
            if (err != null || res == null) {
                return retryReply();
            }
            String operationId = res.operationId() == null ? null
                    : res.operationId().map(OperationId::value).orElse(null);
            if (res.errorCode() == FuguErrorCode.OK && res.status() != null
                    && res.status().orElse(null) == OperationStatus.COMMITTED) {
                return new LifePayoutDispatcher.GatewayReply(
                        LifePayoutDispatcher.GatewayOutcome.COMMITTED, operationId);
            }
            if (res.errorCode() == FuguErrorCode.INVALID_ARGUMENT) {
                return new LifePayoutDispatcher.GatewayReply(
                        LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED, operationId);
            }
            return retryReply();
        } catch (RuntimeException ex) {
            return retryReply();
        }
    }

    /**
     * Two-leg synthesis: any permanent rejection dominates (operation id from
     * the rejecting leg, player leg preferred); all legs committed confirms
     * (player leg's operation id preferred, treasury leg's as fallback);
     * anything else stays retryable-unknown.
     */
    private static LifePayoutDispatcher.GatewayReply combineLegs(
            LifePayoutDispatcher.GatewayReply player,
            LifePayoutDispatcher.GatewayReply treasury) {
        LifePayoutDispatcher.GatewayOutcome playerOutcome =
                player == null ? null : player.outcome();
        LifePayoutDispatcher.GatewayOutcome treasuryOutcome =
                treasury == null ? null : treasury.outcome();
        if (playerOutcome == LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED
                || treasuryOutcome == LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED) {
            String operationId = null;
            if (playerOutcome == LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED) {
                operationId = player.operationId();
            }
            if (operationId == null
                    && treasuryOutcome == LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED) {
                operationId = treasury.operationId();
            }
            return new LifePayoutDispatcher.GatewayReply(
                    LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED, operationId);
        }
        if (playerOutcome == LifePayoutDispatcher.GatewayOutcome.COMMITTED
                && treasuryOutcome == LifePayoutDispatcher.GatewayOutcome.COMMITTED) {
            String operationId = player.operationId() != null
                    ? player.operationId() : treasury.operationId();
            return new LifePayoutDispatcher.GatewayReply(
                    LifePayoutDispatcher.GatewayOutcome.COMMITTED, operationId);
        }
        return retryReply();
    }

    private static LifePayoutDispatcher.GatewayReply retryReply() {
        return new LifePayoutDispatcher.GatewayReply(
                LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, null);
    }

    private static CompletableFuture<LifePayoutDispatcher.GatewayReply> retryable() {
        return CompletableFuture.completedFuture(retryReply());
    }

    private static CompletableFuture<LifePayoutDispatcher.GatewayReply> completed(
            LifePayoutDispatcher.GatewayOutcome outcome, String operationId) {
        return CompletableFuture.completedFuture(
                new LifePayoutDispatcher.GatewayReply(outcome, operationId));
    }
}
