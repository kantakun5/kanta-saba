package dev.fugu.gacha;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Locks blackjack, slot, and coinflip stakes against one daily total.
 * A failed hold must {@link #refund}; a finished bet keeps the usage.
 */
final class CasinoWagerGate {
    interface JobsGrossSource {
        String dayKey(Instant instant);

        long grossMinor(String playerId, String dayKey);
    }

    interface LimitSettings {
        long minCoins();

        int scale();

        double jobsRatio();
    }

    static final class Attempt {
        private final CasinoWagerBook.Reservation reservation;
        private final String message;
        private final long remainingMinor;
        private final AtomicBoolean refunded = new AtomicBoolean(false);

        private Attempt(CasinoWagerBook.Reservation reservation, String message, long remainingMinor) {
            this.reservation = reservation;
            this.message = message;
            this.remainingMinor = remainingMinor;
        }

        static Attempt accepted(CasinoWagerBook.Reservation reservation, long remainingMinor) {
            return new Attempt(reservation, "", remainingMinor);
        }

        static Attempt rejected(String message, long remainingMinor) {
            return new Attempt(null, message, remainingMinor);
        }

        boolean accepted() {
            return reservation != null;
        }

        String message() {
            return message;
        }

        long remainingMinor() {
            return remainingMinor;
        }

        CasinoWagerBook.Reservation reservation() {
            return reservation;
        }

        boolean markRefunded() {
            return accepted() && refunded.compareAndSet(false, true);
        }
    }

    private final CasinoWagerBook book;
    private final JobsGrossSource jobs;
    private final LimitSettings settings;
    private final Supplier<Instant> clock;

    CasinoWagerGate(
            CasinoWagerBook book, JobsGrossSource jobs, LimitSettings settings, Supplier<Instant> clock) {
        this.book = book;
        this.jobs = jobs;
        this.settings = settings;
        this.clock = clock;
    }

    static LimitSettings settings(JavaPlugin plugin) {
        return new LimitSettings() {
            @Override
            public long minCoins() {
                return Math.max(0L, plugin.getConfig().getLong("daily-wager-min-coins", 1000L));
            }

            @Override
            public int scale() {
                return plugin.getConfig().getInt("currency-scale", 2);
            }

            @Override
            public double jobsRatio() {
                return plugin.getConfig().getDouble("daily-wager-jobs-ratio", 1.0D);
            }
        };
    }

    record BudgetView(long remainingMinor, long limitMinor, int scale) {}

    BudgetView budget(UUID playerId) {
        Quote quote = quote(playerId);
        long remaining = book.remaining(quote.playerId(), quote.dayKey(), quote.limitMinor());
        return new BudgetView(Math.max(0L, remaining), quote.limitMinor(), quote.scale());
    }

    /** Preview only. Does not lock the budget. */
    Optional<String> rejection(UUID playerId, long amountMinor) {
        if (amountMinor <= 0L) {
            return Optional.of("金額が不正です");
        }
        Quote quote = quote(playerId);
        long remaining = book.remaining(quote.playerId(), quote.dayKey(), quote.limitMinor());
        if (amountMinor > remaining) {
            return Optional.of(CasinoDailyLimits.overLimitMessage(remaining, quote.scale()));
        }
        return Optional.empty();
    }

    Attempt begin(UUID playerId, long amountMinor) {
        if (amountMinor <= 0L) {
            return Attempt.rejected("金額が不正です", 0L);
        }
        Quote quote = quote(playerId);
        synchronized (book) {
            long remaining = book.remaining(quote.playerId(), quote.dayKey(), quote.limitMinor());
            Optional<CasinoWagerBook.Reservation> reserved =
                    book.tryReserve(quote.playerId(), quote.dayKey(), amountMinor, quote.limitMinor());
            if (reserved.isEmpty()) {
                return Attempt.rejected(CasinoDailyLimits.overLimitMessage(remaining, quote.scale()), remaining);
            }
            book.save();
            long after = book.remaining(quote.playerId(), quote.dayKey(), quote.limitMinor());
            return Attempt.accepted(reserved.get(), after);
        }
    }

    void refund(Attempt attempt) {
        if (attempt == null || !attempt.markRefunded()) {
            return;
        }
        book.refund(attempt.reservation());
    }

    void attach(Attempt attempt, String operationId) {
        if (attempt == null || !attempt.accepted()) {
            return;
        }
        book.attach(attempt.reservation(), operationId);
    }

    void commit(String operationId) {
        book.commit(operationId);
    }

    void voidHold(String operationId) {
        book.voidHold(operationId);
    }

    private Quote quote(UUID playerId) {
        Instant instant = clock.get();
        String id = playerId.toString();
        String day = jobs.dayKey(instant);
        long gross = jobs.grossMinor(id, day);
        int scale = settings.scale();
        long limit = CasinoDailyLimits.limitMinor(settings.minCoins(), scale, settings.jobsRatio(), gross);
        return new Quote(id, day, scale, limit);
    }

    private record Quote(String playerId, String dayKey, int scale, long limitMinor) {}
}
