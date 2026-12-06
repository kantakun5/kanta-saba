package dev.fugu.raid;

/** Floor theme used by multi-floor P5 modular raid layouts. */
public enum RaidFloorTheme {
    FACILITY,
    ARCHIVE,
    VAULT_FORGE,
    ABYSS_SANCTUM;

    /**
     * Resolves the floor theme for a multi-floor raid:
     * <ul>
     *   <li>2F: {@code FACILITY -> VAULT_FORGE}
     *   <li>3F: {@code FACILITY -> ARCHIVE -> VAULT_FORGE}
     *   <li>4F+: {@code FACILITY -> ARCHIVE... -> VAULT_FORGE -> ABYSS_SANCTUM}
     * </ul>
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
        if (floorCount >= 4) {
            if (floor == floorCount - 1) {
                return ABYSS_SANCTUM;
            }
            if (floor == floorCount - 2) {
                return VAULT_FORGE;
            }
            return ARCHIVE;
        }
        if (floor == floorCount - 1) {
            return VAULT_FORGE;
        }
        return ARCHIVE;
    }
}
