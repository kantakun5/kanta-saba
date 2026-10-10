package dev.fugu.contracts.state;

public enum ApprovalStatus {
    UNUSED,
    CONSUMED,
    EXPIRED,
    CANCELLED;

    public static final String NAMESPACE = "approval_status";
    public static final int ENUM_VERSION = 1;

    public static ApprovalStatus parseExact(String raw) {
        return StateParse.parseRaw(ApprovalStatus.class, NAMESPACE, raw);
    }

    public static ApprovalStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(ApprovalStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static ApprovalStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
