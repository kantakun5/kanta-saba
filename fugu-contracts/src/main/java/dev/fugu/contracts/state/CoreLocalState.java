package dev.fugu.contracts.state;

public enum CoreLocalState {
    MAINTENANCE,
    ACTIVE;

    public static final String NAMESPACE = "core_local_state";
    public static final int ENUM_VERSION = 1;

    public static CoreLocalState parseExact(String raw) {
        return StateParse.parseRaw(CoreLocalState.class, NAMESPACE, raw);
    }

    public static CoreLocalState parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(CoreLocalState.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static CoreLocalState parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
