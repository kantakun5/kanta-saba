package dev.fugu.contracts.ids;

import java.util.Objects;

public record DeploymentId(String value) {
    public DeploymentId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("DeploymentId must not be blank");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
