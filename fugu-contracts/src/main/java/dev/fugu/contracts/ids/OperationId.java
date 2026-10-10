package dev.fugu.contracts.ids;

import java.util.Objects;

public record OperationId(String value) {
    public OperationId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("OperationId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
