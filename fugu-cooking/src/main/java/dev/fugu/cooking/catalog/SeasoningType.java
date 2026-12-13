package dev.fugu.cooking.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Optional coin-sink seasonings added alongside main ingredients. */
public enum SeasoningType {
    SECRET_DASHI("secret_dashi", "秘伝のダシ", 100L, 1, 0, false),
    SPECIAL_SPICE("special_spice", "特選スパイス", 200L, 1, 15, false),
    GOLD_LEAF("gold_leaf", "金箔トッピング", 500L, 0, 0, true);

    private static final Map<String, SeasoningType> BY_ID;

    static {
        Map<String, SeasoningType> map = new LinkedHashMap<>();
        for (SeasoningType value : values()) {
            map.put(value.id, value);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private final String id;
    private final String displayName;
    private final long priceCoins;
    private final int qualityBonus;
    private final int durationBonusPercent;
    private final boolean forceThreeStars;

    SeasoningType(
            String id,
            String displayName,
            long priceCoins,
            int qualityBonus,
            int durationBonusPercent,
            boolean forceThreeStars) {
        this.id = id;
        this.displayName = displayName;
        this.priceCoins = priceCoins;
        this.qualityBonus = qualityBonus;
        this.durationBonusPercent = durationBonusPercent;
        this.forceThreeStars = forceThreeStars;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public long priceCoins() {
        return priceCoins;
    }

    public int qualityBonus() {
        return qualityBonus;
    }

    public int durationBonusPercent() {
        return durationBonusPercent;
    }

    public boolean forceThreeStars() {
        return forceThreeStars;
    }

    public String modelId() {
        return "seasoning_" + id;
    }

    public String token() {
        return "seasoning:" + id;
    }

    public static Optional<SeasoningType> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String norm = id.strip().toLowerCase(Locale.ROOT);
        if (norm.startsWith("seasoning:")) {
            norm = norm.substring(10);
        }
        return Optional.ofNullable(BY_ID.get(norm));
    }
}
