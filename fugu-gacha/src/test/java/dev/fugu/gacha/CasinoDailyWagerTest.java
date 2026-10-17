package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.JobsDailyIncomeService;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CasinoDailyWagerTest {
    private static final long COIN = 100L;
    private static final long FLOOR = 1_000L * COIN;

    @TempDir File tempDir;

    @Test
    void floorIsOneThousandCoinsUnlessJobsGrossIsHigher() {
        assertEquals(FLOOR, CasinoDailyLimits.limitMinor(1000, 2, 1.0, 0L));
        assertEquals(FLOOR, CasinoDailyLimits.limitMinor(1000, 2, 1.0, 500L * COIN));
        assertEquals(2_500L * COIN, CasinoDailyLimits.limitMinor(1000, 2, 1.0, 2_500L * COIN));
        assertEquals(1_250L * COIN, CasinoDailyLimits.limitMinor(1000, 2, 0.5, 2_500L * COIN));
    }

    @Test
    void perBetMaxStaysInFrontOfTheDailyCap() {
        long max = 10_000L * COIN;
        assertEquals(CasinoDailyLimits.StakeCheck.DAILY, CasinoDailyLimits.classify(max, max, FLOOR));
        assertEquals(CasinoDailyLimits.StakeCheck.OK, CasinoDailyLimits.classify(max, max, max));
        assertEquals(
                CasinoDailyLimits.StakeCheck.PER_BET,
                CasinoDailyLimits.classify(max + 1, max, Long.MAX_VALUE));
    }

    @Test
    void threeGamesShareOneCapAndAPartialBetIsRefused() {
        CasinoWagerGate gate = gate(0L, Instant.parse("2026-10-17T12:00:00Z"));
        UUID player = UUID.randomUUID();
        CasinoWagerGate.Attempt slot = gate.begin(player, 600L * COIN);
        assertTrue(slot.accepted());
        CasinoWagerGate.Attempt blackjack = gate.begin(player, 500L * COIN);
        assertFalse(blackjack.accepted());
        assertEquals(400L * COIN, blackjack.remainingMinor());
        assertTrue(blackjack.message().contains("残り 400.00"));
        assertTrue(blackjack.message().contains("仕事で稼ぐと増えます"));
        assertTrue(gate.begin(player, 400L * COIN).accepted());
        assertFalse(gate.begin(player, 1L).accepted());
    }

    @Test
    void coinflipCountsEachPlayerAndAVoidReturnsTheBudget() {
        CasinoWagerGate gate = gate(0L, Instant.parse("2026-10-17T12:00:00Z"));
        UUID challenger = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        long stake = 800L * COIN;
        CasinoWagerGate.Attempt left = gate.begin(challenger, stake);
        CasinoWagerGate.Attempt right = gate.begin(target, stake);
        assertTrue(left.accepted());
        assertTrue(right.accepted());
        assertFalse(gate.begin(challenger, 300L * COIN).accepted());
        gate.refund(left);
        gate.refund(left);
        assertTrue(gate.begin(challenger, 300L * COIN).accepted());
        assertTrue(gate.rejection(target, 300L * COIN).isPresent());
        assertTrue(gate.rejection(target, 200L * COIN).isEmpty());
    }

    @Test
    void dayRollsAtTwoAmTokyoAndTheCapEmpties() {
        Instant before =
                ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(1, 59), CasinoDay.ZONE).toInstant();
        Instant after =
                ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(2, 0), CasinoDay.ZONE).toInstant();
        assertEquals("2026-08-08", CasinoDay.dayKey(before));
        assertEquals("2026-08-09", CasinoDay.dayKey(after));

        AtomicReference<Instant> clock = new AtomicReference<>(before);
        CasinoWagerGate gate = gate(0L, clock);
        UUID player = UUID.randomUUID();
        assertTrue(gate.begin(player, FLOOR).accepted());
        assertFalse(gate.begin(player, 1L).accepted());
        clock.set(after);
        assertTrue(gate.begin(player, FLOOR).accepted());
    }

    @Test
    void missingOrFailingJobsServiceUsesTheFloor() {
        Logger logger = Logger.getLogger("casino-wager-test");
        Instant now = Instant.parse("2026-08-08T20:00:00Z");
        BukkitJobsGross absent = new BukkitJobsGross(logger, () -> null);
        assertEquals(CasinoDay.dayKey(now), absent.dayKey(now));
        assertEquals(0L, absent.grossMinor("player", "2026-08-08"));

        BukkitJobsGross down =
                new BukkitJobsGross(logger, () -> new FixedIncome("should-not-be-used", 9_999L, true));
        assertEquals(CasinoDay.dayKey(now), down.dayKey(now));
        assertEquals(0L, down.grossMinor("player", "2026-08-08"));

        BukkitJobsGross present = new BukkitJobsGross(logger, () -> new FixedIncome("2099-01-01", 2_500L * COIN, false));
        assertEquals("2099-01-01", present.dayKey(now));
        assertEquals(2_500L * COIN, present.grossMinor("player", "2099-01-01"));

        CasinoWagerGate gate = gate(present, Instant::now);
        UUID player = UUID.randomUUID();
        assertTrue(gate.begin(player, 2_500L * COIN).accepted());
        assertFalse(gate.begin(player, 1L).accepted());
    }

    @Test
    void usageSurvivesReloadAndAnOrphanVoidReturnsThatDay() {
        Logger logger = Logger.getLogger("casino-wager-test");
        File file = new File(tempDir, "casino-wagers.yml");
        String player = "11111111-1111-1111-1111-111111111111";
        String day = "2026-10-17";
        CasinoWagerBook book = new CasinoWagerBook(file, logger);
        Optional<CasinoWagerBook.Reservation> reserved = book.tryReserve(player, day, 60_000L, FLOOR);
        assertTrue(reserved.isPresent());
        book.attach(reserved.get(), "op-1");

        CasinoWagerBook loaded = CasinoWagerBook.load(file, logger);
        assertEquals(60_000L, loaded.wagered(player, day));
        loaded.voidHold("op-1");
        loaded.voidHold("op-1");
        assertEquals(0L, loaded.wagered(player, day));

        CasinoWagerBook again = CasinoWagerBook.load(file, logger);
        assertEquals(0L, again.wagered(player, day));
        assertTrue(again.tryReserve(player, day, FLOOR, FLOOR).isPresent());
    }

    private CasinoWagerGate gate(long grossMinor, Instant now) {
        return gate(grossMinor, () -> now);
    }

    private CasinoWagerGate gate(long grossMinor, AtomicReference<Instant> clock) {
        return gate(grossMinor, clock::get);
    }

    private CasinoWagerGate gate(long grossMinor, java.util.function.Supplier<Instant> clock) {
        return gate(new GrossSource(grossMinor), clock);
    }

    private CasinoWagerGate gate(CasinoWagerGate.JobsGrossSource jobs, java.util.function.Supplier<Instant> clock) {
        CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, UUID.randomUUID() + ".yml"), Logger.getLogger("casino-wager-test"));
        return new CasinoWagerGate(book, jobs, settings(), clock);
    }

    private static CasinoWagerGate.LimitSettings settings() {
        return new CasinoWagerGate.LimitSettings() {
            @Override
            public long minCoins() {
                return 1000L;
            }

            @Override
            public int scale() {
                return 2;
            }

            @Override
            public double jobsRatio() {
                return 1.0;
            }
        };
    }

    private static final class GrossSource implements CasinoWagerGate.JobsGrossSource {
        private final long grossMinor;

        private GrossSource(long grossMinor) {
            this.grossMinor = grossMinor;
        }

        @Override
        public String dayKey(Instant instant) {
            return CasinoDay.dayKey(instant);
        }

        @Override
        public long grossMinor(String playerId, String dayKey) {
            return grossMinor;
        }
    }

    private static final class FixedIncome implements JobsDailyIncomeService {
        private final String day;
        private final long gross;
        private final boolean fail;

        private FixedIncome(String day, long gross, boolean fail) {
            this.day = day;
            this.gross = gross;
            this.fail = fail;
        }

        @Override
        public String dayKey(Instant instant) {
            if (fail) {
                throw new IllegalStateException("down");
            }
            return day;
        }

        @Override
        public Instant nextRollover(Instant instant) {
            return instant;
        }

        @Override
        public JobsDailyIncomeService.Snapshot get(String playerId, String dayKey) {
            if (fail) {
                throw new IllegalStateException("down");
            }
            return new JobsDailyIncomeService.Snapshot(gross, 0L);
        }

        @Override
        public CompletableFuture<JobsDailyIncomeService.Applied> apply(
                String playerId, String dayKey, long grossDelta, JobsDailyIncomeService.TaxCalculator taxOf) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }

        @Override
        public CompletableFuture<JobsDailyIncomeService.Snapshot> revert(
                String playerId, String dayKey, long grossDelta, long taxDelta) {
            return CompletableFuture.failedFuture(new UnsupportedOperationException());
        }
    }
}
