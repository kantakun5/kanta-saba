package dev.fugu.chatai;

import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * In-memory acceptance gate (design section 4.3, additional-design section 3.2): personal
 * in-flight 1, global concurrent 2 (configurable), cooldown 10s on a monotonic clock, daily
 * limit 50 keyed by the acceptance-time Tokyo 02:00 day key. Accepted reservations only become
 * durable successes through the single-transaction commit in the store layer.
 */
public final class ChatRateLimiter {

    public enum AcquireResult {
        ACCEPTED,
        COOLDOWN,
        DAILY_LIMIT,
        PERSONAL_IN_FLIGHT,
        GLOBAL_LIMIT
    }

    private final ChatAiConfig.Limits limits;
    private final LongSupplier nanoTicker;

    public ChatRateLimiter(ChatAiConfig config) {
        this(config, System::nanoTime);
    }

    public ChatRateLimiter(ChatAiConfig config, LongSupplier nanoTicker) {
        this.limits = config == null ? ChatAiConfig.defaults().limits() : config.limits();
        this.nanoTicker = nanoTicker == null ? System::nanoTime : nanoTicker;
    }

    /**
     * Reserves a slot if cooldown, daily count and concurrency allow it. On acceptance the
     * cooldown starts immediately and remains even if the request later fails or is cancelled.
     * L1 implements the exact boundary semantics.
     */
    public AcquireResult tryAcquire(UUID playerId, String dayKey) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Settles a previously accepted reservation exactly once. {@code success=true} counts one
     * daily success; {@code false} rolls the daily reservation back. Either way the in-flight
     * slot is freed and the cooldown is kept.
     */
    public void complete(UUID playerId, String dayKey, boolean success) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public boolean isInFlight(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public int activeCount() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public int dailyCount(UUID playerId, String dayKey) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Remaining cooldown in milliseconds on the monotonic ticker; {@code 0} when free. */
    public long cooldownRemainingMillis(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Tokyo (Asia/Tokyo) day key with the 02:00 boundary, for an epoch-milli instant. */
    public static String dayKeyTokyo(long epochMs) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
