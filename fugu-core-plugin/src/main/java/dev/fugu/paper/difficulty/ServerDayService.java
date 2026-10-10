package dev.fugu.paper.difficulty;

import dev.fugu.core.difficulty.ServerDayCore;
import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Accrues Paper process uptime into {@link ServerDayCore} while the plugin is enabled.
 * Does not follow Minecraft day or wall-calendar day.
 */
public final class ServerDayService {
    private final ServerDayCore store;
    private final Clock clock;
    private final Logger logger;
    private final AtomicLong sessionStartedAtMs = new AtomicLong(0L);
    private volatile ServerDayCore.State cached;

    public ServerDayService(ServerDayCore store, Clock clock, Logger logger) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.cached = store.load();
    }

    public void startSession() {
        sessionStartedAtMs.set(clock.millis());
        cached = store.load();
        logger.info(
                "server-day session start day="
                        + cached.currentDay()
                        + " difficultyPct=+"
                        + cached.difficultyPercent()
                        + "% (no cap)");
    }

    /** Periodic flush of elapsed uptime since last flush. */
    public ServerDayCore.State flush() {
        long now = clock.millis();
        long started = sessionStartedAtMs.getAndSet(now);
        if (started <= 0L) {
            sessionStartedAtMs.set(now);
            cached = store.load();
            return cached;
        }
        long elapsed = Math.max(0L, now - started);
        if (elapsed > 0L) {
            int before = cached == null ? 0 : cached.currentDay();
            cached = store.addUptime(elapsed);
            if (cached.currentDay() != before) {
                logger.info(
                        "server-day rollover day="
                                + cached.currentDay()
                                + " difficultyPct=+"
                                + cached.difficultyPercent()
                                + "%");
            }
        } else {
            cached = store.load();
        }
        return cached;
    }

    public ServerDayCore.State snapshot() {
        return flush();
    }

    public ServerDayCore.State setDay(int day) {
        sessionStartedAtMs.set(clock.millis());
        cached = store.setDay(day);
        return cached;
    }

    public ServerDayCore.State cachedOrLoad() {
        ServerDayCore.State c = cached;
        return c != null ? c : store.load();
    }
}
