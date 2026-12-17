package dev.fugu.fishing.core;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Shared attributes of one fish species: id, Japanese display name, rarity and
 * coarse habitat tags. Fishing-specific data (price, size, weather, ...) lives in
 * {@code fugu-fishing} only.
 */
public record FishCoreSpecies(
        String id, String jaName, FishCoreRarity rarity, Set<FishCoreHabitat> habitats) {

    public FishCoreSpecies {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(jaName, "jaName");
        Objects.requireNonNull(rarity, "rarity");
        Objects.requireNonNull(habitats, "habitats");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (jaName.isBlank()) {
            throw new IllegalArgumentException("jaName must not be blank");
        }
        if (habitats.isEmpty()) {
            throw new IllegalArgumentException("habitats must not be empty");
        }
        habitats = Collections.unmodifiableSet(EnumSet.copyOf(habitats));
    }

    public boolean hasHabitat(FishCoreHabitat habitat) {
        Objects.requireNonNull(habitat, "habitat");
        return habitats.contains(habitat);
    }
}
