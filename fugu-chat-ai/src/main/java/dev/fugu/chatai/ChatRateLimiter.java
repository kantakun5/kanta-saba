package dev.fugu.chatai;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * In-memory acceptance gate (design section 4.3, additional-design section 3.2): personal
 * in-flight 1, global concurrent from {@code request.max-concurrent} (default 2), cooldown
 * 10s on a monotonic clock, daily limit 50 keyed by the acceptance-time Tokyo 02:00 day key.
 * Accepted reservations only become durable successes through the single-transaction commit
 * in the store layer.
 *
 * <p>Contract details:
 *
 * <ul>
 *   <li>{@link #tryAcquire} rejection priority follows the design flow:
 *       {@code PERSONAL_IN_FLIGHT} &gt; {@code COOLDOWN} &gt; {@code DAILY_LIMIT} &gt;
 *       {@code GLOBAL_LIMIT}. A {@code null} player id is rejected as {@code COOLDOWN}
 *       without mutating state; a {@code null} day key is treated as {@code ""}.
 *   <li>On acceptance the daily reservation is counted immediately ("pending reservations
 *       also count toward the daily limit") and the cooldown starts. The cooldown remains
 *       after failure/cancellation.
 *   <li>{@link #complete} settles a reservation exactly once: {@code success=true} keeps the
 *       daily count (the reservation becomes the success); {@code false} rolls the daily
 *       reservation for the <em>actual</em> accepted day key back. Either way the in-flight
 *       slot is freed. Completing an unknown or already-settled player is a no-op.
 *   <li>This class is the fast in-memory gate only. The durable request/budget ledgers (L2
 *       store layer, wired by {@code ChatAiService}) remain authoritative after restarts.
 *   <li>{@link #reconfigure(ChatAiConfig)} swaps limits/concurrency in place for
 *       {@code /ai reload} without discarding cooldown, in-flight or daily state.
 * </ul>
 */
public final class ChatRateLimiter {

    public enum AcquireResult {
        ACCEPTED,
        COOLDOWN,
        DAILY_LIMIT,
        PERSONAL_IN_FLIGHT,
        GLOBAL_LIMIT
    }

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    private ChatAiConfig.Limits limits;
    private int maxConcurrent;
    private final LongSupplier nanoTicker;

    /** Player -> nanoTime of the latest acceptance (cooldown origin). */
    private final Map<UUID, Long> lastAcceptNanos = new HashMap<>();
    /** Player -> acceptance day key of the in-flight reservation. */
    private final Map<UUID, String> inFlightDayByPlayer = new HashMap<>();
    /** Player -> (day key -> reserved-or-succeeded count). */
    private final Map<UUID, Map<String, Integer>> dailyCounts = new HashMap<>();

    public ChatRateLimiter(ChatAiConfig config) {
        this(config, System::nanoTime);
    }

    public ChatRateLimiter(ChatAiConfig config, LongSupplier nanoTicker) {
        ChatAiConfig effective = config == null ? ChatAiConfig.defaults() : config;
        this.limits = limitsOf(effective);
        this.maxConcurrent = clampMaxConcurrent(effective.request().maxConcurrent());
        this.nanoTicker = nanoTicker == null ? System::nanoTime : nanoTicker;
    }

    /**
     * Replaces the configured limits/concurrency in place (the {@code /ai reload} contract):
     * cooldown origin, in-flight reservations and daily counts are all preserved, and the new
     * {@code cooldown-seconds} / {@code daily-limit} / {@code request.max-concurrent} apply to
     * subsequent {@link #tryAcquire} and {@link #cooldownRemainingMillis} calls. A {@code null}
     * config means {@link ChatAiConfig#defaults()}. If the new concurrency cap is at or below
     * the current in-flight count, no in-flight entry is evicted; new acquisitions simply stay
     * rejected until completions bring the count back under the cap.
     */
    public synchronized void reconfigure(ChatAiConfig config) {
        ChatAiConfig effective = config == null ? ChatAiConfig.defaults() : config;
        this.limits = limitsOf(effective);
        this.maxConcurrent = clampMaxConcurrent(effective.request().maxConcurrent());
        // lastAcceptNanos, inFlightDayByPlayer and dailyCounts intentionally survive reload.
    }

    private static ChatAiConfig.Limits limitsOf(ChatAiConfig config) {
        ChatAiConfig.Limits limits = config.limits();
        return limits == null ? ChatAiConfig.defaults().limits() : limits;
    }

    private static int clampMaxConcurrent(int concurrent) {
        return concurrent < 1 ? 1 : Math.min(concurrent, 8);
    }

    /**
     * Reserves a slot if cooldown, daily count and concurrency allow it. On acceptance the
     * cooldown starts immediately and remains even if the request later fails or is cancelled.
     */
    public synchronized AcquireResult tryAcquire(UUID playerId, String dayKey) {
        if (playerId == null) {
            return AcquireResult.COOLDOWN;
        }
        String day = dayKey == null ? "" : dayKey;
        if (inFlightDayByPlayer.containsKey(playerId)) {
            return AcquireResult.PERSONAL_IN_FLIGHT;
        }
        long now = nanoTicker.getAsLong();
        Long lastAccept = lastAcceptNanos.get(playerId);
        if (lastAccept != null && cooldownRemainingNanos(lastAccept, now) > 0L) {
            return AcquireResult.COOLDOWN;
        }
        int daily = dailyCountLocked(playerId, day);
        if (daily >= Math.max(1, limits.dailyLimit())) {
            return AcquireResult.DAILY_LIMIT;
        }
        if (inFlightDayByPlayer.size() >= maxConcurrent) {
            return AcquireResult.GLOBAL_LIMIT;
        }
        inFlightDayByPlayer.put(playerId, day);
        dailyCounts.computeIfAbsent(playerId, k -> new HashMap<>()).merge(day, 1, Integer::sum);
        lastAcceptNanos.put(playerId, now);
        return AcquireResult.ACCEPTED;
    }

    /**
     * Settles a previously accepted reservation exactly once. {@code success=true} counts one
     * daily success; {@code false} rolls the daily reservation back. Either way the in-flight
     * slot is freed and the cooldown is kept.
     */
    public synchronized void complete(UUID playerId, String dayKey, boolean success) {
        if (playerId == null) {
            return;
        }
        String acceptedDay = inFlightDayByPlayer.remove(playerId);
        if (acceptedDay == null) {
            return;
        }
        if (!success) {
            Map<String, Integer> byDay = dailyCounts.get(playerId);
            if (byDay != null) {
                int current = byDay.getOrDefault(acceptedDay, 0);
                if (current <= 1) {
                    byDay.remove(acceptedDay);
                } else {
                    byDay.put(acceptedDay, current - 1);
                }
                if (byDay.isEmpty()) {
                    dailyCounts.remove(playerId);
                }
            }
        }
    }

    public synchronized boolean isInFlight(UUID playerId) {
        return playerId != null && inFlightDayByPlayer.containsKey(playerId);
    }

    public synchronized int activeCount() {
        return inFlightDayByPlayer.size();
    }

    public synchronized int dailyCount(UUID playerId, String dayKey) {
        if (playerId == null) {
            return 0;
        }
        return dailyCountLocked(playerId, dayKey == null ? "" : dayKey);
    }

    private int dailyCountLocked(UUID playerId, String dayKey) {
        Map<String, Integer> byDay = dailyCounts.get(playerId);
        return byDay == null ? 0 : byDay.getOrDefault(dayKey, 0);
    }

    /** Remaining cooldown in milliseconds on the monotonic ticker; {@code 0} when free. */
    public synchronized long cooldownRemainingMillis(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        Long lastAccept = lastAcceptNanos.get(playerId);
        if (lastAccept == null) {
            return 0L;
        }
        long remaining = cooldownRemainingNanos(lastAccept, nanoTicker.getAsLong());
        if (remaining <= 0L) {
            return 0L;
        }
        return (remaining + 999_999L) / 1_000_000L;
    }

    private long cooldownRemainingNanos(long lastAcceptNanosValue, long nowNanos) {
        long cooldownSeconds = limits.cooldownSeconds();
        if (cooldownSeconds <= 0L) {
            return 0L;
        }
        long cooldownNanos = cooldownSeconds * 1_000_000_000L;
        long elapsed = nowNanos - lastAcceptNanosValue;
        if (elapsed >= cooldownNanos) {
            return 0L;
        }
        // Includes elapsed < 0 (ticker regression in tests): still cooling down.
        return cooldownNanos - elapsed;
    }

    /** Tokyo (Asia/Tokyo) day key with the 02:00 boundary, for an epoch-milli instant. */
    public static String dayKeyTokyo(long epochMs) {
        return Instant.ofEpochMilli(epochMs)
                .atZone(TOKYO)
                .minusHours(2L)
                .toLocalDate()
                .toString();
    }
}
