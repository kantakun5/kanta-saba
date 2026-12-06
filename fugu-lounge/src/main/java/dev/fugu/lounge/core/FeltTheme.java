package dev.fugu.lounge.core;

import java.util.Locale;

/** Billiard table felt cloth theme matching the 3D resource pack variants. */
public enum FeltTheme {
    GREEN("クラシック緑", "green"),
    NAVY("ロイヤル紺", "navy"),
    WINE("ワイン赤", "wine");

    private final String displayName;
    private final String key;

    FeltTheme(String displayName, String key) {
        this.displayName = displayName;
        this.key = key;
    }

    public String displayName() {
        return displayName;
    }

    public String key() {
        return key;
    }

    public FeltTheme next() {
        FeltTheme[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static FeltTheme parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return GREEN;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "navy", "royal_navy", "blue" -> NAVY;
            case "wine", "red", "burgundy" -> WINE;
            default -> GREEN;
        };
    }
}
