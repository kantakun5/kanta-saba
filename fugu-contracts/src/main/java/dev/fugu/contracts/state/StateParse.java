package dev.fugu.contracts.state;

final class StateParse {
    private StateParse() {}

    static <E extends Enum<E>> E parse(
            Class<E> type,
            String expectedNamespace,
            int expectedVersion,
            String namespace,
            int enumVersion,
            String value) {
        if (!expectedNamespace.equals(namespace) || expectedVersion != enumVersion) {
            throw new IllegalArgumentException(
                    "namespace/version mismatch for "
                            + expectedNamespace
                            + ": got "
                            + namespace
                            + "/"
                            + enumVersion);
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(value)) {
                return constant;
            }
        }
        throw new IllegalArgumentException("Unknown " + expectedNamespace + " value: " + value);
    }

    static <E extends Enum<E>> E parseRaw(Class<E> type, String namespaceLabel, String raw) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(raw)) {
                return constant;
            }
        }
        throw new IllegalArgumentException("Unknown " + namespaceLabel + " value: " + raw);
    }
}
