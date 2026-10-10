package dev.fugu.contracts.manifest;

public enum BomParticipation {
    REQUIRED_SERVER,
    REQUIRED_CLIENT,
    OPTIONAL_BRIDGE,
    FORBIDDEN;

    public static BomParticipation parseExact(String value) {
        if (value == null) {
            throw new IllegalArgumentException("BomParticipation value must not be null");
        }
        for (BomParticipation item : values()) {
            if (item.name().equals(value)) {
                return item;
            }
        }
        throw new IllegalArgumentException("unknown BomParticipation: " + value);
    }
}
