package dev.fugu.core.reward;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Login-reward calendar periods (D-032): Asia/Tokyo, rolls at 02:00.
 */
public final class LoginRewardPeriods {
    public static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
    public static final LocalTime ROLLOVER = LocalTime.of(2, 0);
    public static final int DEFAULT_BACKLOG_CAP_DAYS = 90;

    private LoginRewardPeriods() {}

    public static LocalDate periodDate(Instant instant) {
        return periodDate(instant, Clock.system(ZONE));
    }

    public static LocalDate periodDate(Instant instant, Clock clock) {
        Objects.requireNonNull(instant, "instant");
        ZoneId zone = clock.getZone();
        ZonedDateTime z = instant.atZone(zone);
        if (z.toLocalTime().isBefore(ROLLOVER)) {
            return z.toLocalDate().minusDays(1);
        }
        return z.toLocalDate();
    }

    public static LocalDate currentPeriod(Clock clock) {
        Objects.requireNonNull(clock, "clock");
        return periodDate(clock.instant(), clock);
    }

    public static String periodId(LocalDate periodDate) {
        return Objects.requireNonNull(periodDate, "periodDate").toString();
    }

    /** Inclusive window ending at {@code current}, oldest-first, length {@code capDays}. */
    public static List<LocalDate> backlogWindow(LocalDate current, int capDays) {
        Objects.requireNonNull(current, "current");
        if (capDays < 1) {
            throw new IllegalArgumentException("capDays must be >= 1");
        }
        List<LocalDate> out = new ArrayList<>(capDays);
        for (int i = capDays - 1; i >= 0; i--) {
            out.add(current.minusDays(i));
        }
        return List.copyOf(out);
    }

    /**
     * Consecutive streak with 1-period grace (D-032).
     * Claimed period ids must be ISO dates; gaps of 1 day keep streak, gaps of 2+ reset.
     */
    public static int consecutiveWithGrace(List<LocalDate> claimedNewestFirst) {
        return consecutiveWithGrace(claimedNewestFirst, (LocalDate) null);
    }

    /**
     * Consecutive streak with 1-period grace relative to {@code currentPeriod}.
     * Returns 0 if the latest claimed date is more than 2 periods behind {@code currentPeriod}.
     */
    public static int consecutiveWithGrace(List<LocalDate> claimedNewestFirst, LocalDate currentPeriod) {
        if (claimedNewestFirst == null || claimedNewestFirst.isEmpty()) {
            return 0;
        }
        if (currentPeriod != null
                && currentPeriod.toEpochDay() - claimedNewestFirst.get(0).toEpochDay() > 2) {
            return 0;
        }
        int streak = 1;
        LocalDate prev = claimedNewestFirst.get(0);
        for (int i = 1; i < claimedNewestFirst.size(); i++) {
            LocalDate cur = claimedNewestFirst.get(i);
            long gap = prev.toEpochDay() - cur.toEpochDay();
            if (gap <= 0) {
                continue;
            }
            if (gap == 1 || gap == 2) {
                // one-period grace: skip up to 1 missing day, keep counting from cur
                streak++;
                prev = cur;
            } else {
                break;
            }
        }
        return streak;
    }

    /** String-based overload accepting ISO period IDs (newest-first). */
    public static int consecutiveWithGrace(List<String> claimedDesc, String currentPeriod) {
        if (claimedDesc == null || claimedDesc.isEmpty()) {
            return 0;
        }
        List<LocalDate> dates = new ArrayList<>(claimedDesc.size());
        for (String id : claimedDesc) {
            if (id != null && !id.isBlank()) {
                dates.add(LocalDate.parse(id.trim()));
            }
        }
        LocalDate current =
                (currentPeriod == null || currentPeriod.isBlank())
                        ? null
                        : LocalDate.parse(currentPeriod.trim());
        return consecutiveWithGrace(dates, current);
    }
}
