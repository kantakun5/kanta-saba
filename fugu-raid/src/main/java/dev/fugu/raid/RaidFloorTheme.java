package dev.fugu.raid;

/** Floor theme used by multi-floor P5 modular raid layouts. */
public enum RaidFloorTheme {
    FACILITY,
    ARCHIVE,
    VAULT_FORGE;

    /**
     * Resolves the P5 floor theme for a multi-floor raid.
     *
     * <p>Returns {@code null} when {@code floorCount < 2} so the legacy single-floor path remains
     * untouched.
     */
    public static RaidFloorTheme forFloor(int floor, int floorCount) {
        if (floorCount < 2) {
            return null;
        }
        if (floor < 0 || floor >= floorCount) {
            throw new IllegalArgumentException(
                    "floor out of range: " + floor + " (floorCount=" + floorCount + ")");
        }
        if (floor == 0) {
            return FACILITY;
        }
        if (floor == floorCount - 1) {
            return VAULT_FORGE;
        }
        return ARCHIVE;
    }
}
