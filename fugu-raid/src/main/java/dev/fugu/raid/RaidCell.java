package dev.fugu.raid;

/**
 * 3D grid coordinate (floor, x, z) of one module, optionally carrying P5 floor theme and room
 * template ID.
 *
 * <p>Equality and hashing intentionally depend only on {@code (floor, x, z)} so coordinate-keyed
 * maps and legacy P2/P3/P4 lookups remain 100% compatible.
 */
public record RaidCell(int floor, int x, int z, RaidFloorTheme theme, String templateId) {
    /** Legacy 3D coordinate constructor defaulting {@code theme} and {@code templateId} to null. */
    public RaidCell(int floor, int x, int z) {
        this(floor, x, z, null, null);
    }

    /** Legacy 2D constructor defaulting floor to 0 (1F) and {@code theme}/{@code templateId} to null. */
    public RaidCell(int x, int z) {
        this(0, x, z, null, null);
    }

    public RaidCell plus(RaidDirection direction) {
        return new RaidCell(floor, x + direction.dx(), z + direction.dz());
    }

    /** Returns a copy of this coordinate tagged with the given P5 theme and template ID. */
    public RaidCell withTemplate(RaidFloorTheme theme, String templateId) {
        return new RaidCell(floor, x, z, theme, templateId);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RaidCell that)) {
            return false;
        }
        return floor == that.floor && x == that.x && z == that.z;
    }

    @Override
    public int hashCode() {
        int result = floor;
        result = 31 * result + x;
        result = 31 * result + z;
        return result;
    }
}
