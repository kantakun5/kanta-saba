package dev.fugu.auction;

import java.math.BigInteger;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Split a FLOOR tax into treasury and burn. Treasury = FLOOR(tax × share / 100). The odd minor
 * stays on the burn side. Burn is collected before any treasury payout.
 */
public final class TaxSplit {
    public static final int DEFAULT_TREASURY_SHARE_PERCENT = 50;
    public static final String DEFAULT_TREASURY_UUID = "00000000-0000-0000-0000-000000000001";

    private TaxSplit() {}

    public static int clampPercent(int raw) {
        if (raw < 0) {
            return 0;
        }
        if (raw > 100) {
            return 100;
        }
        return raw;
    }

    public record Shares(long treasuryMinor, long burnMinor) {
        public static Shares of(long taxMinor, int treasurySharePercent) {
            if (taxMinor <= 0) {
                return new Shares(0L, 0L);
            }
            int pct = clampPercent(treasurySharePercent);
            long treasury =
                    BigInteger.valueOf(taxMinor)
                            .multiply(BigInteger.valueOf(pct))
                            .divide(BigInteger.valueOf(100L))
                            .longValueExact();
            return new Shares(treasury, taxMinor - treasury);
        }

        public long total() {
            return treasuryMinor + burnMinor;
        }
    }

    public enum TreasuryAttempt {
        PAID,
        FAILED_SAFE,
        FAILED_HELD
    }

    public interface FallbackMark {
        boolean pending();

        void markPending();

        default CompletableFuture<Void> markPendingAsync() {
            markPending();
            return CompletableFuture.completedFuture(null);
        }

        static FallbackMark memory() {
            return new FallbackMark() {
                private boolean pending;

                @Override
                public boolean pending() {
                    return pending;
                }

                @Override
                public void markPending() {
                    pending = true;
                }
            };
        }
    }

    public record RouteResult(
            boolean ok, long treasuryPaid, long burned, boolean treasuryFellBack, boolean treasuryStuck) {
        static RouteResult failed() {
            return new RouteResult(false, 0L, 0L, false, false);
        }

        static RouteResult done(long treasuryPaid, long burned, boolean fellBack, boolean stuck) {
            return new RouteResult(true, treasuryPaid, burned, fellBack, stuck);
        }
    }

    public static CompletableFuture<RouteResult> route(
            long taxMinor,
            int treasurySharePercent,
            Function<Long, CompletableFuture<TreasuryAttempt>> treasury,
            BiFunction<String, Long, CompletableFuture<Boolean>> sink,
            FallbackMark mark) {
        Shares shares = Shares.of(taxMinor, treasurySharePercent);
        FallbackMark memory = mark == null ? FallbackMark.memory() : mark;
        if (shares.total() == 0L) {
            return CompletableFuture.completedFuture(RouteResult.done(0L, 0L, false, false));
        }
        CompletableFuture<Boolean> burned =
                shares.burnMinor() <= 0L
                        ? CompletableFuture.completedFuture(true)
                        : sink.apply("burn", shares.burnMinor());
        return burned.thenCompose(
                burnOk -> {
                    if (!Boolean.TRUE.equals(burnOk)) {
                        return CompletableFuture.completedFuture(RouteResult.failed());
                    }
                    if (shares.treasuryMinor() <= 0L) {
                        return CompletableFuture.completedFuture(
                                RouteResult.done(0L, shares.burnMinor(), false, false));
                    }
                    if (memory.pending()) {
                        return sinkFallback(shares, sink);
                    }
                    return treasury
                            .apply(shares.treasuryMinor())
                            .thenCompose(
                                    attempt -> {
                                        TreasuryAttempt outcome =
                                                attempt == null ? TreasuryAttempt.FAILED_SAFE : attempt;
                                        if (outcome == TreasuryAttempt.PAID) {
                                            return CompletableFuture.completedFuture(
                                                    RouteResult.done(
                                                            shares.treasuryMinor(), shares.burnMinor(), false, false));
                                        }
                                        if (outcome == TreasuryAttempt.FAILED_HELD) {
                                            return CompletableFuture.completedFuture(
                                                    RouteResult.done(0L, shares.burnMinor(), true, true));
                                        }
                                        return memory.markPendingAsync()
                                                .thenCompose(ignored -> sinkFallback(shares, sink));
                                    });
                });
    }

    private static CompletableFuture<RouteResult> sinkFallback(
            Shares shares, BiFunction<String, Long, CompletableFuture<Boolean>> sink) {
        return sink.apply("fallback", shares.treasuryMinor())
                .thenApply(
                        sunk -> {
                            if (!Boolean.TRUE.equals(sunk)) {
                                return new RouteResult(false, 0L, shares.burnMinor(), true, false);
                            }
                            return RouteResult.done(
                                    0L, shares.burnMinor() + shares.treasuryMinor(), true, false);
                        });
    }
}
