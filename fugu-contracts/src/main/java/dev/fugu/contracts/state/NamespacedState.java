package dev.fugu.contracts.state;

import java.util.Locale;
import java.util.Objects;

public record NamespacedState(String namespace, int enumVersion, String value) {
    public NamespacedState {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(value, "value");
        if (namespace.isBlank() || value.isBlank()) {
            throw new IllegalArgumentException("namespace/value must not be blank");
        }
        if (!value.equals(value.toUpperCase(Locale.ROOT)) || !value.chars().allMatch(c -> c >= 'A' && c <= 'Z' || c == '_')) {
            throw new IllegalArgumentException("value must be uppercase ASCII with underscores: " + value);
        }
        if (enumVersion < 1) {
            throw new IllegalArgumentException("enumVersion must be >= 1");
        }
    }
}
