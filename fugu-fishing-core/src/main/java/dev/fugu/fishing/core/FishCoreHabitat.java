package dev.fugu.fishing.core;

/**
 * Coarse habitat classification shared across modules.
 *
 * <p>Derived from the fishing spawn conditions: {@code NETHER_LAVA} habitats map to
 * {@link #NETHER_LAVA}, {@code END_WATER} habitats map to {@link #END}, and every
 * overworld habitat (river/ocean/cave/swamp/jungle/frozen/...) maps to
 * {@link #OVERWORLD}. A species carries every applicable tag.
 */
public enum FishCoreHabitat {
    OVERWORLD,
    NETHER_LAVA,
    END
}
