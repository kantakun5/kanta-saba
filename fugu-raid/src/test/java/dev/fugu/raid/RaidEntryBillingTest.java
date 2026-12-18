package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit & regression tests for Wave 4A {@link RaidEntryBillingService}, async compensation, /raid join billing, and STARTING shutdown/end refunds (P0-1, P0-2, P2-3). */
final class RaidEntryBillingTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID P3 = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static RaidConfig configWithBilling(boolean chargeEnabled, boolean cooldownEnabled) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", chargeEnabled);
        yaml.set("raid.entry.cooldown-enabled", cooldownEnabled);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin =
                TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        return new RaidConfig(plugin);
    }

    private static final class StubBillingGateway implements RaidEntryBillingService.BillingGateway {
        final AtomicBoolean economyActive = new AtomicBoolean(true);
        final Map<UUID, Long> balancesMinor = new HashMap<>();
        final List<String> chargeKeys = new ArrayList<>();
        final List<String> chargeReasons = new ArrayList<>();
        final List<String> refundKeys = new ArrayList<>();
        final Set<String> creditedRefundKeys = new HashSet<>();
        final ArrayDeque<RaidEntryBillingService.PostingOutcome> refundFailureOutcomes = new ArrayDeque<>();
        final Map<UUID, CompletableFuture<RaidEntryBillingService.PostingOutcome>> heldChargeFutures = new HashMap<>();
        final Map<UUID, String> heldChargeKeys = new HashMap<>();
        final Map<UUID, Long> heldChargeAmounts = new HashMap<>();
        final List<String> reconcileKeys = new ArrayList<>();
        UUID failChargeForPlayer = null;
        UUID unknownOutcomeForPlayer = null;
        boolean unknownDeductsBalance = false;
        boolean refundCreditThenUnknownOnce = false;
        int chargePostCount = 0;
        int refundPostCount = 0;
        RaidEntryBillingService.PostingOutcome reconcileOutcome = RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN;
        long probeMinorPerCoin = 100L;

        void completeHeldChargeCommit(UUID playerId) {
            CompletableFuture<RaidEntryBillingService.PostingOutcome> future = heldChargeFutures.remove(playerId);
            String key = heldChargeKeys.remove(playerId);
            Long amount = heldChargeAmounts.remove(playerId);
            assertTrue(future != null, "expected a held charge for " + playerId);
            long minor = amount == null ? 0L : amount;
            balancesMinor.put(playerId, balancesMinor.getOrDefault(playerId, 0L) - minor);
            chargeKeys.add(playerId + ":" + minor + ":" + key);
            future.complete(RaidEntryBillingService.PostingOutcome.COMMITTED);
        }

        @Override
        public boolean isEconomyActive() {
            return economyActive.get();
        }

        @Override
        public CompletableFuture<Long> getBalanceMinorAsync(UUID playerId, String currencyId) {
            return CompletableFuture.completedFuture(balancesMinor.getOrDefault(playerId, 0L));
        }

        @Override
        public CompletableFuture<RaidEntryBillingService.PostingOutcome> postSinkChargeAsync(
                UUID playerId, String currencyId, long minorCost, String idempotencyKey, String reason) {
            chargePostCount++;
            chargeReasons.add(reason);
            CompletableFuture<RaidEntryBillingService.PostingOutcome> held = heldChargeFutures.get(playerId);
            if (held != null) {
                heldChargeKeys.put(playerId, idempotencyKey);
                heldChargeAmounts.put(playerId, minorCost);
                return held;
            }
            if (!economyActive.get() || playerId.equals(failChargeForPlayer)) {
                return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED);
            }
            if (playerId.equals(unknownOutcomeForPlayer)) {
                if (unknownDeductsBalance) {
                    long bal = balancesMinor.getOrDefault(playerId, 0L);
                    balancesMinor.put(playerId, Math.max(0L, bal - minorCost));
                }
                return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
            }
            long bal = balancesMinor.getOrDefault(playerId, 0L);
            if (bal < minorCost) {
                return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED);
            }
            balancesMinor.put(playerId, bal - minorCost);
            chargeKeys.add(playerId + ":" + minorCost + ":" + idempotencyKey);
            return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.COMMITTED);
        }

        @Override
        public CompletableFuture<RaidEntryBillingService.PostingOutcome> postSourceRefundAsync(
                UUID playerId, String currencyId, long minorAmount, String idempotencyKey, String reason) {
            refundPostCount++;
            if (refundCreditThenUnknownOnce) {
                refundCreditThenUnknownOnce = false;
                if (creditedRefundKeys.add(idempotencyKey)) {
                    balancesMinor.merge(playerId, minorAmount, Long::sum);
                    refundKeys.add(playerId + ":" + minorAmount + ":" + idempotencyKey);
                }
                return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
            }
            RaidEntryBillingService.PostingOutcome failure = refundFailureOutcomes.poll();
            if (failure != null) {
                return CompletableFuture.completedFuture(failure);
            }
            if (!creditedRefundKeys.add(idempotencyKey)) {
                // Core idempotent replay of an already-committed refund: no second credit.
                return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.COMMITTED);
            }
            balancesMinor.merge(playerId, minorAmount, Long::sum);
            refundKeys.add(playerId + ":" + minorAmount + ":" + idempotencyKey);
            return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.COMMITTED);
        }

        @Override
        public CompletableFuture<RaidEntryBillingService.PostingOutcome> reconcileChargeAsync(
                UUID playerId, String currencyId, long minorCost, String idempotencyKey, String reason) {
            reconcileKeys.add(idempotencyKey);
            return CompletableFuture.completedFuture(reconcileOutcome);
        }

        @Override
        public long probeMinorPerCoin() {
            return probeMinorPerCoin;
        }
    }

    private static RaidEntryBillingService billingWith(
            RaidConfig cfg, RaidStatsStore stats, StubBillingGateway gateway, AtomicLong clock) {
        return new RaidEntryBillingService(
                cfg,
                stats,
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                gateway,
                clock::get);
    }

    private static RaidEntryBillingService billingWithJournal(
            RaidConfig cfg,
            RaidStatsStore stats,
            StubBillingGateway gateway,
            AtomicLong clock,
            Path journalPath) {
        return new RaidEntryBillingService(
                cfg,
                stats,
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                gateway,
                clock::get,
                journalPath,
                RaidEntryBillingService.DEFAULT_COMPLETED_REFUND_CACHE_CAPACITY);
    }

    /** Journal FileOps seam with injectable append/read failures (delegates to NIO otherwise). */
    private static final class FailingJournalFileOps implements RaidEntryBillingService.JournalFileOps {
        private final RaidEntryBillingService.NioJournalFileOps delegate = new RaidEntryBillingService.NioJournalFileOps();
        volatile boolean failAppend;
        volatile boolean failRead;
        volatile boolean failWriteAtomically;
        volatile boolean failCopy;

        @Override
        public boolean exists(Path path) {
            return delegate.exists(path);
        }

        @Override
        public long size(Path path) throws IOException {
            return delegate.size(path);
        }

        @Override
        public List<String> readAllLines(Path path) throws IOException {
            if (failRead) throw new IOException("injected journal read failure");
            return delegate.readAllLines(path);
        }

        @Override
        public void append(Path path, String content) throws IOException {
            if (failAppend) throw new IOException("injected journal append failure");
            delegate.append(path, content);
        }

        @Override
        public void writeAtomically(Path path, String content) throws IOException {
            if (failWriteAtomically) throw new IOException("injected journal compact failure");
            delegate.writeAtomically(path, content);
        }

        @Override
        public void copy(Path source, Path target) throws IOException {
            if (failCopy) throw new IOException("injected journal backup failure");
            delegate.copy(source, target);
        }

        @Override
        public int lastByte(Path path) throws IOException {
            return delegate.lastByte(path);
        }
    }

    private static RaidEntryBillingService billingWithJournalOps(
            RaidConfig cfg,
            RaidStatsStore stats,
            StubBillingGateway gateway,
            AtomicLong clock,
            Path journalPath,
            RaidEntryBillingService.JournalFileOps ops) {
        return new RaidEntryBillingService(
                cfg,
                stats,
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                gateway,
                clock::get,
                journalPath,
                RaidEntryBillingService.DEFAULT_COMPLETED_REFUND_CACHE_CAPACITY,
                ops);
    }

    @Test
    void tierFeeAndCooldownConstantsMatchHighStakesEconomy() {
        assertEquals(1_000L, RaidTier.TIER_1.entryCostCoins());
        assertEquals(600, RaidTier.TIER_1.cooldownSeconds());
        assertEquals(5_000L, RaidTier.TIER_2.entryCostCoins());
        assertEquals(900, RaidTier.TIER_2.cooldownSeconds());
        assertEquals(15_000L, RaidTier.TIER_3.entryCostCoins());
        assertEquals(1_800, RaidTier.TIER_3.cooldownSeconds());
    }

    @Test
    void preflightRejectsInsufficientFundsWithoutChargingOtherPartyMembers(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 10_000L * 100L);
        gateway.balancesMinor.put(P2, 4_999L * 100L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        cfg,
                        stats,
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        gateway,
                        clock::get);

        RaidEntryBillingService.ChargeResult res =
                billing.preflightAndChargeAsync("run-t2-1", RaidTier.TIER_2, List.of(P1, P2)).join();

        assertFalse(res.ok());
        assertEquals(10_000L * 100L, gateway.balancesMinor.get(P1), "P1 must not be charged when P2 fails preflight");
        assertEquals(4_999L * 100L, gateway.balancesMinor.get(P2));
        assertTrue(gateway.chargeKeys.isEmpty());
        assertTrue(gateway.refundKeys.isEmpty());
    }

    @Test
    void partialFailureUnknownOutcomeAndCoreInactiveAutoRefundSafely(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 20_000L * 100L);
        gateway.balancesMinor.put(P2, 20_000L * 100L);
        gateway.balancesMinor.put(P3, 20_000L * 100L);
        gateway.failChargeForPlayer = P3;

        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        cfg,
                        stats,
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        gateway,
                        () -> 5_000_000L);

        RaidEntryBillingService.ChargeResult partialFail =
                billing.preflightAndChargeAsync("run-partial", RaidTier.TIER_3, List.of(P1, P2, P3)).join();
        assertFalse(partialFail.ok());
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1));
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P2));
        assertEquals(2, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).contains("raid:entry_refund:run-partial:"));

        // R2-P0-1: OUTCOME_UNKNOWN on P3 refunds ONLY prior COMMITTED members (P1, P2); P3 must NOT be refunded unconditionally
        gateway.failChargeForPlayer = null;
        gateway.unknownOutcomeForPlayer = P3;
        gateway.unknownDeductsBalance = false;
        gateway.refundKeys.clear();
        RaidEntryBillingService.ChargeResult unknownFail =
                billing.preflightAndChargeAsync("run-unknown", RaidTier.TIER_3, List.of(P1, P2, P3)).join();
        assertFalse(unknownFail.ok());
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1));
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P2));
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P3), "OUTCOME_UNKNOWN P3 must NOT receive free-mint refund");
        assertEquals(2, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.stream().noneMatch(k -> k.startsWith(P3.toString())));
        assertTrue(unknownFail.reason().contains("raid:entry:run-unknown:" + P3));

        // Core INACTIVE fail-closed
        gateway.unknownOutcomeForPlayer = null;
        gateway.economyActive.set(false);
        RaidEntryBillingService.ChargeResult coreDown =
                billing.preflightAndChargeAsync("run-down", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(coreDown.ok());
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1));
    }

    @Test
    void finalizeCommitRefundsAbsentAndBuildAbortRefundsAreIdempotent(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 5_000L * 100L);
        gateway.balancesMinor.put(P2, 5_000L * 100L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        cfg,
                        stats,
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        gateway,
                        clock::get);

        assertTrue(billing.preflightAndChargeAsync("run-1", RaidTier.TIER_1, List.of(P1, P2)).join().ok());
        assertEquals(4_000L * 100L, gateway.balancesMinor.get(P1));
        assertEquals(4_000L * 100L, gateway.balancesMinor.get(P2));

        billing.confirmEnteredAndRefundAbsent("run-1", RaidTier.TIER_1, List.of(P1));
        assertEquals(4_000L * 100L, gateway.balancesMinor.get(P1));
        assertEquals(5_000L * 100L, gateway.balancesMinor.get(P2));
        assertEquals(1, stats.snapshot(P1).runsStarted());

        assertFalse(billing.preflightAndChargeAsync("run-2", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(stats.cooldownRemainingSeconds(P1, RaidTier.TIER_1, clock.get()) >= 599);

        assertTrue(stats.clearCooldowns(P1));
        assertTrue(billing.preflightAndChargeAsync("run-3", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(3_000L * 100L, gateway.balancesMinor.get(P1));

        // Repeated refundRun calls must remain strictly idempotent
        gateway.refundKeys.clear();
        billing.refundRun("run-3", "test_abort");
        billing.refundRun("run-3", "test_abort_duplicate");
        assertEquals(4_000L * 100L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size());
    }

    @Test
    void p01JoinRunEnforcesBillingAndCdAndP02StartingEndAndShutdownRefund(@TempDir Path tempDir) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", true);
        yaml.set("raid.entry.cooldown-enabled", true);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin = TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);

        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getSpawnLocation" -> new Location(null, 8, 64, 8);
            case "getMinHeight" -> -64;
            case "getMaxHeight" -> 320;
            case "getPlayers", "getEntities", "getEntitiesByClass" -> List.of();
            default -> null;
        });
        AtomicBoolean p2InRaid = new AtomicBoolean(false);
        PlayerInventory emptyInv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
            case "getStorageContents", "getArmorContents" -> new ItemStack[0];
            default -> null;
        });
        Player p1 = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "starterP1";
            case "isOnline" -> true;
            case "getWorld" -> overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "getInventory" -> emptyInv;
            default -> null;
        });
        Player p2 = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P2;
            case "getName" -> "joinerP2";
            case "isOnline" -> true;
            case "getWorld" -> p2InRaid.get() ? raidWorld : overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "teleport", "teleportAsync" -> { p2InRaid.set(true); yield m.getName().equals("teleport") ? true : CompletableFuture.completedFuture(true); }
            case "getInventory" -> emptyInv;
            case "getFoodLevel" -> 20;
            case "getSaturation" -> 5.0f;
            case "getActivePotionEffects" -> List.of();
            case "hasPermission" -> true;
            default -> null;
        });

        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> P1.equals(a[0]) ? p1 : (P2.equals(a[0]) ? p2 : null);
            case "getWorld" -> "fugu_raid".equals(a[0]) ? raidWorld : ("world".equals(a[0]) ? overworld : null);
            case "getOnlinePlayers" -> List.of(p1, p2);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidStatsStore stats = new RaidStatsStore(tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        // B-230: Core effective unit verifiable+canonical (100 minor/coin) for new charges.
        gateway.probeMinorPerCoin = 100L;
        gateway.balancesMinor.put(P1, 20_000L * 100L);
        gateway.balancesMinor.put(P2, 1_000L * 100L); // Too poor for Tier 2 (5,000)
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = new RaidEntryBillingService(config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), gateway, clock::get);
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);

        try {
            // 1. P0-2: STARTING -> admin endRunByAdmin refunds P1
            runService.startRun(p1, null, RaidTier.TIER_2);
            assertEquals(RaidRunState.STARTING, runService.state());
            assertEquals(15_000L * 100L, gateway.balancesMinor.get(P1));

            // P0-1: /raid join during STARTING is blocked completely without enqueue
            runService.joinRun(p2);
            assertEquals(1_000L * 100L, gateway.balancesMinor.get(P2));
            assertFalse(runService.isActiveParticipant(P2));

            runService.endRunByAdmin(p1);
            assertEquals(RaidRunState.IDLE, runService.state());
            assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1), "STARTING admin end must refund P1");

            // 2. P0-1: ACTIVE /raid join rejects NSF, Core inactive, charges NSF-safe when funded, & sets CD
            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("run-active-t2", 42L, 1L, RaidTier.TIER_2);
            session.activate(1_000_000_000L, 900);
            session.addParticipant(P1);
            // B-230 G7-M40-05: mid-run join requires the recorded starting party (P1+P2).
            runService.recordRunPartyForJoinValidation(
                    List.of(P1, P2), UUID.fromString("00000000-0000-0000-0000-0000000000aa"), false);

            // Poor P2 rejected
            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2));
            assertEquals(1_000L * 100L, gateway.balancesMinor.get(P2));

            // Fund P2 with 10,000, but turn Core offline -> fail closed
            gateway.balancesMinor.put(P2, 10_000L * 100L);
            gateway.economyActive.set(false);
            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2));

            // Enable Core -> P2 pays 5,000, enters active run, and gets Tier 2 CD
            gateway.economyActive.set(true);
            runService.joinRun(p2);
            assertTrue(runService.isActiveParticipant(P2));
            assertEquals(5_000L * 100L, gateway.balancesMinor.get(P2));
            assertTrue(stats.cooldownRemainingSeconds(P2, RaidTier.TIER_2, clock.get()) >= 899);

            // 3. P0-2: STARTING -> shutdown() refunds charged starter
            session.tryBeginFinishing();
            session.finishToIdle();
            p2InRaid.set(false);
            runService.startRun(p1, null, RaidTier.TIER_3);
            assertEquals(RaidRunState.STARTING, runService.state());
            assertEquals(5_000L * 100L, gateway.balancesMinor.get(P1));
            runService.shutdown();
            assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1), "shutdown during STARTING must refund P1");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void r2p01StaleControlEpochIsExplicitRejectAndUnknownDoesNotMintCurrency(@TempDir Path tempDir) {
        var logger = RaidLootTagVanillaTest.PaperRuntime.silentLogger();
        // Core evidence: CurrencyCore fences on epoch as the first TX statement
        // (fenceStaleOrThrow, CurrencyCore.java:654/:689) before any insert, so a first
        // submission rejected as STALE_CONTROL_EPOCH definitively debited 0 minor.
        assertEquals(
                RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED,
                RaidEntryBillingService.classifyOutcome(
                        dev.fugu.contracts.error.FuguErrorCode.STALE_CONTROL_EPOCH, null, P1, logger),
                "STALE_CONTROL_EPOCH must classify as EXPLICIT_REJECTED (fence runs before any DB write)");
        assertEquals(
                RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN,
                RaidEntryBillingService.classifyOutcome(
                        dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN, null, P1, logger));
        assertEquals(
                RaidEntryBillingService.PostingOutcome.COMMITTED,
                RaidEntryBillingService.classifyOutcome(
                        dev.fugu.contracts.error.FuguErrorCode.OK, null, P1, logger));

        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(tempDir.resolve("raid-stats.yml"), logger);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 20_000L * 100L);
        gateway.balancesMinor.put(P2, 20_000L * 100L);
        gateway.unknownOutcomeForPlayer = P2;
        gateway.unknownDeductsBalance = false;
        RaidEntryBillingService billing = new RaidEntryBillingService(cfg, stats, logger, gateway, () -> 1_000_000L);

        // Active mid-run join OUTCOME_UNKNOWN without commit: must NOT mint +15,000 coins
        RaidEntryBillingService.ChargeResult joinUnknown =
                billing.chargeSingleForActiveJoinAsync("run-r2-join", RaidTier.TIER_3, P2).join();
        assertFalse(joinUnknown.ok());
        assertTrue(gateway.refundKeys.isEmpty(), "OUTCOME_UNKNOWN single join must never call postSourceRewardAsync");
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P2));
        assertTrue(joinUnknown.reason().contains("raid:entry:run-r2-join:" + P2));

        // Party preflight+charge: P1 COMMITTED, P2 OUTCOME_UNKNOWN -> ONLY P1 refunded, P2 never minted
        RaidEntryBillingService.ChargeResult partyUnknown =
                billing.preflightAndChargeAsync("run-r2-party", RaidTier.TIER_3, List.of(P1, P2)).join();
        assertFalse(partyUnknown.ok());
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).startsWith(P1.toString()));
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1));
        assertEquals(20_000L * 100L, gateway.balancesMinor.get(P2));
    }

    // ---------------------------------------------------------------------------------------------
    // B-230 L2: bounded refund retry, durable obligations, cancellation intent, revalidation,
    // unknown reconciliation, per-attempt ids / same-run rejoin, currency-unit gate.
    // Tier 1 fee = 1,000 coins * 100 minor = 100,000 minor in these fixtures.
    // ---------------------------------------------------------------------------------------------

    @Test
    void refundTransientFailuresRetryAndRecoverExactlyOnce(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-retry", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED);
        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
        billing.refundRun("run-retry", "test_abort");
        assertEquals(1, billing.pendingRefundCount(), "failed refund must remain a durable obligation");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundPostCount);

        billing.retryPendingRefundsNow();
        assertEquals(1, billing.pendingRefundCount());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(2, gateway.refundPostCount);

        billing.retryPendingRefundsNow();
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size(), "exactly one refund credit");
        assertEquals(3, gateway.refundPostCount);

        billing.refundRun("run-retry", "test_abort_duplicate");
        billing.retryPendingRefundsNow();
        assertEquals(3, gateway.refundPostCount, "resolved obligation must never be reposted");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void refundLostResponseAfterCreditDoesNotDoubleCreditOnRetry(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-lost", RaidTier.TIER_1, List.of(P1)).join().ok());
        gateway.refundCreditThenUnknownOnce = true;
        billing.refundRun("run-lost", "test_abort");
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "Core credited despite the lost response");
        assertEquals(1, billing.pendingRefundCount(), "unknown outcome must stay pending, not be dropped");

        billing.retryPendingRefundsNow();
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "same-key retry must replay, never double-credit");
        assertEquals(1, gateway.refundKeys.size());
        assertEquals(2, gateway.refundPostCount);
    }

    @Test
    void completedRefundCacheEvictionNeitherDoubleRefundsNorLosesPendingObligations(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        // Overflow the bounded completed-key cache (capacity 4096 default is too large to fill here,
        // so use many distinct runs against a second small-cache instance below as well).
        for (int i = 0; i < 20; i++) {
            gateway.balancesMinor.put(P1, 500_000L);
            assertTrue(billing.preflightAndChargeAsync("run-evict-" + i, RaidTier.TIER_1, List.of(P1)).join().ok());
            billing.refundRun("run-evict-" + i, "test_abort");
            assertEquals(500_000L, gateway.balancesMinor.get(P1));
        }
        assertEquals(20, gateway.refundKeys.size());
        int postsAfterCompletions = gateway.refundPostCount;
        billing.refundRun("run-evict-0", "test_abort_duplicate");
        billing.retryPendingRefundsNow();
        assertEquals(postsAfterCompletions, gateway.refundPostCount, "completed refunds stay completed after eviction pressure");

        // A pending obligation must survive cache churn entirely (it is not stored in the cache).
        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
        gateway.balancesMinor.put(P1, 500_000L);
        assertTrue(billing.preflightAndChargeAsync("run-evict-pending", RaidTier.TIER_1, List.of(P1)).join().ok());
        billing.refundRun("run-evict-pending", "test_abort");
        assertEquals(1, billing.pendingRefundCount());
        for (int i = 20; i < 40; i++) {
            gateway.balancesMinor.put(P2, 500_000L);
            assertTrue(billing.preflightAndChargeAsync("run-evict-b-" + i, RaidTier.TIER_1, List.of(P2)).join().ok());
            billing.refundRun("run-evict-b-" + i, "test_abort");
        }
        assertEquals(1, billing.pendingRefundCount(), "pending obligation must never be evicted");
        billing.retryPendingRefundsNow();
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void smallCompletedCacheEvictionKeepsCompletionRecords(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = new RaidEntryBillingService(
                cfg,
                stats,
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                gateway,
                clock::get,
                null,
                16);

        for (int i = 0; i < 20; i++) {
            gateway.balancesMinor.put(P1, 500_000L);
            assertTrue(billing.preflightAndChargeAsync("run-cache-" + i, RaidTier.TIER_1, List.of(P1)).join().ok());
            billing.refundRun("run-cache-" + i, "test_abort");
        }
        String firstRefundKey = "raid:entry_refund:run-cache-0:" + P1 + "#a1";
        assertFalse(billing.isCompletedRefundCached(firstRefundKey), "oldest key should be evicted from the bounded cache");
        int posts = gateway.refundPostCount;
        billing.refundRun("run-cache-0", "test_abort_duplicate");
        billing.retryPendingRefundsNow();
        assertEquals(posts, gateway.refundPostCount, "cache eviction must not resurrect a completed refund");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void restartRestoresPendingRefundAndUnknownChargeFromJournal(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("raid-entry-billing-journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billingA = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billingA.preflightAndChargeAsync("run-j1", RaidTier.TIER_1, List.of(P1)).join().ok());
        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
        billingA.refundRun("run-j1", "test_shutdown");
        assertEquals(1, billingA.pendingRefundCount());

        gateway.unknownOutcomeForPlayer = P2;
        assertFalse(billingA.chargeSingleForActiveJoinAsync("run-j2", RaidTier.TIER_2, P2).join().ok());
        assertEquals(1, billingA.pendingUnknownChargeCount());
        billingA.shutdown();

        RaidEntryBillingService billingB = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertEquals(1, billingB.pendingRefundCount(), "pending refund obligation must survive restart");
        assertEquals(1, billingB.pendingUnknownChargeCount(), "unknown charge must survive restart as a hold");
        assertTrue(billingB.hasUnresolvedAttempt("run-j2", P2));

        int chargePosts = gateway.chargePostCount;
        assertFalse(billingB.chargeSingleForActiveJoinAsync("run-j2", RaidTier.TIER_2, P2).join().ok());
        assertEquals(chargePosts, gateway.chargePostCount, "unknown hold must block any new charge posting");

        billingB.retryPendingRefundsNow();
        assertEquals(0, billingB.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "restarted instance completes the same refund id once");

        gateway.unknownOutcomeForPlayer = null;
        gateway.reconcileOutcome = RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED;
        RaidEntryBillingService.ReconcileOutcome outcome =
                billingB.reconcileUnknownChargeAsync("run-j2", P2).join();
        assertEquals(RaidEntryBillingService.UnknownResolution.NOW_REJECTED_NO_CHARGE, outcome.resolution());
        assertTrue(outcome.chargeIdempotencyKey().contains("#a1"));
        assertFalse(billingB.hasUnresolvedAttempt("run-j2", P2));

        RaidEntryBillingService.ChargeResult rejoined =
                billingB.chargeSingleForActiveJoinAsync("run-j2", RaidTier.TIER_2, P2).join();
        assertTrue(rejoined.ok(), "after definitive rejection a fresh attempt id is issued: " + rejoined.reason());
        assertTrue(gateway.chargeKeys.stream().anyMatch(k -> k.contains("#a2")), gateway.chargeKeys.toString());
        billingB.shutdown();
    }

    @Test
    void delayedChargeResponseAfterRefundRunRequestRefundsCommittedCharge(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        gateway.heldChargeFutures.put(P1, new CompletableFuture<>());
        CompletableFuture<RaidEntryBillingService.ChargeResult> future =
                billing.preflightAndChargeAsync("run-delay", RaidTier.TIER_1, List.of(P1));
        billing.refundRun("run-delay", "test_shutdown_during_billing");
        gateway.completeHeldChargeCommit(P1);

        RaidEntryBillingService.ChargeResult result = future.join();
        assertFalse(result.ok(), "a charge committed after the abort must not start the run");
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "committed-then-aborted charge must be refunded once");
        assertEquals(1, gateway.refundKeys.size());
        assertEquals(0, billing.pendingRefundCount());
        assertFalse(billing.hasUnresolvedAttempt("run-delay", P1));
    }

    @Test
    void startingLeaveIntentDuringAndBeforeBillingBlocksEntry(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        // Leave intent while the charge is in flight.
        gateway.heldChargeFutures.put(P1, new CompletableFuture<>());
        CompletableFuture<RaidEntryBillingService.ChargeResult> inFlight =
                billing.preflightAndChargeAsync("run-leave1", RaidTier.TIER_1, List.of(P1));
        assertEquals(
                RaidEntryBillingService.CancellationRegistration.RECORDED_ON_LIVE_ATTEMPT,
                billing.requestCancellation("run-leave1", P1));
        assertTrue(billing.isCancellationRequested("run-leave1", P1));
        gateway.completeHeldChargeCommit(P1);
        assertFalse(inFlight.join().ok());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "cancelled committed charge must be refunded");
        assertFalse(billing.hasUnresolvedAttempt("run-leave1", P1));

        // Leave intent before any charge was posted (placeholder attempt).
        assertEquals(
                RaidEntryBillingService.CancellationRegistration.RECORDED_AWAITING_CHARGE,
                billing.requestCancellation("run-leave2", P1));
        int chargePosts = gateway.chargePostCount;
        RaidEntryBillingService.ChargeResult blocked =
                billing.preflightAndChargeAsync("run-leave2", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok());
        assertTrue(blocked.reason().contains("キャンセル"), blocked.reason());
        assertEquals(chargePosts, gateway.chargePostCount, "cancelled-before-charge must never post a charge");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));

        // Intent consumed: a fresh start for the same run id issues the next attempt and proceeds.
        assertTrue(billing.preflightAndChargeAsync("run-leave2", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertTrue(gateway.chargeKeys.stream().anyMatch(k -> k.contains("run-leave1:") && k.contains("#a1")));
        assertTrue(gateway.chargeKeys.stream().anyMatch(k -> k.contains("run-leave2:") && k.contains("#a2")));
    }

    @Test
    void explicitRejectNeedsNoRefundAndAllowsFreshAttempt(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.failChargeForPlayer = P1;
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertFalse(billing.chargeSingleForActiveJoinAsync("run-rej", RaidTier.TIER_1, P1).join().ok());
        assertEquals(0, gateway.refundPostCount, "explicit reject means 0 minor debited; refund would mint");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertFalse(billing.hasUnresolvedAttempt("run-rej", P1));

        gateway.failChargeForPlayer = null;
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-rej", RaidTier.TIER_1, P1).join().ok());
        assertTrue(gateway.chargeKeys.stream().anyMatch(k -> k.contains("#a2")), gateway.chargeKeys.toString());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void unknownChargeIsHeldUntilReconciledThenRefundedOnceWhenIneligible(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.unknownOutcomeForPlayer = P1;
        gateway.unknownDeductsBalance = true;
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertFalse(billing.chargeSingleForActiveJoinAsync("run-unk", RaidTier.TIER_1, P1).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1), "lost response after debit");
        assertEquals(1, billing.pendingUnknownChargeCount());

        RaidEntryBillingService.RevalidationResult held = billing.revalidateBeforeEntry(
                "run-unk", RaidTier.TIER_1, List.of(P1), id -> false);
        assertEquals(List.of(P1), held.heldUnknown());
        assertTrue(held.refundEnqueued().isEmpty(), "unknown outcome must never be blind-refunded");
        assertTrue(held.eligibleToEnter().isEmpty());
        assertEquals(0, gateway.refundPostCount);

        int chargePosts = gateway.chargePostCount;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-unk", RaidTier.TIER_1, P1).join().ok());
        assertEquals(chargePosts, gateway.chargePostCount, "rejoin during unknown hold must not post again");

        gateway.unknownOutcomeForPlayer = null;
        gateway.reconcileOutcome = RaidEntryBillingService.PostingOutcome.COMMITTED;
        RaidEntryBillingService.ReconcileOutcome reconciled =
                billing.reconcileUnknownChargeAsync("run-unk", P1).join();
        assertEquals(RaidEntryBillingService.UnknownResolution.NOW_COMMITTED, reconciled.resolution());
        assertTrue(gateway.reconcileKeys.stream().anyMatch(k -> k.contains("#a1")));
        // The earlier revalidation recorded a cancel intent (eligible=false), so the reconciled
        // commit is immediately refund-obligated instead of sitting in COMMITTED.
        assertFalse(billing.isChargedForRun("run-unk", P1));
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "reconciled-then-cancelled charge refunded once");
        assertEquals(1, gateway.refundKeys.size());

        RaidEntryBillingService.RevalidationResult again = billing.revalidateBeforeEntry(
                "run-unk", RaidTier.TIER_1, List.of(P1), id -> false);
        assertTrue(again.refundEnqueued().isEmpty());
        assertEquals(1, gateway.refundPostCount);

        // Without a cancel intent, reconciliation lands in COMMITTED and only a later
        // ineligibility verdict enqueues the refund.
        gateway.balancesMinor.put(P2, 500_000L);
        gateway.unknownOutcomeForPlayer = P2;
        gateway.unknownDeductsBalance = true;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-unk2", RaidTier.TIER_1, P2).join().ok());
        gateway.unknownOutcomeForPlayer = null;
        assertEquals(
                RaidEntryBillingService.UnknownResolution.NOW_COMMITTED,
                billing.reconcileUnknownChargeAsync("run-unk2", P2).join().resolution());
        assertTrue(billing.isChargedForRun("run-unk2", P2));
        RaidEntryBillingService.RevalidationResult kicked = billing.revalidateBeforeEntry(
                "run-unk2", RaidTier.TIER_1, List.of(P2), id -> false);
        assertEquals(List.of(P2), kicked.refundEnqueued());
        assertEquals(500_000L, gateway.balancesMinor.get(P2));
    }

    @Test
    void partyRevalidationRefundsOnlyIneligibleCommittedMembers(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-party", RaidTier.TIER_1, List.of(P1, P2)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(400_000L, gateway.balancesMinor.get(P2));

        // P2 left/was kicked during billing; P3 never charged. Only P1 may enter now.
        RaidEntryBillingService.RevalidationResult result = billing.revalidateBeforeEntry(
                "run-party", RaidTier.TIER_1, List.of(P1, P2, P3), id -> !id.equals(P2));
        assertEquals(List.of(P1), result.eligibleToEnter());
        assertEquals(List.of(P2), result.refundEnqueued());
        assertEquals(List.of(P3), result.ineligibleUncharged());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(500_000L, gateway.balancesMinor.get(P2));

        billing.confirmEnteredAndRefundAbsent("run-party", RaidTier.TIER_1, List.of(P1));
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(1, gateway.refundKeys.size(), "entry confirmation must not double-refund kicked member");
        assertFalse(billing.isChargedForRun("run-party", P1));
    }

    @Test
    void refundedMemberRejoinsSameRunUnderFreshAttemptId(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-rejoin", RaidTier.TIER_1, List.of(P1)).join().ok());
        billing.refundRun("run-rejoin", "raid_start_aborted_for_test");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));

        // Same run, same player: the old code reused raid:entry:<run>:<player> with a different
        // reason and died on IDEMPOTENCY_CONFLICT. The fresh attempt succeeds instead.
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-rejoin", RaidTier.TIER_1, P1).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertTrue(gateway.chargeKeys.get(0).contains("#a1"), gateway.chargeKeys.toString());
        assertTrue(gateway.chargeKeys.get(1).contains("#a2"), gateway.chargeKeys.toString());
        assertEquals("raid_entry_tier_1", gateway.chargeReasons.get(0));
        assertEquals("raid_join_tier_1", gateway.chargeReasons.get(1));

        // Idempotent resend while committed: success without a second posting.
        int chargePosts = gateway.chargePostCount;
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-rejoin", RaidTier.TIER_1, P1).join().ok());
        assertEquals(chargePosts, gateway.chargePostCount);

        billing.refundDirect("run-rejoin", P1, RaidTier.TIER_1, "raid_join_teleport_failed");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(2, gateway.refundKeys.size());

        assertTrue(billing.chargeSingleForActiveJoinAsync("run-rejoin", RaidTier.TIER_1, P1).join().ok());
        assertTrue(gateway.chargeKeys.get(2).contains("#a3"), gateway.chargeKeys.toString());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void currencyUnitMismatchBlocksNewChargesButNotExistingRefunds(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        // UNVERIFIABLE (no probe) also stops new charges fail-closed (audit §3.3).
        gateway.probeMinorPerCoin = -1L;
        assertEquals(RaidEntryBillingService.CurrencyUnitStatus.UNVERIFIABLE, billing.currencyUnitStatus());
        assertFalse(billing.canStartNewCharge(), "unverifiable currency unit must stop new charges");
        RaidEntryBillingService.ChargeResult unverifiableBlocked =
                billing.preflightAndChargeAsync("run-cur-unverifiable", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(unverifiableBlocked.ok());
        assertTrue(unverifiableBlocked.reason().contains("通貨単位"), unverifiableBlocked.reason());
        assertEquals(0, gateway.chargePostCount);
        assertEquals(500_000L, gateway.balancesMinor.get(P1));

        gateway.probeMinorPerCoin = 1000L; // config is scale 2 => 100 minor/coin
        assertEquals(RaidEntryBillingService.CurrencyUnitStatus.MISMATCH, billing.currencyUnitStatus());
        assertFalse(billing.canStartNewCharge());
        RaidEntryBillingService.ChargeResult blocked =
                billing.preflightAndChargeAsync("run-cur", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok());
        assertTrue(blocked.reason().contains("通貨単位"), blocked.reason());
        assertEquals(0, gateway.chargePostCount);
        assertEquals(500_000L, gateway.balancesMinor.get(P1));

        gateway.probeMinorPerCoin = 100L;
        assertEquals(RaidEntryBillingService.CurrencyUnitStatus.MATCH, billing.currencyUnitStatus());
        assertTrue(billing.preflightAndChargeAsync("run-cur", RaidTier.TIER_1, List.of(P1)).join().ok());

        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
        billing.refundRun("run-cur", "test_abort");
        assertEquals(1, billing.pendingRefundCount());

        gateway.probeMinorPerCoin = 1000L;
        billing.retryPendingRefundsNow();
        assertEquals(0, billing.pendingRefundCount(), "existing obligations use journaled amounts regardless of the gate");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void productionCoreProbeConvertsConfigValuesFailClosed() {
        // FuguCore currency-scale (top-level config) -> minor/coin via 10^scale.
        assertEquals(100L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(2));
        assertEquals(1000L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(3));
        assertEquals(1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(0));
        assertEquals(1_000_000L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(6));
        assertEquals(100L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue("2"));
        assertEquals(100L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(2.0d));
        // Unset / out-of-range / malformed values stay UNVERIFIABLE (-1), never guessed.
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(null));
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(7));
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(-1));
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue("scale-two"));
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(2.5d));
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromCoreConfigValue(Boolean.TRUE));
        // Lookup failures (including a throwing lookup) are UNVERIFIABLE, not exceptions.
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromLookup(null));
        assertEquals(-1L, RaidEntryBillingService.probeMinorPerCoinFromLookup(() -> null));
        assertEquals(
                -1L,
                RaidEntryBillingService.probeMinorPerCoinFromLookup(
                        () -> {
                            throw new IllegalStateException("boom");
                        }));
        assertEquals(100L, RaidEntryBillingService.probeMinorPerCoinFromLookup(() -> 2));
    }

    @Test
    void productionConstructorProbeReadsFuguCorePluginConfig(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats-prod.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());

        AtomicReference<org.bukkit.plugin.Plugin> coreRef = new AtomicReference<>();
        AtomicBoolean coreEnabled = new AtomicBoolean(true);
        AtomicReference<YamlConfiguration> coreYaml =
                new AtomicReference<>(new YamlConfiguration());
        org.bukkit.plugin.Plugin corePlugin =
                BukkitServerTestSupport.proxy(
                        org.bukkit.plugin.Plugin.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "isEnabled" -> coreEnabled.get();
                                    case "getConfig" -> coreYaml.get();
                                    case "getName" -> "FuguCore";
                                    default -> null;
                                });
        org.bukkit.plugin.PluginManager pluginManager =
                BukkitServerTestSupport.proxy(
                        org.bukkit.plugin.PluginManager.class,
                        (m, a) ->
                                "getPlugin".equals(m.getName())
                                        && a.length > 0
                                        && "FuguCore".equals(a[0])
                                        ? coreRef.get()
                                        : null);
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getPluginManager".equals(m.getName())) return pluginManager;
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(server);
        RaidEntryBillingService billing = null;
        try {
            // Production constructor (gateway == null -> CoreBridge config probe).
            billing = new RaidEntryBillingService(plugin, cfg, stats);

            coreRef.set(null);
            assertEquals(
                    RaidEntryBillingService.CurrencyUnitStatus.UNVERIFIABLE,
                    billing.currencyUnitStatus(),
                    "FuguCore plugin missing -> UNVERIFIABLE");

            YamlConfiguration scale2 = new YamlConfiguration();
            scale2.set("currency-scale", 2);
            coreYaml.set(scale2);
            coreRef.set(corePlugin);
            coreEnabled.set(false);
            assertEquals(
                    RaidEntryBillingService.CurrencyUnitStatus.UNVERIFIABLE,
                    billing.currencyUnitStatus(),
                    "FuguCore disabled -> UNVERIFIABLE");

            coreEnabled.set(true);
            coreYaml.set(new YamlConfiguration());
            assertEquals(
                    RaidEntryBillingService.CurrencyUnitStatus.UNVERIFIABLE,
                    billing.currencyUnitStatus(),
                    "currency-scale unset -> UNVERIFIABLE");

            coreYaml.set(scale2);
            assertEquals(
                    RaidEntryBillingService.CurrencyUnitStatus.MATCH,
                    billing.currencyUnitStatus(),
                    "FuguCore currency-scale=2 -> probe 100 -> MATCH");
            assertTrue(billing.canStartNewCharge());
            assertTrue(cfg.canStartNewCurrencyTransaction(2));

            YamlConfiguration scale3 = new YamlConfiguration();
            scale3.set("currency-scale", 3);
            coreYaml.set(scale3);
            assertEquals(
                    RaidEntryBillingService.CurrencyUnitStatus.MISMATCH,
                    billing.currencyUnitStatus(),
                    "FuguCore currency-scale=3 -> probe 1000 -> MISMATCH");
            assertFalse(billing.canStartNewCharge());
            assertFalse(cfg.canStartNewCurrencyTransaction(3));
            assertFalse(cfg.canStartNewCurrencyTransaction(null), "unverifiable -> gate stops");

            YamlConfiguration scale9 = new YamlConfiguration();
            scale9.set("currency-scale", 9);
            coreYaml.set(scale9);
            assertEquals(
                    RaidEntryBillingService.CurrencyUnitStatus.UNVERIFIABLE,
                    billing.currencyUnitStatus(),
                    "out-of-range scale -> UNVERIFIABLE");
        } finally {
            if (billing != null) {
                billing.shutdown();
            }
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void refundRoundExhaustionRetainsObligationUntilBackoffElapses(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-exhaust", RaidTier.TIER_1, List.of(P1)).join().ok());
        for (int i = 0; i < RaidEntryBillingService.MAX_REFUND_POST_ATTEMPTS_PER_ROUND; i++) {
            gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
        }
        billing.refundRun("run-exhaust", "test_abort");
        for (int i = 1; i < RaidEntryBillingService.MAX_REFUND_POST_ATTEMPTS_PER_ROUND; i++) {
            billing.retryPendingRefundsNow();
        }
        assertEquals(RaidEntryBillingService.MAX_REFUND_POST_ATTEMPTS_PER_ROUND, gateway.refundPostCount);
        assertEquals(1, billing.pendingRefundCount(), "exhaustion must retain, never drop, the obligation");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        billing.retryPendingRefunds();
        assertEquals(
                RaidEntryBillingService.MAX_REFUND_POST_ATTEMPTS_PER_ROUND,
                gateway.refundPostCount,
                "due-only retry must respect the exhausted pause");

        clock.addAndGet(RaidEntryBillingService.REFUND_EXHAUSTED_PAUSE_MS + 1L);
        billing.retryPendingRefunds();
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size());
    }

    @Test
    void b230CurrencyGateStartingLeaveDuringBillingAndJoinRejections(@TempDir Path tempDir)
            throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", true);
        yaml.set("raid.entry.cooldown-enabled", true);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin =
                TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getSpawnLocation" -> new Location(null, 8, 64, 8);
                                    case "getMinHeight" -> -64;
                                    case "getMaxHeight" -> 320;
                                    case "getPlayers", "getEntities", "getEntitiesByClass" -> List.of();
                                    default -> null;
                                });
        PlayerInventory emptyInv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents", "getArmorContents" -> new ItemStack[0];
                                    default -> null;
                                });
        Player p1 =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> P1;
                                    case "getName" -> "starterP1";
                                    case "isOnline" -> true;
                                    case "getWorld" -> overworld;
                                    case "getLocation" -> new Location(overworld, 0, 64, 0);
                                    case "getInventory" -> emptyInv;
                                    default -> null;
                                });
        Player p2 =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> P2;
                                    case "getName" -> "joinerP2";
                                    case "isOnline" -> true;
                                    case "getWorld" -> overworld;
                                    case "getLocation" -> new Location(overworld, 0, 64, 0);
                                    case "getInventory" -> emptyInv;
                                    case "getFoodLevel" -> 20;
                                    case "getSaturation" -> 5.0f;
                                    case "hasPermission" -> true;
                                    default -> null;
                                });
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server =
                BukkitServerTestSupport.server(
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getPlayer" -> P1.equals(a[0]) ? p1 : (P2.equals(a[0]) ? p2 : null);
                                    case "getWorld" ->
                                            "fugu_raid".equals(a[0])
                                                    ? raidWorld
                                                    : ("world".equals(a[0]) ? overworld : null);
                                    case "getOnlinePlayers" -> List.of(p1, p2);
                                    default -> {
                                        try {
                                            yield m.invoke(delegate, a);
                                        } catch (Exception ex) {
                                            yield null;
                                        }
                                    }
                                });
        Server prev = BukkitServerTestSupport.install(server);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats-l6.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 20_000L * 100L);
        gateway.balancesMinor.put(P2, 20_000L * 100L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        config,
                        stats,
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        gateway,
                        clock::get);
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-l6.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        try {
            // 1) B-230 currency gate: UNVERIFIABLE Core unit stops NEW transactions.
            gateway.probeMinorPerCoin = -1L;
            assertEquals(-1L, gateway.probeMinorPerCoin);
            assertFalse(runService.canStartNewRaidCurrencyTransaction());
            java.util.concurrent.atomic.AtomicBoolean confirmedFlag =
                    new java.util.concurrent.atomic.AtomicBoolean(true);
            runService.startRun(p1, null, RaidTier.TIER_1, confirmedFlag::set);
            assertFalse(confirmedFlag.get(), "unverifiable currency must not confirm start");
            assertEquals(RaidRunState.IDLE, runService.state());
            assertEquals(0, gateway.chargePostCount);
            assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1));

            // 2) STARTING leave while billing is in flight: intent recorded, abort to IDLE,
            // late committed charge refunded exactly once.
            gateway.probeMinorPerCoin = 100L;
            assertTrue(runService.canStartNewRaidCurrencyTransaction());
            gateway.heldChargeFutures.put(P1, new CompletableFuture<>());
            runService.startRun(p1, null, RaidTier.TIER_1);
            assertEquals(RaidRunState.STARTING, runService.state());
            String startingRunId = runService.activeRunId();
            assertTrue(runService.handleLeave(p1), "STARTING leave during billing must be handled");
            assertEquals(RaidRunState.IDLE, runService.state(), "all-left STARTING aborts to IDLE");
            assertTrue(billing.isCancellationRequested(startingRunId, P1));
            gateway.completeHeldChargeCommit(P1);
            long deadline = System.currentTimeMillis() + 5_000L;
            while (System.currentTimeMillis() < deadline
                    && gateway.balancesMinor.get(P1) != 20_000L * 100L) {
                Thread.sleep(10L);
            }
            assertEquals(
                    20_000L * 100L,
                    gateway.balancesMinor.get(P1),
                    "late committed charge after STARTING leave must be refunded");
            assertEquals(1, gateway.refundKeys.size());

            // 3) Join rejections: solo-started run, non-member, capacity, unresolved attempt.
            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            UUID p3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
            UUID p4 = UUID.fromString("00000000-0000-0000-0000-000000000004");
            UUID extra = UUID.fromString("00000000-0000-0000-0000-000000000005");
            assertTrue(session.beginStarting("run-join-reject", 42L, 1L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));

            runService.recordRunPartyForJoinValidation(List.of(P1), null, true);
            int chargesBefore = gateway.chargePostCount;
            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2), "solo-started run rejects joins");
            assertEquals(chargesBefore, gateway.chargePostCount);

            runService.recordRunPartyForJoinValidation(
                    List.of(P1, p3), UUID.fromString("00000000-0000-0000-0000-0000000000aa"), false);
            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2), "non-party-member rejected");
            assertEquals(chargesBefore, gateway.chargePostCount);

            // Capacity: 4 active participants already (P1,p3,p4,extra), member P2 still rejected.
            assertTrue(session.addParticipant(p3));
            assertTrue(session.addParticipant(p4));
            assertTrue(session.addParticipant(extra));
            runService.recordRunPartyForJoinValidation(
                    List.of(P1, P2, p3, p4), UUID.fromString("00000000-0000-0000-0000-0000000000aa"), false);
            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2), "5th participant rejected at capacity 4");
            assertEquals(chargesBefore, gateway.chargePostCount);
            session.tryBeginFinishing();
            session.finishToIdle();

            // Unresolved prior attempt blocks rejoin (same run): charge P2, then join is rejected.
            assertTrue(session.beginStarting("run-join-unresolved", 43L, 2L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(
                    List.of(P1, P2), UUID.fromString("00000000-0000-0000-0000-0000000000aa"), false);
            assertTrue(
                    billing.preflightAndChargeAsync("run-join-unresolved", RaidTier.TIER_1, List.of(P2))
                            .join()
                            .ok());
            assertTrue(billing.hasUnresolvedAttempt("run-join-unresolved", P2));
            int chargesAfterPreflight = gateway.chargePostCount;
            long p2Balance = gateway.balancesMinor.get(P2);
            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2), "unresolved attempt blocks join");
            assertEquals(chargesAfterPreflight, gateway.chargePostCount);
            assertEquals(p2Balance, (long) gateway.balancesMinor.get(P2));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Patrol follow-up: journal fail-closed degraded mode + UNKNOWN absent cancel persistence.
    // Tier 1 fee = 100,000 minor in these fixtures; stub probe defaults to MATCH (100).
    // ---------------------------------------------------------------------------------------------

    @Test
    void journalWriteFailureBlocksNewChargesUntilRecovery(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        ops.failAppend = true;
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        RaidEntryBillingService.ChargeResult blocked =
                billing.preflightAndChargeAsync("run-jfail-charge", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok());
        assertTrue(blocked.reason().contains("ジャーナル"), blocked.reason());
        assertEquals(0, gateway.chargePostCount, "degraded journal must never post a charge");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertTrue(billing.isJournalDegraded());
        assertFalse(billing.canStartNewCharge());

        // Recovery: probe write succeeds, degraded clears, the same run can charge (fresh post).
        ops.failAppend = false;
        assertTrue(billing.preflightAndChargeAsync("run-jfail-charge", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertFalse(billing.isJournalDegraded());
        assertEquals(1, gateway.chargePostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
    }

    @Test
    void journalWriteFailureDefersRefundEnqueueUntilRecovery(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        assertTrue(billing.preflightAndChargeAsync("run-jfail-refund", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        ops.failAppend = true;
        billing.refundRun("run-jfail-refund", "test_abort");
        assertTrue(billing.isJournalDegraded());
        assertEquals(0, billing.pendingRefundCount(), "no durable obligation may be created while degraded");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1), "charge remains held, never minted or lost");
        assertTrue(billing.isChargedForRun("run-jfail-refund", P1));

        ops.failAppend = false;
        // Recovery alone (periodic retry hook) must re-drive the deferred obligation;
        // deliberately no second refundRun call here.
        billing.retryPendingRefunds();
        assertFalse(billing.isJournalDegraded());
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "deferred obligation completes exactly once after recovery");
        assertEquals(1, gateway.refundKeys.size());
    }

    @Test
    void journalReadFailureOnRestartPreservesOriginalAndStaysDegraded(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billingA = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertTrue(billingA.preflightAndChargeAsync("run-jread", RaidTier.TIER_1, List.of(P1)).join().ok());
        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN);
        billingA.refundRun("run-jread", "test_shutdown");
        assertEquals(1, billingA.pendingRefundCount());
        billingA.shutdown();
        String original = Files.readString(journal, StandardCharsets.UTF_8);
        assertFalse(original.isBlank());

        FailingJournalFileOps failingOps = new FailingJournalFileOps();
        failingOps.failRead = true;
        RaidEntryBillingService billingB = billingWithJournalOps(cfg, stats, gateway, clock, journal, failingOps);
        assertTrue(billingB.isJournalDegraded(), "unreadable journal must latch degraded mode");
        assertEquals(0, billingB.pendingRefundCount(), "no state is invented from an unreadable journal");
        assertEquals(original, Files.readString(journal, StandardCharsets.UTF_8),
                "original journal file must be preserved untouched on read failure");

        int chargePosts = gateway.chargePostCount;
        RaidEntryBillingService.ChargeResult blocked =
                billingB.preflightAndChargeAsync("run-jread-2", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok());
        assertEquals(chargePosts, gateway.chargePostCount);

        // With reads restored, a fresh instance loads the preserved obligations normally.
        RaidEntryBillingService billingC = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertFalse(billingC.isJournalDegraded());
        assertEquals(1, billingC.pendingRefundCount());
        billingC.retryPendingRefundsNow();
        assertEquals(0, billingC.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size());
        billingC.shutdown();
    }

    @Test
    void refundRunWhileAlreadyDegradedIsSweptOnRecoveryWithoutManualRetry(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing = billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);

        assertTrue(billing.preflightAndChargeAsync("run-r3-target", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // Latch degraded mode via an unrelated failed charge persist (P2), so the target attempt
        // is still a plain COMMITTED+cancelRequested=false charge when refundRun is called.
        ops.failAppend = true;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-r3-degrader", RaidTier.TIER_1, P2).join().ok());
        assertTrue(billing.isJournalDegraded());
        assertFalse(billing.isCancellationRequested("run-r3-target", P1));

        // Already-degraded refundRun: obligation must be marked (cancel intent retained in memory)
        // even though the probe persist fails, instead of orphaning the COMMITTED attempt.
        billing.refundRun("run-r3-target", "test_abort_while_degraded");
        assertTrue(billing.isCancellationRequested("run-r3-target", P1),
                "enqueue while degraded must retain the cancel intent for the recovery sweep");
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertTrue(billing.isChargedForRun("run-r3-target", P1));

        // Recovery alone (periodic retry hook; no second refundRun) re-drives it exactly once.
        ops.failAppend = false;
        billing.retryPendingRefunds();
        assertFalse(billing.isJournalDegraded());
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size(), "deferred-while-degraded refund completes exactly once");
        assertTrue(gateway.refundKeys.get(0).contains("run-r3-target")
                && gateway.refundKeys.get(0).contains("#a1"));
        assertFalse(billing.hasUnresolvedAttempt("run-r3-target", P1));

        // Restart must not resurrect the completed refund.
        billing.shutdown();
        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        int refundPosts = gateway.refundPostCount;
        restarted.retryPendingRefundsNow();
        assertEquals(refundPosts, gateway.refundPostCount);
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        restarted.shutdown();
    }

    @Test
    void journalWriteFailureDoesNotReuseAttemptSequenceAfterRestart(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billingA = billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);

        assertTrue(billingA.preflightAndChargeAsync("run-jseq", RaidTier.TIER_1, List.of(P1)).join().ok());
        billingA.refundRun("run-jseq", "test_abort");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));

        ops.failAppend = true;
        RaidEntryBillingService.ChargeResult blocked =
                billingA.chargeSingleForActiveJoinAsync("run-jseq", RaidTier.TIER_1, P1).join();
        assertFalse(blocked.ok());
        assertEquals(1, gateway.chargePostCount, "no charge may post while its CHARGING record is not durable");
        ops.failAppend = false;

        assertTrue(billingA.chargeSingleForActiveJoinAsync("run-jseq", RaidTier.TIER_1, P1).join().ok());
        assertTrue(gateway.chargeKeys.get(1).contains("#a2"), gateway.chargeKeys.toString());
        billingA.shutdown();

        RaidEntryBillingService billingB = billingWithJournal(cfg, stats, gateway, clock, journal);
        billingB.refundDirect("run-jseq", P1, RaidTier.TIER_1, "test_abort");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertTrue(billingB.chargeSingleForActiveJoinAsync("run-jseq", RaidTier.TIER_1, P1).join().ok());
        assertTrue(gateway.chargeKeys.get(2).contains("#a3"),
                "sequence must continue after restart, never reuse a posted id: " + gateway.chargeKeys);
        billingB.shutdown();
    }

    @Test
    void confirmAbsentUnknownPersistsCancelIntentAndAutoRefundsAfterReconcile(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.unknownOutcomeForPlayer = P1;
        gateway.unknownDeductsBalance = true;
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertFalse(billing.chargeSingleForActiveJoinAsync("run-unk-absent", RaidTier.TIER_1, P1).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // Player absent at entry confirmation while outcome is still UNKNOWN.
        billing.confirmEnteredAndRefundAbsent("run-unk-absent", RaidTier.TIER_1, List.of());
        assertTrue(billing.isCancellationRequested("run-unk-absent", P1),
                "absent UNKNOWN must persist a cancel intent");
        assertEquals(1, billing.pendingUnknownChargeCount());
        assertEquals(0, gateway.refundPostCount, "unknown must not be blind-refunded");

        gateway.unknownOutcomeForPlayer = null;
        gateway.reconcileOutcome = RaidEntryBillingService.PostingOutcome.COMMITTED;
        RaidEntryBillingService.ReconcileOutcome reconciled =
                billing.reconcileUnknownChargeAsync("run-unk-absent", P1).join();
        assertEquals(RaidEntryBillingService.UnknownResolution.NOW_COMMITTED, reconciled.resolution());
        assertEquals(500_000L, gateway.balancesMinor.get(P1),
                "reconciled commit with persisted cancel intent must auto-refund exactly once");
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).contains("run-unk-absent") && gateway.refundKeys.get(0).contains("#a1"));
        assertEquals(0, billing.pendingRefundCount());
        assertFalse(billing.hasUnresolvedAttempt("run-unk-absent", P1));
    }

    // ---------------------------------------------------------------------------------------------
    // Round-2 patrol: deferred-obligation auto re-drive (recovery + startup), corrupt-journal
    // fail-closed handling with .corrupt-* preservation, and torn-tail append guard.
    // ---------------------------------------------------------------------------------------------

    private static String journalAttemptLine(
            String runId, UUID playerId, int seq, String state, boolean cancelRequested, long minor) {
        java.util.Base64.Encoder enc = java.util.Base64.getUrlEncoder().withoutPadding();
        java.util.function.Function<String, String> b64 = s -> s.isEmpty()
                ? ""
                : enc.encodeToString(s.getBytes(StandardCharsets.UTF_8));
        return String.join("\t",
                "A", runId, playerId.toString(), Integer.toString(seq), state, cancelRequested ? "1" : "0",
                b64.apply("TIER_1"), b64.apply("coins"), Long.toString(minor),
                b64.apply("raid_entry_tier_1"), "", "0", "0", "0");
    }

    @Test
    void startupSweepReDrivesDeferredCommittedCancelObligation(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        // Previous process: charge committed, refund owed (cancel=1) but deferred by a degraded
        // journal; only COMMITTED+cancelRequested was durable.
        Files.writeString(journal,
                "FUBJ1\n" + journalAttemptLine("run-sweep", P1, 1, "COMMITTED", true, 100_000L) + "\n",
                StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 400_000L); // charge already debited pre-restart
        AtomicLong clock = new AtomicLong(1_000_000L);

        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertEquals(500_000L, gateway.balancesMinor.get(P1),
                "startup sweep must complete the deferred refund exactly once without manual refundRun");
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).contains("run-sweep") && gateway.refundKeys.get(0).contains("#a1"));
        assertEquals(0, billing.pendingRefundCount());
        assertFalse(billing.hasUnresolvedAttempt("run-sweep", P1));
        billing.shutdown();
    }

    @Test
    void corruptMixedLinesAreBackedUpAndValidRecordsRecovered(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        String validLine = journalAttemptLine("run-mix", P1, 1, "COMMITTED", false, 100_000L);
        Files.writeString(journal, "FUBJ1\n" + validLine + "\nGARBAGE NOT A RECORD\n", StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 400_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);

        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertTrue(billing.isChargedForRun("run-mix", P1), "valid record must be recovered");
        assertFalse(billing.isJournalDegraded(), "partial corruption with successful backup may resume");
        assertTrue(billing.canStartNewCharge());
        try (var stream = Files.list(tempDir)) {
            List<Path> backups = stream.filter(p -> p.getFileName().toString().contains(".corrupt-")).toList();
            assertEquals(1, backups.size(), "exactly one .corrupt-* backup expected");
            assertTrue(Files.readString(backups.get(0), StandardCharsets.UTF_8).contains("GARBAGE NOT A RECORD"),
                    "backup must preserve the original corrupt content");
        }
        billing.shutdown();
    }

    @Test
    void allCorruptJournalStaysDegradedAndNeverResumesCharges(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        String original = "FUBJ1\nGARBAGE ONE\nBROKEN\tLINE\tHERE\n";
        Files.writeString(journal, original, StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);

        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertTrue(billing.isJournalDegraded(), "all-corrupt journal must stay degraded");
        assertFalse(billing.canStartNewCharge());
        RaidEntryBillingService.ChargeResult blocked =
                billing.preflightAndChargeAsync("run-allcorrupt", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok(), "empty recovered state must never resume charges");
        assertEquals(0, gateway.chargePostCount);
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(original, Files.readString(journal, StandardCharsets.UTF_8),
                "original all-corrupt journal must be preserved untouched (no compaction/append)");
        try (var stream = Files.list(tempDir)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().contains(".corrupt-")),
                    "a .corrupt-* backup copy must exist");
        }
        billing.shutdown();
        assertEquals(original, Files.readString(journal, StandardCharsets.UTF_8),
                "shutdown compaction must also preserve the unreadable original");
    }

    @Test
    void tornFinalLineIsTerminatedBeforeNextAppend(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        // Valid final record without trailing newline (crash-torn append boundary).
        Files.writeString(journal,
                "FUBJ1\n" + journalAttemptLine("run-nl", P1, 1, "COMMITTED", false, 100_000L),
                StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        ops.failWriteAtomically = true; // startup compaction fails: original tail stays unterminated
        ops.failAppend = true; // recovery probe also fails at startup: degraded must latch
        RaidEntryBillingService billing = billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);
        assertTrue(billing.isJournalDegraded());

        ops.failWriteAtomically = false;
        ops.failAppend = false;
        billing.retryPendingRefunds(); // recovery probe append must terminate the torn line first

        List<String> lines = Files.readAllLines(journal, StandardCharsets.UTF_8);
        assertTrue(billing.isChargedForRun("run-nl", P1));
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("A\t") && line.split("\t", -1).length >= 14),
                "torn record must remain its own parseable line: " + lines);
        assertTrue(lines.stream().noneMatch(line -> line.contains("#probe") && !line.equals("#probe")),
                "probe must never be concatenated onto the torn record line: " + lines);
        billing.shutdown();
    }
}
