package dev.fugu.tv.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.ItemTradeVolume;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.tv.FuguTvPlugin;
import dev.fugu.tv.cmd.TvCommand;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.purchase.TvEconomyBridge;
import dev.fugu.tv.purchase.TvPurchaseService;
import dev.fugu.tv.purchase.TvTraderUnlockBridge;
import dev.fugu.tv.purchase.TvVerifyExtension;
import dev.fugu.tv.verify.cmd.TvVerifyCommandHandler;
import dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class TvVerifyCommandHandlerTest {

    @TempDir
    Path temp;

    static final UUID BOT1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID BOT2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final ControlContext CTX = new ControlContext(new DeploymentId("dep-1"), 1L);

    static final class FakeSender implements TvCommand.TvSender {
        boolean console;
        UUID uuid;
        boolean op;
        boolean admin;
        boolean online = true;
        final List<String> messages = new ArrayList<>();

        static FakeSender player(UUID uuid) {
            var s = new FakeSender();
            s.uuid = uuid;
            return s;
        }

        static FakeSender console() {
            var s = new FakeSender();
            s.console = true;
            return s;
        }

        @Override public boolean isConsole() { return console; }
        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return console ? "CONSOLE" : "Bot"; }
        @Override public boolean isOp() { return op; }
        @Override public boolean hasPermission(String node) {
            if (console) return true;
            if ("fugu.tv.admin".equals(node)) return admin;
            if ("fugu.tv.use".equals(node)) return true;
            return false;
        }
        @Override public boolean online() { return online; }
        @Override public boolean dead() { return false; }
        @Override public String worldName() { return "world"; }
        @Override public double x() { return 0; }
        @Override public double y() { return 64; }
        @Override public double z() { return 0; }
        @Override public void sendMessage(String message) {
            synchronized (messages) { messages.add(message); }
        }

        boolean saw(String substring) {
            synchronized (messages) { return messages.stream().anyMatch(m -> m.contains(substring)); }
        }

        String await(String substring) throws Exception {
            long deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline) {
                synchronized (messages) {
                    for (String m : messages) {
                        if (m.contains(substring)) return m;
                    }
                }
                Thread.sleep(10);
            }
            throw new AssertionError("missing '" + substring + "' in " + messages);
        }
    }

    static final class FakeCurrency implements CurrencyService {
        volatile CurrencyService.PostingResult chargeResult =
                CurrencyService.PostingResult.committed(new OperationId("ledger-1"), false);
        volatile CurrencyService.PostingResult fundResult =
                CurrencyService.PostingResult.committed(new OperationId("fund-ledger-1"), false);
        volatile boolean fundSequence;
        volatile long fixedBalance = 10_000_000L;
        final AtomicInteger balanceCalls = new AtomicInteger();
        final Map<String, CurrencyService.BalanceResult> byPlayer = new LinkedHashMap<>();

        @Override
        public CurrencyService.BalanceResult getBalance(CurrencyService.BalanceRequest request) {
            var mapped = byPlayer.get(request.playerId().value());
            if (mapped != null) {
                return mapped;
            }
            int call = balanceCalls.incrementAndGet();
            long amount = fundSequence ? (call <= 1 ? 0L : 5_500_000L) : fixedBalance;
            return CurrencyService.BalanceResult.ok(
                    dev.fugu.contracts.money.Money.ofMinor(request.currencyId(), amount));
        }

        @Override public CurrencyService.PostingResult postSourceReward(CurrencyService.PostingRequest r) { return fundResult; }
        @Override public CompletableFuture<CurrencyService.PostingResult> postSourceRewardAsync(CurrencyService.PostingRequest r) {
            return CompletableFuture.completedFuture(fundResult);
        }
        @Override public CompletableFuture<CurrencyService.PostingResult> postSinkChargeAsync(CurrencyService.PostingRequest r) {
            return CompletableFuture.completedFuture(chargeResult);
        }
    }

    static final class FakeOperation implements OperationService {
        volatile OperationService.OperationResult result = OperationService.OperationResult.ok(
                new OperationId("delivery-1"), OperationStatus.COMMITTED, "ent-1", false);

        @Override public OperationService.OperationResult executeReward(OperationService.RewardOperationRequest r) { return result; }
        @Override public OperationService.OperationResult getStatus(OperationId op) {
            return OperationService.OperationResult.error(FuguErrorCode.NOT_FOUND);
        }
    }

    static final class FakeControl implements ControlPlaneService {
        @Override public AdoptResult adoptContract(AdoptRequest r) { return AdoptResult.ok(CTX, CoreLocalState.ACTIVE); }
        @Override public StatusResult status() { return new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(CTX)); }
    }

    static final class FakeTrader implements TraderStateService {
        volatile boolean unlocked = true;
        @Override public State get(PlayerId p, String t) { return new State(3, null, null, null); }
        @Override public int addReputation(PlayerId p, String t, int d, Instant n) { return 0; }
        @Override public boolean completeDelivery(PlayerId p, String t, String per, String ok, Instant n) { return true; }
        @Override public int purchased(PlayerId p, String t, String item, String per) { return 0; }
        @Override public boolean tryRecordPurchase(PlayerId p, String t, String item, String per, int limit, Instant n) { return true; }
        @Override public void reset(PlayerId p, String t) {}
        @Override public boolean isUnlocked(PlayerId p, String t) { return unlocked; }
        @Override public Set<String> unlockedTraders(PlayerId p) { return unlocked ? Set.of("blocks") : Set.of(); }
    }

    static final class FakeEntitlement implements EntitlementService {
        volatile EntitlementService.MailboxResult result = EntitlementService.MailboxResult.ok(List.of());
        final Map<String, EntitlementService.MailboxResult> byPlayer = new LinkedHashMap<>();

        @Override
        public MailboxResult listMailbox(MailboxRequest request) {
            var mapped = byPlayer.get(request.playerId().value());
            return mapped != null ? mapped : result;
        }
    }

    static final class FakeTradeLog implements ItemTradeLogService {
        volatile List<ItemTradeVolume> volumes = List.of(new ItemTradeVolume("fugu_tv:tv_small_1x1", 500_000L));
        @Override public void record(String t, String c, String d, int q, long a) {}
        @Override public List<ItemTradeVolume> volumeBetween(Instant from, Instant to) { return volumes; }
    }

    public static final class FakeCorePlugin {
        public String currencyId() { return "fugu_coin"; }
        public int currencyScale() { return 2; }
    }

    public static final class FakeVillagerPlugin {
        public Map<String, Object> traders() { return Map.of("blocks", new Object()); }
    }

    private record Fixture(TvDatabase db, TvDbWriter writer, FakeCurrency currency, FakeOperation operation,
            FakeEntitlement entitlement, TvEconomyBridge bridge, TvPurchaseService service,
            TvVerifyCommandHandler handler, AtomicBoolean gateValid, AtomicReference<String> phase,
            AtomicReference<String> catalogGeneration, AtomicBoolean simulateDisconnect,
            AtomicBoolean mutationsAccepting, AtomicBoolean flipCatalogOnThirdFreeSlot) {}

    /** Test-seam payload syntax check (Material cannot bootstrap ItemStack here). */
    static boolean fakePayloadOk(String payload, dev.fugu.tv.core.furniture.TvFurnitureSpec spec, String token) {
        return payload != null && token != null
                && payload.contains("\"id\":\"" + spec.skuId() + "\"")
                && payload.contains("\"count\":1")
                && payload.contains("\"item_b64\":\"");
    }

    private Fixture newFixture(String name) throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve(name + ".db"), true);
        TvDbWriter writer = new TvDbWriter();
        var gate = new DispatchGate("boot-test");
        var currency = new FakeCurrency();
        var operation = new FakeOperation();
        var entitlement = new FakeEntitlement();
        var trader = new FakeTrader();
        var tradeLog = new FakeTradeLog();
        var bridge = new TvEconomyBridge(
                () -> new TvEconomyBridge.Services(currency, operation, entitlement, new FakeControl(), trader, tradeLog),
                FakeCorePlugin::new);
        var gateValid = new AtomicBoolean(true);
        var phase = new AtomicReference<>("main");
        var catalogGeneration = new AtomicReference<>("b234b-v1");
        var simulateDisconnect = new AtomicBoolean(false);
        var mutationsAccepting = new AtomicBoolean(true);
        var flipCatalogOnThirdFreeSlot = new AtomicBoolean(false);
        var freeSlotCalls = new AtomicInteger();
        var connCalls = new AtomicInteger();
        // Fake PayloadVerifier seam: production default stays strict.
        var service = new TvPurchaseService(db, writer, gate, bridge, gateValid::get, 5_000L,
                TvVerifyCommandHandlerTest::fakePayloadOk);
        var traderBridge = new TvTraderUnlockBridge(() -> trader, FakeVillagerPlugin::new);
        TvVerifyExtension extension = new TvVerifyExtensionImpl(
                dev.fugu.tv.config.TvBuildMetadata.verifyDefault(),
                p -> gateValid.get() && p.equals(phase.get()),
                phase::get);
        Map<String, String> flags = new LinkedHashMap<>();
        for (String k : TvCommand.CORE_RUNTIME_FLAG_KEYS) {
            flags.put(k, "false");
        }
        flags.put("currency-id", "fugu_coin");
        flags.put("currency-scale", "2");
        var ctx = new TvVerifyCommandHandler.VerifyContext() {
            @Override public TvPurchaseService purchaseService() { return service; }
            @Override public TvEconomyBridge economyBridge() { return bridge; }
            @Override public TvTraderUnlockBridge traderBridge() { return traderBridge; }
            @Override public Optional<TvVerifyExtension> verifyExtension() { return Optional.of(extension); }
            @Override public String bootInstanceId() { return "boot-test"; }
            @Override public boolean readyNormal() { return true; }
            @Override public Optional<ControlContext> adoptedContext() { return Optional.of(CTX); }
            @Override public boolean currencyMatches() { return bridge.fuguCoreCurrencyMatches(); }
            @Override public boolean traderUnlocked(UUID player) { return traderBridge.isBlocksUnlocked(player); }
            @Override public int freeSlots(UUID player) {
                int call = freeSlotCalls.incrementAndGet();
                if (flipCatalogOnThirdFreeSlot.get() && call == 3) {
                    // Flip between point 2 and the point-3 buildAuth evaluation:
                    // only a fresh point-3 recompute can see the new generation.
                    catalogGeneration.set("b234b-v2");
                }
                return 1;
            }
            @Override public boolean mutationsAccepting() { return mutationsAccepting.get(); }
            @Override public Optional<UUID> resolvePlayerUuid(String name) {
                if ("fugubot1".equals(name)) return Optional.of(BOT1);
                if ("fugubot2".equals(name)) return Optional.of(BOT2);
                return Optional.empty();
            }
            @Override public Map<String, String> coreRuntimeFlags() { return flags; }
            @Override public CurrencyService currencyService() { return currency; }
            @Override public EntitlementService entitlementService() { return entitlement; }
            @Override public ItemTradeLogService tradeLogService() { return tradeLog; }
            @Override public TraderStateService traderService() { return trader; }
            @Override public Optional<FuguTvPlugin.AdminStatusSnapshot> adminSnapshot() { return Optional.empty(); }
            @Override public Executor asyncExecutor() { return Runnable::run; }
            @Override public String connectionIdOf(UUID player) {
                if (simulateDisconnect.get()) {
                    // First read (buy-entry capture) differs from later reads.
                    return connCalls.incrementAndGet() == 1 ? "conn-boot" : "conn-other";
                }
                return "conn-" + player;
            }
            @Override public String buildDeliveryPayloadJson(
                    dev.fugu.tv.core.furniture.TvFurnitureSpec spec, String issuedToken) {
                return "{\"id\":\"" + spec.skuId() + "\",\"count\":1,\"item_b64\":\"ZmFrZQ==\"}";
            }
            @Override public boolean verifyDeliveryPayload(String payload,
                    dev.fugu.tv.core.furniture.TvFurnitureSpec spec, String issuedToken) {
                return fakePayloadOk(payload, spec, issuedToken);
            }
            @Override public String catalogGeneration() { return catalogGeneration.get(); }
        };
        return new Fixture(db, writer, currency, operation, entitlement, bridge, service,
                new TvVerifyCommandHandler(ctx), gateValid, phase, catalogGeneration, simulateDisconnect,
                mutationsAccepting, flipCatalogOnThirdFreeSlot);
    }

    private void close(Fixture f) throws Exception {
        try { f.db().close(); } finally { f.writer().close(); }
    }

    @Test
    void layer3ConsoleRefusedAndGateInvalidRefused() throws Exception {
        var f = newFixture("layer3-gate");
        try {
            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            assertTrue(console.saw("player-only"));

            var bot = FakeSender.player(BOT1);
            f.gateValid().set(false);
            f.handler().handle(bot, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            assertTrue(bot.saw("rejected"));
            assertFalse(bot.saw("quoteId="));
        } finally { close(f); }
    }

    @Test
    void layer1PlayersRefusedFundAndAdminDiag() throws Exception {
        var f = newFixture("layer1");
        try {
            var opPlayer = FakeSender.player(BOT1);
            opPlayer.op = true;
            opPlayer.admin = true;
            f.handler().handle(opPlayer, new String[]{"fund", "fugubot1", "run-1", "verify-run1"});
            assertTrue(opPlayer.saw("console-only"));
            f.handler().handle(opPlayer, new String[]{"admin-diag", "runtime-state"});
            assertTrue(opPlayer.saw("console-only"));
            assertEquals(0, f.bridge().fundApiInvocations());
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_verify_funding_ops"));
        } finally { close(f); }
    }

    @Test
    void quoteBuyFlowDeliversMailboxRightNotClaimedAndOtherPlayerCannotUseQuote() throws Exception {
        var f = newFixture("buy");
        try {
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            String quoteLine = bot1.await("quoteId=");
            String quoteId = extract(quoteLine, "quoteId=");
            assertTrue(quoteLine.contains("unitPriceMinor=500000"), quoteLine);

            var bot2 = FakeSender.player(BOT2);
            f.handler().handle(bot2, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            assertTrue(bot2.saw("rejected"));
            assertEquals(0, f.bridge().chargeApiInvocations());

            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_wide_3x2", quoteId});
            assertTrue(bot1.saw("tv verify buy: rejected"));

            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            String bought = bot1.await("state=DELIVERED");
            assertTrue(bought.contains("mailboxRight=created"), bought);
            assertTrue(bought.contains("recipientClaimed=false"), bought);
            assertEquals(1, f.bridge().chargeApiInvocations());
            assertEquals(1, f.bridge().rewardMailApiInvocations());
            assertEquals(1L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders WHERE state='DELIVERED'"));

            String orderId = extract(bought, "orderId=");
            var otherOrder = FakeSender.player(BOT2);
            f.handler().handle(otherOrder, new String[]{"order", orderId});
            assertTrue(otherOrder.saw("not found"), otherOrder.messages.toString());

            var selfOrder = FakeSender.player(BOT1);
            f.handler().handle(selfOrder, new String[]{"order", orderId});
            assertTrue(selfOrder.saw("state=DELIVERED"), selfOrder.messages.toString());
        } finally { close(f); }
    }

    @Test
    void buyRejectedWhenConnectionChangesAfterQuote() throws Exception {
        var f = newFixture("buy-conn");
        try {
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            String quoteId = extract(bot1.await("quoteId="), "quoteId=");
            // Connection superseded between capture and point-2 authorization.
            f.simulateDisconnect().set(true);
            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            assertTrue(bot1.saw("tv verify buy: rejected"), bot1.messages.toString());
            assertEquals(0, f.bridge().chargeApiInvocations());
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders"));
        } finally { close(f); }
    }

    @Test
    void buyRejectedWhenCatalogGenerationChangesAfterQuote() throws Exception {
        var f = newFixture("buy-catalog");
        try {
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            String quoteId = extract(bot1.await("quoteId="), "quoteId=");
            f.catalogGeneration().set("b234b-v2");
            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            assertTrue(bot1.saw("tv verify buy: rejected"), bot1.messages.toString());
            assertEquals(0, f.bridge().chargeApiInvocations());
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders"));
        } finally { close(f); }
    }

    @Test
    void buyRejectedWhenBuyerOfflineAfterQuote() throws Exception {
        var f = newFixture("buy-offline");
        try {
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            String quoteId = extract(bot1.await("quoteId="), "quoteId=");
            bot1.online = false;
            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            assertTrue(bot1.saw("tv verify buy: rejected"), bot1.messages.toString());
            assertEquals(0, f.bridge().chargeApiInvocations());
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders"));
        } finally { close(f); }
    }

    private static String extract(String line, String key) {
        int i = line.indexOf(key);
        if (i < 0) return "";
        int start = i + key.length();
        int end = start;
        while (end < line.length() && line.charAt(end) != ' ') end++;
        return line.substring(start, end);
    }

    @Test
    void myMailboxSelfOnlyWithPayloadHash() throws Exception {
        var f = newFixture("mailbox");
        try {
            String payload = "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1}";
            f.entitlement().byPlayer.put(BOT1.toString(), EntitlementService.MailboxResult.ok(List.of(
                    new EntitlementService.MailboxEntry(new dev.fugu.contracts.ids.EntitlementId("ent-9"),
                            dev.fugu.contracts.state.EntitlementStatus.AVAILABLE, "item", payload))));
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"my-mailbox"});
            String line = bot1.await("entitlementId=ent-9");
            String expectedSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
            assertTrue(line.contains("payloadSha256=" + expectedSha), line);
            assertTrue(line.contains("recipientClaimed=false"), line);

            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"my-mailbox"});
            assertTrue(console.saw("player-only"));
        } finally { close(f); }
    }

    @Test
    void fundSingletonOnceSecondAttemptAddsNoApiCall() throws Exception {
        var f = newFixture("fund");
        f.currency().fundSequence = true;
        try {
            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"fund", "fugubot1", "run-1", "verify-run1"});
            console.await("state=FUND_COMMITTED");
            assertEquals(1, f.bridge().fundApiInvocations());
            var persistedBefore = f.service().persistedCasReservations().get("fund");
            assertEquals(1L, persistedBefore);

            var console2 = FakeSender.console();
            f.handler().handle(console2, new String[]{"fund", "fugubot1", "run-2", "verify-run2"});
            console2.await("rejected singleton");
            assertEquals(1, f.bridge().fundApiInvocations());
            assertEquals(persistedBefore, f.service().persistedCasReservations().get("fund"));
        } finally { close(f); }
    }

    @Test
    void runtimeStateFlagsAndRestartCheckPhaseGate() throws Exception {
        var f = newFixture("runtime");
        try {
            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"admin-diag", "runtime-state"});
            for (String key : TvCommand.CORE_RUNTIME_FLAG_KEYS) {
                assertTrue(console.saw("." + key + "=false"), key + " in " + console.messages);
            }
            assertTrue(console.saw("currency-id=fugu_coin"));
            // Control-plane 3-point match is explicitly reported.
            assertTrue(console.saw("stateActive=true"), console.messages.toString());
            assertTrue(console.saw("deploymentIdMatch=true"), console.messages.toString());
            assertTrue(console.saw("controlEpochMatch=true"), console.messages.toString());
            assertTrue(console.saw("state=ACTIVE"), console.messages.toString());

            // restart-check phase: admin-diag still allowed, fund (main-only) refused.
            f.phase().set("restart-check");
            var console2 = FakeSender.console();
            f.handler().handle(console2, new String[]{"admin-diag", "runtime-state"});
            assertTrue(console2.saw("gatePhase=restart-check"));
            f.handler().handle(console2, new String[]{"fund", "fugubot1", "run-1", "verify-run1"});
            assertTrue(console2.saw("tv verify fund: rejected"));
            assertEquals(0, f.bridge().fundApiInvocations());
        } finally { close(f); }
    }

    @Test
    void consoleSenderMessagesStillReachOriginalSenderViaLogMirrorWrapper() throws Exception {
        var f = newFixture("console-mirror");
        try {
            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"no-such-subcommand"});
            // The console log-mirror wrapper must still deliver exactly once
            // to the original sender (Bukkit logging is swallowed without a server).
            long delivered = console.messages.stream()
                    .filter(m -> m.equals("tv verify: unknown or unavailable command")).count();
            assertEquals(1L, delivered, console.messages.toString());
            assertTrue(console.isConsole());
        } finally { close(f); }
    }

    @Test
    void coreBusinessSnapshotApiErrorsAreNotZero() throws Exception {
        var f = newFixture("snapshot");
        try {
            f.currency().byPlayer.put(BOT1.toString(), CurrencyService.BalanceResult.ok(
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId("fugu_coin"), 12_345L)));
            f.currency().byPlayer.put(BOT2.toString(),
                    CurrencyService.BalanceResult.error(FuguErrorCode.VALIDATION_FAILED));
            String payload = "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1}";
            f.entitlement().byPlayer.put(BOT1.toString(), EntitlementService.MailboxResult.ok(List.of(
                    new EntitlementService.MailboxEntry(new dev.fugu.contracts.ids.EntitlementId("ent-1"),
                            dev.fugu.contracts.state.EntitlementStatus.AVAILABLE, "item", payload))));
            f.entitlement().byPlayer.put(BOT2.toString(),
                    EntitlementService.MailboxResult.error(FuguErrorCode.INTERNAL));

            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"admin-diag", "core-business-snapshot",
                    "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z"});
            assertTrue(console.saw("observedStatusScope=AVAILABLE_ONLY"), console.messages.toString());
            assertTrue(console.saw("player=fugubot1 balance: apiOk=true errorCode=OK currencyId=fugu_coin scale=2 amountMinor=12345"),
                    console.messages.toString());
            assertTrue(console.saw("player=fugubot2 balance: apiOk=false errorCode=VALIDATION_FAILED"),
                    console.messages.toString());
            assertFalse(console.messages.stream().anyMatch(m -> m.contains("player=fugubot2 balance") && m.contains("amountMinor=")),
                    console.messages.toString());
            assertTrue(console.saw("player=fugubot1 mailbox: apiOk=true"), console.messages.toString());
            assertTrue(console.saw("player=fugubot2 mailbox: apiOk=false errorCode=INTERNAL"), console.messages.toString());
            assertTrue(console.saw("mailboxEntry: entitlementId=ent-1"), console.messages.toString());
            assertTrue(console.saw("recipientClaimed=false"), console.messages.toString());
            assertTrue(console.saw("trade: apiOk=true observedScope=FIXED_WINDOW_AGGREGATE"), console.messages.toString());
            assertTrue(console.saw("fugu_tv:tv_small_1x1=500000"), console.messages.toString());
            assertTrue(console.saw("blocksUnlocked=true"), console.messages.toString());
            assertTrue(console.saw("persistedCasReservations="), console.messages.toString());
            assertTrue(console.saw("bootApiInvocations="), console.messages.toString());
            for (String m : console.messages) {
                assertFalse(m.contains("apiOk=false") && m.contains("amountMinor=0"), m);
            }
        } finally { close(f); }
    }

    @Test
    void tradeVolumeCommand() throws Exception {
        var f = newFixture("trade");
        try {
            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"admin-diag", "trade-volume", "0", "100000"});
            assertTrue(console.saw("apiOk=true"), console.messages.toString());
            assertTrue(console.saw("fugu_tv:tv_small_1x1=500000"));
        } finally { close(f); }
    }

    @Test
    void buyRejectedWhileDrainingWithoutReserveInsert() throws Exception {
        var f = newFixture("buy-draining");
        try {
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            String quoteId = extract(bot1.await("quoteId="), "quoteId=");
            f.mutationsAccepting().set(false);
            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            assertTrue(bot1.saw("tv verify buy: rejected"), bot1.messages.toString());
            assertEquals(0, f.bridge().chargeApiInvocations());
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders"));
        } finally { close(f); }
    }

    @Test
    void fundRejectedWhileDrainingWithoutDbWrite() throws Exception {
        var f = newFixture("fund-draining");
        f.currency().fundSequence = true;
        try {
            f.mutationsAccepting().set(false);
            var console = FakeSender.console();
            f.handler().handle(console, new String[]{"fund", "fugubot1", "run-1", "verify-run1"});
            assertTrue(console.await("tv verify fund: rejected").contains("rejected"),
                    console.messages.toString());
            assertEquals(0, f.bridge().fundApiInvocations());
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_verify_funding_ops"));
        } finally { close(f); }
    }

    @Test
    void buyPoint3FreshCatalogRecheckBlocksCharge() throws Exception {
        var f = newFixture("buy-point3-catalog");
        try {
            var bot1 = FakeSender.player(BOT1);
            f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
            String quoteId = extract(bot1.await("quoteId="), "quoteId=");
            // Generation flips during the point-3 free-slot read, i.e. after the
            // point-2 capture but before the point-3 buildAuth evaluation.
            f.flipCatalogOnThirdFreeSlot().set(true);
            f.handler().handle(bot1, new String[]{"buy", "fugu_tv:tv_small_1x1", quoteId});
            assertTrue(bot1.saw("state=REJECTED"), bot1.messages.toString());
            assertEquals(0, f.bridge().chargeApiInvocations());
            assertEquals(0, f.bridge().rewardMailApiInvocations());
            assertEquals(1L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders WHERE state='REJECTED'"));
        } finally { close(f); }
    }

    @Test
    void quotesBoundedAtMaxWithOldestEvicted() throws Exception {
        var f = newFixture("quotes-bound");
        try {
            var bot1 = FakeSender.player(BOT1);
            String firstQuoteId = null;
            String lastQuoteId = null;
            int total = TvVerifyCommandHandler.MAX_QUOTES + 4;
            for (int i = 0; i < total; i++) {
                int seenBefore;
                synchronized (bot1.messages) {
                    seenBefore = bot1.messages.size();
                }
                f.handler().handle(bot1, new String[]{"quote", "fugu_tv:tv_small_1x1"});
                // Wait until this iteration's quote line is appended (putQuote runs
                // just before that send), so puts are fully serialized and the
                // bound/eviction outcome is deterministic.
                String line = null;
                long deadline = System.currentTimeMillis() + 10_000;
                while (line == null && System.currentTimeMillis() < deadline) {
                    synchronized (bot1.messages) {
                        for (int j = bot1.messages.size() - 1; j >= seenBefore; j--) {
                            String candidate = bot1.messages.get(j);
                            if (candidate.contains("quoteId=")) {
                                line = candidate;
                                break;
                            }
                        }
                    }
                    if (line == null) {
                        Thread.sleep(5);
                    }
                }
                assertTrue(line != null, "quote " + i + " never issued");
                String quoteId = extract(line, "quoteId=");
                if (i == 0) {
                    firstQuoteId = quoteId;
                }
                lastQuoteId = quoteId;
            }
            // The oldest quote was evicted at the bound; the newest still buys.
            var botFirst = FakeSender.player(BOT1);
            f.handler().handle(botFirst, new String[]{"buy", "fugu_tv:tv_small_1x1", firstQuoteId});
            assertTrue(botFirst.saw("tv verify buy: rejected"), botFirst.messages.toString());
            assertEquals(0, f.bridge().chargeApiInvocations());

            var botLast = FakeSender.player(BOT1);
            f.handler().handle(botLast, new String[]{"buy", "fugu_tv:tv_small_1x1", lastQuoteId});
            String bought = botLast.await("state=DELIVERED");
            assertTrue(bought.contains("mailboxRight=created"), bought);
            assertEquals(1, f.bridge().chargeApiInvocations());
        } finally { close(f); }
    }
}
