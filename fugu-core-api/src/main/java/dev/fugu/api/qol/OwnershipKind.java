package dev.fugu.api.qol;

/** Ownership verdict returned by {@link ProtectedBlockQuerySpi} queries. */
public enum OwnershipKind {
    PROVEN_UNOWNED,
    OWNED,
    UNKNOWN
}
