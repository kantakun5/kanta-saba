package dev.fugu.playerux.plaza;

import java.util.Random;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.generator.ChunkGenerator;

/**
 * Fully empty chunk generator for the dedicated plaza world {@code fugu_hub} (B-304).
 * No noise/surface/caves/decorations/mobs/structures are ever generated; the plaza
 * architecture is materialized deterministically from {@link PlazaBlueprint} instead.
 */
public final class PlazaVoidGenerator extends ChunkGenerator {

    @Override
    public boolean shouldGenerateNoise() {
        return false;
    }

    @Override
    public boolean shouldGenerateSurface() {
        return false;
    }

    @Override
    public boolean shouldGenerateCaves() {
        return false;
    }

    @Override
    public boolean shouldGenerateDecorations() {
        return false;
    }

    @Override
    public boolean shouldGenerateMobs() {
        return false;
    }

    @Override
    public boolean shouldGenerateStructures() {
        return false;
    }

    @Override
    public Location getFixedSpawnLocation(World world, Random random) {
        return new Location(world, PlazaBlueprint.SPAWN_X, PlazaBlueprint.SPAWN_Y,
                PlazaBlueprint.SPAWN_Z, PlazaBlueprint.SPAWN_YAW, PlazaBlueprint.SPAWN_PITCH);
    }
}
