package dev.fugu.contracts.state;

public enum ControlTransitionStatus {
    REQUESTED,
    FENCING,
    DRAINING,
    MAINTENANCE_READY,
    ACTIVE_READY,
    FAILED,
    STOPPED_UNVERIFIED;

    public static final String NAMESPACE = "control_transition_status";
    public static final int ENUM_VERSION = 1;

    public static ControlTransitionStatus parseExact(String raw) {
        return StateParse.parseRaw(ControlTransitionStatus.class, NAMESPACE, raw);
    }

    public static ControlTransitionStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(
                ControlTransitionStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static ControlTransitionStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
