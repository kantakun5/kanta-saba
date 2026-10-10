package dev.fugu.bags;

import java.util.Locale;
import java.util.Optional;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

/** D-036 rarity table. Slot counts and virtual stack caps are the source of truth. */
public enum BagRarity {
    COMMON(9, 512L, "コモン", NamedTextColor.GRAY, 21001),
    UNCOMMON(18, 2_048L, "アンコモン", NamedTextColor.GREEN, 21002),
    RARE(27, 8_192L, "レア", NamedTextColor.AQUA, 21003),
    EPIC(36, 32_768L, "エピック", NamedTextColor.LIGHT_PURPLE, 21004),
    LEGENDARY(54, 131_072L, "レジェンダリー", NamedTextColor.GOLD, 21005);

    private final int slots;
    private final long maxStack;
    private final String jaName;
    private final TextColor color;
    private final int customModelData;

    BagRarity(int slots, long maxStack, String jaName, TextColor color, int customModelData) {
        this.slots = slots;
        this.maxStack = maxStack;
        this.jaName = jaName;
        this.color = color;
        this.customModelData = customModelData;
    }

    public int slots() {
        return slots;
    }

    public long maxStack() {
        return maxStack;
    }

    public String jaName() {
        return jaName;
    }

    public TextColor color() {
        return color;
    }

    public int customModelData() {
        return customModelData;
    }

    public int inventorySize() {
        return slots;
    }

    public static Optional<BagRarity> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
