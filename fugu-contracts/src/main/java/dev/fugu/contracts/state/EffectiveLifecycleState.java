package dev.fugu.contracts.state;

public enum EffectiveLifecycleState {
    MAINTENANCE,
    ACTIVE;

    public static final String NAMESPACE = "effective_lifecycle_state";
    public static final int ENUM_VERSION = 1;

    public static EffectiveLifecycleState parseExact(String raw) {
        return StateParse.parseRaw(EffectiveLifecycleState.class, NAMESPACE, raw);
    }

    public static EffectiveLifecycleState parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(
                EffectiveLifecycleState.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static EffectiveLifecycleState parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
