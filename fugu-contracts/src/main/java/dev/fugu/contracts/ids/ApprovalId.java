package dev.fugu.contracts.ids;

import java.util.Objects;

public record ApprovalId(String value) {
    public ApprovalId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("ApprovalId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
