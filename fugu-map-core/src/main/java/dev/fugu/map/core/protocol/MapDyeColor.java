package dev.fugu.map.core.protocol;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Non-neon Minecraft dye presets (MINECRAFT-UI-DESIGN-SYSTEM.md section 2.5,
 * B-242a fixed 12-colour preset).
 */
public enum MapDyeColor {
    FOREST_GREEN("forest_green", 0xFF3A7D44),
    CRIMSON_RED("crimson_red", 0xFF8C2D38),
    ALCHEMY_PURPLE("alchemy_purple", 0xFF6E4494),
    FORGE_COPPER("forge_copper", 0xFF9E4B1E),
    STEEL_BLUE("steel_blue", 0xFF3E618C),
    WARM_AMBER("warm_amber", 0xFFA66321),
    ORE_TEAL("ore_teal", 0xFF247870),
    LAPIS_INDIGO("lapis_indigo", 0xFF3B4D9B),
    MOSS_GREEN("moss_green", 0xFF4E7A38),
    GOLD_OCHRE("gold_ochre", 0xFFB07D2B),
    ROSE_CLAY("rose_clay", 0xFF9C5368),
    SLATE_STONE("slate_stone", 0xFF5A626A);

    private final String id;
    private final int argb;

    MapDyeColor(String id, int argb) {
        this.id = id;
        this.argb = argb;
    }

    public String id() {
        return id;
    }

    public int argb() {
        return argb;
    }

    /** RGB without alpha. */
    public int rgb() {
        return argb & 0x00FFFFFF;
    }

    public static List<MapDyeColor> all() {
        return Arrays.asList(values());
    }

    public static Optional<MapDyeColor> findById(String id) {
        if (id == null || id.isEmpty()) {
            return Optional.empty();
        }
        for (MapDyeColor c : values()) {
            if (c.id.equals(id)) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    /** Strict lookup: unknown/null/blank ids are rejected. */
    public static MapDyeColor fromId(String id) {
        Objects.requireNonNull(id, "id");
        return findById(id).orElseThrow(() -> new IllegalArgumentException("Unknown dye color id: " + id));
    }

    /** Lenient lookup: unknown/null/blank ids fall back to {@link #FOREST_GREEN}. */
    public static MapDyeColor fromIdOrDefault(String id) {
        return findById(id).orElse(FOREST_GREEN);
    }

    public static boolean isValidId(String id) {
        return findById(id).isPresent();
    }
}
