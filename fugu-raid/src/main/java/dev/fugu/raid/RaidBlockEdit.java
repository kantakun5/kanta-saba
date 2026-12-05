package dev.fugu.raid;

import java.util.Objects;
import org.bukkit.Material;

/** Pure-data block placement instruction produced by module synthesis. */
public record RaidBlockEdit(int x, int y, int z, Material material, String blockDataSpec) {
    public RaidBlockEdit {
        Objects.requireNonNull(material, "material");
    }

    /** Legacy 4-argument constructor defaulting {@code blockDataSpec} to {@code null}. */
    public RaidBlockEdit(int x, int y, int z, Material material) {
        this(x, y, z, material, null);
    }

    /** Returns whether this edit carries an explicit BlockData specification string. */
    public boolean hasBlockDataSpec() {
        return blockDataSpec != null;
    }
}
