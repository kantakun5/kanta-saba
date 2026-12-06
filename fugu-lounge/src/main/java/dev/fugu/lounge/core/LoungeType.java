package dev.fugu.lounge.core;

import java.util.Locale;

/** Installed lounge furniture / game station types. */
public enum LoungeType {
    BILLIARDS("ビリヤード台"),
    DARTS("ダーツボード");

    private final String displayName;

    LoungeType(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public static LoungeType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "BILLIARDS", "POOL", "TABLE" -> BILLIARDS;
            case "DARTS", "DART", "DARTBOARD" -> DARTS;
            default -> null;
        };
    }
}
