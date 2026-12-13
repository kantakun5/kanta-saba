package dev.fugu.cooking.catalog;

/** Cooking station types (all 6 stations in B-185 v2). */
public enum DishStation {
    CAULDRON("ポイポイ大釜"),
    SKILLET("鉄フライパン"),
    CUTTING_BOARD("檜まな板＆包丁台"),
    STONE_OVEN("レンガ石窯オーブン"),
    CAFE_COUNTER("喫茶・スイーツ台"),
    SMOKER_HEARTH("囲炉裏・燻製器");

    private final String displayName;

    DishStation(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
