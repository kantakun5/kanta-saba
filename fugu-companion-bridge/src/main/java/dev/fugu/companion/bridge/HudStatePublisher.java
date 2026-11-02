package dev.fugu.companion.bridge;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleSupplier;

/**
 * Publishes TPS/MSPT + absolute balance_minor snapshots with a monotonic sequence.
 */
public final class HudStatePublisher {
    private final CurrencyService currencyService;
    private final CurrencyId currencyId;
    private final int amountContractVersion;
    private final int displayMetadataVersion;
    private final DoubleSupplier tpsSupplier;
    private final DoubleSupplier msptSupplier;
    private final AtomicLong sequence = new AtomicLong();

    public HudStatePublisher(
            CurrencyService currencyService,
            CurrencyId currencyId,
            int amountContractVersion,
            int displayMetadataVersion,
            DoubleSupplier tpsSupplier,
            DoubleSupplier msptSupplier) {
        this.currencyService = Objects.requireNonNull(currencyService, "currencyService");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        if (amountContractVersion < 1 || displayMetadataVersion < 1) {
            throw new IllegalArgumentException("versions must be >= 1");
        }
        this.amountContractVersion = amountContractVersion;
        this.displayMetadataVersion = displayMetadataVersion;
        this.tpsSupplier = Objects.requireNonNull(tpsSupplier, "tpsSupplier");
        this.msptSupplier = Objects.requireNonNull(msptSupplier, "msptSupplier");
    }

    public StateS2C snapshot(PlayerId playerId, ControlContext controlContext) {
        CurrencyService.BalanceResult balance =
                currencyService.getBalance(new CurrencyService.BalanceRequest(playerId, currencyId, controlContext));
        long balanceMinor = balance.balance().map(m -> m.amountMinor()).orElse(0L);
        return snapshotWithBalance(balanceMinor);
    }

    /** Builds a snapshot from an already-cached balance; never touches SQLite. */
    public StateS2C snapshotWithBalance(long balanceMinor) {
        long seq = sequence.incrementAndGet();
        return new StateS2C(
                seq,
                tpsSupplier.getAsDouble(),
                msptSupplier.getAsDouble(),
                currencyId.value(),
                balanceMinor,
                amountContractVersion,
                displayMetadataVersion);
    }

    public long currentSequence() {
        return sequence.get();
    }
}
