package dev.fugu.raid;

/** Grid coordinate of one module. */
public record RaidCell(int x, int z) {
    public RaidCell plus(RaidDirection direction) {
        return new RaidCell(x + direction.dx(), z + direction.dz());
    }
}
