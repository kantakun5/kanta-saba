package dev.fugu.hub;

import java.util.Locale;

/**
 * One of the nine player-facing {@code /menu} categories.
 *
 * <p>{@code material} is a Bukkit Material name; {@code background} is the Companion
 * progress-tile background key ({@code stone}, {@code husbandry}, {@code adventure},
 * {@code nether}, {@code end}).
 */
public record HubCategory(
        String id,
        String title,
        String shortTitle,
        String material,
        String background,
        String description,
        boolean opOnly) {

    public HubCategory(
            String id,
            String title,
            String shortTitle,
            String material,
            String background,
            String description) {
        this(id, title, shortTitle, material, background, description, false);
    }

    /** Companion item icon id, for example {@code minecraft:sunflower}. */
    public String icon() {
        return "minecraft:" + material.toLowerCase(Locale.ROOT);
    }
}
