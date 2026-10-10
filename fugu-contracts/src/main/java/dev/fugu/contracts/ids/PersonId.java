package dev.fugu.contracts.ids;

import java.util.Objects;

public record PersonId(String value) {
    public PersonId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("PersonId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
