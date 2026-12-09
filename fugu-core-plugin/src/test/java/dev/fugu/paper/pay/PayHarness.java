package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.tab.TabDirectory;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.core.FuguCore;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/** Shared in-memory Core + service wiring for B-136 Pay tests (no Bukkit, no Paper server). */
final class PayHarness implements AutoCloseable {
    static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    static final UUID CAROL = UUID.fromString("33333333-3333-4333-8333-333333333333");
    static final UUID GHOST = UUID.fromString("99999999-9999-4999-8999-999999999999");
    static final CurrencyId COIN = new CurrencyId("fugu_coin");
    static final DeploymentId DEPLOYMENT = new DeploymentId("dep-pay-b136");
    static final Logger LOG = Logger.getLogger("fugu-pay-test");

    final FuguCore core;
    final ControlContext ctx;
    final TabDirectory directoryOverride;
    final PayOperationReader readerOverride;
    final AtomicLong now = new AtomicLong(1_700_000_000_000L);
    final Map<String, UUID> online = new ConcurrentHashMap<>();
    final List<UUID> receiptPokes = new CopyOnWriteArrayList<>();
    final AtomicInteger fundCounter = new AtomicInteger();

    CurrencyService currency;
    PayService service;

    PayHarness() {
        this(null, null, null);
    }

    PayHarness(CurrencyService currencyOverride) {
        this(currencyOverride, null, null);
    }

    PayHarness(CurrencyService currencyOverride, TabDirectory directoryOverride) {
        this(currencyOverride, directoryOverride, null);
    }

    PayHarness(
            CurrencyService currencyOverride,
            TabDirectory directoryOverride,
            PayOperationReader readerOverride) {
        core = FuguCore.openInMemory();
        ctx = activate(core);
        this.directoryOverride = directoryOverride;
        this.readerOverride = readerOverride;
        this.currency = currencyOverride == null ? core.currency() : currencyOverride;
        this.service = build();
        seen(ALICE, "Alice");
        seen(BOB, "Bob");
        online.put("Alice", ALICE);
        online.put("Bob", BOB);
    }

    @Override
    public void close() {
        core.close();
    }

    PayService build() {
        TabDirectory directory =
                directoryOverride == null ? core.playerDirectory() : directoryOverride;
        CurrencyCore currencyCore = (CurrencyCore) core.currency();
        PayPresence presence =
                new PayPresence() {
                    @Override
                    public Optional<UUID> onlineIdByName(String name) {
                        return Optional.ofNullable(online.get(name));
                    }

                    @Override
                    public boolean isOnline(UUID playerId) {
                        return online.containsValue(playerId);
                    }
                };
        return new PayService(
                core.payIntents(),
                core.payNotifications(),
                directory,
                currency,
                readerOverride == null ? currencyCore::lookupOperation : readerOverride,
                () -> ctx,
                COIN,
                2,
                presence,
                now::get,
                ForkJoinPool.commonPool(),
                receiptPokes::add,
                LOG);
    }

    /** Simulates a server restart: a fresh service over the same database. */
    PayService restart() {
        service = build();
        return service;
    }

    void seen(UUID player, String name) {
        core.playerDirectory().recordSeen(player, name, now.get());
    }

    void fund(UUID player, long minor) {
        CurrencyService.PostingResult result =
                core.currency()
                        .postSourceReward(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey(
                                                "fund-" + player + "-" + fundCounter.incrementAndGet()),
                                        new PlayerId(player.toString()),
                                        new AccountId("unused:sink"),
                                        Money.ofMinor(COIN, minor),
                                        ctx,
                                        "test_fund"));
        assertEquals(dev.fugu.contracts.error.FuguErrorCode.OK, result.errorCode());
    }

    long balance(UUID player) {
        return core.currency()
                .getBalance(
                        new CurrencyService.BalanceRequest(
                                new PlayerId(player.toString()), COIN, ctx))
                .balance()
                .orElseThrow()
                .amountMinor();
    }

    long accountCount(UUID player) {
        try (PreparedStatement ps =
                core.engine()
                        .connection()
                        .prepareStatement("SELECT COUNT(*) FROM accounts WHERE player_id = ?")) {
            ps.setString(1, player.toString());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    long operationCount() {
        try (PreparedStatement ps =
                        core.engine().connection().prepareStatement("SELECT COUNT(*) FROM operations");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    PayIntent start(UUID from, String target, String amount) {
        PayResult result = service.start(from, target, amount);
        assertEquals(PayResultCode.CREATED, result.code(), "start rejected: " + result.code());
        return result.intent();
    }

    PayIntent reload(PayIntent intent) {
        return core.payIntents().find(intent.intentId()).orElseThrow();
    }

    PayIntentState state(PayIntent intent) {
        return reload(intent).state();
    }

    PayResult advance(PayIntent intent) {
        now.set(intent.createdUtc() + 3_000L);
        return service.advance(intent.from(), intent.intentId(), now.get());
    }

    PayResult confirm(PayIntent intent) {
        now.set(Math.max(now.get(), intent.createdUtc() + 3_000L));
        return service.confirm(intent.from(), intent.intentId()).join();
    }

    PayResult status(PayIntent intent) {
        return service.status(intent.from(), intent.intentId());
    }

    long pendingNotifications(UUID recipient) {
        return core.payNotifications().list(recipient, 50).stream()
                .filter(n -> !n.delivered())
                .count();
    }

    List<PayIntent> history(UUID player) {
        return core.payIntents().history(player, 50, 0);
    }

    static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, 1L, true));
        assertEquals(dev.fugu.contracts.error.FuguErrorCode.OK, adopted.errorCode());
        return adopted.adoptedContext();
    }

    /** Currency double that records the transfer request and can be settled by the test. */
    static final class FakeCurrency implements CurrencyService {
        final List<TransferRequest> requests = new CopyOnWriteArrayList<>();
        final CompletableFuture<PostingResult> future = new CompletableFuture<>();
        final boolean alwaysCommit;

        FakeCurrency(boolean alwaysCommit) {
            this.alwaysCommit = alwaysCommit;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            throw new UnsupportedOperationException("getBalance");
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException("postSourceReward");
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            requests.add(request);
            if (alwaysCommit) {
                return CompletableFuture.completedFuture(
                        PostingResult.committed(
                                new OperationId(UUID.randomUUID().toString()), false));
            }
            return future;
        }

        void commit() {
            future.complete(
                    PostingResult.committed(
                            new OperationId(UUID.randomUUID().toString()), false));
        }

        void fail() {
            future.complete(PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.VALIDATION_FAILED));
        }

        void loseReply() {
            future.completeExceptionally(new RuntimeException("reply lost"));
        }
    }

    /** Returns one fixed error code without touching Core. */
    static final class ForcedErrorCurrency implements CurrencyService {
        final List<TransferRequest> requests = new CopyOnWriteArrayList<>();
        final dev.fugu.contracts.error.FuguErrorCode code;

        ForcedErrorCurrency(dev.fugu.contracts.error.FuguErrorCode code) {
            this.code = code;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            throw new UnsupportedOperationException("getBalance");
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException("postSourceReward");
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            requests.add(request);
            return CompletableFuture.completedFuture(PostingResult.error(code));
        }
    }

    /** Delegates to real Core, then loses the reply so Pay must mark UNKNOWN. */
    static final class CommitThenFailCurrency implements CurrencyService {
        final CurrencyService real;
        final AtomicInteger calls = new AtomicInteger();

        CommitThenFailCurrency(CurrencyService real) {
            this.real = real;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            throw new UnsupportedOperationException("getBalance");
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException("postSourceReward");
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            calls.incrementAndGet();
            return real.transferAsync(request)
                    .thenCompose(
                            result ->
                                    CompletableFuture.failedFuture(
                                            new RuntimeException("reply lost after commit")));
        }
    }

    static void await(CompletableFuture<?> future) {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
