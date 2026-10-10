package dev.fugu.contracts.money;

import dev.fugu.contracts.ids.CurrencyId;
import java.util.Objects;

public record Money(CurrencyId currencyId, long amountMinor) {
    public Money {
        Objects.requireNonNull(currencyId, "currencyId");
    }

    public static Money ofMinor(CurrencyId currencyId, long amountMinor) {
        return new Money(currencyId, amountMinor);
    }

    public Money add(Money other) {
        requireSameCurrency(other);
        return new Money(currencyId, Math.addExact(amountMinor, other.amountMinor));
    }

    public Money subtract(Money other) {
        requireSameCurrency(other);
        return new Money(currencyId, Math.subtractExact(amountMinor, other.amountMinor));
    }

    public boolean isPositive() {
        return amountMinor > 0;
    }

    public boolean isZero() {
        return amountMinor == 0;
    }

    private void requireSameCurrency(Money other) {
        Objects.requireNonNull(other, "other");
        if (!currencyId.equals(other.currencyId)) {
            throw new IllegalArgumentException("currency mismatch");
        }
    }
}
