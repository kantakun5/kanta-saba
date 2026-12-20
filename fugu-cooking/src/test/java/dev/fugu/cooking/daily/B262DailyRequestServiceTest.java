package dev.fugu.cooking.daily;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DailyRequestClaimRow;
import dev.fugu.cooking.daily.DailyCookingRequestService.ClaimOutcome;
import dev.fugu.cooking.daily.DailyCookingRequestService.ClaimStatus;
import dev.fugu.cooking.daily.DailyCookingRequestService.InventoryPort;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-262 daily-request claim flow against a real DB + fake ledger + fake inventory port. */
class B262DailyRequestServiceTest {
    private static final String DAY_KEY = "2026-12-19";
    private static final IngredientId TARGET = DailyCookingRequest.selectForDayKey(DAY_KEY);
    private static final IngredientId OTHER = DailyCookingRequest.candidates().stream()
            .filter(id -> id != TARGET)
            .findFirst()
            .orElseThrow();

    @TempDir
    Path temp;

    /** Mutable fake player state behind a dynamic {@link Player} proxy. */
    private static final class FakePlayerState {
        final UUID uuid = UUID.randomUUID();
        final AtomicBoolean online = new AtomicBoolean(true);
        final AtomicBoolean dead = new AtomicBoolean(false);
    }

    private static Player fakePlayer(FakePlayerState state) {
        return (Player) Proxy.newProxyInstance(
                B262DailyRequestServiceTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> state.uuid;
                    case "isOnline" -> state.online.get();
                    case "isDead" -> state.dead.get();
                    case "getName" -> "Tester";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Plugin fakePlugin() {
        return fakePlugin(true);
    }

    private static Plugin fakePlugin(boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
                B262DailyRequestServiceTest.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLogger" -> Logger.getLogger("b262-daily-test");
                    case "isEnabled" -> enabled;
                    default -> defaultValue(method.getReturnType());
                });
    }

    /**
     * Installs a non-primary-thread fake {@link Server} into the private
     * {@code Bukkit.server} field so the null-dispatcher disabled fallback in
     * {@code dispatchMain} becomes reachable (plugin-disabled simulation).
     * The previous value must be restored via {@link #restoreFakeBukkitServer}.
     */
    private static Object installFakeBukkitServer() throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Object previous = field.get(null);
        Server server = (Server) Proxy.newProxyInstance(
                B262DailyRequestServiceTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isPrimaryThread" -> false;
                    case "getName" -> "FakeServer";
                    default -> defaultValue(method.getReturnType());
                });
        field.set(null, server);
        return previous;
    }

    private static void restoreFakeBukkitServer(Object previous) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, previous);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        return null;
    }

    /** In-memory inventory: counts per (player, ingredient) plus delivered reward seeds. */
    private static final class FakePort implements InventoryPort {
        final Map<UUID, Map<IngredientId, Integer>> counts = new HashMap<>();
        final List<CropType> deliveredSeeds = new ArrayList<>();
        boolean failConsume;
        boolean failCount;

        void setHeld(UUID uuid, IngredientId ingredient, int amount) {
            counts.computeIfAbsent(uuid, k -> new HashMap<>()).put(ingredient, amount);
        }

        int held(UUID uuid, IngredientId ingredient) {
            return counts.getOrDefault(uuid, Map.of()).getOrDefault(ingredient, 0);
        }

        @Override
        public int countHeld(Player player, IngredientId ingredient) {
            if (failCount) {
                throw new IllegalStateException("injected count failure");
            }
            return held(player.getUniqueId(), ingredient);
        }

        @Override
        public boolean consumeHeld(Player player, IngredientId ingredient, int amount) {
            if (failConsume) {
                throw new IllegalStateException("injected consume failure");
            }
            UUID uuid = player.getUniqueId();
            int current = held(uuid, ingredient);
            if (current < amount) {
                return false;
            }
            setHeld(uuid, ingredient, current - amount);
            return true;
        }

        @Override
        public void restoreIngredient(Player player, IngredientId ingredient, int amount) {
            UUID uuid = player.getUniqueId();
            setHeld(uuid, ingredient, held(uuid, ingredient) + amount);
        }

        @Override
        public void deliverSeed(Player player, CropType crop) {
            deliveredSeeds.add(crop);
        }
    }

    /** Ledger fake with an optionally manual (test-driven) source-reward completion. */
    private static final class ManualCurrencyService implements CurrencyService {
        long balanceMinor;
        boolean failSource;
        boolean definitiveSourceFail;
        boolean sourceCommitUnknown;
        boolean failSink;
        boolean definitiveSinkFail;
        boolean sinkCommitUnknown;
        boolean manualSource;
        CompletableFuture<PostingResult> manualFuture;
        String manualKey;
        long manualMinor;
        /** Mid-flight hook fired at the top of {@link #postSinkCharge} (B-271 blocked-turn tests). */
        Runnable onSinkCharge;
        final Map<String, PostingResult> seen = new HashMap<>();
        final List<String> ops = new ArrayList<>();

        ManualCurrencyService(long initialMinor) {
            this.balanceMinor = initialMinor;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(dev.fugu.contracts.money.Money.ofMinor(new CurrencyId("fugu_coin"), balanceMinor));
        }

        private PostingResult replayOf(PostingResult original) {
            return PostingResult.ok(
                    original.operationId().orElse(new OperationId("op-replay")),
                    dev.fugu.contracts.state.OperationStatus.COMMITTED, true);
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return replayOf(seen.get(key));
            }
            if (failSource) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.MAINTENANCE_REQUIRED);
            }
            if (definitiveSourceFail) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.VALIDATION_FAILED);
            }
            if (sourceCommitUnknown) {
                // Posting actually commits, but the caller only sees COMMIT_UNKNOWN.
                balanceMinor += request.amount().amountMinor();
                ops.add(key);
                seen.put(key, PostingResult.committed(new OperationId("op-" + ops.size()), false));
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN);
            }
            balanceMinor += request.amount().amountMinor();
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }

        @Override
        public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
            if (manualSource && manualFuture == null) {
                manualFuture = new CompletableFuture<>();
                manualKey = request.idempotencyKey().value();
                manualMinor = request.amount().amountMinor();
                return manualFuture;
            }
            return CompletableFuture.completedFuture(postSourceReward(request));
        }

        void completeManualSourceOk() {
            assertNotNull(manualFuture, "manual source reward must be pending");
            balanceMinor += manualMinor;
            ops.add(manualKey);
            PostingResult res = PostingResult.committed(new OperationId("op-manual"), false);
            seen.put(manualKey, res);
            CompletableFuture<PostingResult> future = manualFuture;
            manualFuture = null;
            future.complete(res);
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            return CompletableFuture.completedFuture(postSinkCharge(request));
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            if (onSinkCharge != null) {
                onSinkCharge.run();
            }
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return replayOf(seen.get(key));
            }
            if (failSink) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.MAINTENANCE_REQUIRED);
            }
            if (definitiveSinkFail) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.VALIDATION_FAILED);
            }
            long amt = request.amount().amountMinor();
            if (sinkCommitUnknown) {
                // Clawback actually charges, but the caller only sees COMMIT_UNKNOWN.
                balanceMinor -= amt;
                ops.add(key);
                seen.put(key, PostingResult.committed(new OperationId("op-" + ops.size()), false));
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN);
            }
            if (balanceMinor < amt) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.VALIDATION_FAILED);
            }
            balanceMinor -= amt;
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }
    }

    private static CookingEconomy economyWith(ManualCurrencyService currency) {
        ControlContext ctx = new ControlContext(new DeploymentId("test-deploy"), 1L);
        CookingEconomy.LedgerGateway gateway = new CookingEconomy.LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                return Optional.of(currency);
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                return Optional.of(ctx);
            }
        };
        return new CookingEconomy(CookingConfig.defaults(), gateway);
    }

    private DailyCookingRequestService newService(
            CookingDatabase db, CookingEconomy economy, InventoryPort port) {
        DailyCookingRequestService service = new DailyCookingRequestService(
                fakePlugin(), CookingConfig.defaults(), db, economy,
                Runnable::run, port, () -> DAY_KEY, () -> CropType.TOMATO);
        if (port instanceof FakePort fakePort) {
            service.setImmediateDeliverer(player -> deliverPendingSeeds(db, fakePort, player));
        }
        return service;
    }

    /** Simulates {@code FuguCookingPlugin.deliverPendingForPlayer} for queued seed rows only. */
    private static void deliverPendingSeeds(CookingDatabase db, FakePort port, Player player) {
        try {
            for (CookingDatabase.PendingDeliveryRow row : db.listPendingDeliveries(player.getUniqueId())) {
                if ("seed".equals(row.itemKind())) {
                    port.deliverSeed(player, CropType.byId(row.itemId()).orElseThrow());
                    db.deletePendingDelivery(row.id());
                }
            }
        } catch (Exception ex) {
            throw new AssertionError("seed delivery simulation failed", ex);
        }
    }

    /** Runs DDL (fault-injection triggers) on a second connection, like an external fault. */
    private static void executeSql(CookingDatabase db, String sql) throws Exception {
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db.dbFile());
             java.sql.Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private ClaimOutcome claim(DailyCookingRequestService service, Player player) {
        AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
        service.claim(player, ref::set);
        return ref.get();
    }

    /**
     * B-271/Dot監査 e0986325: puts the live operation journal into the degraded
     * (lifecycle-blocked) state so {@code CookingDatabase.isOperationLifecycleBlocked()}
     * reports true for the rest of this test, mirroring a corrupt/lost journal
     * generation at startup or a runtime degradation.
     */
    private static void degradeLifecycle(CookingDatabase db) {
        db.operationJournal().degradeWithReason("test-lifecycle-blocked");
        assertTrue(db.operationJournal().isDegraded());
        assertTrue(db.isOperationLifecycleBlocked());
    }

    @Test
    void successfulClaimConsumesExactlyThreePays250AndGrantsSeed() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 4);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-success.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome outcome = claim(service, player);
            assertNotNull(outcome);
            assertEquals(ClaimStatus.SUCCESS, outcome.status(), outcome.message());
            assertEquals(1, port.held(state.uuid, TARGET), "4 held -> exactly 3 consumed, 1 remains");
            assertEquals(25_000L, currency.balanceMinor, "250C credited");
            assertEquals(List.of(CropType.TOMATO), port.deliveredSeeds, "picked reward seed granted");
            assertEquals(CropType.TOMATO, outcome.rewardSeedCrop());
            DailyRequestClaimRow row = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
            assertTrue(row.completed());
            assertEquals(TARGET.id(), row.ingredientId());
            assertEquals("tomato", row.rewardSeedId());
            assertTrue(db.listPendingDeliveries(state.uuid).isEmpty(),
                    "immediate delivery consumed the TX-seeded pending row");

            // Second claim the same day: already completed, nothing moves.
            ClaimOutcome second = claim(service, player);
            assertEquals(ClaimStatus.ALREADY_COMPLETED, second.status());
            assertEquals(1, port.held(state.uuid, TARGET));
            assertEquals(25_000L, currency.balanceMinor);
            assertEquals(1, port.deliveredSeeds.size());
        }
    }

    @Test
    void insufficientAndWrongIngredientConsumeAndPayNothing() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-insufficient.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);

            port.setHeld(state.uuid, TARGET, 2);
            ClaimOutcome shortByOne = claim(service, player);
            assertEquals(ClaimStatus.INSUFFICIENT_ITEMS, shortByOne.status());
            assertEquals(2, port.held(state.uuid, TARGET));
            assertEquals(0L, currency.balanceMinor);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).isEmpty(), "no reservation left behind");
            assertTrue(port.deliveredSeeds.isEmpty());

            // Plenty of the wrong ingredient still cannot satisfy the request.
            port.setHeld(state.uuid, TARGET, 0);
            port.setHeld(state.uuid, OTHER, 9);
            ClaimOutcome wrong = claim(service, player);
            assertEquals(ClaimStatus.INSUFFICIENT_ITEMS, wrong.status());
            assertEquals(9, port.held(state.uuid, OTHER));
            assertEquals(0L, currency.balanceMinor);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).isEmpty());
        }
    }

    @Test
    void maintenanceCoinFailureKeepsPendingRowAndRetryCompletes() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.failSource = true; // MAINTENANCE_REQUIRED (non-deterministic)
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-coin-fail.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome failed = claim(service, player);
            assertEquals(ClaimStatus.COIN_FAILED, failed.status(), failed.message());
            assertEquals(3, port.held(state.uuid, TARGET), "ingredients are never consumed on coin failure");
            assertEquals(0L, currency.balanceMinor);
            DailyRequestClaimRow pending = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
            assertTrue(pending.pending(), "MAINTENANCE keeps the PENDING reservation for resume");
            assertEquals("tomato", pending.rewardSeedId());
            assertTrue(port.deliveredSeeds.isEmpty());

            currency.failSource = false;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.SUCCESS, retried.status(), retried.message());
            assertEquals(0, port.held(state.uuid, TARGET));
            assertEquals(25_000L, currency.balanceMinor, "retry credits exactly once");
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-" + DAY_KEY + "-" + state.uuid)).count());
            assertEquals(List.of(CropType.TOMATO), port.deliveredSeeds);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
        }
    }

    @Test
    void commitUnknownKeepsPendingAndRetryCompletesWithSingleCredit() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.sourceCommitUnknown = true; // commits, but caller sees COMMIT_UNKNOWN
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-commit-unknown.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome failed = claim(service, player);
            assertEquals(ClaimStatus.COIN_FAILED, failed.status(), failed.message());
            assertTrue(failed.message().contains("COMMIT_UNKNOWN"), failed.message());
            assertEquals(3, port.held(state.uuid, TARGET), "unknown outcome must not consume yet");
            assertEquals(25_000L, currency.balanceMinor, "posting actually committed exactly once");
            DailyRequestClaimRow pending = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
            assertTrue(pending.pending(), "COMMIT_UNKNOWN keeps PENDING (no deletion, no REFUNDED guess)");
            assertTrue(port.deliveredSeeds.isEmpty());

            // Retry resumes the same row/seed/key; the replayed OK proceeds to completion.
            currency.sourceCommitUnknown = false;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.SUCCESS, retried.status(), retried.message());
            assertEquals(0, port.held(state.uuid, TARGET), "retry consumes exactly 3");
            assertEquals(25_000L, currency.balanceMinor, "replay must not double-credit");
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-" + DAY_KEY + "-" + state.uuid)).count());
            assertEquals(List.of(CropType.TOMATO), port.deliveredSeeds);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
        }
    }

    @Test
    void definitiveCoinFailureDeletesReservationAndAllowsRetry() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.definitiveSourceFail = true; // VALIDATION_FAILED: definitively uncharged
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-definitive-fail.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome failed = claim(service, player);
            assertEquals(ClaimStatus.COIN_FAILED, failed.status(), failed.message());
            assertEquals(3, port.held(state.uuid, TARGET));
            assertEquals(0L, currency.balanceMinor);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).isEmpty(),
                    "definitive failure releases the reservation");
            assertTrue(port.deliveredSeeds.isEmpty());

            currency.definitiveSourceFail = false;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.SUCCESS, retried.status(), retried.message());
            assertEquals(0, port.held(state.uuid, TARGET));
            assertEquals(25_000L, currency.balanceMinor);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
        }
    }

    @Test
    void itemsSpentAfterPaymentAreRefundedAndMarkedRefunded() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-refund.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            assertNull(ref.get(), "claim awaits the coin posting");
            assertTrue(service.isClaimInFlight(state.uuid));
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).isPresent(), "PENDING reservation exists");

            // Player spends the ingredients before the posting completes.
            port.setHeld(state.uuid, TARGET, 1);
            currency.completeManualSourceOk();

            ClaimOutcome outcome = ref.get();
            assertNotNull(outcome);
            assertEquals(ClaimStatus.REFUNDED, outcome.status(), outcome.message());
            assertEquals(1, port.held(state.uuid, TARGET), "remaining ingredient untouched");
            assertEquals(0L, currency.balanceMinor, "reward posted then refunded: net zero");
            assertTrue(currency.ops.contains("cook-daily-request-" + DAY_KEY + "-" + state.uuid));
            assertTrue(currency.ops.contains("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid));
            DailyRequestClaimRow refundedRow = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
            assertTrue(refundedRow.refunded(), "refund success marks the row REFUNDED (kept, not deleted)");
            assertFalse(refundedRow.completed());
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(state.uuid));

            // Same-day re-claim: REFUNDED row blocks re-posting/consuming (no double credit).
            port.setHeld(state.uuid, TARGET, 3);
            currency.manualSource = false;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.COIN_FAILED, retried.status(), retried.message());
            assertTrue(retried.message().contains("返金済み"), retried.message());
            assertEquals(3, port.held(state.uuid, TARGET), "REFUNDED retry never consumes");
            assertEquals(0L, currency.balanceMinor, "REFUNDED retry never double-credits");
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-" + DAY_KEY + "-" + state.uuid)).count());
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid)).count());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded());
            assertTrue(port.deliveredSeeds.isEmpty());
        }
    }

    @Test
    void goingOfflineAfterPaymentRefundsWithoutConsuming() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-offline.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            state.online.set(false);
            currency.completeManualSourceOk();

            ClaimOutcome outcome = ref.get();
            assertNotNull(outcome);
            assertEquals(ClaimStatus.REFUNDED, outcome.status(), outcome.message());
            assertEquals(3, port.held(state.uuid, TARGET), "offline inventory is never consumed from");
            assertEquals(0L, currency.balanceMinor, "reward refunded after offline revalidation");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded(),
                    "offline refund also lands in REFUNDED");
            assertTrue(port.deliveredSeeds.isEmpty());
        }
    }

    @Test
    void refundFailureMarksRefundPendingAndRequeryRefunds() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        currency.failSink = true; // clawback (SINK) cannot complete yet
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-refund-fail.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            port.setHeld(state.uuid, TARGET, 1); // spent before revalidation
            currency.completeManualSourceOk();

            ClaimOutcome outcome = ref.get();
            assertNotNull(outcome);
            assertEquals(ClaimStatus.REFUND_FAILED, outcome.status(), outcome.message());
            assertEquals(1, port.held(state.uuid, TARGET), "failed refund still never consumes");
            assertEquals(25_000L, currency.balanceMinor, "reward stands until a retry refunds or completes");
            DailyRequestClaimRow pending = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
            assertTrue(pending.refundPending(),
                    "unknown-outcome refund parks the row in REFUND_PENDING for re-query");
            assertTrue(port.deliveredSeeds.isEmpty());

            // Next click re-queries the same refund key first: now OK, so the clawback is
            // confirmed -> REFUNDED (no consume/seed even though ingredients are back).
            port.setHeld(state.uuid, TARGET, 3);
            currency.manualSource = false;
            currency.failSink = false;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.REFUNDED, retried.status(), retried.message());
            assertEquals(3, port.held(state.uuid, TARGET), "confirmed refund never consumes");
            assertEquals(0L, currency.balanceMinor, "re-query clawback deducts the reward exactly once");
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-" + DAY_KEY + "-" + state.uuid)).count());
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid)).count());
            assertTrue(port.deliveredSeeds.isEmpty());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded());
        }
    }

    @Test
    void concurrentClaimWhileInFlightIsBusyAndNeverDoublePays() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 6);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-busy.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> first = new AtomicReference<>();
            service.claim(player, first::set);
            assertNull(first.get());

            ClaimOutcome busy = claim(service, player);
            assertEquals(ClaimStatus.BUSY, busy.status());

            currency.completeManualSourceOk();
            assertNotNull(first.get());
            assertEquals(ClaimStatus.SUCCESS, first.get().status(), first.get().message());
            assertEquals(3, port.held(state.uuid, TARGET), "exactly one 3-consumption");
            assertEquals(25_000L, currency.balanceMinor, "exactly one reward");
        }
    }

    @Test
    void completedClaimSurvivesRestartAndBlocksDoubleReward() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        Path dbPath = temp.resolve("claim-restart.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            assertEquals(ClaimStatus.SUCCESS, claim(service, player).status());
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            DailyCookingRequestService service = newService(reopened, economyWith(currency), port);
            port.setHeld(state.uuid, TARGET, 3);
            ClaimOutcome afterRestart = claim(service, player);
            assertEquals(ClaimStatus.ALREADY_COMPLETED, afterRestart.status());
            assertEquals(3, port.held(state.uuid, TARGET), "no second consumption after restart");
            assertEquals(25_000L, currency.balanceMinor, "no second reward after restart");
            assertEquals(1, port.deliveredSeeds.size(), "no second seed after restart");
        }
    }

    @Test
    void completionTxFailureRestoresIngredientsAndClawbacks() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-tx-fail.db"))) {
            executeSql(db, "CREATE TRIGGER fail_daily_seed_insert BEFORE INSERT ON pending_deliveries "
                    + "BEGIN SELECT RAISE(ABORT, 'injected pending insert failure'); END");
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome outcome = claim(service, player);
            assertNotNull(outcome);
            assertEquals(ClaimStatus.REFUNDED, outcome.status(), outcome.message());
            assertEquals(3, port.held(state.uuid, TARGET),
                    "consumed ingredients are restored when the completion TX fails");
            assertEquals(0L, currency.balanceMinor, "reward clawed back after TX failure");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded());
            assertTrue(db.listPendingDeliveries(state.uuid).isEmpty(),
                    "rolled-back TX leaves no seed pending row");
            assertTrue(port.deliveredSeeds.isEmpty(), "no seed granted on TX failure");
            executeSql(db, "DROP TRIGGER IF EXISTS fail_daily_seed_insert");
        }
    }

    @Test
    void consumeExceptionRefundsWithoutCompletingOrGranting() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.failConsume = true;
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-consume-fail.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome outcome = claim(service, player);
            assertNotNull(outcome);
            assertEquals(ClaimStatus.REFUNDED, outcome.status(), outcome.message());
            assertEquals(3, port.held(state.uuid, TARGET), "failed consume leaves ingredients untouched");
            assertEquals(0L, currency.balanceMinor, "reward clawed back");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded());
            assertTrue(db.listPendingDeliveries(state.uuid).isEmpty());
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(state.uuid), "exception path still releases in-flight");
        }
    }

    @Test
    void completionTxCreatesSeedPendingRowAtomicallyAndImmediateDeliveryIsIdempotent() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        Path dbPath = temp.resolve("claim-atomic-pending.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            // Simulate offline-at-delivery: deliverer present but does not hand over yet.
            service.setImmediateDeliverer(p -> {});
            ClaimOutcome outcome = claim(service, player);
            assertEquals(ClaimStatus.SUCCESS, outcome.status(), outcome.message());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed(),
                    "COMPLETED is committed together with the seed row");
            var pending = db.listPendingDeliveries(state.uuid);
            assertEquals(1, pending.size(), "seed pending row exists atomically with COMPLETED");
            assertEquals("seed", pending.get(0).itemKind());
            assertEquals("tomato", pending.get(0).itemId());
            assertTrue(port.deliveredSeeds.isEmpty(), "not yet handed over");

            // Join-time delivery hands it over exactly once; a second pass is a no-op.
            deliverPendingSeeds(db, port, player);
            deliverPendingSeeds(db, port, player);
            assertEquals(List.of(CropType.TOMATO), port.deliveredSeeds);
            assertTrue(db.listPendingDeliveries(state.uuid).isEmpty());
        }
        // Restart: completed state (and single delivery) survives; no re-seed.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            DailyCookingRequestService service = newService(reopened, economyWith(currency), port);
            port.setHeld(state.uuid, TARGET, 3);
            assertEquals(ClaimStatus.ALREADY_COMPLETED, claim(service, player).status());
            assertEquals(1, port.deliveredSeeds.size());
            assertEquals(25_000L, currency.balanceMinor);
        }
    }

    @Test
    void refundCommitUnknownThenRequeryOkMarksRefunded() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        currency.sinkCommitUnknown = true; // clawback charges, but caller sees COMMIT_UNKNOWN
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-refund-unknown.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            port.setHeld(state.uuid, TARGET, 1);
            currency.completeManualSourceOk();

            ClaimOutcome outcome = ref.get();
            assertNotNull(outcome);
            assertEquals(ClaimStatus.REFUND_FAILED, outcome.status(), outcome.message());
            assertEquals(0L, currency.balanceMinor, "clawback actually charged exactly once");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refundPending());

            // Re-query replays the same refund key (OK) -> REFUNDED determined, no consume.
            port.setHeld(state.uuid, TARGET, 3);
            currency.manualSource = false;
            currency.sinkCommitUnknown = false;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.REFUNDED, retried.status(), retried.message());
            assertEquals(3, port.held(state.uuid, TARGET));
            assertEquals(0L, currency.balanceMinor, "replay must not deduct twice");
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid)).count());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded());
            assertTrue(port.deliveredSeeds.isEmpty());
        }
    }

    @Test
    void refundPendingDefinitiveRequeryResumesToCompletion() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        currency.failSink = true; // first clawback: MAINTENANCE -> REFUND_PENDING
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-refund-definitive.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            port.setHeld(state.uuid, TARGET, 1);
            currency.completeManualSourceOk();
            assertEquals(ClaimStatus.REFUND_FAILED, ref.get().status(), ref.get().message());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refundPending());
            assertEquals(25_000L, currency.balanceMinor, "reward still credited (clawback never charged)");

            // Re-query now definitively uncharged -> revert to PENDING -> normal completion.
            port.setHeld(state.uuid, TARGET, 3);
            currency.manualSource = false;
            currency.failSink = false;
            currency.definitiveSinkFail = true;
            ClaimOutcome retried = claim(service, player);
            assertEquals(ClaimStatus.SUCCESS, retried.status(), retried.message());
            assertEquals(0, port.held(state.uuid, TARGET), "resumed claim consumes the restored 3");
            assertEquals(25_000L, currency.balanceMinor, "reward replay: still exactly one credit");
            assertEquals(0, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid)).count());
            assertEquals(List.of(CropType.TOMATO), port.deliveredSeeds);
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
        }
    }

    @Test
    void resumedRowValuesAreAuthoritativeForConsumeRewardAndSeed() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        // Row differs from today's config-driven request on every axis.
        port.setHeld(state.uuid, OTHER, 2);
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-row-values.db"))) {
            assertTrue(db.insertDailyRequestClaim(new DailyRequestClaimRow(
                    DAY_KEY, state.uuid.toString(), OTHER.id(), 2, 999L, "rice",
                    DailyRequestClaimRow.STATUS_PENDING, 1_000L, 0L)));
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome outcome = claim(service, player);
            assertEquals(ClaimStatus.SUCCESS, outcome.status(), outcome.message());
            assertEquals(0, port.held(state.uuid, OTHER), "consumes the row's required count of the row's ingredient");
            assertEquals(3, port.held(state.uuid, TARGET), "config ingredient is untouched");
            assertEquals(99_900L, currency.balanceMinor, "pays the row's rewardCoins (999C), not config's 250C");
            assertEquals(List.of(CropType.RICE), port.deliveredSeeds, "grants the row's reward seed");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
        }
    }

    @Test
    void corruptResumedRowIdsFailSafeAsDbFailed() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-corrupt-row.db"))) {
            assertTrue(db.insertDailyRequestClaim(new DailyRequestClaimRow(
                    DAY_KEY, state.uuid.toString(), "no_such_ingredient", 3, 250L, "rice",
                    DailyRequestClaimRow.STATUS_PENDING, 1_000L, 0L)));
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome outcome = claim(service, player);
            assertEquals(ClaimStatus.DB_FAILED, outcome.status(), outcome.message());
            assertEquals(3, port.held(state.uuid, TARGET), "corrupt row never consumes");
            assertEquals(0L, currency.balanceMinor, "corrupt row never charges/credits");
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(state.uuid));
        }
    }

    @Test
    void countExplosionAfterPaymentIsGuardedRefundedAndReleased() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-count-explosion.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            port.failCount = true; // revalidation countHeld explodes after payment
            currency.completeManualSourceOk();

            assertNotNull(ref.get(), "guarded pipeline must still deliver exactly one callback");
            assertEquals(ClaimStatus.REFUNDED, ref.get().status(), ref.get().message());
            assertEquals(3, port.held(state.uuid, TARGET), "nothing consumed on the guarded path");
            assertEquals(0L, currency.balanceMinor, "reward clawed back by the emergency path");
            assertFalse(service.isClaimInFlight(state.uuid), "in-flight always released");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refunded());
            assertTrue(port.deliveredSeeds.isEmpty());
        }
    }

    @Test
    void throwingCallbackStillReleasesInFlightExactlyOnce() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-callback-throws.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            service.claim(player, outcome -> {
                throw new IllegalStateException("injected callback failure");
            });
            assertFalse(service.isClaimInFlight(state.uuid),
                    "callback exception must not leak the in-flight lock");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
            assertEquals(List.of(CropType.TOMATO), port.deliveredSeeds);
            // A follow-up claim is not stuck BUSY.
            assertEquals(ClaimStatus.ALREADY_COMPLETED, claim(service, player).status());
        }
    }

    @Test
    void unavailablePlayerIsRejectedBeforeAnyDbOrLedgerWrite() throws Exception {
        FakePlayerState state = new FakePlayerState();
        state.online.set(false);
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-unavailable.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            ClaimOutcome outcome = claim(service, player);
            assertEquals(ClaimStatus.NOT_AVAILABLE, outcome.status());
            assertEquals(0L, currency.balanceMinor);
            assertEquals(3, port.held(state.uuid, TARGET));
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).isEmpty());
        }
    }

    // ---- B-271/Dot監査 e0986325: dependent-operation lifecycle gate ----

    @Test
    void blockedClaimIssuesNoChargeConsumeRowOrDelivery() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-blocked-entry.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            degradeLifecycle(db);

            ClaimOutcome outcome = claim(service, player);
            assertNotNull(outcome);
            assertEquals(ClaimStatus.NOT_AVAILABLE, outcome.status(), outcome.message());
            assertEquals("料理の台帳が保護状態のため、デイリー依頼は現在停止しています", outcome.message());
            assertEquals(DailyCookingRequestService.LIFECYCLE_BLOCKED_MESSAGE, outcome.message());
            assertEquals(0L, currency.balanceMinor, "blocked claim must never post the reward");
            assertTrue(currency.ops.isEmpty(), "no ledger posting at all while blocked");
            assertEquals(3, port.held(state.uuid, TARGET), "ingredients never consumed while blocked");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).isEmpty(),
                    "no claim row created while blocked");
            assertTrue(db.listPendingDeliveries(state.uuid).isEmpty(),
                    "no seed pending-delivery row created while blocked");
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(state.uuid), "no in-flight residue while blocked");
        }
    }

    @Test
    void blockedReClickOnPendingAndRefundPendingRowsLeavesRowsAndLedgerUntouched() throws Exception {
        FakePlayerState pendingState = new FakePlayerState();
        Player pendingPlayer = fakePlayer(pendingState);
        FakePlayerState refundState = new FakePlayerState();
        Player refundPlayer = fakePlayer(refundState);
        FakePort port = new FakePort();
        port.setHeld(pendingState.uuid, TARGET, 3);
        port.setHeld(refundState.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-blocked-resume.db"))) {
            assertTrue(db.insertDailyRequestClaim(new DailyRequestClaimRow(
                    DAY_KEY, pendingState.uuid.toString(), TARGET.id(), 3, 250L, "tomato",
                    DailyRequestClaimRow.STATUS_PENDING, 1_000L, 0L)));
            assertTrue(db.insertDailyRequestClaim(new DailyRequestClaimRow(
                    DAY_KEY, refundState.uuid.toString(), TARGET.id(), 3, 250L, "tomato",
                    DailyRequestClaimRow.STATUS_REFUND_PENDING, 1_000L, 0L)));
            DailyRequestClaimRow pendingBefore =
                    db.findDailyRequestClaim(DAY_KEY, pendingState.uuid).orElseThrow();
            DailyRequestClaimRow refundBefore =
                    db.findDailyRequestClaim(DAY_KEY, refundState.uuid).orElseThrow();
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            degradeLifecycle(db);

            ClaimOutcome pendingOutcome = claim(service, pendingPlayer);
            assertEquals(ClaimStatus.NOT_AVAILABLE, pendingOutcome.status(), pendingOutcome.message());
            ClaimOutcome refundOutcome = claim(service, refundPlayer);
            assertEquals(ClaimStatus.NOT_AVAILABLE, refundOutcome.status(), refundOutcome.message());

            assertTrue(currency.ops.isEmpty(),
                    "no reward posting and no refund re-query while blocked");
            assertEquals(0L, currency.balanceMinor);
            assertEquals(3, port.held(pendingState.uuid, TARGET));
            assertEquals(3, port.held(refundState.uuid, TARGET));
            assertEquals(pendingBefore, db.findDailyRequestClaim(DAY_KEY, pendingState.uuid).orElseThrow(),
                    "PENDING row unchanged by blocked re-click");
            assertEquals(refundBefore, db.findDailyRequestClaim(DAY_KEY, refundState.uuid).orElseThrow(),
                    "REFUND_PENDING row unchanged (no revert, no refund mark) while blocked");
            assertTrue(db.findDailyRequestClaim(DAY_KEY, pendingState.uuid).orElseThrow().pending());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, refundState.uuid).orElseThrow().refundPending());
            assertTrue(db.listPendingDeliveries(pendingState.uuid).isEmpty());
            assertTrue(db.listPendingDeliveries(refundState.uuid).isEmpty());
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(pendingState.uuid));
            assertFalse(service.isClaimInFlight(refundState.uuid));
        }
    }

    @Test
    void midFlightBlockDuringRefundRequeryPreventsRevertAndRepost() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        currency.failSink = true; // first clawback: MAINTENANCE -> REFUND_PENDING
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-blocked-midflight-requery.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            port.setHeld(state.uuid, TARGET, 1);
            currency.completeManualSourceOk();
            assertEquals(ClaimStatus.REFUND_FAILED, ref.get().status(), ref.get().message());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refundPending());
            assertEquals(25_000L, currency.balanceMinor);
            List<String> opsBefore = List.copyOf(currency.ops);

            // Re-click resumes as REFUND_PENDING; the lifecycle turns blocked while the
            // already-sent refund re-query is in flight (the hook degrades the journal
            // inside the sink posting), and the definitive verdict must then neither
            // revert the row to PENDING nor re-post the reward.
            port.setHeld(state.uuid, TARGET, 3);
            currency.manualSource = false;
            currency.failSink = false;
            currency.definitiveSinkFail = true;
            currency.onSinkCharge = () -> db.operationJournal().degradeWithReason("test-midflight-blocked");
            ClaimOutcome outcome = claim(service, player);

            assertNotNull(outcome);
            assertEquals(ClaimStatus.NOT_AVAILABLE, outcome.status(), outcome.message());
            assertEquals(DailyCookingRequestService.LIFECYCLE_BLOCKED_MESSAGE, outcome.message());
            assertTrue(db.isOperationLifecycleBlocked());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().refundPending(),
                    "blocked mid-flight re-query must not revert REFUND_PENDING -> PENDING");
            assertEquals(opsBefore, currency.ops,
                    "no new ledger posting (refund or reward) after the block");
            assertEquals(25_000L, currency.balanceMinor,
                    "definitive re-query charged nothing; reward never re-posted");
            assertEquals(3, port.held(state.uuid, TARGET), "ingredients never consumed");
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(state.uuid));
        }
    }

    @Test
    void midFlightBlockAfterRewardPostedKeepsSeedQueuedUndelivered() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-blocked-seed-delivery.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            service.claim(player, ref::set);
            assertNull(ref.get(), "claim awaits the coin posting");

            // The lifecycle turns blocked after the reward was sent but before it lands:
            // the already-posted reward still completes this claim atomically (no new
            // posting/refund is issued for it), but the immediate seed handover is held
            // and the seed row stays queued for the gated delivery engine.
            degradeLifecycle(db);
            currency.completeManualSourceOk();

            ClaimOutcome outcome = ref.get();
            assertNotNull(outcome);
            assertEquals(ClaimStatus.SUCCESS, outcome.status(), outcome.message());
            assertTrue(db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow().completed());
            assertEquals(0, port.held(state.uuid, TARGET), "already-paid claim consumes exactly 3");
            assertEquals(25_000L, currency.balanceMinor);
            assertTrue(port.deliveredSeeds.isEmpty(),
                    "no direct seed handover while lifecycle-blocked");
            var pending = db.listPendingDeliveries(state.uuid);
            assertEquals(1, pending.size(),
                    "seed pending row stays queued for the gated delivery engine");
            assertEquals("seed", pending.get(0).itemKind());
            assertEquals("tomato", pending.get(0).itemId());
            assertFalse(service.isClaimInFlight(state.uuid));
        }
    }

    @Test
    void blockedAfterRewardPostedRefundThenFinishHoldsRefundPendingWithoutClawback() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("claim-blocked-refund-then-finish.db"))) {
            DailyCookingRequestService service = newService(db, economyWith(currency), port);
            AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
            AtomicInteger callbacks = new AtomicInteger();
            service.claim(player, outcome -> {
                callbacks.incrementAndGet();
                ref.set(outcome);
            });
            assertNull(ref.get(), "claim awaits the coin posting");
            assertTrue(service.isClaimInFlight(state.uuid));

            // Ingredients drop short before revalidation, then the lifecycle turns
            // blocked after the reward was sent but before it lands. Revalidation now
            // takes the refundThenFinish path, which must post no new clawback while
            // blocked and instead park the row in REFUND_PENDING for re-query.
            port.setHeld(state.uuid, TARGET, 1);
            degradeLifecycle(db);
            currency.completeManualSourceOk();

            ClaimOutcome outcome = ref.get();
            assertNotNull(outcome);
            assertEquals(1, callbacks.get(), "callback fires exactly once");
            assertEquals(ClaimStatus.REFUND_FAILED, outcome.status(), outcome.message());
            assertEquals(DailyCookingRequestService.LIFECYCLE_BLOCKED_MESSAGE, outcome.message());
            assertEquals(25_000L, currency.balanceMinor,
                    "reward stands: no clawback is posted while blocked");
            assertEquals(1, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-" + DAY_KEY + "-" + state.uuid)).count(),
                    "only the already-sent reward posting exists");
            assertEquals(0, currency.ops.stream()
                    .filter(k -> k.equals("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid)).count(),
                    "no SINK clawback posting while blocked");
            DailyRequestClaimRow row = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
            assertTrue(row.refundPending(),
                    "blocked refund holds the row in REFUND_PENDING for re-query after repair");
            assertFalse(row.completed());
            assertFalse(row.refunded());
            assertEquals(1, port.held(state.uuid, TARGET), "ingredients never consumed");
            assertTrue(db.listPendingDeliveries(state.uuid).isEmpty());
            assertTrue(port.deliveredSeeds.isEmpty());
            assertFalse(service.isClaimInFlight(state.uuid), "in-flight released");
        }
    }

    @Test
    void blockedRefundAfterDisablePostsNoClawbackAndHoldsRefundPendingQuietly() throws Exception {
        FakePlayerState state = new FakePlayerState();
        Player player = fakePlayer(state);
        FakePort port = new FakePort();
        port.setHeld(state.uuid, TARGET, 3);
        ManualCurrencyService currency = new ManualCurrencyService(0L);
        currency.manualSource = true;
        // Plugin-disabled simulation: a null main-thread dispatcher plus a disabled
        // plugin and a non-primary-thread Bukkit server send the reward completion
        // through dispatchMain's disabled fallback (onDisabledAfterRewardPosted ->
        // refundAfterDisable) instead of the main-thread onRewardPosted path.
        Object previousServer = installFakeBukkitServer();
        try {
            try (CookingDatabase db =
                    new CookingDatabase(temp.resolve("claim-blocked-refund-after-disable.db"))) {
                DailyCookingRequestService service = new DailyCookingRequestService(
                        fakePlugin(false), CookingConfig.defaults(), db, economyWith(currency),
                        null, port, () -> DAY_KEY, () -> CropType.TOMATO);
                service.setImmediateDeliverer(p -> deliverPendingSeeds(db, port, p));
                AtomicInteger afterChangeCount = new AtomicInteger();
                service.setAfterChange(p -> afterChangeCount.incrementAndGet());
                AtomicReference<ClaimOutcome> ref = new AtomicReference<>();
                AtomicInteger callbacks = new AtomicInteger();
                service.claim(player, outcome -> {
                    callbacks.incrementAndGet();
                    ref.set(outcome);
                });
                assertNull(ref.get(), "claim awaits the coin posting");
                assertTrue(service.isClaimInFlight(state.uuid));

                // The lifecycle turns blocked after the reward was sent but before it
                // lands; the disabled fallback must then post no clawback, hold the
                // row in REFUND_PENDING and finish quietly exactly once.
                port.setHeld(state.uuid, TARGET, 1);
                degradeLifecycle(db);
                currency.completeManualSourceOk();

                ClaimOutcome outcome = ref.get();
                assertNotNull(outcome);
                assertEquals(1, callbacks.get(), "quiet callback fires exactly once");
                assertEquals(0, afterChangeCount.get(), "disabled path stays quiet (no afterChange)");
                assertEquals(ClaimStatus.REFUND_FAILED, outcome.status(), outcome.message());
                assertEquals(DailyCookingRequestService.LIFECYCLE_BLOCKED_MESSAGE, outcome.message());
                assertEquals(25_000L, currency.balanceMinor,
                        "reward stands: no clawback is posted while blocked");
                assertEquals(0, currency.ops.stream()
                        .filter(k -> k.equals("cook-daily-request-refund-" + DAY_KEY + "-" + state.uuid)).count(),
                        "no SINK clawback posting on the disabled path while blocked");
                DailyRequestClaimRow row = db.findDailyRequestClaim(DAY_KEY, state.uuid).orElseThrow();
                assertTrue(row.refundPending(), "disabled blocked refund holds REFUND_PENDING");
                assertFalse(row.completed());
                assertFalse(row.refunded());
                assertEquals(1, port.held(state.uuid, TARGET), "inventory untouched on disabled path");
                assertTrue(db.listPendingDeliveries(state.uuid).isEmpty());
                assertTrue(port.deliveredSeeds.isEmpty());
                assertFalse(service.isClaimInFlight(state.uuid), "in-flight released");
            }
        } finally {
            restoreFakeBukkitServer(previousServer);
        }
    }
}
