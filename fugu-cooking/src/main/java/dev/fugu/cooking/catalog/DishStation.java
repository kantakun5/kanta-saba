package dev.fugu.cooking.catalog;

/** Cooking station types. */
public enum DishStation {
    CAULDRON("ポイポイ大釜"),
    SKILLET("鉄フライパン");

    private final String displayName;

    DishStation(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
