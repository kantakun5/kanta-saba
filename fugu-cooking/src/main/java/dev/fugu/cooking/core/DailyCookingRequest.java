package dev.fugu.cooking.core;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientGuideCatalog;
import dev.fugu.cooking.catalog.IngredientId;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * B-262 daily ingredient request: one non-crop ingredient per day (02:00 JST boundary,
 * same day key as {@link DailySpecial}), identical for every player and never repeating
 * the previous day's ingredient. Required count / coin reward come from {@link CookingConfig}.
 */
public record DailyCookingRequest(
        String dayKey, IngredientId ingredient, int requiredCount, long rewardCoins) {

    /** Reward seeds granted per completed request (fixed at 1). */
    public static final int REWARD_SEED_COUNT = 1;

    public DailyCookingRequest {
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(ingredient, "ingredient");
        requiredCount = Math.max(1, requiredCount);
        rewardCoins = Math.max(0L, rewardCoins);
    }

    public String ingredientId() {
        return ingredient.id();
    }

    public String ingredientName() {
        return ingredient.displayName();
    }

    public int rewardSeedCount() {
        return REWARD_SEED_COUNT;
    }

    /** The 36 non-crop candidates the daily request is drawn from. */
    public static List<IngredientId> candidates() {
        return IngredientGuideCatalog.nonCropIngredients();
    }

    /**
     * Deterministic pick for a date; the previous day's pick is always avoided. The adjusted
     * sequence is walked from a fixed anchor so the guarantee holds for every consecutive pair
     * (a one-day lookback alone can collide with yesterday's already-adjusted pick).
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, IngredientId> SELECT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static IngredientId selectForDate(LocalDate date) {
        Objects.requireNonNull(date, "date");
        return SELECT_CACHE.computeIfAbsent(date.toString(), key -> {
            List<IngredientId> all = candidates();
            return all.get(adjustedIndexFor(date, all.size()));
        });
    }

    private static final LocalDate ANCHOR = LocalDate.of(1970, 1, 1);

    private static int adjustedIndexFor(LocalDate date, int size) {
        LocalDate start = date.isBefore(ANCHOR) ? date : ANCHOR;
        int prevIdx = indexFor(start.minusDays(1), size);
        int idx = prevIdx;
        for (LocalDate day = start; !day.isAfter(date); day = day.plusDays(1)) {
            idx = indexFor(day, size);
            if (idx == prevIdx && size > 1) {
                idx = (idx + 1) % size;
            }
            prevIdx = idx;
            if (day.equals(date)) {
                return idx;
            }
        }
        return idx;
    }

    /** Deterministic pick for an ISO day key ({@code yyyy-MM-dd}, {@link DailySpecial} format). */
    public static IngredientId selectForDayKey(String dayKey) {
        Objects.requireNonNull(dayKey, "dayKey");
        try {
            return selectForDate(LocalDate.parse(dayKey.strip()));
        } catch (RuntimeException ex) {
            List<IngredientId> all = candidates();
            int idx = Math.floorMod(dayKey.strip().hashCode(), all.size());
            return all.get(idx);
        }
    }

    public static DailyCookingRequest forDate(LocalDate date, CookingConfig config) {
        Objects.requireNonNull(date, "date");
        CookingConfig cfg = config == null ? CookingConfig.defaults() : config;
        return new DailyCookingRequest(
                date.toString(), selectForDate(date),
                cfg.dailyRequestRequiredCount(), cfg.dailyRequestRewardCoins());
    }

    public static DailyCookingRequest forDayKey(String dayKey, CookingConfig config) {
        Objects.requireNonNull(dayKey, "dayKey");
        CookingConfig cfg = config == null ? CookingConfig.defaults() : config;
        return new DailyCookingRequest(
                dayKey.strip(), selectForDayKey(dayKey),
                cfg.dailyRequestRequiredCount(), cfg.dailyRequestRewardCoins());
    }

    public static DailyCookingRequest forToday(Clock clock, CookingConfig config) {
        return forDate(DailySpecial.effectiveDate(
                clock == null ? Clock.system(DailySpecial.JST) : clock), config);
    }

    public static DailyCookingRequest forToday(CookingConfig config) {
        return forDate(DailySpecial.effectiveDate(Clock.system(DailySpecial.JST)), config);
    }

    /** Uniformly picks one of the 12 crop seeds (the request's random reward seed). */
    public static CropType randomSeedCrop(RandomGenerator random) {
        Objects.requireNonNull(random, "random");
        CropType[] crops = CropType.values();
        return crops[random.nextInt(crops.length)];
    }

    private static int indexFor(LocalDate date, int size) {
        long seed = date.toEpochDay() * 6364136223846793005L + 1442695040888963407L;
        seed ^= (seed >>> 33);
        seed *= 0xff51afd7ed558ccdL;
        seed ^= (seed >>> 33);
        return Math.floorMod(seed, size);
    }
}
