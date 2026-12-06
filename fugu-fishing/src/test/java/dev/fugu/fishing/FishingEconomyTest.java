package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FishingEconomyTest {
    @TempDir
    Path tempDir;

    @Test
    void enforcesDaily25000CapAndResetsAtTwoAmJst() throws Exception {
        UUID player = UUID.fromString("44444444-4444-4444-4444-444444444444");
        FakeCurrencyService currency = new FakeCurrencyService();
        FakeControlPlaneService control = new FakeControlPlaneService(CoreLocalState.ACTIVE);
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy =
                new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));

        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            Instant beforeTwoAm =
                    ZonedDateTime.of(2026, 12, 6, 1, 50, 0, 0, FishingDatabase.JST).toInstant();
            FishingEconomy.SellOutcome first =
                    economy.sellFishAtomic(db, UUID.randomUUID(), player, 25_000L, beforeTwoAm);
            assertTrue(first.isOk());
            assertEquals(2_500_000L, first.minorCredited());
            assertEquals(25_000L, economy.balanceCoins(player));
            assertEquals(0L, first.dailyRemainingMinor());

            FishingEconomy.SellOutcome blocked =
                    economy.sellFishAtomic(db, UUID.randomUUID(), player, 1L, beforeTwoAm);
            assertFalse(blocked.isOk());
            assertEquals(FishingEconomy.SellStatus.DAILY_LIMIT_EXCEEDED, blocked.status());
            assertEquals(1, currency.sourceCalls);

            Instant afterTwoAm =
                    ZonedDateTime.of(2026, 12, 6, 2, 0, 0, 0, FishingDatabase.JST).toInstant();
            FishingEconomy.SellOutcome nextDay =
                    economy.sellFishAtomic(db, UUID.randomUUID(), player, 500L, afterTwoAm);
            assertTrue(nextDay.isOk());
            assertEquals(25_500L, economy.balanceCoins(player));
        }
    }

    @Test
    void rollsBackDailyReservationOnDefiniteCreditFailureAndFailsClosedOnUnknown() throws Exception {
        UUID player = UUID.fromString("55555555-5555-5555-5555-555555555555");
        FakeCurrencyService currency = new FakeCurrencyService();
        FakeControlPlaneService control = new FakeControlPlaneService(CoreLocalState.ACTIVE);
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy =
                new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));
        Instant now = Instant.parse("2026-12-06T06:00:00Z");

        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            currency.nextError = FuguErrorCode.CORE_BACKPRESSURE;
            FishingEconomy.SellOutcome failed =
                    economy.sellFishAtomic(db, UUID.randomUUID(), player, 1_000L, now);
            assertFalse(failed.isOk());
            assertEquals(FishingEconomy.SellStatus.CREDIT_FAILED, failed.status());
            assertEquals(0L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));
            assertEquals(0L, economy.balanceMinor(player));

            currency.nextError = FuguErrorCode.COMMIT_UNKNOWN;
            FishingEconomy.SellOutcome unknown =
                    economy.sellFishAtomic(db, UUID.randomUUID(), player, 1_000L, now);
            assertFalse(unknown.isOk());
            assertEquals(FuguErrorCode.COMMIT_UNKNOWN, unknown.errorCode());
            assertEquals(100_000L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));
        }
    }

    @Test
    void chargeSinkDeductsCoinsAndMaintenanceBlocksWithoutTouchingDb() throws Exception {
        UUID player = UUID.fromString("66666666-6666-6666-6666-666666666666");
        FakeCurrencyService currency = new FakeCurrencyService();
        FakeControlPlaneService control = new FakeControlPlaneService(CoreLocalState.ACTIVE);
        FishingConfig config = FishingConfig.defaults();
        FishingEconomy economy =
                new FishingEconomy(config, () -> Optional.of(currency), () -> Optional.of(control));

        currency.balances.put(player.toString(), 600_000L); // 6,000 coins
        FishingEconomy.PayResult buyTank =
                economy.chargeSink(
                                UUID.randomUUID(),
                                "shop-aquarium",
                                player,
                                config.coinsToMinor(DisplayKitKind.AQUARIUM.priceCoins()),
                                "fishing-shop")
                        .join();
        assertTrue(buyTank.ok());
        assertEquals(1_000L, economy.balanceCoins(player));

        control.state = CoreLocalState.MAINTENANCE;
        try (FishingDatabase db = new FishingDatabase(tempDir.resolve("fishing.db"))) {
            Instant now = Instant.parse("2026-12-06T06:00:00Z");
            FishingEconomy.SellOutcome maint =
                    economy.sellFishAtomic(db, UUID.randomUUID(), player, 100L, now);
            assertEquals(FishingEconomy.SellStatus.LEDGER_UNAVAILABLE, maint.status());
            assertEquals(0L, db.getDailySoldMinor(player, FishingDatabase.dayKey(now)));
        }
    }

    private static final class FakeControlPlaneService implements ControlPlaneService {
        CoreLocalState state;
        private final ControlContext ctx =
                new ControlContext(new DeploymentId("00000000-0000-0000-0000-000000000099"), 1L);

        FakeControlPlaneService(CoreLocalState state) {
            this.state = state;
        }

        @Override
        public AdoptResult adoptContract(AdoptRequest request) {
            return AdoptResult.ok(ctx, state);
        }

        @Override
        public StatusResult status() {
            return new StatusResult(FuguErrorCode.OK, state, Optional.of(ctx));
        }
    }

    private static final class FakeCurrencyService implements CurrencyService {
        final Map<String, Long> balances = new HashMap<>();
        final AtomicInteger opSeq = new AtomicInteger(1);
        FuguErrorCode nextError = FuguErrorCode.OK;
        int sourceCalls;

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            long bal = balances.getOrDefault(request.playerId().value(), 0L);
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), bal));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            sourceCalls++;
            if (nextError != FuguErrorCode.OK) {
                return PostingResult.error(nextError);
            }
            balances.merge(request.playerId().value(), request.amount().amountMinor(), Long::sum);
            return PostingResult.committed(new OperationId("op-" + opSeq.getAndIncrement()), false);
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            if (nextError != FuguErrorCode.OK) {
                return PostingResult.error(nextError);
            }
            long cur = balances.getOrDefault(request.playerId().value(), 0L);
            if (cur < request.amount().amountMinor()) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balances.put(request.playerId().value(), cur - request.amount().amountMinor());
            return PostingResult.committed(new OperationId("op-" + opSeq.getAndIncrement()), false);
        }
    }
}
