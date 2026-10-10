package dev.fugu.contracts.state;

public enum OperationStatus {
    REQUESTED,
    HELD,
    PENDING,
    COMMITTED,
    RELEASED,
    REJECTED,
    UNKNOWN,
    QUARANTINED;

    public static final String NAMESPACE = "operation_status";
    public static final int ENUM_VERSION = 1;

    public static OperationStatus parseExact(String raw) {
        return StateParse.parseRaw(OperationStatus.class, NAMESPACE, raw);
    }

    public static OperationStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(OperationStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static OperationStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
