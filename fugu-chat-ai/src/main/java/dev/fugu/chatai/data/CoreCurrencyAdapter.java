package dev.fugu.chatai.data;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Optional FuguCore currency reader (design section 4.8). This is the ONLY L3a class that
 * links {@code CurrencyService}/{@code ControlPlaneService} types; no Core type appears in
 * any other L3a public signature. Constructors store only the currency-id <em>string</em>:
 * no Core type is created, resolved or linked until {@link #balanceMinor(UUID)} runs inside
 * its {@code try/catch (LinkageError)} gate, so constructing this adapter (and therefore
 * {@code PlayerDataCollector}) can never fail on a missing/old Core — only the balance
 * section degrades.
 *
 * <p>Compatibility gate (fail-closed): Bukkit server present, both services registered with
 * non-null providers, {@code getBalance} present on the interface, control status
 * {@code OK + ACTIVE} with an adopted context, and an {@code OK} balance result whose money
 * currency matches the requested id. Missing/old/incompatible classes or a {@link LinkageError}
 * disable the adapter permanently; a merely absent/stopped service yields an empty result
 * for that call and is retried next time. Callers treat empty as "unavailable", never zero.
 *
 * <p>Modeled on {@code EconomyClient.activeEconomy()} (fugu-player-ux) and
 * {@code BukkitLifeCurrencyGateway} (fugu-life). The default currency id is
 * {@code fugu_coin} (see {@code LifePluginSettings.DEFAULT_CURRENCY_ID}).
 */
public final class CoreCurrencyAdapter {

    public static final String DEFAULT_CURRENCY_ID = "fugu_coin";

    /** Package-private test seam only; never part of any public signature. */
    record Resolved(CurrencyService service, ControlContext context) {}

    /** Signals a hard incompatibility (old API / class mismatch): the adapter disables itself. */
    private static final class IncompatibleCoreException extends RuntimeException {
        private IncompatibleCoreException(String message) {
            super(message);
        }
    }

    /** Currency-id text only; the Core {@code CurrencyId} type is built lazily per call. */
    private final String currencyIdValue;

    /** Test seam; {@code null} means production Bukkit resolution (also lazy, per call). */
    private final Supplier<Optional<Resolved>> resolver;

    private volatile boolean disabled;

    /** Production adapter resolving Core services through the Bukkit ServicesManager per call. */
    public CoreCurrencyAdapter() {
        this(DEFAULT_CURRENCY_ID, null);
    }

    public CoreCurrencyAdapter(String currencyId) {
        this(currencyId, null);
    }

    CoreCurrencyAdapter(String currencyId, Supplier<Optional<Resolved>> resolver) {
        this.currencyIdValue =
                currencyId == null || currencyId.isBlank()
                        ? DEFAULT_CURRENCY_ID
                        : currencyId.trim();
        this.resolver = resolver;
    }

    /**
     * Balance in minor units (scale 2 for {@code fugu_coin}); empty when unavailable. This
     * is the only entry point that creates Core types, resolves services or calls
     * {@code getBalance}, all inside the linkage gate below.
     */
    public Optional<Long> balanceMinor(UUID playerId) {
        if (playerId == null || disabled) {
            return Optional.empty();
        }
        try {
            CurrencyId currencyId = new CurrencyId(currencyIdValue);
            Optional<Resolved> resolved =
                    resolver != null ? resolver.get() : resolveFromBukkit();
            if (resolved == null || resolved.isEmpty()) {
                return Optional.empty();
            }
            Resolved active = resolved.get();
            CurrencyService.BalanceResult result =
                    active.service()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            active.context()));
            if (result == null
                    || result.errorCode() != FuguErrorCode.OK
                    || result.balance() == null
                    || result.balance().isEmpty()) {
                return Optional.empty();
            }
            Money money = result.balance().get();
            if (money == null || !currencyId.equals(money.currencyId())) {
                return Optional.empty();
            }
            return Optional.of(money.amountMinor());
        } catch (IncompatibleCoreException ex) {
            disabled = true;
            return Optional.empty();
        } catch (LinkageError ex) {
            disabled = true;
            return Optional.empty();
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** True once a hard incompatibility (old API / linkage failure) disabled this adapter. */
    public boolean isDisabled() {
        return disabled;
    }

    public String currencyId() {
        return currencyIdValue;
    }

    private static Optional<Resolved> resolveFromBukkit() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<CurrencyService> currencyRegistration =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        if (currencyRegistration == null) {
            return Optional.empty();
        }
        CurrencyService service = currencyRegistration.getProvider();
        if (service == null) {
            return Optional.empty();
        }
        RegisteredServiceProvider<ControlPlaneService> controlRegistration =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (controlRegistration == null) {
            return Optional.empty();
        }
        ControlPlaneService control = controlRegistration.getProvider();
        if (control == null) {
            return Optional.empty();
        }
        // 正規互換確認: the read method must exist on the linked interface.
        try {
            CurrencyService.class.getMethod("getBalance", CurrencyService.BalanceRequest.class);
        } catch (NoSuchMethodException ex) {
            throw new IncompatibleCoreException("CurrencyService#getBalance missing");
        }
        ControlPlaneService.StatusResult status = control.status();
        if (status == null
                || status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext() == null
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Resolved(service, status.adoptedContext().get()));
    }
}
