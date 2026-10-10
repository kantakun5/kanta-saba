package dev.fugu.vault;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * VaultUnlocked compatibility facade. Synchronous write methods fail closed (D-017).
 */
public final class VaultBridgeEconomy {
    private final CurrencyService currencyService;
    private final CurrencyId currencyId;
    private final int scale;

    public VaultBridgeEconomy(CurrencyService currencyService, CurrencyId currencyId, int scale) {
        this.currencyService = Objects.requireNonNull(currencyService, "currencyService");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        if (scale < 0) {
            throw new IllegalArgumentException("scale must be >= 0");
        }
        this.scale = scale;
    }

    public BigDecimal getBalance(PlayerId playerId, ControlContext controlContext) {
        CurrencyService.BalanceResult result =
                currencyService.getBalance(new CurrencyService.BalanceRequest(playerId, currencyId, controlContext));
        if (!result.errorCode().isOk() || result.balance().isEmpty()) {
            throw new IllegalStateException("balance read failed: " + result.errorCode());
        }
        return VaultAmountConverter.toMajorExact(result.balance().get().amountMinor(), scale);
    }

    /**
     * Fail-closed: main-thread synchronous deposit waiting on COMMIT is outside compatibility scope.
     */
    public boolean depositSync(PlayerId playerId, BigDecimal amount) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(amount, "amount");
        VaultAmountConverter.toMinorExact(amount, scale); // validate exactness first
        VaultSyncWriteGuard.depositPlayerSyncForbidden();
        return false;
    }

    /**
     * Fail-closed: main-thread synchronous withdraw waiting on COMMIT is outside compatibility scope.
     */
    public boolean withdrawSync(PlayerId playerId, BigDecimal amount) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(amount, "amount");
        VaultAmountConverter.toMinorExact(amount, scale);
        VaultSyncWriteGuard.withdrawPlayerSyncForbidden();
        return false;
    }

    public CompletableFuture<FuguErrorCode> depositAsyncUnsupported() {
        return CompletableFuture.completedFuture(FuguErrorCode.PERMISSION_DENIED);
    }
}
