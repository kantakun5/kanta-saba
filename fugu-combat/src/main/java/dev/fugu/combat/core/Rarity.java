package dev.fugu.combat.core;

import java.util.Locale;
import net.kyori.adventure.text.format.NamedTextColor;

/** Skill item rarity. Rarity = stat lines + unique-effect tier. */
public enum Rarity {
    COMMON("common", "コモン", NamedTextColor.GRAY, 0, 1.00, 0),
    RARE("rare", "レア", NamedTextColor.GREEN, 1, 1.05, 1),
    EPIC("epic", "エピック", NamedTextColor.LIGHT_PURPLE, 2, 1.10, 2),
    LEGENDARY("legendary", "レジェンド", NamedTextColor.GOLD, 4, 1.15, 3);

    private final String id;
    private final String display;
    private final NamedTextColor color;
    private final int statLines;
    private final double multiplier;
    private final int uniqueTier;

    Rarity(
            String id,
            String display,
            NamedTextColor color,
            int statLines,
            double multiplier,
            int uniqueTier) {
        this.id = id;
        this.display = display;
        this.color = color;
        this.statLines = statLines;
        this.multiplier = multiplier;
        this.uniqueTier = uniqueTier;
    }

    public String id() {
        return id;
    }

    public String display() {
        return display;
    }

    public NamedTextColor color() {
        return color;
    }

    public int statLines() {
        return statLines;
    }

    public double multiplier() {
        return multiplier;
    }

    /** 0 = none, 1 = I, 2 = II, 3 = III. */
    public int uniqueTier() {
        return uniqueTier;
    }

    public boolean atLeast(Rarity other) {
        return ordinal() >= other.ordinal();
    }

    public static Rarity fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return COMMON;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        for (Rarity rarity : values()) {
            if (rarity.id.equals(key) || rarity.name().equalsIgnoreCase(key)) {
                return rarity;
            }
        }
        return COMMON;
    }
}
