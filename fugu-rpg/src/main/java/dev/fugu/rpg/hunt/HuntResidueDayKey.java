package dev.fugu.rpg.hunt;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * B-251 ハント残滓の日次キー（純 Java）。
 *
 * <p>日付境界は Asia/Tokyo 02:00。01:59:59.999 は前日、02:00:00.000 から当日として扱う
 * （計画書 B-251 §3.2.1 の「東京 02:00 リセット」）。戻り値は {@code yyyy-MM-dd}。</p>
 */
public final class HuntResidueDayKey {
    public static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");

    private HuntResidueDayKey() {}

    /** 現在時刻（Asia/Tokyo・02:00 境界）の日キー。 */
    public static String currentDayKey() {
        return dayKey(Instant.now());
    }

    public static String dayKey(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return dayKey(instant.atZone(ZONE).toLocalDateTime());
    }

    public static String dayKey(long epochMilli) {
        return dayKey(Instant.ofEpochMilli(epochMilli));
    }

    /** Tokyo ローカル日時に対する 02:00 境界の日キー。 */
    public static String dayKey(LocalDateTime tokyoLocal) {
        Objects.requireNonNull(tokyoLocal, "tokyoLocal");
        LocalDate date = tokyoLocal.toLocalDate();
        if (tokyoLocal.toLocalTime().isBefore(java.time.LocalTime.of(2, 0))) {
            date = date.minusDays(1);
        }
        return date.format(DateTimeFormatter.ISO_LOCAL_DATE);
    }
}
