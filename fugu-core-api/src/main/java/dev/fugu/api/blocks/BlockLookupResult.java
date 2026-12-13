package dev.fugu.api.blocks;

import java.util.Objects;

/**
 * Result of a synchronous snapshot lookup.
 * Invariants: FOUND carries a non-null value; every other status carries null, so a caller
 * can never accidentally use a stale value for an unloaded/unknown/tombstone block.
 */
public record BlockLookupResult<T>(LookupStatus status, T value) {
    public BlockLookupResult {
        Objects.requireNonNull(status, "status");
        if (status == LookupStatus.FOUND && value == null) {
            throw new IllegalArgumentException("FOUND requires a non-null value");
        }
        if (status != LookupStatus.FOUND && value != null) {
            throw new IllegalArgumentException("non-FOUND results must not carry a value");
        }
    }

    public static <T> BlockLookupResult<T> found(T value) {
        return new BlockLookupResult<>(LookupStatus.FOUND, Objects.requireNonNull(value, "value"));
    }

    public static <T> BlockLookupResult<T> notFound() {
        return new BlockLookupResult<>(LookupStatus.NOT_FOUND, null);
    }

    public static <T> BlockLookupResult<T> unloaded() {
        return new BlockLookupResult<>(LookupStatus.UNLOADED, null);
    }

    public static <T> BlockLookupResult<T> unknown() {
        return new BlockLookupResult<>(LookupStatus.UNKNOWN, null);
    }

    public static <T> BlockLookupResult<T> deletedTombstone() {
        return new BlockLookupResult<>(LookupStatus.DELETED_TOMBSTONE, null);
    }

    public boolean isFound() {
        return status == LookupStatus.FOUND;
    }

    public boolean isNotFound() {
        return status == LookupStatus.NOT_FOUND;
    }

    /** UNLOADED / UNKNOWN / DELETED_TOMBSTONE: the identified block must fail closed. */
    public boolean isFailClosedRequired() {
        return status.isFailClosedRequired();
    }

    public T requireFoundValue() {
        if (!isFound()) {
            throw new IllegalStateException("lookup did not find a value: " + status);
        }
        return value;
    }
}
