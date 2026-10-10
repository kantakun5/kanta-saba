package dev.fugu.signshop;

import net.kyori.adventure.text.format.NamedTextColor;

/** 販売 = chest sells to players / 買取 = chest buys from players. */
public enum ShopMode {
    SELL("販売", NamedTextColor.GREEN),
    BUY("買取", NamedTextColor.RED);

    private final String label;
    private final NamedTextColor color;

    ShopMode(String label, NamedTextColor color) {
        this.label = label;
        this.color = color;
    }

    public String label() {
        return label;
    }

    public NamedTextColor color() {
        return color;
    }

    public static ShopMode fromArg(String raw) {
        if (raw == null || raw.isBlank()) {
            return SELL;
        }
        return switch (raw.trim().toLowerCase()) {
            case "buy", "買取", "kaitori" -> BUY;
            case "sell", "販売", "hanbai" -> SELL;
            default -> throw new IllegalArgumentException("mode must be sell/buy (販売/買取)");
        };
    }

    public static ShopMode fromStored(String raw) {
        if (raw == null || raw.isBlank()) {
            return SELL;
        }
        try {
            return ShopMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return SELL;
        }
    }
}
