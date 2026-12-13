package dev.fugu.cooking.core;

import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic daily special dish rotated at 02:00 JST using a date-seeded hash.
 */
public final class DailySpecial {
    public static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    private DailySpecial() {}

    public static LocalDate effectiveDate(Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(Objects.requireNonNull(clock, "clock")).withZoneSameInstant(JST);
        return now.getHour() < 2 ? now.toLocalDate().minusDays(1) : now.toLocalDate();
    }

    public static String dayKey(Clock clock) {
        return effectiveDate(clock).toString();
    }

    public static String currentDayKey() {
        return dayKey(Clock.system(JST));
    }

    public static DishDefinition forToday() {
        return forDate(effectiveDate(Clock.system(JST)));
    }

    public static DishDefinition forDate(LocalDate date) {
        Objects.requireNonNull(date, "date");
        List<DishDefinition> all = DishCatalog.allDishes();
        int size = all.size();
        int idx = indexFor(date, size);
        // Avoid repeating the previous day's special.
        int prevIdx = indexFor(date.minusDays(1), size);
        if (idx == prevIdx && size > 1) {
            idx = (idx + 1) % size;
        }
        return all.get(idx);
    }

    private static int indexFor(LocalDate date, int size) {
        long seed = date.toEpochDay() * 6364136223846793005L + 1442695040888963407L;
        seed ^= (seed >>> 33);
        seed *= 0xff51afd7ed558ccdL;
        seed ^= (seed >>> 33);
        return Math.floorMod(seed, size);
    }
}
