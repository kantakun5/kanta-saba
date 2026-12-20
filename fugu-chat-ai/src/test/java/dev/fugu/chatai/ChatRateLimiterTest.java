package dev.fugu.chatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ChatRateLimiterTest {

    private static final long SECOND = 1_000_000_000L;

    private static ChatAiConfig configWith(int cooldownSeconds, int dailyLimit, int maxConcurrent) {
        ChatAiConfig d = ChatAiConfig.defaults();
        return new ChatAiConfig(
                true,
                ChatAiConfig.Provider.LOCAL,
                d.local(),
                d.sarashina(),
                new ChatAiConfig.Request(
                        d.request().timeoutSeconds(),
                        maxConcurrent,
                        d.request().maxCompletionTokens(),
                        d.request().responseMaxBytes(),
                        d.request().temperature(),
                        d.request().reasoningEffort()),
                new ChatAiConfig.Limits(cooldownSeconds, dailyLimit, 200),
                d.answer(),
                d.history(),
                d.persona(),
                d.knowledge(),
                d.consent(),
                d.budget());
    }

    @Test
    void acceptThenCooldownBoundaryAtExactlyCooldownSeconds() {
        AtomicLong nanos = new AtomicLong(10 * SECOND);
        ChatRateLimiter limiter =
                new ChatRateLimiter(configWith(10, 50, 2), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-19"));
        limiter.complete(player, "2026-12-19", true);

        assertEquals(
                ChatRateLimiter.AcquireResult.COOLDOWN, limiter.tryAcquire(player, "2026-12-19"));
        assertTrue(limiter.cooldownRemainingMillis(player) > 9_000L);
        assertTrue(limiter.cooldownRemainingMillis(player) <= 10_000L);

        nanos.addAndGet(10 * SECOND - 1);
        assertEquals(
                ChatRateLimiter.AcquireResult.COOLDOWN, limiter.tryAcquire(player, "2026-12-19"));

        nanos.addAndGet(1); // exactly at the 10s boundary: cooldown has elapsed
        assertEquals(0L, limiter.cooldownRemainingMillis(player));
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-19"));
    }

    @Test
    void zeroCooldownNeverBlocks() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(0, 50, 2), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));
        limiter.complete(player, "d1", true);
        assertEquals(0L, limiter.cooldownRemainingMillis(player));
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));
    }

    @Test
    void personalInFlightTakesPriorityOverCooldown() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(10, 50, 2), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));
        assertTrue(limiter.isInFlight(player));
        assertEquals(1, limiter.activeCount());
        // Both in-flight and cooldown apply; the in-flight reason must win.
        assertEquals(
                ChatRateLimiter.AcquireResult.PERSONAL_IN_FLIGHT,
                limiter.tryAcquire(player, "d1"));
        limiter.complete(player, "d1", true);
        assertFalse(limiter.isInFlight(player));
        assertEquals(0, limiter.activeCount());
        // Cooldown (10s) is still in force after settling.
        assertEquals(
                ChatRateLimiter.AcquireResult.COOLDOWN, limiter.tryAcquire(player, "d1"));
    }

    @Test
    void dailyLimitCountsReservationsAndRollsBackOnFailure() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(0, 2, 8), nanos::get);
        UUID player = UUID.randomUUID();

        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-19"));
        // Pending reservation already counts toward the daily limit.
        assertEquals(1, limiter.dailyCount(player, "2026-12-19"));
        limiter.complete(player, "2026-12-19", false);
        assertEquals(0, limiter.dailyCount(player, "2026-12-19"), "failure must roll back");

        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-19"));
        limiter.complete(player, "2026-12-19", true);
        assertEquals(1, limiter.dailyCount(player, "2026-12-19"), "success keeps the count");

        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-19"));
        limiter.complete(player, "2026-12-19", true);
        assertEquals(2, limiter.dailyCount(player, "2026-12-19"));
        assertEquals(
                ChatRateLimiter.AcquireResult.DAILY_LIMIT,
                limiter.tryAcquire(player, "2026-12-19"));

        // A different acceptance day key has its own counter.
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-20"));
        assertEquals(1, limiter.dailyCount(player, "2026-12-20"));
        assertEquals(2, limiter.dailyCount(player, "2026-12-19"));
    }

    @Test
    void failureKeepsCooldown() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(10, 50, 2), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));
        limiter.complete(player, "d1", false);
        assertEquals(0, limiter.dailyCount(player, "d1"));
        assertEquals(
                ChatRateLimiter.AcquireResult.COOLDOWN, limiter.tryAcquire(player, "d1"));
    }

    @Test
    void globalLimitBlocksThirdPlayerAndFreesOnComplete() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(0, 50, 2), nanos::get);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        assertEquals(ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(a, "d1"));
        assertEquals(ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(b, "d1"));
        assertEquals(ChatRateLimiter.AcquireResult.GLOBAL_LIMIT, limiter.tryAcquire(c, "d1"));
        limiter.complete(a, "d1", false);
        assertEquals(ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(c, "d1"));
        assertEquals(2, limiter.activeCount());
    }

    @Test
    void completeIsExactlyOnce() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(0, 50, 2), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));
        limiter.complete(player, "d1", false);
        limiter.complete(player, "d1", false);
        limiter.complete(player, "d1", true);
        assertEquals(0, limiter.dailyCount(player, "d1"));
        assertEquals(0, limiter.activeCount());
        // Completing a player who never acquired is a no-op.
        limiter.complete(UUID.randomUUID(), "d1", true);
        assertEquals(0, limiter.activeCount());
    }

    @Test
    void rollbackUsesAcceptedDayEvenIfCompleteReportsAnotherDay() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(0, 50, 2), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "2026-12-19"));
        limiter.complete(player, "2026-12-20", false);
        assertEquals(0, limiter.dailyCount(player, "2026-12-19"));
    }

    @Test
    void nullPlayerIsRejectedWithoutMutation() {
        ChatRateLimiter limiter =
                new ChatRateLimiter(configWith(10, 50, 2), new AtomicLong()::get);
        assertEquals(ChatRateLimiter.AcquireResult.COOLDOWN, limiter.tryAcquire(null, "d1"));
        assertEquals(0, limiter.activeCount());
        assertFalse(limiter.isInFlight(null));
        assertEquals(0L, limiter.cooldownRemainingMillis(null));
        assertEquals(0, limiter.dailyCount(null, "d1"));
        limiter.complete(null, "d1", true); // must not throw
    }

    @Test
    void tokyoDayKeyUses0200Boundary() {
        ZoneId tokyo = ZoneId.of("Asia/Tokyo");
        long before =
                ZonedDateTime.of(2026, 12, 19, 1, 59, 59, 0, tokyo).toInstant().toEpochMilli();
        long atBoundary =
                ZonedDateTime.of(2026, 12, 19, 2, 0, 0, 0, tokyo).toInstant().toEpochMilli();
        long justAfter =
                ZonedDateTime.of(2026, 12, 19, 2, 0, 1, 0, tokyo).toInstant().toEpochMilli();
        long lateNight =
                ZonedDateTime.of(2026, 12, 19, 23, 30, 0, 0, tokyo).toInstant().toEpochMilli();
        long earlyNext =
                ZonedDateTime.of(2026, 12, 20, 1, 30, 0, 0, tokyo).toInstant().toEpochMilli();

        assertEquals("2026-12-18", ChatRateLimiter.dayKeyTokyo(before));
        assertEquals("2026-12-19", ChatRateLimiter.dayKeyTokyo(atBoundary));
        assertEquals("2026-12-19", ChatRateLimiter.dayKeyTokyo(justAfter));
        assertEquals("2026-12-19", ChatRateLimiter.dayKeyTokyo(lateNight));
        assertEquals("2026-12-19", ChatRateLimiter.dayKeyTokyo(earlyNext));
    }

    @Test
    void reconfigurePreservesStateAndAppliesNewLimits() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(10, 50, 2), nanos::get);
        UUID settled = UUID.randomUUID();
        UUID inFlight = UUID.randomUUID();
        UUID newcomer = UUID.randomUUID();

        // Build state under the old limits: one settled success (daily=1, cooldown
        // running) and one still in-flight reservation.
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(settled, "d1"));
        limiter.complete(settled, "d1", true);
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(inFlight, "d1"));
        assertTrue(limiter.cooldownRemainingMillis(settled) > 0L);

        // Reload with tighter limits: cooldown 0s, daily 1, concurrency 1.
        limiter.reconfigure(configWith(0, 1, 1));

        // State survives the swap untouched.
        assertTrue(limiter.isInFlight(inFlight), "in-flight reservation must survive reload");
        assertEquals(1, limiter.activeCount());
        assertEquals(1, limiter.dailyCount(settled, "d1"), "daily count must survive reload");
        assertEquals(1, limiter.dailyCount(inFlight, "d1"));

        // New cooldown (0s) applies immediately to the preserved cooldown origin.
        assertEquals(0L, limiter.cooldownRemainingMillis(settled));

        // New daily limit (1) applies to the preserved count.
        assertEquals(
                ChatRateLimiter.AcquireResult.DAILY_LIMIT, limiter.tryAcquire(settled, "d1"));

        // New concurrency cap (1) blocks newcomers while the preserved slot is occupied.
        assertEquals(
                ChatRateLimiter.AcquireResult.GLOBAL_LIMIT, limiter.tryAcquire(newcomer, "d1"));

        // Settling under the new configuration frees the preserved slot normally.
        limiter.complete(inFlight, "d1", true);
        assertFalse(limiter.isInFlight(inFlight));
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(newcomer, "d1"));
        assertEquals(1, limiter.dailyCount(newcomer, "d1"));
    }

    @Test
    void reconfigureNullRestoresDefaultsPreservingState() {
        AtomicLong nanos = new AtomicLong(0L);
        ChatRateLimiter limiter = new ChatRateLimiter(configWith(10, 1, 1), nanos::get);
        UUID player = UUID.randomUUID();
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));

        limiter.reconfigure(null); // defaults: cooldown 10s, daily 50, concurrency 2

        assertTrue(limiter.isInFlight(player));
        assertEquals(1, limiter.dailyCount(player, "d1"));
        assertEquals(10_000L, limiter.cooldownRemainingMillis(player));

        limiter.complete(player, "d1", true);
        nanos.addAndGet(10 * SECOND);
        // Default daily limit (50) no longer blocks at the preserved count of 1.
        assertEquals(
                ChatRateLimiter.AcquireResult.ACCEPTED, limiter.tryAcquire(player, "d1"));
        assertEquals(2, limiter.dailyCount(player, "d1"));
    }
}
