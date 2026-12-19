package dev.fugu.qol.spi;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Real {@link DragonCorePort} over the registered {@code FuguCore} services (Q-16, B-243a
 * section 4.4 (2)): {@link ControlPlaneService#status()} supplies the exact
 * {@code ControlContext} bound into the payout record, and
 * {@link CurrencyService#postSourceRewardAsync} performs the SOURCE posting. Services are
 * re-resolved through the {@code ServicesManager} on every call so late registration works.
 *
 * <p>Fail-closed everywhere: no registered service, a non-{@code OK} / non-{@code ACTIVE}
 * status, or any exception reads as inactive ({@code UNPAID_CORE_INACTIVE} in the dragon
 * service) or an exceptionally completed posting (quarantined as
 * {@code UNKNOWN_NEEDS_REVIEW} by the caller). This class is only loaded when {@code FuguCore}
 * is present (see {@link QolSpiInstaller}).
 */
public final class CoreDragonPort implements DragonCorePort {

    public static final String CURRENCY_ID = "fugu_coin";

    private final Supplier<ControlPlaneService> controlSupplier;
    private final Supplier<CurrencyService> currencySupplier;

    /** Production form: services resolved via the Bukkit {@code ServicesManager} per call. */
    public CoreDragonPort() {
        this(
                () -> lookup(ControlPlaneService.class),
                () -> lookup(CurrencyService.class));
    }

    /** Seam form for tests (fake services). */
    public CoreDragonPort(
            Supplier<ControlPlaneService> controlSupplier, Supplier<CurrencyService> currencySupplier) {
        this.controlSupplier = controlSupplier;
        this.currencySupplier = currencySupplier;
    }

    /**
     * Resolves a service only through its actual {@code ServicesManager} registration, and
     * only when the registering plugin is the enabled {@code FuguCore} plugin. Anything else
     * (unregistered, foreign provider, disabled core) reads as unavailable (fail-closed).
     */
    static <T> T lookup(Class<T> serviceType) {
        try {
            if (serviceType == null || Bukkit.getServer() == null || Bukkit.getServicesManager() == null) {
                return null;
            }
            RegisteredServiceProvider<T> registration = Bukkit.getServicesManager().getRegistration(serviceType);
            if (registration == null) {
                return null;
            }
            Plugin registrant = registration.getPlugin();
            if (registrant == null || !"FuguCore".equals(registrant.getName()) || !registrant.isEnabled()) {
                return null;
            }
            return registration.getProvider();
        } catch (Throwable ex) {
            return null;
        }
    }

    @Override
    public ControlStatus status() {
        try {
            ControlPlaneService control = controlSupplier == null ? null : controlSupplier.get();
            if (control == null) {
                return ControlStatus.inactive("CORE_UNAVAILABLE");
            }
            ControlPlaneService.StatusResult result = control.status();
            if (result == null || result.errorCode() == null) {
                return ControlStatus.inactive("CORE_INACTIVE");
            }
            if (!result.errorCode().isOk()
                    || result.localState() != CoreLocalState.ACTIVE
                    || result.adoptedContext() == null
                    || result.adoptedContext().isEmpty()) {
                return ControlStatus.inactive(result.errorCode().name());
            }
            ControlContext context = result.adoptedContext().get();
            if (context.deploymentId() == null
                    || context.deploymentId().value() == null
                    || context.deploymentId().value().isBlank()) {
                return ControlStatus.inactive("CORE_INACTIVE");
            }
            return ControlStatus.active(
                    new CoreControlContext(context.deploymentId().value(), context.controlEpoch()));
        } catch (Throwable ex) {
            return ControlStatus.inactive("CORE_UNAVAILABLE");
        }
    }

    @Override
    public CompletableFuture<PostingResponse> postSourceRewardAsync(PostingRequest request) {
        if (request == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("posting request is null"));
        }
        try {
            CurrencyService currency = currencySupplier == null ? null : currencySupplier.get();
            if (currency == null) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("FuguCore CurrencyService unavailable (fail-closed)"));
            }
            CurrencyService.PostingRequest coreRequest = toCoreRequest(request);
            CompletableFuture<CurrencyService.PostingResult> future =
                    currency.postSourceRewardAsync(coreRequest);
            if (future == null) {
                return CompletableFuture.failedFuture(new IllegalStateException("core returned null future"));
            }
            return future.thenApply(CoreDragonPort::toResponse);
        } catch (Throwable ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    static CurrencyService.PostingRequest toCoreRequest(PostingRequest request) {
        Objects.requireNonNull(request, "request");
        UUID playerUuid = Objects.requireNonNull(request.playerUuid(), "playerUuid");
        CoreControlContext context = Objects.requireNonNull(request.context(), "context");
        String sink = request.sinkAccountId() == null || request.sinkAccountId().isBlank()
                ? "unused:sink"
                : request.sinkAccountId().strip();
        return new CurrencyService.PostingRequest(
                new IdempotencyKey(request.idempotencyKey()),
                new PlayerId(playerUuid.toString()),
                new AccountId(sink),
                Money.ofMinor(new CurrencyId(CURRENCY_ID), request.amountMinor()),
                new ControlContext(new DeploymentId(context.deploymentId()), context.controlEpoch()),
                request.reason() == null ? "" : request.reason());
    }

    static PostingResponse toResponse(CurrencyService.PostingResult result) {
        if (result == null || result.errorCode() == null) {
            return PostingResponse.error("COMMIT_UNKNOWN");
        }
        return new PostingResponse(
                result.errorCode().name(),
                result.operationId().map(id -> id.value()),
                result.status().map(status -> status.name()),
                result.replay());
    }
}
