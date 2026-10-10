package dev.fugu.contracts.ids;

import java.util.Objects;

public record ClaimAttemptId(String value) {
    public ClaimAttemptId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("ClaimAttemptId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
