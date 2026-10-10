package dev.fugu.contracts.ids;

import java.util.Objects;

public record CurrencyId(String value) {
    public CurrencyId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("CurrencyId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
