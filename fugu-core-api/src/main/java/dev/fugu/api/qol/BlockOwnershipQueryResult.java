package dev.fugu.api.qol;

/**
 * Result of a {@link ProtectedBlockQuerySpi} ownership query.
 *
 * <p>Invariants enforced by the compact constructor: a non-{@code OWNED} verdict never carries an
 * owner plugin, and an {@code OWNED} verdict without an owner plugin is downgraded fail-closed to
 * {@link OwnershipKind#UNKNOWN}.
 */
public record BlockOwnershipQueryResult(OwnershipKind kind, String ownerPlugin, String reason) {
    public BlockOwnershipQueryResult {
        kind = kind == null ? OwnershipKind.UNKNOWN : kind;
        ownerPlugin = ownerPlugin == null ? "" : ownerPlugin.strip();
        reason = reason == null ? "" : reason;
        if (kind != OwnershipKind.OWNED) {
            ownerPlugin = "";
        } else if (ownerPlugin.isBlank()) {
            kind = OwnershipKind.UNKNOWN;
            ownerPlugin = "";
            if (reason.isBlank()) {
                reason = "owned without owner plugin";
            }
        }
    }

    public static BlockOwnershipQueryResult provenUnowned() {
        return provenUnowned("");
    }

    public static BlockOwnershipQueryResult provenUnowned(String reason) {
        return new BlockOwnershipQueryResult(OwnershipKind.PROVEN_UNOWNED, "", reason);
    }

    public static BlockOwnershipQueryResult owned(String ownerPlugin) {
        return owned(ownerPlugin, "");
    }

    /**
     * {@code OWNED} result, or fail-closed {@code UNKNOWN} when {@code ownerPlugin} is {@code null}
     * or blank (never throws for a missing owner).
     */
    public static BlockOwnershipQueryResult owned(String ownerPlugin, String reason) {
        if (ownerPlugin == null || ownerPlugin.isBlank()) {
            return unknown("ownerPlugin required");
        }
        return new BlockOwnershipQueryResult(OwnershipKind.OWNED, ownerPlugin, reason);
    }

    public static BlockOwnershipQueryResult unknown() {
        return unknown("");
    }

    public static BlockOwnershipQueryResult unknown(String reason) {
        return new BlockOwnershipQueryResult(OwnershipKind.UNKNOWN, "", reason);
    }
}
