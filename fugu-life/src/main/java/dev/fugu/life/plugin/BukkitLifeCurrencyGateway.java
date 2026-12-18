package dev.fugu.life.plugin;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
 * Core currency payouts for {@link LifePayoutDispatcher} (B-245b Slice 1):
 * sends the outbox net amount through the async Source posting entry point
 * under the outbox idempotency key. Only a committed OK result confirms;
 * an explicit invalid-argument error is a permanent rejection; every other
 * outcome (not ready, unknown commit, maintenance, nulls, exceptions) stays
 * retryable-unknown so the dispatcher re-inquires with the same key. This
 * gateway never throws out of {@link #sendReward}.
 */
public final class BukkitLifeCurrencyGateway implements LifePayoutDispatcher.PayoutGateway {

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
            String idempotencyKey, UUID playerId, long netMinor, String payoutKind,
            String businessId) {
        try {
            if (idempotencyKey == null || playerId == null || !isReady()) {
                return retryable();
            }
            Optional<CurrencyService> currency = ledgerGateway.currencyService();
            Optional<ControlContext> context = ledgerGateway.activeControlContext();
            if (currency == null || currency.isEmpty() || context == null || context.isEmpty()) {
                return retryable();
            }
            CurrencyService.PostingRequest request = new CurrencyService.PostingRequest(
                    new IdempotencyKey("fugu-life:" + idempotencyKey),
                    new PlayerId(playerId.toString()),
                    new AccountId("unused:sink"),
                    Money.ofMinor(new CurrencyId(currencyId), netMinor),
                    context.get(),
                    "fugu_life_payout:" + payoutKind);
            CompletableFuture<CurrencyService.PostingResult> future =
                    currency.get().postSourceRewardAsync(request);
            if (future == null) {
                return retryable();
            }
            return future.handle((res, err) -> {
                if (err != null || res == null) {
                    return retryReply();
                }
                if (res.errorCode() == FuguErrorCode.OK
                        && res.status().orElse(null) == OperationStatus.COMMITTED) {
                    return new LifePayoutDispatcher.GatewayReply(
                            LifePayoutDispatcher.GatewayOutcome.COMMITTED,
                            res.operationId().map(OperationId::value).orElse(null));
                }
                if (res.errorCode() == FuguErrorCode.INVALID_ARGUMENT) {
                    return new LifePayoutDispatcher.GatewayReply(
                            LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED,
                            res.operationId().map(OperationId::value).orElse(null));
                }
                return retryReply();
            });
        } catch (RuntimeException ex) {
            return retryable();
        }
    }

    private static LifePayoutDispatcher.GatewayReply retryReply() {
        return new LifePayoutDispatcher.GatewayReply(
                LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, null);
    }

    private static CompletableFuture<LifePayoutDispatcher.GatewayReply> retryable() {
        return CompletableFuture.completedFuture(retryReply());
    }
}
