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
        private final String reservationId;
        private final String message;
        private final long remainingMinor;
        private final AtomicBoolean refunded = new AtomicBoolean(false);

        private Attempt(CasinoWagerBook.Reservation reservation, String message, long remainingMinor) {
            this(reservation, null, message, remainingMinor);
        }

        private Attempt(
                CasinoWagerBook.Reservation reservation,
                String reservationId,
                String message,
                long remainingMinor) {
            this.reservation = reservation;
            this.reservationId = reservationId;
            this.message = message;
            this.remainingMinor = remainingMinor;
        }

        static Attempt accepted(CasinoWagerBook.Reservation reservation, long remainingMinor) {
            return new Attempt(reservation, "", remainingMinor);
        }

        /** Ledger-authoritative acceptance (B-248): no legacy YAML reservation exists. */
        static Attempt acceptedLedger(String reservationId, long remainingMinor) {
            return new Attempt(null, reservationId, "", remainingMinor);
        }

        static Attempt rejected(String message, long remainingMinor) {
            return new Attempt(null, message, remainingMinor);
        }

        boolean accepted() {
            return reservation != null || reservationId != null;
        }

        boolean ledgerBacked() {
            return reservationId != null;
        }

        String reservationId() {
            return reservationId;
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
    private volatile GachaLedgerDb ledger;

    CasinoWagerGate(
            CasinoWagerBook book, JobsGrossSource jobs, LimitSettings settings, Supplier<Instant> clock) {
        this.book = book;
        this.jobs = jobs;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * B-248: bind the SQLite ledger as the shared-wager authority. Once bound, begin/attach/
     * commit/refund/voidHold operate only on {@code casino_wager_pending_holds} /
     * {@code casino_wager_daily_settled}; the YAML book is no longer written. A null/unopen ledger
     * keeps the legacy book path (unit tests without a live ledger).
     */
    void bindLedger(GachaLedgerDb ledgerDb) {
        this.ledger = ledgerDb;
    }

    GachaLedgerDb ledger() {
        return ledger;
    }

    boolean ledgerBacked() {
        return ledger != null && ledger.isOpen() && !ledger.isFailClosed();
    }

    /** Bound but unavailable: fail closed (the YAML book path is never a fallback). */
    private boolean ledgerBoundUnavailable() {
        return ledger != null && !ledgerBacked();
    }

    private long usedMinor(Quote quote) {
        if (ledgerBoundUnavailable()) {
            return Long.MAX_VALUE / 4L;
        }
        if (ledgerBacked()) {
            return ledger.dailyUsedMinor(quote.playerId(), quote.dayKey());
        }
        return book.wagered(quote.playerId(), quote.dayKey());
    }

    private long remainingMinor(Quote quote) {
        long used = usedMinor(quote);
        if (quote.limitMinor() <= used) {
            return 0L;
        }
        return quote.limitMinor() - used;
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
        return new BudgetView(Math.max(0L, remainingMinor(quote)), quote.limitMinor(), quote.scale());
    }

    /** Preview only. Does not lock the budget. */
    Optional<String> rejection(UUID playerId, long amountMinor) {
        if (amountMinor <= 0L) {
            return Optional.of("金額が不正です");
        }
        Quote quote = quote(playerId);
        long remaining = remainingMinor(quote);
        if (amountMinor > remaining) {
            return Optional.of(CasinoDailyLimits.overLimitMessage(remaining, quote.scale()));
        }
        return Optional.empty();
    }

    Attempt begin(UUID playerId, long amountMinor) {
        return begin(playerId, amountMinor, "UNKNOWN", null);
    }

    /** Shared-gate begin (B-248 table): RESERVED insert only, cap checked in the same TX. */
    Attempt begin(UUID playerId, long amountMinor, String gameKind, String spinId) {
        if (ledgerBoundUnavailable()) {
            return Attempt.rejected("台帳が利用できません（運営確認中）", 0L);
        }
        if (amountMinor <= 0L) {
            return Attempt.rejected("金額が不正です", 0L);
        }
        Quote quote = quote(playerId);
        if (ledgerBacked()) {
            String reservationId = "wager:" + java.util.UUID.randomUUID();
            long now = System.currentTimeMillis();
            GachaLedgerDb.WagerHoldRow hold =
                    new GachaLedgerDb.WagerHoldRow(
                            reservationId, null, spinId, quote.playerId(), quote.dayKey(),
                            amountMinor, gameKind == null ? "UNKNOWN" : gameKind, "RESERVED", now, now);
            boolean ok = ledger.tryBeginWagerHold(hold, quote.limitMinor());
            long remaining = remainingMinor(quote);
            if (!ok) {
                return Attempt.rejected(
                        CasinoDailyLimits.overLimitMessage(remaining, quote.scale()), remaining);
            }
            return Attempt.acceptedLedger(reservationId, remaining);
        }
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

    /**
     * Slot leg 1 (design 5.4): cap-check + {@code slot_spins(PRE_HOLD)} + wager {@code RESERVED}
     * insert in ONE ledger transaction. Falls back to a plain ledger {@link #begin} when no ledger
     * is bound (legacy tests).
     */
    Attempt beginSlotPreHold(java.util.UUID playerId, long amountMinor, GachaLedgerDb.SlotSpinRow spin) {
        if (ledgerBoundUnavailable()) {
            return Attempt.rejected("台帳が利用できません（運営確認中）", 0L);
        }
        if (amountMinor <= 0L || spin == null) {
            return Attempt.rejected("金額が不正です", 0L);
        }
        Quote quote = quote(playerId);
        if (ledgerBacked()) {
            long now = System.currentTimeMillis();
            GachaLedgerDb.WagerHoldRow hold =
                    new GachaLedgerDb.WagerHoldRow(
                            spin.wagerReservationId(), null, spin.spinId(), quote.playerId(),
                            spin.businessDayKey(), amountMinor, "SLOT", "RESERVED", now, now);
            boolean[] accepted = {false};
            ledger.inTransaction(
                    conn -> {
                        long used = GachaLedgerDb.dailyUsedMinorLocked(conn, quote.playerId(), quote.dayKey());
                        if (quote.limitMinor() < 0L
                                || used > quote.limitMinor()
                                || amountMinor > quote.limitMinor() - used) {
                            return null;
                        }
                        ledger.insertSlotPreHoldTx(conn, spin, hold);
                        accepted[0] = true;
                        return null;
                    });
            long remaining = remainingMinor(quote);
            if (!accepted[0]) {
                return Attempt.rejected(
                        CasinoDailyLimits.overLimitMessage(remaining, quote.scale()), remaining);
            }
            return Attempt.acceptedLedger(spin.wagerReservationId(), remaining);
        }
        return begin(playerId, amountMinor, "SLOT", spin.spinId());
    }

    void refund(Attempt attempt) {
        if (attempt == null || !attempt.markRefunded()) {
            return;
        }
        if (attempt.ledgerBacked()) {
            if (ledgerBacked()) {
                ledger.deleteWagerHold(attempt.reservationId(), "RESERVED");
            }
            return;
        }
        if (ledgerBoundUnavailable()) {
            return;
        }
        book.refund(attempt.reservation());
    }

    void attach(Attempt attempt, String operationId) {
        if (attempt == null || !attempt.accepted()) {
            return;
        }
        if (attempt.ledgerBacked()) {
            if (ledgerBacked()) {
                ledger.casWagerHoldState(attempt.reservationId(), "RESERVED", "ATTACHED", operationId);
            }
            return;
        }
        if (ledgerBoundUnavailable()) {
            return;
        }
        book.attach(attempt.reservation(), operationId);
    }

    void commit(String operationId) {
        if (ledgerBacked()) {
            ledger.commitWagerHold(operationId);
            return;
        }
        if (ledgerBoundUnavailable()) {
            return;
        }
        book.commit(operationId);
    }

    void voidHold(String operationId) {
        if (ledgerBacked()) {
            ledger.deleteWagerHoldByOp(operationId, "ATTACHED");
            return;
        }
        if (ledgerBoundUnavailable()) {
            return;
        }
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
