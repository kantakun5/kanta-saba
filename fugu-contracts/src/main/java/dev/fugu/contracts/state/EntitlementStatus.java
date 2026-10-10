package dev.fugu.contracts.state;

public enum EntitlementStatus {
    AVAILABLE,
    FULFILLED,
    CANCELLED,
    EXPIRED;

    public static final String NAMESPACE = "entitlement_status";
    public static final int ENUM_VERSION = 1;

    public static EntitlementStatus parseExact(String raw) {
        return StateParse.parseRaw(EntitlementStatus.class, NAMESPACE, raw);
    }

    public static EntitlementStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(EntitlementStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static EntitlementStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
