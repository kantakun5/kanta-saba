package dev.fugu.contracts.state;

public enum CasinoWagerStatus {
    QUOTED,
    STAKED,
    RESOLVED,
    PAID,
    REFUNDED,
    CANCELLED,
    EXPIRED,
    MANUAL_REVIEW;

    public static final String NAMESPACE = "casino_wager_status";
    public static final int ENUM_VERSION = 1;

    public static CasinoWagerStatus parseExact(String raw) {
        return StateParse.parseRaw(CasinoWagerStatus.class, NAMESPACE, raw);
    }

    public static CasinoWagerStatus parseExact(String namespace, int enumVersion, String value) {
        return StateParse.parse(CasinoWagerStatus.class, NAMESPACE, ENUM_VERSION, namespace, enumVersion, value);
    }

    public static CasinoWagerStatus parseExact(NamespacedState state) {
        return parseExact(state.namespace(), state.enumVersion(), state.value());
    }

    public NamespacedState toNamespaced() {
        return new NamespacedState(NAMESPACE, ENUM_VERSION, name());
    }
}
