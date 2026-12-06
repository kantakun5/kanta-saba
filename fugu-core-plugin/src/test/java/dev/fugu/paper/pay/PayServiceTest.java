package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.core.FuguCore;
import dev.fugu.paper.notice.JoinNotices;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PayServiceTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID CHARLIE = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private static final class StubRuntime implements PayService.Runtime {
        boolean economyActive = true;
        CurrencyService currency;
        ControlContext ctx;
        final Set<UUID> raidPlayers = new HashSet<>();
        final Map<String, PayService.TargetInfo> onlineByName = new HashMap<>();
        final Map<String, PayService.TargetInfo> cachedOfflineByName = new HashMap<>();
        final List<String> notifications = new ArrayList<>();
        RuntimeException asyncFailure;
        final AtomicInteger asyncCalls = new AtomicInteger();

        @Override
        public boolean isEconomyActive() {
            return economyActive;
        }

        @Override
        public CurrencyService currencyService() {
            return currency;
        }

        @Override
        public ControlContext controlContext() {
            return ctx;
        }

        @Override
        public boolean isInRaidWorld(UUID playerId) {
            return raidPlayers.contains(playerId);
        }

        @Override
        public Optional<PayService.TargetInfo> findOnlineTarget(String name) {
            for (PayService.TargetInfo info : onlineByName.values()) {
                if (info.name().equalsIgnoreCase(name)) {
                    return Optional.of(info);
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<PayService.TargetInfo> findCachedOfflineTarget(String name) {
            for (PayService.TargetInfo info : cachedOfflineByName.values()) {
                if (info.name().equalsIgnoreCase(name)) {
                    return Optional.of(info);
                }
            }
            return Optional.empty();
        }

        @Override
        public List<PayService.TargetInfo> listOnlineTargets(UUID excludePlayerId) {
            return onlineByName.values().stream()
                    .filter(t -> excludePlayerId == null || !t.playerId().equals(excludePlayerId))
                    .toList();
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public void runAsync(Runnable task) {
            asyncCalls.incrementAndGet();
            if (asyncFailure != null) {
                throw asyncFailure;
            }
            task.run();
        }

        @Override
        public boolean notifyRecipient(UUID targetId, String senderName, String formattedAmount) {
            boolean online = onlineByName.values().stream().anyMatch(t -> t.playerId().equals(targetId));
            if (online) {
                notifications.add(targetId + ":" + senderName + " から " + formattedAmount + " ふぐコイン を受け取りました");
            }
            return online;
        }

        @Override
        public void logInfo(String message) {}

        @Override
        public void logWarning(String message, Throwable error) {}
    }

    @Test
    void transferMovesCoinsNotifiesOnlineRecipientAndChecksBalance() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-pay"), 1L, true))
                            .adoptedContext();
            core.currency()
                    .postSourceReward(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey("seed-alice"),
                                    new PlayerId(ALICE.toString()),
                                    new AccountId("system:source"),
                                    Money.ofMinor(COIN, 50_000L),
                                    ctx,
                                    "seed"));

            StubRuntime rt = new StubRuntime();
            rt.currency = core.currency();
            rt.ctx = ctx;
            rt.onlineByName.put("Bob", new PayService.TargetInfo(BOB, "Bob", true));
            rt.cachedOfflineByName.put("Charlie", new PayService.TargetInfo(CHARLIE, "Charlie", false));

            PayService pay = new PayService(rt, COIN, 2, 1L, 100_000_000L);
            PayService.TransferOutcome ok =
                    pay.transferAsync(ALICE, "Alice", BOB, "Bob", 12_550L).join();

            assertTrue(ok.ok());
            assertEquals(FuguErrorCode.OK, ok.errorCode());
            assertEquals(37_450L, ok.newBalanceMinor());
            assertTrue(ok.recipientOnline());
            assertEquals(1, rt.notifications.size());
            assertTrue(rt.notifications.get(0).contains("Alice から 125.5 ふぐコイン を受け取りました"));

            long bobBal =
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(new PlayerId(BOB.toString()), COIN, ctx))
                            .balance()
                            .orElseThrow()
                            .amountMinor();
            assertEquals(12_550L, bobBal);

            // Offline cached target receives funds without online chat notification.
            PayService.TransferOutcome offlineOk =
                    pay.transferAsync(ALICE, "Alice", CHARLIE, "Charlie", 10_000L).join();
            assertTrue(offlineOk.ok());
            assertFalse(offlineOk.recipientOnline());
            assertEquals(1, rt.notifications.size());
        }
    }

    @Test
    void rejectsSelfMaintenanceRaidBoundsAndInsufficientFunds() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-pay-err"), 1L, true))
                            .adoptedContext();
            core.currency()
                    .postSourceReward(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey("seed-alice-2"),
                                    new PlayerId(ALICE.toString()),
                                    new AccountId("system:source"),
                                    Money.ofMinor(COIN, 5_000L),
                                    ctx,
                                    "seed"));

            StubRuntime rt = new StubRuntime();
            rt.currency = core.currency();
            rt.ctx = ctx;
            PayService pay = new PayService(rt, COIN, 2, 100L, 1_000_000L);

            assertEquals(
                    "自分自身には送金できません。",
                    pay.transferAsync(ALICE, "Alice", ALICE, "Alice", 1_000L).join().message());

            assertFalse(pay.transferAsync(ALICE, "Alice", BOB, "Bob", 0L).join().ok());
            assertFalse(pay.transferAsync(ALICE, "Alice", BOB, "Bob", 50L).join().ok());
            assertFalse(pay.transferAsync(ALICE, "Alice", BOB, "Bob", 2_000_000L).join().ok());

            PayService.TransferOutcome nsf =
                    pay.transferAsync(ALICE, "Alice", BOB, "Bob", 10_000L).join();
            assertFalse(nsf.ok());
            assertEquals(FuguErrorCode.VALIDATION_FAILED, nsf.errorCode());

            rt.raidPlayers.add(ALICE);
            PayService.TransferOutcome raidSender =
                    pay.transferAsync(ALICE, "Alice", BOB, "Bob", 1_000L).join();
            assertFalse(raidSender.ok());
            assertTrue(raidSender.message().contains("レイドワールド"));
            rt.raidPlayers.clear();

            rt.raidPlayers.add(BOB);
            assertFalse(pay.transferAsync(ALICE, "Alice", BOB, "Bob", 1_000L).join().ok());
            rt.raidPlayers.clear();

            rt.economyActive = false;
            assertEquals(
                    JoinNotices.MAINTENANCE,
                    pay.transferAsync(ALICE, "Alice", BOB, "Bob", 1_000L).join().message());
        }
    }

    @Test
    void inFlightLockPreventsDoubleSpendAndReleasesOnCompletion() {
        StubRuntime rt = new StubRuntime();
        CompletableFuture<CurrencyService.PostingResult> pendingTransfer = new CompletableFuture<>();
        rt.ctx = new ControlContext(new DeploymentId("dep-lock"), 1L);
        rt.currency =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.ok(Money.ofMinor(COIN, 50_000L));
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
                        assertEquals(PayService.TRANSFER_REASON, request.reason());
                        assertTrue(request.idempotencyKey().value().startsWith("pay:" + ALICE + ":" + BOB + ":1000:"));
                        return pendingTransfer;
                    }
                };

        PayService pay = new PayService(rt, COIN, 2, 1L, 100_000_000L);
        CompletableFuture<PayService.TransferOutcome> first =
                pay.transferAsync(ALICE, "Alice", BOB, "Bob", 1_000L);
        assertTrue(pay.isInFlight(ALICE));

        PayService.TransferOutcome second =
                pay.transferAsync(ALICE, "Alice", BOB, "Bob", 1_000L).join();
        assertFalse(second.ok());
        assertEquals(FuguErrorCode.QUEUE_FULL, second.errorCode());

        pendingTransfer.complete(
                CurrencyService.PostingResult.committed(new OperationId("op-1"), false));
        assertTrue(first.join().ok());
        assertFalse(pay.isInFlight(ALICE));
    }

    @Test
    void targetResolutionAmountParsingAndAsyncFailureSafety() {
        StubRuntime rt = new StubRuntime();
        rt.onlineByName.put("Alice", new PayService.TargetInfo(ALICE, "Alice", true));
        rt.onlineByName.put("Bob", new PayService.TargetInfo(BOB, "Bob", true));
        rt.cachedOfflineByName.put("Bob", new PayService.TargetInfo(CHARLIE, "Bob", false));
        rt.cachedOfflineByName.put("Charlie", new PayService.TargetInfo(CHARLIE, "Charlie", false));
        rt.asyncFailure = new IllegalStateException("plugin disabling");
        rt.currency =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.ok(Money.ofMinor(COIN, 100L));
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        throw new UnsupportedOperationException();
                    }
                };
        rt.ctx = new ControlContext(new DeploymentId("dep"), 1L);

        PayService pay = new PayService(rt, COIN, 2, 1L, 100_000_000L);

        // Online takes precedence over cached offline.
        PayService.TargetLookup bobLookup = pay.resolveTarget(ALICE, "bob");
        assertEquals(PayService.LookupStatus.FOUND, bobLookup.status());
        assertEquals(BOB, bobLookup.target().playerId());
        assertTrue(bobLookup.target().online());

        PayService.TargetLookup charlieLookup = pay.resolveTarget(ALICE, "charlie");
        assertEquals(PayService.LookupStatus.FOUND, charlieLookup.status());
        assertEquals(CHARLIE, charlieLookup.target().playerId());
        assertFalse(charlieLookup.target().online());

        assertEquals(PayService.LookupStatus.SELF, pay.resolveTarget(ALICE, "Alice").status());
        assertEquals(PayService.LookupStatus.NOT_FOUND, pay.resolveTarget(ALICE, "Unknown").status());
        assertEquals(PayService.LookupStatus.EMPTY_INPUT, pay.resolveTarget(ALICE, "  \u3000 ").status());

        assertEquals(OptionalLong.of(10_000L), pay.parseAmountMinor("100"));
        assertEquals(OptionalLong.of(100_050L), pay.parseAmountMinor("1,000.5"));
        assertTrue(pay.parseAmountMinor("-10").isEmpty());
        assertTrue(pay.parseAmountMinor("1.234").isEmpty());
        assertTrue(pay.parseAmountMinor("1e3").isEmpty());
        assertEquals("1,000", pay.formatCoins(100_000L));
        assertEquals("1,000.5", pay.formatCoins(100_050L));
        assertTrue(PayService.isRaidWorldName("fugu_raid"));
        assertTrue(PayService.isRaidWorldName("fugu_raid_2"));
        assertFalse(PayService.isRaidWorldName("world"));

        // Async scheduler failure must complete cleanly with empty, never hang.
        assertTrue(pay.getBalanceMinorAsync(ALICE).join().isEmpty());
    }
}
