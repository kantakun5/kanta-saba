package dev.fugu.cooking.catalog;

/** Dish categories: the five standard categories plus the B-251 boss feast category. */
public enum DishCategory {
    JAPANESE_SEAFOOD("和食・海鮮"),
    HEARTY_MEAT("麺・ガッツリ肉"),
    EXPLORATION_WORK("探索・作業飯"),
    SWEETS_DRINKS("スイーツ・ドリンク"),
    FEAST_PLATTER("ごちそう大皿"),
    /** B-251 ボス料理「覇王の饗宴」（{@code boss-dishes.enabled} が ON のときのみ表示・調理可）。 */
    BOSS_FEAST("覇王の饗宴");

    private final String displayName;

    DishCategory(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
