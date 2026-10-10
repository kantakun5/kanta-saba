package dev.fugu.contracts.ids;

import java.util.Objects;

public record EntitlementId(String value) {
    public EntitlementId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("EntitlementId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
