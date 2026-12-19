package dev.fugu.life.ledger;

import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import dev.fugu.life.core.LifePayoutCalculator;

/**
 * Sandbox server clock (spec 3.2.1). Business time is always derived here server-side
 * (Asia/Tokyo 02:00 business day via {@link LifePayoutCalculator}); client timestamps are
 * never trusted. {@link #set(Instant)} exists only to inject fixed times and clock regressions
 * in unit tests. Diagnostic wall time ({@link #diagnosticNowMs()}) must never decide business
 * dates, deadlines or the 60-second decay window.
 */
public final class LifeClock {

    private final AtomicReference<Instant> current;
    private final boolean system;

    public LifeClock(Instant initial) {
        this.current = new AtomicReference<>(Objects.requireNonNull(initial, "initial"));
        this.system = false;
    }

    private LifeClock() {
        this.current = new AtomicReference<>();
        this.system = true;
    }

    /**
     * Live production clock: every {@link #now()} returns the current real time
     * ({@code Instant.now()}). Use this from the plugin; use
     * {@link #LifeClock(Instant)} only from tests that need a fixed time.
     */
    public static LifeClock system() {
        return new LifeClock();
    }

    public boolean isSystem() {
        return system;
    }

    public Instant now() {
        return system ? Instant.now() : current.get();
    }

    /** Test-only time injection, including deliberate regressions (fixed clocks only). */
    public void set(Instant instant) {
        if (system) {
            throw new IllegalStateException("system LifeClock cannot be set; use a fixed clock in tests");
        }
        current.set(Objects.requireNonNull(instant, "instant"));
    }

    /** Diagnostic-only wall clock; never a business-time source. */
    public long diagnosticNowMs() {
        return System.currentTimeMillis();
    }

    public static String dayKey(Instant instant) {
        return LifePayoutCalculator.dayKey(instant);
    }

    public static String weekKey(Instant instant) {
        return LifePayoutCalculator.weekKey(instant);
    }

    public static Instant nextRollover(Instant instant) {
        return LifePayoutCalculator.nextRollover(instant);
    }
}
