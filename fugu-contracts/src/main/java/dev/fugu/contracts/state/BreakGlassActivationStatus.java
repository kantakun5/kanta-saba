package dev.fugu.contracts.state;

public enum BreakGlassActivationStatus {
    UNUSED,
    CONSUMED,
    EXPIRED,
    CANCELLED;

    public static final String NAMESPACE = "break_glass_activation_status";
    public static final int ENUM_VERSION = 1;

    public static BreakGlassActivationStatus parseExact(String raw) {
        return StateParse.parseRaw(BreakGlassActivationStatus.class, NAMESPACE, raw);
    }

    public static BreakGlassActivationStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(
                BreakGlassActivationStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static BreakGlassActivationStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
