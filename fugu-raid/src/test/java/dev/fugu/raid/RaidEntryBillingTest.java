package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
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
        final List<String> refundKeys = new ArrayList<>();
        UUID failChargeForPlayer = null;
        UUID unknownOutcomeForPlayer = null;
        boolean unknownDeductsBalance = false;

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
            balancesMinor.merge(playerId, minorAmount, Long::sum);
            refundKeys.add(playerId + ":" + minorAmount + ":" + idempotencyKey);
            return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.COMMITTED);
        }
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
        assertEquals(
                RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED,
                RaidEntryBillingService.classifyOutcome(
                        dev.fugu.contracts.error.FuguErrorCode.STALE_CONTROL_EPOCH, null, P1, logger),
                "STALE_CONTROL_EPOCH must classify as EXPLICIT_REJECTED (0 minor charged)");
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
}
