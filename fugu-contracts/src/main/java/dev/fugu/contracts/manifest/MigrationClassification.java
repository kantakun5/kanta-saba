package dev.fugu.contracts.manifest;

public enum MigrationClassification {
    NONE,
    COMPATIBLE,
    STATEFUL;

    public static MigrationClassification parseExact(String value) {
        if (value == null) {
            throw new IllegalArgumentException("MigrationClassification value must not be null");
        }
        for (MigrationClassification item : values()) {
            if (item.name().equals(value)) {
                return item;
            }
        }
        throw new IllegalArgumentException("unknown MigrationClassification: " + value);
    }
}
