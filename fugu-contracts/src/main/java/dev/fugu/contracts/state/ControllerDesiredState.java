package dev.fugu.contracts.state;

public enum ControllerDesiredState {
    MAINTENANCE,
    ACTIVE;

    public static final String NAMESPACE = "controller_desired_state";
    public static final int ENUM_VERSION = 1;

    public static ControllerDesiredState parseExact(String raw) {
        return StateParse.parseRaw(ControllerDesiredState.class, NAMESPACE, raw);
    }

    public static ControllerDesiredState parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(
                ControllerDesiredState.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static ControllerDesiredState parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
