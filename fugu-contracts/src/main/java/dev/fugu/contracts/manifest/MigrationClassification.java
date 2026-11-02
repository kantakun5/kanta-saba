package dev.fugu.contracts.manifest;

/** Manifest values use the kebab-case wire form from the platform schema. */
public enum MigrationClassification {
    BACKWARD_COMPATIBLE("backward-compatible"),
    VERIFIED_DOWN_MIGRATION("verified-down-migration"),
    IRREVERSIBLE("irreversible"),
    // Legacy names kept so older manifests keep validating.
    NONE("NONE"),
    COMPATIBLE("COMPATIBLE"),
    STATEFUL("STATEFUL");

    private final String wire;

    MigrationClassification(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public static MigrationClassification parseExact(String value) {
        if (value == null) {
            throw new IllegalArgumentException("MigrationClassification value must not be null");
        }
        for (MigrationClassification item : values()) {
            if (item.wire.equals(value) || item.name().equals(value)) {
                return item;
            }
        }
        throw new IllegalArgumentException("unknown MigrationClassification: " + value);
    }
}
