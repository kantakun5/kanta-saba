package dev.fugu.tv.core.protocol;

import java.util.Objects;

/**
 * Wrapper for diagnostic code that must never render a secret value.
 * {@link #toString()} always returns {@code <REDACTED>}. This type is deliberately
 * not used as a field of any shared DTO; it exists only for redacted logging paths.
 */
public final class TvRedactedSecret {
    private final String value;

    private TvRedactedSecret(String value) {
        this.value = value;
    }

    public static TvRedactedSecret of(String value) {
        return new TvRedactedSecret(Objects.requireNonNull(value, "value"));
    }

    public static TvRedactedSecret redacted() {
        return new TvRedactedSecret("");
    }

    public boolean isPresent() {
        return !value.isEmpty();
    }

    /** Constant-shape comparison without exposing the wrapped value. */
    public boolean matches(String candidate) {
        if (candidate == null) {
            return false;
        }
        return value.equals(candidate);
    }

    @Override
    public String toString() {
        return "<REDACTED>";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TvRedactedSecret that && value.equals(that.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }
}
