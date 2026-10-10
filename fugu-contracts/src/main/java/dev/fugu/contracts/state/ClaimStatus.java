package dev.fugu.contracts.state;

public enum ClaimStatus {
    CLAIMING,
    PENDING_RETRY,
    DELIVERED,
    CLAIMED,
    UNKNOWN,
    QUARANTINED;

    public static final String NAMESPACE = "claim_status";
    public static final int ENUM_VERSION = 1;

    public static ClaimStatus parseExact(String raw) {
        return StateParse.parseRaw(ClaimStatus.class, NAMESPACE, raw);
    }

    public static ClaimStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(ClaimStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static ClaimStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
