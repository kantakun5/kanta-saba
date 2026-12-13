package dev.fugu.cooking.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Placeable utensils (5 types; the cauldron is a vanilla block).
 * {@code id} is stored in PDC {@code CookingKeys.UTENSIL_ID} ({@code utensil_id}).
 */
public enum UtensilType {
    IRON_SKILLET("iron_skillet", "鉄フライパン", DishStation.SKILLET, "iron_skillet", "iron_skillet_toss", 500L),
    CUTTING_BOARD("cutting_board", "檜まな板＆包丁台", DishStation.CUTTING_BOARD, "cutting_board", "cutting_board_active", 500L),
    STONE_OVEN("stone_oven", "レンガ石窯オーブン", DishStation.STONE_OVEN, "stone_oven", "stone_oven_baking", 800L),
    CAFE_COUNTER("cafe_counter", "喫茶・スイーツ台", DishStation.CAFE_COUNTER, "cafe_counter", "cafe_counter_active", 400L),
    SMOKER_HEARTH("smoker_hearth", "囲炉裏・燻製器", DishStation.SMOKER_HEARTH, "smoker_hearth", "smoker_hearth_smoking", 600L);

    private static final Map<String, UtensilType> BY_ID;
    private static final Map<DishStation, UtensilType> BY_STATION;

    static {
        Map<String, UtensilType> byId = new LinkedHashMap<>();
        Map<DishStation, UtensilType> byStation = new LinkedHashMap<>();
        for (UtensilType value : values()) {
            byId.put(value.id, value);
            byStation.put(value.station, value);
        }
        BY_ID = Collections.unmodifiableMap(byId);
        BY_STATION = Collections.unmodifiableMap(byStation);
    }

    private final String id;
    private final String displayName;
    private final DishStation station;
    private final String idleModelId;
    private final String activeModelId;
    private final long defaultPriceCoins;

    UtensilType(
            String id,
            String displayName,
            DishStation station,
            String idleModelId,
            String activeModelId,
            long defaultPriceCoins) {
        this.id = id;
        this.displayName = displayName;
        this.station = station;
        this.idleModelId = idleModelId;
        this.activeModelId = activeModelId;
        this.defaultPriceCoins = Math.max(0L, defaultPriceCoins);
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public DishStation station() {
        return station;
    }

    public String idleModelId() {
        return idleModelId;
    }

    public String activeModelId() {
        return activeModelId;
    }

    public long defaultPriceCoins() {
        return defaultPriceCoins;
    }

    public static Optional<UtensilType> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String norm = id.strip().toLowerCase(Locale.ROOT);
        if (norm.startsWith("utensil:")) {
            norm = norm.substring("utensil:".length());
        }
        UtensilType direct = BY_ID.get(norm);
        if (direct != null) {
            return Optional.of(direct);
        }
        try {
            return Optional.of(UtensilType.valueOf(norm.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public static Optional<UtensilType> byStation(DishStation station) {
        if (station == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_STATION.get(station));
    }
}
