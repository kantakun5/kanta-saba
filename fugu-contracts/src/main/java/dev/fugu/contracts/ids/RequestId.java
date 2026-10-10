package dev.fugu.contracts.ids;

import java.util.Objects;

public record RequestId(String value) {
    public RequestId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("RequestId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
