package dev.fugu.contracts.ids;

import java.util.Objects;

public record ClientContractId(String value) {
    public ClientContractId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("ClientContractId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
