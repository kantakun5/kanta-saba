package dev.fugu.cooking.catalog;

/** Five standard dish categories (6 dishes each = 30 dishes). */
public enum DishCategory {
    JAPANESE_SEAFOOD("和食・海鮮"),
    HEARTY_MEAT("麺・ガッツリ肉"),
    EXPLORATION_WORK("探索・作業飯"),
    SWEETS_DRINKS("スイーツ・ドリンク"),
    FEAST_PLATTER("ごちそう大皿");

    private final String displayName;

    DishCategory(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
