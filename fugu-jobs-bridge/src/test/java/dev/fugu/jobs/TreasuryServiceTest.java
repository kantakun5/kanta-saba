package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TreasuryServiceTest {
    @TempDir Path temp;

    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-test"), 1L);
    private static final UUID TREASURY = UUID.fromString(JobsTaxSettings.DEFAULT_TREASURY);

    @Test
    void progressGaugeFormatsZeroPartialAndGoalReached() {
        assertEquals("[□□□□□□□□□□] 0%", TreasuryStateStore.formatGauge(0L, 10_000_000L, 10));
        assertEquals("[■■■■■■□□□□] 62%", TreasuryStateStore.formatGauge(6_200_000L, 10_000_000L, 10));
        assertEquals(
                "[■■■■■■■■■■] 125%（目標達成！）",
                TreasuryStateStore.formatGauge(12_500_000L, 10_000_000L, 10));
    }

    @Test
    void dividendSplitsEquallyFromTreasuryWithZeroMinting() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        FakeCurrency currency = new FakeCurrency();
        currency.balances.put(TREASURY, 1_000_000L); // 10,000 coins
        currency.balances.put(p1, 0L);
        currency.balances.put(p2, 0L);
        AtomicLong now = new AtomicLong(1_700_000_000_000L);

        FakePort port =
                new FakePort(
                        currency,
                        List.of(
                                new TreasuryService.OnlineRecipient(p1, "Alice"),
                                new TreasuryService.OnlineRecipient(p2, "Bob"),
                                new TreasuryService.OnlineRecipient(TREASURY, "Treasury")));
        TreasuryStateStore store =
                new TreasuryStateStore(
                        new File(temp.toFile(), "treasury-div.yml"),
                        port.logger(),
                        TreasurySettings.defaults(2));
        TreasuryService svc =
                new TreasuryService(
                        port,
                        COIN,
                        JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of()).settings(),
                        TreasurySettings.defaults(2),
                        store,
                        now::get);

        // 501 minor split among 2 players -> 250 each = 500 total; zero source mints.
        TreasuryService.ActionOutcome res = svc.executeDividend("op", 501L).join();
        assertTrue(res.ok(), res.message());
        assertEquals(2, res.count());
        assertEquals(500L, res.transferredMinor());
        assertEquals(999_500L, currency.balances.get(TREASURY));
        assertEquals(250L, currency.balances.get(p1));
        assertEquals(250L, currency.balances.get(p2));
        assertEquals(0, currency.sourceCalls, "dividend must NEVER mint new coins");
        assertEquals(1, store.recentRedemptions(5).size());
        assertEquals("DIVIDEND", store.recentRedemptions(5).get(0).mode());
    }

    @Test
    void boostCashbackTransfersStrictlyFromTreasuryAndCapsAtBudget() {
        UUID worker = UUID.randomUUID();
        FakeCurrency currency = new FakeCurrency();
        currency.balances.put(TREASURY, 500_000L); // 5,000 coins
        currency.balances.put(worker, 0L);
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        FakePort port = new FakePort(currency, List.of(new TreasuryService.OnlineRecipient(worker, "Miner")));
        File stateFile = new File(temp.toFile(), "treasury-boost.yml");
        TreasuryStateStore store = new TreasuryStateStore(stateFile, port.logger(), TreasurySettings.defaults(2));
        TreasuryService svc =
                new TreasuryService(
                        port,
                        COIN,
                        JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of()).settings(),
                        TreasurySettings.defaults(2),
                        store,
                        now::get);

        // Activate +25% boost with 1000 minor (10 coins) budget for 60 min
        TreasuryService.ActionOutcome started = svc.activateBoost("op", 1_000L, 2_500, 60).join();
        assertTrue(started.ok(), started.message());
        assertTrue(svc.activeBoost().isPresent());

        // Duplicate boost must be rejected while active
        assertFalse(svc.activateBoost("op", 1_000L, 2_500, 60).join().ok());

        // First Jobs payout of 2000 minor -> 25% = 500 minor transferred from treasury
        assertEquals(500L, svc.tryApplyJobsBoost(worker, "Miner", 2_000L, CTX).join());
        assertEquals(499_500L, currency.balances.get(TREASURY));
        assertEquals(500L, currency.balances.get(worker));
        assertEquals(500L, svc.activeBoost().orElseThrow().remainingMinor());

        // Reload state from disk -> remaining budget survives restart!
        TreasuryStateStore reloaded = new TreasuryStateStore(stateFile, port.logger(), TreasurySettings.defaults(2));
        reloaded.load();
        assertEquals(500L, reloaded.activeBoost(now.get()).orElseThrow().remainingMinor());

        // Second Jobs payout of 4000 minor -> wants 1000 minor, clamped to remaining 500 minor, then auto-ends!
        assertEquals(500L, svc.tryApplyJobsBoost(worker, "Miner", 4_000L, CTX).join());
        assertEquals(499_000L, currency.balances.get(TREASURY));
        assertEquals(1_000L, currency.balances.get(worker));
        assertTrue(svc.activeBoost().isEmpty(), "boost must terminate once budget is exhausted");
        assertEquals(0, currency.sourceCalls, "boost cashback must NEVER mint new coins");
    }

    @Test
    void grantAndBurnEnforceBalanceAndNeverMint() {
        UUID winner = UUID.randomUUID();
        FakeCurrency currency = new FakeCurrency();
        currency.balances.put(TREASURY, 10_000L);
        currency.balances.put(winner, 0L);
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        FakePort port = new FakePort(currency, List.of(new TreasuryService.OnlineRecipient(winner, "Win")));
        TreasuryStateStore store =
                new TreasuryStateStore(
                        new File(temp.toFile(), "treasury-grant.yml"),
                        port.logger(),
                        TreasurySettings.defaults(2));
        TreasuryService svc =
                new TreasuryService(
                        port,
                        COIN,
                        JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of()).settings(),
                        TreasurySettings.defaults(2),
                        store,
                        now::get);

        // Over-balance grant rejected
        assertFalse(svc.executeGrant("op", winner, "Win", 20_000L, "大会優勝").join().ok());
        // Valid grant transfers cleanly
        TreasuryService.ActionOutcome g = svc.executeGrant("op", winner, "Win", 6_000L, "大会優勝").join();
        assertTrue(g.ok(), g.message());
        assertEquals(4_000L, currency.balances.get(TREASURY));
        assertEquals(6_000L, currency.balances.get(winner));

        // Burn remaining 4000 minor
        TreasuryService.ActionOutcome b = svc.executeBurn("op", 4_000L, "調整").join();
        assertTrue(b.ok(), b.message());
        assertEquals(0L, currency.balances.get(TREASURY));
        assertEquals(4_000L, currency.sinkTotal);
        assertEquals(0, currency.sourceCalls);
    }

    @Test
    void stopBoostIfIdDoesNotCancelNewerBoost() {
        TreasuryStateStore store =
                new TreasuryStateStore(
                        new File(temp.toFile(), "treasury-stop-id.yml"),
                        Logger.getLogger("TreasuryServiceTest"),
                        TreasurySettings.defaults(2));
        store.startBoost("boost-old", 2_500, 10_000L, 1_000L, 600_000L, "op");
        store.stopBoost();
        store.startBoost("boost-new", 2_500, 10_000L, 2_000L, 600_000L, "op");
        assertTrue(store.stopBoostIfId("boost-old").isEmpty());
        assertTrue(store.activeBoost(2_500L).isPresent());
        assertEquals("boost-new", store.activeBoost(2_500L).get().boostId());
        assertTrue(store.stopBoostIfId("boost-new").isPresent());
        assertTrue(store.activeBoost(2_500L).isEmpty());
    }

    @Test
    void taxCommandFormatIncludesTreasuryAndServerTaxSummary() {
        JobsTaxSettings tax =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of()).settings();
        JobsDailyIncomeService.Snapshot snap = new JobsDailyIncomeService.Snapshot(1_600_000L, 5_000L);
        TreasuryStateStore.ActiveBoost boost =
                new TreasuryStateStore.ActiveBoost("b1", 2_500, 2_000_000L, 500_000L, 0L, 1_800_000L, "op");
        List<String> lines =
                JobsTaxCommand.formatLines(
                        tax,
                        snap,
                        Duration.ofHours(3).plusMinutes(12),
                        OptionalLong.of(6_200_000L),
                        10_000_000L,
                        Optional.of(boost),
                        0L);
        String joined = String.join("\n", lines);
        assertTrue(joined.contains("今日の税（Jobs）"));
        assertTrue(joined.contains("Jobs 収入  16000 ふぐコイン"));
        assertTrue(joined.contains("次の段階（税 10%）まで あと 34000 ふぐコイン"));
        assertTrue(joined.contains("国庫残高  62000 / 目標 100000 ふぐコイン [■■■■■■□□□□] 62%"));
        assertTrue(joined.contains("国庫ブースト発動中  Jobs +25%"));
        assertTrue(joined.contains("/trade 0%"));
        assertTrue(joined.contains("/treasury"));
    }

    private static final class FakePort implements TreasuryService.RuntimePort {
        private final FakeCurrency currency;
        private final List<TreasuryService.OnlineRecipient> online;
        private final List<String> broadcasts = new ArrayList<>();
        private final ControlPlaneService control = new FakeControlPlane();
        private final Logger logger = Logger.getLogger("TreasuryServiceTest");

        FakePort(FakeCurrency currency, List<TreasuryService.OnlineRecipient> online) {
            this.currency = currency;
            this.online = online;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public void scheduleAsync(Runnable task) {
            task.run();
        }

        @Override
        public CurrencyService currencyService() {
            return currency;
        }

        @Override
        public ControlPlaneService controlPlaneService() {
            return control;
        }

        @Override
        public List<TreasuryService.OnlineRecipient> onlinePlayers() {
            return online;
        }

        @Override
        public void sendPlayer(UUID playerId, String message) {}

        @Override
        public void broadcast(String message) {
            broadcasts.add(message);
        }

        @Override
        public Logger logger() {
            return logger;
        }
    }

    private static final class FakeControlPlane implements ControlPlaneService {
        @Override
        public AdoptResult adoptContract(AdoptRequest request) {
            return AdoptResult.ok(CTX, CoreLocalState.ACTIVE);
        }

        @Override
        public StatusResult status() {
            return new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(CTX));
        }
    }

    private static final class FakeCurrency implements CurrencyService {
        final Map<UUID, Long> balances = new HashMap<>();
        final AtomicInteger seq = new AtomicInteger(1);
        int sourceCalls;
        long sinkTotal;

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balances.getOrDefault(id, 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            sourceCalls++;
            UUID id = UUID.fromString(request.playerId().value());
            balances.merge(id, request.amount().amountMinor(), Long::sum);
            return PostingResult.committed(new OperationId("src-" + seq.getAndIncrement()), false);
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            UUID from = UUID.fromString(request.fromPlayerId().value());
            UUID to = UUID.fromString(request.toPlayerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(from, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(from, bal - amt);
            balances.merge(to, amt, Long::sum);
            return CompletableFuture.completedFuture(
                    PostingResult.committed(new OperationId("xfer-" + seq.getAndIncrement()), false));
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(id, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(id, bal - amt);
            sinkTotal += amt;
            return CompletableFuture.completedFuture(
                    PostingResult.committed(new OperationId("sink-" + seq.getAndIncrement()), false));
        }
    }
}
