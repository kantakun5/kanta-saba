package dev.fugu.tv.purchase;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Core API adapter completed via :fugu-core-api services only. The sole access to
 * FuguCorePlugin#currencyId()/currencyScale() goes through constant-pool-isolated
 * reflection. TV-side API-entry counters prove only calls through this adapter;
 * they never claim Core-internal totals or other plugins' writes.
 */
public final class TvEconomyBridge {

    public record Services(
            CurrencyService currency,
            OperationService operation,
            EntitlementService entitlement,
            ControlPlaneService control,
            TraderStateService trader,
            ItemTradeLogService tradeLog) {}

    public record BootApiInvocations(long charge, long fund, long rewardMail, long refund) {}

    private final Supplier<Services> services;
    private final Supplier<Object> fuguCorePlugin;
    private final AtomicLong chargeApiInvocations = new AtomicLong();
    private final AtomicLong fundApiInvocations = new AtomicLong();
    private final AtomicLong rewardMailApiInvocations = new AtomicLong();
    private final AtomicLong refundApiInvocations = new AtomicLong();

    public TvEconomyBridge(Supplier<Services> services, Supplier<Object> fuguCorePlugin) {
        this.services = services;
        this.fuguCorePlugin = fuguCorePlugin;
    }

    private Services svc() {
        try {
            return services == null ? null : services.get();
        } catch (Throwable e) {
            return null;
        }
    }

    public Optional<ControlPlaneService.StatusResult> controlStatus() {
        Services s = svc();
        if (s == null || s.control() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(s.control().status());
    }

    public Optional<ControlContext> adoptedContextIfActive() {
        return controlStatus()
                .filter(r -> r.errorCode() == FuguErrorCode.OK && r.localState() == CoreLocalState.ACTIVE)
                .flatMap(ControlPlaneService.StatusResult::adoptedContext);
    }

    public boolean controlActive() {
        return adoptedContextIfActive().isPresent();
    }

    /** Reflection-isolated FuguCore currency/scale agreement (fugu_coin / 2 only). */
    public boolean fuguCoreCurrencyMatches() {
        Object plugin = fuguCorePlugin == null ? null : safeGet(fuguCorePlugin);
        if (plugin == null) {
            return false;
        }
        Optional<Object> currency = TvPluginReflection.invokeNoArg(plugin, "currencyId");
        Optional<Object> scale = TvPluginReflection.invokeNoArg(plugin, "currencyScale");
        boolean currencyOk = currency.isPresent() && "fugu_coin".equals(String.valueOf(currency.get()));
        boolean scaleOk = scale.isPresent() && scale.get() instanceof Number n && n.longValue() == 2L;
        return currencyOk && scaleOk;
    }

    private static Object safeGet(Supplier<Object> supplier) {
        try {
            return supplier.get();
        } catch (Throwable e) {
            return null;
        }
    }

    public CurrencyService.BalanceResult getBalance(PlayerId player, CurrencyId currency, ControlContext ctx) {
        Services s = svc();
        if (s == null || s.currency() == null) {
            return CurrencyService.BalanceResult.error(FuguErrorCode.INTERNAL);
        }
        CurrencyService.BalanceResult r = s.currency().getBalance(new CurrencyService.BalanceRequest(player, currency, ctx));
        return r == null ? CurrencyService.BalanceResult.error(FuguErrorCode.INTERNAL) : r;
    }

    /** Sink charge. Counter increments ONLY at this actual API entry (never pre-incremented on dispatch grant). */
    public CurrencyService.PostingResult chargeSink(CurrencyService.PostingRequest request, long timeoutMs) {
        Services s = svc();
        if (s == null || s.currency() == null) {
            throw new IllegalStateException("CurrencyService unavailable");
        }
        chargeApiInvocations.incrementAndGet();
        try {
            return s.currency().postSinkChargeAsync(request).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("charge interrupted", e);
        } catch (Exception e) {
            throw new RuntimeException("charge failed", e);
        }
    }

    public CurrencyService.PostingResult fundSource(CurrencyService.PostingRequest request, long timeoutMs) {
        Services s = svc();
        if (s == null || s.currency() == null) {
            throw new IllegalStateException("CurrencyService unavailable");
        }
        fundApiInvocations.incrementAndGet();
        try {
            return s.currency().postSourceRewardAsync(request).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("fund interrupted", e);
        } catch (Exception e) {
            throw new RuntimeException("fund failed", e);
        }
    }

    /** Mail (entitlement right) creation. Runs on tv-core-io; caller handles exceptions as indeterminate. */
    public OperationService.OperationResult executeRewardMail(OperationService.RewardOperationRequest request) {
        Services s = svc();
        if (s == null || s.operation() == null) {
            throw new IllegalStateException("OperationService unavailable");
        }
        rewardMailApiInvocations.incrementAndGet();
        return s.operation().executeReward(request);
    }

    /** Diagnostic only: never used to finalize, resend, or refund. */
    public OperationService.OperationResult getOperationStatus(dev.fugu.contracts.ids.OperationId operationId) {
        Services s = svc();
        if (s == null || s.operation() == null) {
            return OperationService.OperationResult.error(FuguErrorCode.INTERNAL);
        }
        OperationService.OperationResult r = s.operation().getStatus(operationId);
        return r == null ? OperationService.OperationResult.error(FuguErrorCode.INTERNAL) : r;
    }

    public EntitlementService.MailboxResult listMailbox(PlayerId player, ControlContext ctx) {
        Services s = svc();
        if (s == null || s.entitlement() == null) {
            return EntitlementService.MailboxResult.error(FuguErrorCode.INTERNAL);
        }
        EntitlementService.MailboxResult r = s.entitlement().listMailbox(new EntitlementService.MailboxRequest(player, ctx));
        return r == null ? EntitlementService.MailboxResult.error(FuguErrorCode.INTERNAL) : r;
    }

    public BootApiInvocations bootApiInvocations() {
        return new BootApiInvocations(
                chargeApiInvocations.get(), fundApiInvocations.get(),
                rewardMailApiInvocations.get(), refundApiInvocations.get());
    }

    public long chargeApiInvocations() { return chargeApiInvocations.get(); }
    public long fundApiInvocations() { return fundApiInvocations.get(); }
    public long rewardMailApiInvocations() { return rewardMailApiInvocations.get(); }
    /** Always 0 in Wave 2A: auto-refund is physically sealed and no refund entry exists. */
    public long refundApiInvocations() { return refundApiInvocations.get(); }
}
