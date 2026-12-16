package dev.fugu.life.skill;

/**
 * Pure protection-query snapshot (spec 3.6.5). Defaults must never be permissive:
 * an unregistered provider or a non-positive epoch is a denial upstream.
 */
public record ProtectionQueryResult(boolean providerRegistered, boolean allowed,
                                    long protectionEpoch, String reasonCode) {

    public ProtectionQueryResult {
        if (protectionEpoch < 0) {
            throw new IllegalArgumentException("protectionEpoch must be >= 0: " + protectionEpoch);
        }
        if (reasonCode == null || reasonCode.isEmpty()) {
            throw new IllegalArgumentException("reasonCode must be non-empty");
        }
    }

    public static ProtectionQueryResult allowed(long protectionEpoch) {
        return new ProtectionQueryResult(true, true, protectionEpoch, "OK");
    }

    public static ProtectionQueryResult denied(long protectionEpoch) {
        return new ProtectionQueryResult(true, false, protectionEpoch, "DENIED_PROTECTION");
    }

    public static ProtectionQueryResult notRegistered() {
        return new ProtectionQueryResult(false, false, 0L, "DENIED_PROTECTION_PROVIDER_MISSING");
    }
}
