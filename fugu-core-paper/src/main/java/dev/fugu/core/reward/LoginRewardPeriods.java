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
        if (claimedNewestFirst == null || claimedNewestFirst.isEmpty()) {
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
            if (gap == 1) {
                streak++;
                prev = cur;
            } else if (gap == 2) {
                // one-period grace: skip the missing day, keep counting from cur
                streak++;
                prev = cur;
            } else {
                break;
            }
        }
        return streak;
    }
}
