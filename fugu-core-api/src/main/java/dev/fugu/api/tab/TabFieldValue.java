package dev.fugu.api.tab;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Immutable masked value of one {@link TabFieldKind}.
 *
 * <p>Only {@link TabState#VISIBLE} carries a payload. {@link TabState#HIDDEN} and every other
 * non-visible state carry neither text nor number, so a hidden value cannot leak by accident.
 * {@code updatedAtEpochMs} is kept for every state so callers can decide whether a snapshot is
 * still fresh. A visible value must have a positive timestamp.
 */
public record TabFieldValue(
        TabFieldKind kind,
        TabState state,
        String textValue,
        Long numberValue,
        long updatedAtEpochMs) {

    public TabFieldValue {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        if (updatedAtEpochMs < 0) {
            throw new IllegalArgumentException("updatedAtEpochMs must be >= 0");
        }
        if (state == TabState.VISIBLE) {
            if ((textValue == null) == (numberValue == null)) {
                throw new IllegalArgumentException(
                        "VISIBLE needs exactly one text or number value for " + kind);
            }
            if (updatedAtEpochMs == 0) {
                throw new IllegalArgumentException("VISIBLE needs a positive updatedAtEpochMs");
            }
            if (textValue != null) {
                if (kind.valueType() != TabFieldKind.ValueType.TEXT) {
                    throw new IllegalArgumentException(kind + " is numeric, not text");
                }
                if (textValue.isBlank()) {
                    throw new IllegalArgumentException("VISIBLE text must not be blank");
                }
            } else if (kind.valueType() != TabFieldKind.ValueType.NUMBER) {
                throw new IllegalArgumentException(kind + " is text, not numeric");
            }
        } else if (textValue != null || numberValue != null) {
            throw new IllegalArgumentException(state + " must not carry a value for " + kind);
        }
    }

    public static TabFieldValue visibleText(TabFieldKind kind, String text, long updatedAtEpochMs) {
        return new TabFieldValue(kind, TabState.VISIBLE, text, null, updatedAtEpochMs);
    }

    public static TabFieldValue visibleNumber(
            TabFieldKind kind, long number, long updatedAtEpochMs) {
        return new TabFieldValue(kind, TabState.VISIBLE, null, number, updatedAtEpochMs);
    }

    public static TabFieldValue hidden(TabFieldKind kind, long updatedAtEpochMs) {
        return withoutValue(kind, TabState.HIDDEN, updatedAtEpochMs);
    }

    public static TabFieldValue unknown(TabFieldKind kind, long updatedAtEpochMs) {
        return withoutValue(kind, TabState.UNKNOWN, updatedAtEpochMs);
    }

    public static TabFieldValue unavailable(TabFieldKind kind, long updatedAtEpochMs) {
        return withoutValue(kind, TabState.UNAVAILABLE, updatedAtEpochMs);
    }

    public static TabFieldValue unsupported(TabFieldKind kind, long updatedAtEpochMs) {
        return withoutValue(kind, TabState.UNSUPPORTED, updatedAtEpochMs);
    }

    public static TabFieldValue none(TabFieldKind kind, long updatedAtEpochMs) {
        return withoutValue(kind, TabState.NONE, updatedAtEpochMs);
    }

    /** Builds a non-visible value. {@link TabState#VISIBLE} is rejected. */
    public static TabFieldValue withoutValue(
            TabFieldKind kind, TabState state, long updatedAtEpochMs) {
        if (state == TabState.VISIBLE) {
            throw new IllegalArgumentException("VISIBLE requires a payload");
        }
        return new TabFieldValue(kind, state, null, null, updatedAtEpochMs);
    }

    public Optional<String> text() {
        return Optional.ofNullable(textValue);
    }

    public OptionalLong number() {
        return numberValue == null ? OptionalLong.empty() : OptionalLong.of(numberValue);
    }

    public boolean hasValue() {
        return state == TabState.VISIBLE;
    }

    /**
     * True only for a visible value whose timestamp is in the past and within {@code ttlMillis}.
     * Non-visible states and future timestamps are not fresh.
     */
    public boolean isFresh(long nowEpochMs, long ttlMillis) {
        if (ttlMillis < 0) {
            throw new IllegalArgumentException("ttlMillis must be >= 0");
        }
        if (!hasValue()) {
            return false;
        }
        long age = nowEpochMs - updatedAtEpochMs;
        return age >= 0 && age <= ttlMillis;
    }
}
