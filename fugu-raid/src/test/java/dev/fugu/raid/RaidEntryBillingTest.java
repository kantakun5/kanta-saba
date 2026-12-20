package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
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
    private static final UUID P4 = UUID.fromString("00000000-0000-0000-0000-000000000004");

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
        /** B-271: tampered backup copy content (verification must reject it as preserved). */
        volatile boolean tamperCopy;
        /** B-271 §8.4: when &gt;= 0, appends after this many successful appends start failing. */
        volatile int failAfterAppends = -1;
        volatile int appendCount;
        /**
         * B-271 Savant P2 race hook: when armed, the next first-creation {@link #append} first
         * writes {@link #competingContent} as if a competing process created the journal after
         * the ABSENT probe, then delegates — the exclusive CREATE_NEW must refuse.
         */
        volatile boolean raceCompetingCreate;
        volatile String competingContent = "";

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
        public byte[] readAllBytes(Path path) throws IOException {
            if (failRead) throw new IOException("injected journal read failure");
            return delegate.readAllBytes(path);
        }

        @Override
        public void append(Path path, String content) throws IOException {
            appendCount++;
            if (failAppend || (failAfterAppends >= 0 && appendCount > failAfterAppends)) {
                throw new IOException("injected journal append failure");
            }
            if (raceCompetingCreate) {
                raceCompetingCreate = false;
                Files.writeString(path, competingContent, StandardCharsets.UTF_8);
            }
            delegate.append(path, content);
        }

        @Override
        public void appendExisting(Path path, String content) throws IOException {
            appendCount++;
            if (failAppend || (failAfterAppends >= 0 && appendCount > failAfterAppends)) {
                throw new IOException("injected journal append failure");
            }
            delegate.appendExisting(path, content);
        }

        @Override
        public void writeAtomically(Path path, String content) throws IOException {
            if (failWriteAtomically) throw new IOException("injected journal compact failure");
            delegate.writeAtomically(path, content);
        }

        @Override
        public void copy(Path source, Path target) throws IOException {
            if (failCopy) throw new IOException("injected journal backup failure");
            if (tamperCopy) {
                Files.writeString(target, "tampered-backup-copy", StandardCharsets.UTF_8);
                return;
            }
            delegate.copy(source, target);
        }

        @Override
        public int lastByte(Path path) throws IOException {
            return delegate.lastByte(path);
        }
    }

    /** Stats FileOps seam with an injectable atomic-move failure (delegates to NIO otherwise). */
    private static final class FailingStatsFileOps implements RaidStatsStore.FileOps {
        volatile boolean failMove;

        @Override
        public boolean exists(Path path) {
            return Files.exists(path);
        }

        @Override
        public String readString(Path path) throws IOException {
            return Files.readString(path, StandardCharsets.UTF_8);
        }

        @Override
        public void writeString(Path path, String content) throws IOException {
            Files.writeString(path, content, StandardCharsets.UTF_8);
        }

        @Override
        public void moveAtomicOrReplace(Path source, Path target) throws IOException {
            if (failMove) {
                throw new IOException("injected stats atomic move failure");
            }
            Files.move(
                    source,
                    target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        }

        @Override
        public void createDirectories(Path dir) throws IOException {
            Files.createDirectories(dir);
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

        billing.tryConfirmEnteredAndRefundAbsent("run-1", RaidTier.TIER_1, List.of(P1));
        assertEquals(4_000L * 100L, gateway.balancesMinor.get(P1));
        // §8.4 (442df3e2 revision): P2's absence from the entered list alone (partial
        // success / no teleport attempt recorded for P2) does NOT prove non-entry, so P2
        // stays held COMMITTED with no refund — P1's confirmation must not decide P2.
        assertEquals(4_000L * 100L, gateway.balancesMinor.get(P2), "unproven absent COMMITTED must be held, not refunded");
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-1", P2).orElseThrow());
        assertEquals(0, gateway.refundPostCount);
        assertEquals(1, stats.snapshot(P1).runsStarted());

        // With P2's own durable authoritative non-entry proof recorded, the same
        // confirmation compensates P2 through the separate refund op exactly once.
        assertTrue(billing.recordAuthoritativeNonEntry("run-1", P2));
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-1", RaidTier.TIER_1, List.of(P1)));
        assertEquals(5_000L * 100L, gateway.balancesMinor.get(P2), "proven non-entry is compensated once");
        assertEquals(1, gateway.refundKeys.size());
        assertEquals(1, stats.snapshot(P1).runsStarted(), "proven-absent compensation must not re-record entered stats");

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

    // ---------------------------------------------------------------------------------------------
    // B-271 (CB210): a degraded raid-stats ledger refuses entry/billing/entry-confirmation
    // before any BillingGateway side effect, while the journaled refund path still works.
    // ---------------------------------------------------------------------------------------------

    @Test
    void degradedStatsStoreBlocksChargesAndFreeEntryWithoutGatewaySideEffects(@TempDir Path tempDir)
            throws IOException {
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore stats =
                new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.isDegraded());

        RaidConfig cfg = configWithBilling(true, true);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertFalse(billing.canStartNewCharge());
        assertFalse(billing.checkLocalCooldownAndEconomy(RaidTier.TIER_1, List.of(P1)).ok());

        RaidEntryBillingService.ChargeResult preflight =
                billing.preflightAndChargeAsync("run-degraded", RaidTier.TIER_1, List.of(P1, P2)).join();
        assertFalse(preflight.ok());
        assertTrue(preflight.reason().contains("戦績ストア"), preflight.reason());

        RaidEntryBillingService.ChargeResult single =
                billing.chargeSingleForActiveJoinAsync("run-degraded-join", RaidTier.TIER_1, P1).join();
        assertFalse(single.ok());

        // Free entry (charging disabled) is refused too: entry confirmation records stats.
        RaidEntryBillingService freeBilling =
                billingWith(configWithBilling(false, true), stats, gateway, clock);
        assertFalse(
                freeBilling
                        .preflightAndChargeAsync("run-degraded-free", RaidTier.TIER_1, List.of(P1))
                        .join()
                        .ok());
        assertFalse(
                freeBilling
                        .chargeSingleForActiveJoinAsync("run-degraded-free-join", RaidTier.TIER_1, P1)
                        .join()
                        .ok());

        assertEquals(0, gateway.chargePostCount, "degraded stats must never reach BillingGateway");
        assertEquals(0, gateway.refundPostCount);
        assertTrue(gateway.chargeKeys.isEmpty());
        assertTrue(gateway.refundKeys.isEmpty());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(500_000L, gateway.balancesMinor.get(P2));
        assertFalse(billing.hasUnresolvedAttempt("run-degraded", P1));
        assertFalse(billing.hasUnresolvedAttempt("run-degraded-join", P1));
        assertEquals(0, stats.snapshot(P1).runsStarted());
    }

    @Test
    void degradedStatsBlocksEntryConfirmationButPreservesRefundPath(@TempDir Path tempDir)
            throws IOException {
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        RaidStatsStore stats =
                new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-deg-confirm", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // Ledger becomes degraded (reload onto a players-less file); save is refused.
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        stats.load();
        assertTrue(stats.isDegraded());
        assertFalse(stats.save());

        billing.tryConfirmEnteredAndRefundAbsent("run-deg-confirm", RaidTier.TIER_1, List.of(P1));
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertTrue(
                billing.isChargedForRun("run-deg-confirm", P1),
                "entry confirmation must be refused while degraded (no ENTERED transition)");
        assertEquals(0, gateway.refundPostCount, "entered player must not be refunded by a refused confirmation");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        billing.tryRecordJoinedPlayerEntered(P1, "Alpha", RaidTier.TIER_1);
        assertTrue(billing.isChargedForRun("run-deg-confirm", P1));
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertEquals(0L, stats.cooldownRemainingSeconds(P1, RaidTier.TIER_1, clock.get()));

        // Revalidation under degradation makes nobody eligible but still refunds the charge
        // through the existing durable WAL/refund path exactly once.
        RaidEntryBillingService.RevalidationResult rev =
                billing.revalidateBeforeEntry("run-deg-confirm", RaidTier.TIER_1, List.of(P1), id -> true);
        assertTrue(rev.eligibleToEnter().isEmpty());
        assertEquals(List.of(P1), rev.refundEnqueued());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundPostCount);
        assertEquals(0, billing.pendingRefundCount());
    }

    @Test
    void degradedStatsStoreBlocksRunStartAndJoinBeforeBilling(@TempDir Path tempDir) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", true);
        yaml.set("raid.entry.cooldown-enabled", true);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin = TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);

        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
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
            case "getWorld" -> overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "getInventory" -> emptyInv;
            default -> null;
        });

        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> P1.equals(a[0]) ? p1 : (P2.equals(a[0]) ? p2 : null);
            case "getOnlinePlayers" -> List.of(p1, p2);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore stats =
                new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.isDegraded());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.probeMinorPerCoin = 100L;
        gateway.balancesMinor.put(P1, 20_000L * 100L);
        gateway.balancesMinor.put(P2, 20_000L * 100L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                new RaidEntryBillingService(config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), gateway, clock::get);
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);

        try {
            // Start is refused before billing/build and reports no success confirmation.
            runService.startRun(p1, null, RaidTier.TIER_2);
            assertEquals(RaidRunState.IDLE, runService.state());
            assertEquals(0, gateway.chargePostCount);
            assertEquals(20_000L * 100L, gateway.balancesMinor.get(P1));
            assertEquals(0, stats.snapshot(P1).runsStarted());

            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("run-degraded-active", 42L, 1L, RaidTier.TIER_2);
            session.activate(1_000_000_000L, 900);
            session.addParticipant(P1);
            runService.recordRunPartyForJoinValidation(
                    List.of(P1, P2), UUID.fromString("00000000-0000-0000-0000-0000000000aa"), false);

            runService.joinRun(p2);
            assertFalse(runService.isActiveParticipant(P2));
            assertEquals(0, gateway.chargePostCount);
            assertEquals(0, gateway.refundPostCount);
            assertEquals(20_000L * 100L, gateway.balancesMinor.get(P2));
            assertEquals(0, stats.snapshot(P2).runsStarted());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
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

        billing.tryConfirmEnteredAndRefundAbsent("run-party", RaidTier.TIER_1, List.of(P1));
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
        stats.load();
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        ops.failAppend = true;
        Path journal = tempDir.resolve("journal.tsv");
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);

        RaidEntryBillingService.ChargeResult blocked =
                billing.preflightAndChargeAsync("run-jfail-charge", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok());
        assertTrue(blocked.reason().contains("ジャーナル"), blocked.reason());
        assertEquals(0, gateway.chargePostCount, "degraded journal must never post a charge");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertTrue(billing.isJournalDegraded());
        assertFalse(billing.canStartNewCharge());
        assertFalse(Files.exists(journal), "failed first append must not leave a recreated journal");

        // B-271: the same-instance #probe auto-recovery is abolished. Restoring writability
        // alone clears nothing: gates and retry hooks keep refusing, no probe is appended.
        ops.failAppend = false;
        assertFalse(billing.isJournalWritable(), "no probe auto-recovery in the same instance");
        assertTrue(billing.isJournalDegraded());
        billing.retryPendingRefundsNow();
        assertTrue(billing.isJournalDegraded(), "retry hooks must not auto-clear degraded mode");
        assertFalse(Files.exists(journal), "no probe append may recreate the journal");
        assertFalse(billing.preflightAndChargeAsync("run-jfail-charge", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(0, gateway.chargePostCount);

        // Explicit operator recovery (genuine first initialization still provable) resumes.
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        assertFalse(billing.isJournalDegraded());
        assertTrue(billing.preflightAndChargeAsync("run-jfail-charge", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertFalse(billing.isJournalDegraded());
        assertEquals(1, gateway.chargePostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        billing.shutdown();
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
        // B-271: restoring writability alone recovers nothing (no probe auto-clear); the
        // periodic retry hook still refuses while degraded and must not complete the refund.
        billing.retryPendingRefunds();
        assertTrue(billing.isJournalDegraded(), "no probe auto-recovery in the same instance");
        assertEquals(0, billing.pendingRefundCount(), "obligation stays deferred (not enqueued) while degraded");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        // Explicit operator recovery, then the retry hook re-drives the deferred obligation
        // (deliberately no second refundRun call here).
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        billing.retryPendingRefunds();
        assertFalse(billing.isJournalDegraded());
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "deferred obligation completes exactly once after recovery");
        assertEquals(1, gateway.refundKeys.size());
        billing.shutdown();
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

        // B-271: writability alone recovers nothing (no probe auto-clear). The retry hook
        // still refuses while degraded; explicit operator recovery then lets the hook
        // re-drive the deferred obligation exactly once (no second refundRun).
        ops.failAppend = false;
        billing.retryPendingRefunds();
        assertTrue(billing.isJournalDegraded(), "no probe auto-recovery in the same instance");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertTrue(billing.recoverJournalAfterOperatorRepair());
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
        // B-271: no same-instance auto-recovery; the charge is still refused while degraded.
        assertFalse(billingA.chargeSingleForActiveJoinAsync("run-jseq", RaidTier.TIER_1, P1).join().ok());
        assertEquals(1, gateway.chargePostCount, "still no charge posting while degraded");
        assertTrue(billingA.recoverJournalAfterOperatorRepair());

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
        billing.tryConfirmEnteredAndRefundAbsent("run-unk-absent", RaidTier.TIER_1, List.of());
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
        // B-271 §8.1/§8.7-2 P1-1: construction/loadJournal is read-only — the deferred
        // COMMITTED+cancelRequested obligation must not be swept or dispatched before the
        // pre-publication gate passes (previously loadJournal swept unconditionally).
        assertEquals(0, gateway.refundPostCount,
                "constructor/loadJournal must not dispatch refunds before the publication gate");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-sweep", P1).orElseThrow());
        assertTrue(billing.isCancellationRequested("run-sweep", P1));
        assertEquals(0, billing.pendingRefundCount(), "not yet swept/enqueued before gate/start");

        // Gate passed (healthy ledgers): startRetryScheduler performs the first sweep.
        billing.startRetryScheduler();
        assertEquals(500_000L, gateway.balancesMinor.get(P1),
                "post-gate startup sweep must complete the deferred refund exactly once without manual refundRun");
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).contains("run-sweep") && gateway.refundKeys.get(0).contains("#a1"));
        assertEquals(0, billing.pendingRefundCount());
        assertFalse(billing.hasUnresolvedAttempt("run-sweep", P1));
        billing.shutdown();
    }

    @Test
    void constructionAndStartWhileStatsDegradedDispatchNoDeferredRefund(@TempDir Path tempDir) throws Exception {
        // B-271 §8.1/§8.7-2 P1-1: with the stats ledger degraded the publication gate stays
        // closed, so neither construction/loadJournal nor an (ill-timed) startRetryScheduler
        // call may sweep/dispatch a deferred COMMITTED+cancelRequested refund.
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore stats = new RaidStatsStore(
                statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.isDegraded());
        Path journal = tempDir.resolve("journal.tsv");
        Files.writeString(journal,
                "FUBJ1\n" + journalAttemptLine("run-sweep-deg", P1, 1, "COMMITTED", true, 100_000L) + "\n",
                StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 400_000L); // charge already debited pre-restart
        AtomicLong clock = new AtomicLong(1_000_000L);

        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertFalse(billing.isPublicationReady(), "degraded stats ledger holds the gate closed");
        assertEquals(0, gateway.refundPostCount,
                "constructor/loadJournal must not dispatch while stats are degraded");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-sweep-deg", P1).orElseThrow());

        billing.startRetryScheduler();
        assertEquals(0, gateway.refundPostCount,
                "startRetryScheduler safety guard: degraded at start => no sweep/dispatch");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-sweep-deg", P1).orElseThrow(),
                "deferred obligation stays held (not enqueued/dispatched) while degraded");
        assertEquals(0, billing.pendingRefundCount());

        billing.retryPendingRefundsNow();
        assertEquals(0, gateway.refundPostCount,
                "sweep stays withheld while stats are degraded even via the retry hook");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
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
        assertTrue(billing.isChargedForRun("run-mix", P1), "valid record must be recovered in memory");
        // B-271 (revised): a verified preservation copy alone NEVER auto-resumes this
        // generation. Degraded/read-failed is maintained (no charges, no publication, no
        // compaction over the corrupt original) until operator repair plus a clean restart.
        assertTrue(billing.isJournalDegraded(), "malformed mixed journal stays degraded even with a verified backup");
        assertFalse(billing.isPublicationReady());
        assertFalse(billing.canStartNewCharge());
        assertFalse(billing.recoverJournalAfterOperatorRepair(), "read-failed generation cannot be cleared in-instance");
        assertFalse(billing.preflightAndChargeAsync("run-mix-new", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(0, gateway.chargePostCount);
        try (var stream = Files.list(tempDir)) {
            List<Path> backups = stream.filter(p -> p.getFileName().toString().contains(".corrupt-")).toList();
            assertEquals(1, backups.size(), "exactly one verified .corrupt-* backup expected");
            assertTrue(Files.readString(backups.get(0), StandardCharsets.UTF_8).contains("GARBAGE NOT A RECORD"),
                    "backup must preserve the original corrupt content");
        }
        assertTrue(Files.readString(journal, StandardCharsets.UTF_8).contains("GARBAGE NOT A RECORD"),
                "corrupt original is never compacted/overwritten while degraded");
        billing.shutdown();
        assertTrue(Files.readString(journal, StandardCharsets.UTF_8).contains("GARBAGE NOT A RECORD"),
                "shutdown compaction must also preserve the malformed original");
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
        // B-271: the #probe recovery append is abolished. The retry hook must not append,
        // terminate, or clear anything while degraded; the torn tail stays exactly as found.
        String tornBefore = Files.readString(journal, StandardCharsets.UTF_8);
        billing.retryPendingRefunds();
        assertTrue(billing.isJournalDegraded(), "no probe auto-recovery in the same instance");
        assertEquals(tornBefore, Files.readString(journal, StandardCharsets.UTF_8),
                "degraded retry must not touch the torn journal (no probe append)");
        // Explicit operator recovery (intact generation still verifies), then a real
        // compaction rewrites proper newline-terminated lines — never a concatenated probe.
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        billing.flushJournalForTest();

        List<String> lines = Files.readAllLines(journal, StandardCharsets.UTF_8);
        assertTrue(billing.isChargedForRun("run-nl", P1));
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("A\t") && line.split("\t", -1).length >= 14),
                "torn record must remain its own parseable line: " + lines);
        assertTrue(lines.stream().noneMatch(line -> line.contains("#probe")),
                "no probe line may ever be written: " + lines);
        billing.shutdown();
    }

    // ---------------------------------------------------------------------------------------------
    // B-271 §8.4/§8.7: confirmation boundary — ENTERING before teleport, ENTERED only after
    // durable confirmation, UNKNOWN-like holding of ENTERING (never blind-refunded), and
    // persist/save failures that must not produce success or automatic re-execution.
    // Tier 1 fee = 100,000 minor in these fixtures.
    // Dot revised §8.1/§8.4 item 3 (root cause for the try* renames in this file): HEAD
    // (eafb3052) declared confirmEnteredAndRefundAbsent/recordJoinedPlayerEntered(UUID,...) as
    // public void. Those signatures are restored as void delegates; result-bearing assertions
    // below use the internal try* boundaries. Assertion values are otherwise unchanged, and
    // direct-API confirmation without a dispatch marker remains accepted for B-230 regression
    // fixtures — the production handover (PROCESSING + parent confirmation) is covered by the
    // dispatch lifecycle tests at the end of this file.
    // ---------------------------------------------------------------------------------------------

    @Test
    void enteringHeldAcrossRestartWithoutRefundReentryOrStats(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.preflightAndChargeAsync("run-entering", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // Teleport boundary: ENTERING is journaled first; a second begin must not authorize
        // another teleport, and neither refund nor revalidation may treat ENTERING as absent.
        assertTrue(billing.beginEntering("run-entering", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-entering", P1).orElseThrow());
        assertFalse(billing.beginEntering("run-entering", P1), "ENTERING is already held");
        billing.refundDirect("run-entering", P1, RaidTier.TIER_1, "test_must_not_refund_entering");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        RaidEntryBillingService.RevalidationResult rev =
                billing.revalidateBeforeEntry("run-entering", RaidTier.TIER_1, List.of(P1), id -> true);
        assertTrue(rev.eligibleToEnter().isEmpty());
        assertEquals(List.of(P1), rev.heldUnknown());
        assertTrue(rev.refundEnqueued().isEmpty());
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-entering", RaidTier.TIER_1, List.of()));
        assertEquals(0, gateway.refundPostCount, "absent ENTERING must never be blind-refunded");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-entering", P1).orElseThrow());
        billing.shutdown();

        // Restart: ENTERING survives as held (UNKNOWN-like); retry hooks must not refund,
        // re-enter, or record stats automatically.
        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                restarted.attemptState("run-entering", P1).orElseThrow());
        assertEquals(1, restarted.pendingUnknownChargeCount());
        restarted.retryPendingRefundsNow();
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(0, stats.snapshot(P1).runsStarted());

        // Only an explicit post-teleport confirmation advances ENTERING -> ENTERED + stats.
        assertTrue(restarted.tryConfirmEnteredAndRefundAbsent("run-entering", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                restarted.attemptState("run-entering", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(400_000L, gateway.balancesMinor.get(P1), "confirmed entry is never refunded");
        restarted.shutdown();
    }

    @Test
    void enteringPersistFailureStaysCommittedThenRefundsOnceAfterRecovery(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        assertTrue(billing.preflightAndChargeAsync("run-entering-fail", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // Send-out boundary: ENTERING cannot be journaled -> no teleport is authorized and
        // the attempt stays COMMITTED (refundable via the existing WAL path, deferred while
        // the journal is degraded).
        ops.failAppend = true;
        assertFalse(billing.beginEntering("run-entering-fail", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-entering-fail", P1).orElseThrow());
        assertTrue(billing.isJournalDegraded());
        billing.refundDirect("run-entering-fail", P1, RaidTier.TIER_1, "test_abort");
        assertEquals(0, billing.pendingRefundCount(), "no obligation exists while degraded");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        ops.failAppend = false;
        // B-271: no probe auto-recovery — still degraded, ENTERING still refused, no refund yet.
        billing.retryPendingRefunds();
        assertTrue(billing.isJournalDegraded(), "no probe auto-recovery in the same instance");
        assertFalse(billing.beginEntering("run-entering-fail", P1));
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        billing.retryPendingRefunds();
        assertFalse(billing.isJournalDegraded());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "deferred refund completes exactly once");
        assertEquals(1, gateway.refundKeys.size());
        assertEquals(0, billing.pendingRefundCount());
        assertFalse(billing.beginEntering("run-entering-fail", P1), "refunded attempt cannot enter");
    }

    @Test
    void enteredPersistFailureHoldsEnteringAfterStatsWithoutDoubleRecord(@TempDir Path tempDir) {
        // B-271 §8.4 (revised) + P2-1 expectation change: entered-stats/CD are confirmed
        // BEFORE the ENTERED transition (and marked statsRecorded), so when the
        // ENTERED/marker journal line cannot be persisted the attempt stays ENTERING held
        // with stats already durable — never a reported success, never a refund. When the
        // marker persist itself fails after the stats save succeeded, that is a one-sided
        // save (outcome unknown): the durable marker stays false AND the attempt is latched
        // held for manual reconciliation, so no retry — explicit or after restart — ever
        // re-records the stats row (§8.4 "never re-record stats"; previously the marker
        // rollback licensed a re-recording retry, runsStarted 1 -> 2). (ENTERED was never
        // journaled first and stats second, which could claim ENTERED with no stats.)
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        Path journal = tempDir.resolve("journal.tsv");
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);

        assertTrue(billing.preflightAndChargeAsync("run-entered-fail", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-entered-fail", P1));

        // Post-teleport/pre-confirmation boundary: stats save succeeds, but every journal
        // append now fails -> statsRecorded marker and ENTERED cannot persist -> held
        // ENTERING, no success result, no refund. Stats themselves are truthfully
        // recorded exactly once (the teleport already happened in the caller scenario).
        ops.failAppend = true;
        assertFalse(billing.tryConfirmEnteredAndRefundAbsent("run-entered-fail", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-entered-fail", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted());
        // P2-1 expectation change: the marker persist failed, so the durable marker stays
        // false — isEntryStatsRecorded must not claim durability the journal does not have
        // — AND the attempt is latched outcome-unknown held (one-sided save): §8.4 forbids
        // re-recording its stats or confirming entry on any retry, so it stays ENTERING
        // held for manual reconciliation instead of the old re-recording retry.
        assertFalse(billing.isEntryStatsRecorded("run-entered-fail", P1));
        assertTrue(billing.isEntryStatsOutcomeHeld("run-entered-fail", P1),
                "stats saved + marker failed => outcome-unknown hold, not a re-recordable rollback");
        assertEquals(1, billing.pendingUnknownChargeCount(), "held ENTERING counts as pending-unknown");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // Recovery alone must not auto-confirm, re-enter, or refund. B-271: writability alone
        // does not even clear degraded mode (no probe); explicit operator recovery is required
        // before any later persist (e.g. the field-19 hold) can become durable.
        ops.failAppend = false;
        billing.retryPendingRefundsNow();
        assertTrue(billing.isJournalDegraded(), "no probe auto-recovery in the same instance");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-entered-fail", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(0, gateway.refundPostCount);
        assertTrue(billing.recoverJournalAfterOperatorRepair());

        // Explicit confirmation retries after recovery: still held, still no success, and
        // runsStarted stays 1 (never re-recorded) via both entry points. The first retry
        // durably journals the field-19 hold now that appends succeed again.
        assertFalse(billing.tryConfirmEnteredAndRefundAbsent("run-entered-fail", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-entered-fail", P1).orElseThrow());
        assertFalse(billing.isEntryStatsRecorded("run-entered-fail", P1));
        assertTrue(billing.isEntryStatsOutcomeHeld("run-entered-fail", P1));
        assertEquals(1, stats.snapshot(P1).runsStarted(),
                "P2-1: retry must not re-record stats after a one-sided save");
        assertFalse(billing.tryRecordJoinedPlayerEntered("run-entered-fail", P1, "Alpha", RaidTier.TIER_1));
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(0, gateway.refundPostCount, "held outcome-unknown entry is never blind-refunded");
        assertTrue(stats.cooldownRemainingSeconds(P1, RaidTier.TIER_1, clock.get()) >= 599,
                "the single durable stats save set the cooldown; retries added nothing");

        // Restart: the one-sided stats row is durable exactly once and the field-19 hold
        // survives (journaled on the retry above / shutdown compaction), so a post-restart
        // explicit retry likewise re-records nothing and does not succeed.
        billing.shutdown();
        RaidStatsStore restartedStats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restartedStats.load();
        assertEquals(1, restartedStats.snapshot(P1).runsStarted(),
                "one-sided stats row is durable exactly once across restart");
        RaidEntryBillingService restarted =
                billingWithJournalOps(cfg, restartedStats, gateway, clock, journal, ops);
        assertTrue(restarted.isEntryStatsOutcomeHeld("run-entered-fail", P1),
                "outcome-unknown hold (journal field 19) must survive restart");
        assertFalse(restarted.isEntryStatsRecorded("run-entered-fail", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                restarted.attemptState("run-entered-fail", P1).orElseThrow());
        assertFalse(restarted.tryConfirmEnteredAndRefundAbsent("run-entered-fail", RaidTier.TIER_1, List.of(P1)));
        assertEquals(1, restartedStats.snapshot(P1).runsStarted(),
                "post-restart retry must not re-record stats (manual reconciliation required)");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                restarted.attemptState("run-entered-fail", P1).orElseThrow());
        assertEquals(0, gateway.refundPostCount);
        restarted.shutdown();
    }

    @Test
    void joinedEntryIsRunScopedAndLeavesOldRunAttemptsUntouched(@TempDir Path tempDir) {
        // B-271 P1-1: an old run's held ENTERING attempt (teleport exception) and a
        // deferred-refund COMMITTED attempt (cancelRequested, journal-deferred refund)
        // must survive a new run's joined-entry confirmation untouched — only the new
        // run's latest attempt transitions to ENTERED, stats recorded exactly once.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 2_000_000L);
        gateway.balancesMinor.put(P3, 2_000_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        // Old run 1: charged + ENTERING held (teleport outcome unknown, never confirmed).
        assertTrue(billing.preflightAndChargeAsync("run-old-entering", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-old-entering", P1));

        // New run: charged + ENTERING. (Charged before the deferred setup below so the
        // journal-recovery sweep in the charge path cannot settle the deferred attempt
        // before the assertions; the run-scoped confirmation itself never sweeps.)
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-new", RaidTier.TIER_1, P1).join().ok());
        assertTrue(billing.beginEntering("run-new", P1));

        // Old run 2: charged, refund deferred while the journal is unwritable.
        assertTrue(billing.preflightAndChargeAsync("run-old-deferred", RaidTier.TIER_1, List.of(P1)).join().ok());
        ops.failAppend = true;
        billing.refundRun("run-old-deferred", "test_defer");
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-old-deferred", P1).orElseThrow());
        assertTrue(billing.isCancellationRequested("run-old-deferred", P1));
        assertEquals(0, billing.pendingRefundCount(), "deferred: no durable refund obligation yet");
        ops.failAppend = false;
        // B-271: writability alone recovers nothing (no probe/auto-clear). Explicit operator
        // recovery only clears the degraded latch; it does not sweep the deferred refund, so
        // the run-scoped confirmation below must still leave the old attempts untouched.
        assertTrue(billing.isJournalDegraded(), "no probe auto-recovery in the same instance");
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        assertFalse(billing.isJournalDegraded());

        // Run-id-less compat entry point is ambiguous (two eligible runs): refused, no
        // stats recorded, nothing transitioned.
        assertFalse(billing.tryRecordJoinedPlayerEntered(P1, "Alpha", RaidTier.TIER_1));
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-old-entering", P1).orElseThrow());
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-new", P1).orElseThrow());

        // Run-scoped confirmation touches only the new run's attempt.
        assertTrue(billing.tryRecordJoinedPlayerEntered("run-new", P1, "Alpha", RaidTier.TIER_1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                billing.attemptState("run-new", P1).orElseThrow());
        assertTrue(billing.isEntryStatsRecorded("run-new", P1));
        assertEquals(1, stats.snapshot(P1).runsStarted(), "only the new run records entered stats, once");
        assertTrue(stats.cooldownRemainingSeconds(P1, RaidTier.TIER_1, clock.get()) >= 599);
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-old-entering", P1).orElseThrow(),
                "old ENTERING hold must survive new-run entry (refund obligation preserved)");
        assertFalse(billing.isEntryStatsRecorded("run-old-entering", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-old-deferred", P1).orElseThrow(),
                "deferred old COMMITTED must be unchanged by new-run entry");
        assertTrue(billing.isCancellationRequested("run-old-deferred", P1));
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(0, gateway.refundPostCount, "no old obligation may be settled by new-run entry");
        assertEquals(1, billing.pendingUnknownChargeCount(), "only the old ENTERING hold remains pending-unknown");

        // Idempotent re-confirmation of the same run: success, no second stats record.
        assertTrue(billing.tryRecordJoinedPlayerEntered("run-new", P1, "Alpha", RaidTier.TIER_1));
        assertEquals(1, stats.snapshot(P1).runsStarted());

        // Refusals: no attempt (P3-8), cancelRequested target, out-of-scope UNKNOWN.
        assertFalse(billing.tryRecordJoinedPlayerEntered("run-none", P1, "Alpha", RaidTier.TIER_1));
        assertFalse(billing.tryRecordJoinedPlayerEntered("run-none", P3, "Gamma", RaidTier.TIER_1));
        assertFalse(billing.tryRecordJoinedPlayerEntered(P3, "Gamma", RaidTier.TIER_1));
        assertFalse(billing.tryRecordJoinedPlayerEntered("run-old-deferred", P1, "Alpha", RaidTier.TIER_1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-old-deferred", P1).orElseThrow());
        assertTrue(stats.clearCooldowns(P1), "clear the new run's CD so the UNKNOWN-charge setup can post");
        gateway.unknownOutcomeForPlayer = P1;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-unknown", RaidTier.TIER_1, P1).join().ok());
        assertEquals(
                RaidEntryBillingService.AttemptState.UNKNOWN,
                billing.attemptState("run-unknown", P1).orElseThrow());
        assertFalse(billing.tryRecordJoinedPlayerEntered("run-unknown", P1, "Alpha", RaidTier.TIER_1));
        assertEquals(
                RaidEntryBillingService.AttemptState.UNKNOWN,
                billing.attemptState("run-unknown", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted(), "refused confirmations record no stats");
        assertEquals(0, stats.snapshot(P3).runsStarted());

        // P3-8: stats-only batch confirmation without any attempt is refused.
        assertFalse(billing.tryConfirmEnteredAndRefundAbsent("run-none-confirm", RaidTier.TIER_1, List.of(P3)));
        assertEquals(0, stats.snapshot(P3).runsStarted());
    }

    @Test
    void joinedEntryFailureLeavesNoAttemptTransitionedAndMarkerUnrecorded(@TempDir Path tempDir) {
        // B-271 P1-1/P2-1: when the statsRecorded marker cannot be journaled after the
        // stats save succeeded, the run-scoped joined-entry call fails without
        // transitioning any attempt to ENTERED and without claiming the marker in memory;
        // the target is latched outcome-unknown held (one-sided save, §8.4 never
        // re-record) while other runs stay untouched.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 1_000_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        assertTrue(billing.preflightAndChargeAsync("run-fail-old", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-fail-old", P1));
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-fail-new", RaidTier.TIER_1, P1).join().ok());
        assertTrue(billing.beginEntering("run-fail-new", P1));

        ops.failAppend = true;
        assertFalse(
                billing.tryRecordJoinedPlayerEntered("run-fail-new", P1, "Alpha", RaidTier.TIER_1),
                "marker persist failure must not report entry success");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-fail-new", P1).orElseThrow(),
                "failed confirmation must not transition the target attempt");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-fail-old", P1).orElseThrow(),
                "failed confirmation must not touch the old run's attempt");
        assertFalse(billing.isEntryStatsRecorded("run-fail-new", P1),
                "durable marker stays false when its persist fails");
        assertTrue(billing.isEntryStatsOutcomeHeld("run-fail-new", P1),
                "P2-1: one-sided stats save latches the outcome-unknown hold");
        assertFalse(billing.isEntryStatsOutcomeHeld("run-fail-old", P1));
        assertFalse(billing.isEntryStatsRecorded("run-fail-old", P1));
        assertEquals(1, stats.snapshot(P1).runsStarted(),
                "the one-sided stats save is durable exactly once");
        assertEquals(0, gateway.refundPostCount, "held entries are never blind-refunded");

        // An explicit retry of the held joined entry neither re-records stats nor succeeds.
        assertFalse(
                billing.tryRecordJoinedPlayerEntered("run-fail-new", P1, "Alpha", RaidTier.TIER_1),
                "outcome-held retry must not report entry success");
        assertEquals(1, stats.snapshot(P1).runsStarted(), "outcome-held retry must not re-record stats");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-fail-new", P1).orElseThrow());
    }

    @Test
    void journalCompactionWriteAtomicallyVerifiesReadBackAndFailurePreservesOriginal(@TempDir Path tempDir)
            throws IOException {
        // B-271 P2-5: the NIO atomic write verifies by read-back; a compaction failure
        // latches journalDegraded and leaves the original journal untouched.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        Path journal = tempDir.resolve("journal.tsv");
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing = billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);
        assertTrue(billing.preflightAndChargeAsync("run-compact", RaidTier.TIER_1, List.of(P1)).join().ok());

        RaidEntryBillingService.NioJournalFileOps nio = new RaidEntryBillingService.NioJournalFileOps();
        Path direct = tempDir.resolve("direct.tsv");
        nio.writeAtomically(direct, "FUBJ1\nA\n");
        assertEquals("FUBJ1\nA\n", Files.readString(direct, StandardCharsets.UTF_8));
        nio.writeAtomically(direct, "FUBJ1\nB\n");
        assertEquals("FUBJ1\nB\n", Files.readString(direct, StandardCharsets.UTF_8));

        String before = Files.readString(journal, StandardCharsets.UTF_8);
        ops.failWriteAtomically = true;
        billing.flushJournalForTest();
        assertTrue(billing.isJournalDegraded(), "compaction failure must latch degraded mode");
        assertEquals(
                before,
                Files.readString(journal, StandardCharsets.UTF_8),
                "failed compaction must not replace the original journal");
    }

    @Test
    void firstJournalCreateNewRaceNeverAppendsToCompetingFile(@TempDir Path tempDir) throws IOException {
        // B-271 Savant P2: a competing process creates the journal between the ABSENT probe
        // and the first-creation open. Exclusive CREATE_NEW must refuse with
        // FileAlreadyExistsException semantics: no append, no charge, fail-closed degraded,
        // and the competing file left byte-exact.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        Path journal = tempDir.resolve("journal.tsv");
        FailingJournalFileOps ops = new FailingJournalFileOps();
        String competing = "FUBJ1\nCOMPETING-PROCESS\n";
        ops.competingContent = competing;
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);
        assertTrue(billing.isPublicationReady(), "genuine first run before the race");

        ops.raceCompetingCreate = true;
        RaidEntryBillingService.ChargeResult blocked =
                billing.preflightAndChargeAsync("run-create-race", RaidTier.TIER_1, List.of(P1)).join();
        assertFalse(blocked.ok());
        assertEquals(0, gateway.chargePostCount, "raced first creation must never post a charge");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertTrue(billing.isJournalDegraded(), "FileAlreadyExists on first creation degrades fail-closed");
        assertEquals(
                competing,
                Files.readString(journal, StandardCharsets.UTF_8),
                "competing file must be left byte-exact (never appended to)");

        assertFalse(
                billing.preflightAndChargeAsync("run-create-race-2", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(competing, Files.readString(journal, StandardCharsets.UTF_8));
        billing.shutdown();
        assertEquals(
                competing,
                Files.readString(journal, StandardCharsets.UTF_8),
                "shutdown compaction must not touch the competing file");
    }

    @Test
    void nioAppendCreatesNewExclusivelyAndRefusesExistingFile(@TempDir Path tempDir) throws IOException {
        // B-271 Savant P2 (NIO seam): append is CREATE_NEW-only now — a second creation (or a
        // pre-existing 0-byte file) refuses without appending or truncating.
        RaidEntryBillingService.NioJournalFileOps nio = new RaidEntryBillingService.NioJournalFileOps();
        Path direct = tempDir.resolve("direct-create.tsv");
        nio.append(direct, "FUBJ1\nA\n");
        assertEquals("FUBJ1\nA\n", Files.readString(direct, StandardCharsets.UTF_8));
        assertThrows(FileAlreadyExistsException.class, () -> nio.append(direct, "FUBJ1\nB\n"));
        assertEquals(
                "FUBJ1\nA\n",
                Files.readString(direct, StandardCharsets.UTF_8),
                "refused exclusive create must not append or truncate");

        Path empty = tempDir.resolve("direct-empty.tsv");
        Files.write(empty, new byte[0]);
        assertThrows(FileAlreadyExistsException.class, () -> nio.append(empty, "FUBJ1\nA\n"));
        assertEquals(0L, Files.size(empty), "pre-existing 0-byte file must stay untouched");
    }

    @Test
    void compactionRefusesPreExistingTmpWithoutTruncatingIt(@TempDir Path tempDir) throws IOException {
        // B-271 Savant P3: an existing compaction .tmp (stale partial snapshot) is never
        // truncated/overwritten. Tri-state refusal latches degraded mode and leaves both the
        // journal and the temp exactly as found.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        Path journal = tempDir.resolve("journal.tsv");
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);
        assertTrue(billing.preflightAndChargeAsync("run-compact-tmp", RaidTier.TIER_1, List.of(P1)).join().ok());

        String before = Files.readString(journal, StandardCharsets.UTF_8);
        Path tmp = journal.resolveSibling(journal.getFileName() + ".tmp");
        Files.writeString(tmp, "partial-stale", StandardCharsets.UTF_8);
        billing.flushJournalForTest();
        assertTrue(billing.isJournalDegraded(), "pre-existing compaction temp must fail closed");
        assertEquals(before, Files.readString(journal, StandardCharsets.UTF_8));
        assertEquals(
                "partial-stale",
                Files.readString(tmp, StandardCharsets.UTF_8),
                "pre-existing temp must never be truncated or overwritten");

        int posts = gateway.chargePostCount;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-compact-tmp-2", RaidTier.TIER_1, P2).join().ok());
        assertEquals(posts, gateway.chargePostCount, "no charge may post while compaction-refused degraded");
        billing.shutdown();
        assertEquals(before, Files.readString(journal, StandardCharsets.UTF_8));
        assertEquals("partial-stale", Files.readString(tmp, StandardCharsets.UTF_8));

        // Direct NIO seam: refusal leaves the target uncreated and the temp intact.
        RaidEntryBillingService.NioJournalFileOps nio = new RaidEntryBillingService.NioJournalFileOps();
        Path direct = tempDir.resolve("direct-compact.tsv");
        Path directTmp = direct.resolveSibling(direct.getFileName() + ".tmp");
        Files.writeString(directTmp, "stale", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> nio.writeAtomically(direct, "FUBJ1\nA\n"));
        assertFalse(Files.exists(direct));
        assertEquals("stale", Files.readString(directTmp, StandardCharsets.UTF_8));
    }

    @Test
    void definiteTeleportFailureRollsBackEnteringAndRefundsExactlyOnce(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        assertTrue(billing.preflightAndChargeAsync("run-teleport-fail", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-teleport-fail", P1));

        // Rollback itself cannot persist: ENTERING stays held and refundDirect must no-op.
        ops.failAppend = true;
        assertFalse(billing.abortEntering("run-teleport-fail", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-teleport-fail", P1).orElseThrow());
        billing.refundDirect("run-teleport-fail", P1, RaidTier.TIER_1, "test_must_not_refund");
        assertEquals(0, gateway.refundPostCount);
        assertEquals(400_000L, gateway.balancesMinor.get(P1));

        // B-271: writability alone recovers nothing — the rollback persist is still refused
        // while degraded (ENTERING held, refundDirect still a no-op) until explicit recovery.
        ops.failAppend = false;
        assertFalse(billing.abortEntering("run-teleport-fail", P1), "no probe auto-recovery: rollback still refused");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-teleport-fail", P1).orElseThrow());
        billing.refundDirect("run-teleport-fail", P1, RaidTier.TIER_1, "test_must_not_refund_2");
        assertEquals(0, gateway.refundPostCount);
        assertTrue(billing.recoverJournalAfterOperatorRepair());

        // After recovery the definite failure rolls back to COMMITTED and the existing
        // absent-refund path refunds exactly once (repeated calls stay idempotent).
        assertTrue(billing.abortEntering("run-teleport-fail", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-teleport-fail", P1).orElseThrow());
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-teleport-fail", RaidTier.TIER_1, List.of()));
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-teleport-fail", RaidTier.TIER_1, List.of()));
        assertEquals(1, gateway.refundKeys.size(), "absent refund must remain exactly-once");
        assertEquals(0, billing.pendingRefundCount());
    }

    @Test
    void refundOutcomeUnknownStaysRefundPendingUntilSameKeyRetryConfirms(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.refundCreditThenUnknownOnce = true;
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-refund-unknown", RaidTier.TIER_1, List.of(P1)).join().ok());
        billing.refundRun("run-refund-unknown", "test_abort");
        String refundKey = "raid:entry_refund:run-refund-unknown:" + P1 + "#a1";
        // Core credited once but the outcome was lost: the attempt must stay REFUND_PENDING
        // (never REFUNDED/completed) until a same-key retry confirms it.
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, billing.pendingRefundCount());
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUND_PENDING,
                billing.attemptState("run-refund-unknown", P1).orElseThrow());
        assertFalse(billing.isCompletedRefundCached(refundKey));

        billing.retryPendingRefundsNow();
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "same-key replay must not double-credit");
        assertEquals(1, gateway.refundKeys.size());
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUNDED,
                billing.attemptState("run-refund-unknown", P1).orElseThrow());
        assertTrue(billing.isCompletedRefundCached(refundKey));
    }

    @Test
    void committedPersistFailureHoldsUnknownThenReconcileRefundsOnce(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        // Join appends: NEW(1), CHARGING(2) succeed; the COMMITTED confirmation (3) fails.
        ops.failAfterAppends = 2;
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        RaidEntryBillingService.ChargeResult result =
                billing.chargeSingleForActiveJoinAsync("run-commit-fail", RaidTier.TIER_1, P1).join();
        assertFalse(result.ok(), "an undurable commit must never report charge success");
        assertEquals(1, gateway.chargePostCount, "the single gateway post did happen");
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.UNKNOWN,
                billing.attemptState("run-commit-fail", P1).orElseThrow());
        assertEquals(1, billing.pendingUnknownChargeCount());
        assertEquals(0, gateway.refundPostCount, "unknown must not be blind-refunded");

        ops.failAfterAppends = -1;
        // B-271: no probe auto-recovery — explicit operator recovery before reconciliation
        // may persist its outcome (the intact journal still matches the verified generation).
        assertTrue(billing.isJournalDegraded());
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        gateway.reconcileOutcome = RaidEntryBillingService.PostingOutcome.COMMITTED;
        assertEquals(
                RaidEntryBillingService.UnknownResolution.NOW_COMMITTED,
                billing.reconcileUnknownChargeAsync("run-commit-fail", P1).join().resolution());
        billing.refundDirect("run-commit-fail", P1, RaidTier.TIER_1, "test_abort");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size());
    }

    @Test
    void statsSaveFailureBlocksEntryRecordingAndNewCharges(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        FailingStatsFileOps statsOps = new FailingStatsFileOps();
        RaidStatsStore stats =
                new RaidStatsStore(
                        statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), statsOps);
        stats.load();
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.preflightAndChargeAsync("run-stats-fail", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-stats-fail", P1));

        // Stats save fails at confirmation. B-271 §8.4 (revised) expectation change:
        // stats are confirmed BEFORE the ENTERED transition, so the attempt stays
        // ENTERING held (never ENTERED-without-stats), the stats row is rolled back +
        // write-held, and confirmation reports failure.
        statsOps.failMove = true;
        assertFalse(billing.tryConfirmEnteredAndRefundAbsent("run-stats-fail", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-stats-fail", P1).orElseThrow());
        assertFalse(billing.isEntryStatsRecorded("run-stats-fail", P1));
        assertEquals(0, stats.snapshot(P1).runsStarted(), "stats row must roll back, not phantom-record");
        assertTrue(stats.isWriteHeld());
        assertTrue(stats.isDegraded());
        assertFalse(billing.canStartNewCharge(), "write-held stats must stop new charges");

        int chargesBefore = gateway.chargePostCount;
        assertFalse(billing.preflightAndChargeAsync("run-stats-fail-2", RaidTier.TIER_1, List.of(P2)).join().ok());
        assertEquals(chargesBefore, gateway.chargePostCount, "no gateway side effect while held");

        // No automatic re-record on repeated confirmation/retry hooks.
        assertFalse(billing.tryConfirmEnteredAndRefundAbsent("run-stats-fail", RaidTier.TIER_1, List.of(P1)));
        billing.retryPendingRefundsNow();
        assertEquals(0, stats.snapshot(P1).runsStarted());

        RaidStatsStore restarted =
                new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertFalse(restarted.isDegraded());
        assertEquals(0, restarted.snapshot(P1).runsStarted(), "failed save never reached the file");
    }

    @Test
    void runServiceRevalidatesGateAtAsyncReturnTeleportAndBuildBoundaries(@TempDir Path tempDir)
            throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", true);
        yaml.set("raid.entry.cooldown-enabled", true);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin = TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());

        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getSpawnLocation" -> new Location(null, 8, 64, 8);
            case "getMinHeight" -> -64;
            case "getMaxHeight" -> 320;
            case "getPlayers", "getEntities", "getEntitiesByClass" -> List.of();
            default -> null;
        });
        AtomicBoolean p1InRaid = new AtomicBoolean(false);
        AtomicBoolean p2InRaid = new AtomicBoolean(false);
        AtomicBoolean teleportSucceeds = new AtomicBoolean(true);
        AtomicBoolean teleportThrows = new AtomicBoolean(false);
        PlayerInventory emptyInv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
            case "getStorageContents", "getArmorContents" -> new ItemStack[0];
            default -> null;
        });
        Player p1 = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "starterP1";
            case "isOnline" -> true;
            case "getWorld" -> p1InRaid.get() ? raidWorld : overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "teleport" -> {
                if (teleportThrows.get()) throw new RuntimeException("injected teleport failure");
                if (teleportSucceeds.get()) { p1InRaid.set(true); yield true; }
                yield false;
            }
            case "getInventory" -> emptyInv;
            case "getFoodLevel" -> 20;
            case "getSaturation" -> 5.0f;
            case "hasPermission" -> true;
            default -> null;
        });
        Player p2 = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P2;
            case "getName" -> "joinerP2";
            case "isOnline" -> true;
            case "getWorld" -> p2InRaid.get() ? raidWorld : overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "teleport" -> {
                if (teleportThrows.get()) throw new RuntimeException("injected teleport failure");
                if (teleportSucceeds.get()) { p2InRaid.set(true); yield true; }
                yield false;
            }
            case "getInventory" -> emptyInv;
            case "getFoodLevel" -> 20;
            case "getSaturation" -> 5.0f;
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

        RaidWorldService worldService = new RaidWorldService(plugin, cfg, new RaidLiftService("fugu_raid", 1000L));
        Path statsFile = tempDir.resolve("raid-stats-boundary.yml");
        RaidStatsStore stats =
                new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.probeMinorPerCoin = 100L;
        long initial = 20_000L * 100L;
        gateway.balancesMinor.put(P1, initial);
        gateway.balancesMinor.put(P2, initial);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                new RaidEntryBillingService(cfg, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), gateway, clock::get);
        RaidRunService runService = new RaidRunService(
                plugin, cfg, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending-boundary.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        Field sf = RaidRunService.class.getDeclaredField("session");
        sf.setAccessible(true);
        RaidRunSession session = (RaidRunSession) sf.get(runService);
        UUID partyId = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

        try {
            // A) Async join return after the stats ledger degraded mid-charge: no teleport,
            // no success, exactly one WAL refund of the committed charge.
            assertTrue(session.beginStarting("run-boundary-a", 42L, 1L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(List.of(P1, P2), partyId, false);
            gateway.heldChargeFutures.put(P2, new CompletableFuture<>());
            AtomicBoolean confirmedA = new AtomicBoolean(true);
            runService.joinRun(p2, confirmedA::set);
            assertEquals(1, gateway.chargePostCount);
            Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
            stats.load();
            assertTrue(stats.isDegraded());
            gateway.completeHeldChargeCommit(P2);
            assertFalse(confirmedA.get(), "degraded async return must not confirm join");
            assertFalse(p2InRaid.get(), "degraded gate must block the teleport");
            assertFalse(runService.isActiveParticipant(P2));
            assertEquals(initial, (long) gateway.balancesMinor.get(P2), "committed charge refunded once");
            assertEquals(1, gateway.refundPostCount);
            assertEquals(0, stats.snapshot(P2).runsStarted());
            session.tryBeginFinishing();
            session.finishToIdle();

            // Restore a valid stats ledger for the remaining phases.
            Files.writeString(statsFile, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
            stats.load();
            assertFalse(stats.isDegraded());

            // B) Definite teleport failure: ENTERING rolls back and the WAL refund applies
            // exactly once; no participant, no stats, no confirmation.
            assertTrue(session.beginStarting("run-boundary-b", 42L, 2L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(List.of(P1, P2), partyId, false);
            teleportSucceeds.set(false);
            int chargesB = gateway.chargePostCount;
            int refundsB = gateway.refundPostCount;
            AtomicBoolean confirmedB = new AtomicBoolean(true);
            runService.joinRun(p2, confirmedB::set);
            assertFalse(confirmedB.get());
            assertFalse(p2InRaid.get());
            assertFalse(runService.isActiveParticipant(P2));
            assertEquals(chargesB + 1, gateway.chargePostCount);
            assertEquals(refundsB + 1, gateway.refundPostCount, "teleport failure refunds exactly once");
            assertEquals(initial, (long) gateway.balancesMinor.get(P2));
            assertEquals(
                    RaidEntryBillingService.AttemptState.REFUNDED,
                    billing.attemptState("run-boundary-b", P2).orElseThrow());
            assertEquals(0, stats.snapshot(P2).runsStarted());
            teleportSucceeds.set(true);
            session.tryBeginFinishing();
            session.finishToIdle();

            // C) Teleport success: ENTERING -> ENTERED + stats confirmed before success.
            assertTrue(session.beginStarting("run-boundary-c", 42L, 3L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(List.of(P1, P2), partyId, false);
            int refundsC = gateway.refundPostCount;
            AtomicBoolean confirmedC = new AtomicBoolean(false);
            runService.joinRun(p2, confirmedC::set);
            assertTrue(confirmedC.get(), "only confirmed entry may report success");
            assertTrue(p2InRaid.get());
            assertTrue(runService.isActiveParticipant(P2));
            assertEquals(refundsC, gateway.refundPostCount);
            assertEquals(initial - 100_000L, (long) gateway.balancesMinor.get(P2));
            assertEquals(
                    RaidEntryBillingService.AttemptState.ENTERED,
                    billing.attemptState("run-boundary-c", P2).orElseThrow());
            assertEquals(1, stats.snapshot(P2).runsStarted());
            assertTrue(stats.cooldownRemainingSeconds(P2, RaidTier.TIER_1, clock.get()) >= 599);
            session.tryBeginFinishing();
            session.finishToIdle();
            p2InRaid.set(false);

            // D) Async start return after a stats reload (generation change, still valid):
            // no build/success, committed charge refunded once, session back to IDLE.
            gateway.heldChargeFutures.put(P1, new CompletableFuture<>());
            AtomicBoolean confirmedD = new AtomicBoolean(true);
            runService.startRun(p1, null, RaidTier.TIER_1, confirmedD::set);
            assertEquals(RaidRunState.STARTING, runService.state());
            stats.load();
            assertFalse(stats.isDegraded());
            int refundsD = gateway.refundPostCount;
            gateway.completeHeldChargeCommit(P1);
            assertFalse(confirmedD.get(), "generation change on async return must not confirm start");
            assertEquals(RaidRunState.IDLE, runService.state());
            assertEquals(initial, (long) gateway.balancesMinor.get(P1));
            assertEquals(refundsD + 1, gateway.refundPostCount);

            // E) Build-complete boundary: stats degrade after charging, before
            // onRunBuildReady teleports starters. No teleport; absent refund exactly once.
            assertTrue(
                    billing.preflightAndChargeAsync("run-boundary-e", RaidTier.TIER_1, List.of(P1)).join().ok());
            assertEquals(initial - 100_000L, (long) gateway.balancesMinor.get(P1));
            assertTrue(session.beginStarting("run-boundary-e", 42L, 7L, RaidTier.TIER_1));
            assertTrue(session.enqueuePendingStarter(P1));
            Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
            stats.load();
            assertTrue(stats.isDegraded());
            int refundsE = gateway.refundPostCount;
            boolean started = runService.onRunBuildReady(7L, raidWorld, 42L, null);
            assertTrue(started, "build-ready with no entered starters settles to idle");
            assertFalse(p1InRaid.get(), "build-ready gate must block the starter teleport");
            assertEquals(RaidRunState.IDLE, runService.state());
            assertEquals(initial, (long) gateway.balancesMinor.get(P1));
            assertEquals(refundsE + 1, gateway.refundPostCount, "absent committed starter refunded once");
            assertEquals(0, stats.snapshot(P1).runsStarted());

            // F) B-271 §8.4 (revised): free join (charging disabled) journals a durable
            // ENTERING intent per participant, teleports, then confirms stats -> ENTERED
            // before success — with zero gateway charge/refund side effects.
            Files.writeString(statsFile, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
            stats.load();
            assertFalse(stats.isDegraded());
            RaidEntryBillingService freeBilling =
                    new RaidEntryBillingService(
                            configWithBilling(false, true),
                            stats,
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                            gateway,
                            clock::get);
            runService.bindEntryBillingService(freeBilling);
            assertTrue(session.beginStarting("run-boundary-f", 42L, 11L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(List.of(P1, P2), partyId, false);
            int chargesF = gateway.chargePostCount;
            int refundsF = gateway.refundPostCount;
            long balanceP2BeforeF = gateway.balancesMinor.get(P2);
            AtomicBoolean confirmedF = new AtomicBoolean(false);
            runService.joinRun(p2, confirmedF::set);
            assertTrue(confirmedF.get(), "confirmed free entry may report success");
            assertTrue(p2InRaid.get());
            assertTrue(runService.isActiveParticipant(P2));
            assertEquals(
                    RaidEntryBillingService.AttemptState.ENTERED,
                    freeBilling.attemptState("run-boundary-f", P2).orElseThrow());
            assertTrue(freeBilling.isEntryStatsRecorded("run-boundary-f", P2));
            assertEquals(1, stats.snapshot(P2).runsStarted());
            assertTrue(stats.cooldownRemainingSeconds(P2, RaidTier.TIER_1, clock.get()) >= 599);
            assertEquals(chargesF, gateway.chargePostCount, "free entry must never charge");
            assertEquals(refundsF, gateway.refundPostCount, "free entry must never refund");
            assertEquals(balanceP2BeforeF, (long) gateway.balancesMinor.get(P2), "free entry must never charge");
            session.tryBeginFinishing();
            session.finishToIdle();
            p2InRaid.set(false);

            // G) Free join definite teleport failure: ENTERING resolves to
            // cancelled-no-charge, no stats, no gateway side effects, no success.
            Files.writeString(statsFile, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
            stats.load();
            assertFalse(stats.isDegraded());
            assertTrue(session.beginStarting("run-boundary-g", 42L, 12L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(List.of(P1, P2), partyId, false);
            teleportSucceeds.set(false);
            AtomicBoolean confirmedG = new AtomicBoolean(true);
            runService.joinRun(p2, confirmedG::set);
            assertFalse(confirmedG.get());
            assertFalse(p2InRaid.get());
            assertFalse(runService.isActiveParticipant(P2));
            assertEquals(
                    RaidEntryBillingService.AttemptState.CANCELLED_NO_CHARGE,
                    freeBilling.attemptState("run-boundary-g", P2).orElseThrow());
            assertEquals(0, stats.snapshot(P2).runsStarted(), "failed free teleport records no stats");
            assertEquals(chargesF, gateway.chargePostCount);
            assertEquals(refundsF, gateway.refundPostCount);
            teleportSucceeds.set(true);
            session.tryBeginFinishing();
            session.finishToIdle();

            // H) P2-3: build failure with a free ENTERING starter intent — teleport was
            // never attempted, so the intent resolves CANCELLED_NO_CHARGE instead of
            // lingering in pendingUnknownChargeCount; no stats, no gateway side effects.
            assertTrue(session.beginStarting("run-boundary-h", 42L, 13L, RaidTier.TIER_1));
            assertTrue(session.enqueuePendingStarter(P1));
            assertTrue(freeBilling.beginFreeEntry("run-boundary-h", RaidTier.TIER_1, P1));
            assertEquals(1, freeBilling.pendingUnknownChargeCount());
            int chargesH = gateway.chargePostCount;
            int refundsH = gateway.refundPostCount;
            runService.onRunBuildFailed(13L, new RuntimeException("test build failure"));
            assertEquals(
                    RaidEntryBillingService.AttemptState.CANCELLED_NO_CHARGE,
                    freeBilling.attemptState("run-boundary-h", P1).orElseThrow());
            assertEquals(0, freeBilling.pendingUnknownChargeCount(), "free intent must not linger after build failure");
            assertEquals(0, stats.snapshot(P1).runsStarted());
            assertEquals(chargesH, gateway.chargePostCount);
            assertEquals(refundsH, gateway.refundPostCount);
            assertEquals(RaidRunState.IDLE, runService.state());

            // I) P2-3 + P3-6: build-ready with a degraded stats ledger (gate closed, and
            // no acceptance-generation record) and a free ENTERING starter — teleport was
            // never attempted, so the intent resolves CANCELLED_NO_CHARGE.
            Files.writeString(statsFile, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
            stats.load();
            assertFalse(stats.isDegraded());
            assertTrue(session.beginStarting("run-boundary-i", 42L, 14L, RaidTier.TIER_1));
            assertTrue(session.enqueuePendingStarter(P1));
            assertTrue(freeBilling.beginFreeEntry("run-boundary-i", RaidTier.TIER_1, P1));
            assertEquals(1, freeBilling.pendingUnknownChargeCount());
            Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
            stats.load();
            assertTrue(stats.isDegraded());
            int chargesI = gateway.chargePostCount;
            int refundsI = gateway.refundPostCount;
            boolean startedI = runService.onRunBuildReady(14L, raidWorld, 42L, null);
            assertTrue(startedI, "build-ready with no entered starters settles to idle");
            assertFalse(p1InRaid.get(), "closed gate must block the free starter teleport");
            assertEquals(
                    RaidEntryBillingService.AttemptState.CANCELLED_NO_CHARGE,
                    freeBilling.attemptState("run-boundary-i", P1).orElseThrow());
            assertEquals(0, freeBilling.pendingUnknownChargeCount(), "free intent must not linger after gate closure");
            assertEquals(0, stats.snapshot(P1).runsStarted());
            assertEquals(chargesI, gateway.chargePostCount);
            assertEquals(refundsI, gateway.refundPostCount);
            assertEquals(RaidRunState.IDLE, runService.state());

            // J) P2-2: the teleport call itself throws (RunService-level injection). Unlike
            // a definite false return (phase B), an exception is OUTCOME_UNKNOWN: the
            // ENTERING+PROCESSING attempt stays held — no success, no stats, no refund,
            // no re-teleport — for reconciliation.
            Files.writeString(statsFile, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
            stats.load();
            assertFalse(stats.isDegraded());
            runService.bindEntryBillingService(billing);
            assertTrue(session.beginStarting("run-boundary-j", 42L, 15L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(P1));
            runService.recordRunPartyForJoinValidation(List.of(P1, P2), partyId, false);
            teleportThrows.set(true);
            int chargesJ = gateway.chargePostCount;
            int refundsJ = gateway.refundPostCount;
            int runsP2Before = stats.snapshot(P2).runsStarted();
            AtomicBoolean confirmedJ = new AtomicBoolean(true);
            runService.joinRun(p2, confirmedJ::set);
            assertFalse(confirmedJ.get(), "teleport exception must not confirm join");
            assertFalse(p2InRaid.get(), "teleport exception must not mark the player in-raid");
            assertFalse(runService.isActiveParticipant(P2));
            assertEquals(chargesJ + 1, gateway.chargePostCount);
            assertEquals(refundsJ, gateway.refundPostCount,
                    "teleport exception is OUTCOME_UNKNOWN: held, never blind-refunded");
            assertEquals(
                    RaidEntryBillingService.AttemptState.ENTERING,
                    billing.attemptState("run-boundary-j", P2).orElseThrow(),
                    "teleport exception keeps the attempt ENTERING held (not aborted/refunded)");
            assertTrue(billing.isTeleportDispatchRecorded("run-boundary-j", P2),
                    "durable PROCESSING marker remains: the teleport may have happened");
            assertFalse(billing.isEntryParentConfirmed("run-boundary-j", P2));
            assertTrue(billing.hasUnresolvedAttempt("run-boundary-j", P2));
            assertEquals(runsP2Before, stats.snapshot(P2).runsStarted(),
                    "teleport exception records no entered stats");
            teleportThrows.set(false);
            session.tryBeginFinishing();
            session.finishToIdle();
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // B-271 §8.4 (revised): free-entry intent, per-participant partial confirmation, and
    // the REFUND_PENDING not-sent vs dispatched-unresolved distinction.
    // ---------------------------------------------------------------------------------------------

    @Test
    void freeEntryIntentIsDurableEnteringExcludedFromStatsUntilConfirmed(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(false, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        // Free intent: durable ENTERING before any teleport, non-aggregating (no stats/CD),
        // and no gateway side effects at all.
        assertTrue(billing.beginFreeEntry("run-free", RaidTier.TIER_1, P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-free", P1).orElseThrow());
        assertTrue(billing.beginFreeEntry("run-free", RaidTier.TIER_1, P1), "intent re-register is idempotent");
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertEquals(0L, stats.cooldownRemainingSeconds(P1, RaidTier.TIER_1, clock.get()));
        assertEquals(0, gateway.chargePostCount);
        assertEquals(0, gateway.refundPostCount);
        // Absent (never confirmed entered): held, still no stats and no refund obligation.
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-free", RaidTier.TIER_1, List.of()));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-free", P1).orElseThrow());
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertEquals(0, gateway.refundPostCount);
        billing.shutdown();

        // Restart: the free ENTERING intent survives as held; only post-teleport
        // confirmation advances it (stats first, then ENTERED), exactly once.
        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                restarted.attemptState("run-free", P1).orElseThrow());
        assertTrue(restarted.tryConfirmEnteredAndRefundAbsent("run-free", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                restarted.attemptState("run-free", P1).orElseThrow());
        assertTrue(restarted.isEntryStatsRecorded("run-free", P1));
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertTrue(stats.cooldownRemainingSeconds(P1, RaidTier.TIER_1, clock.get()) >= 599);
        assertTrue(restarted.tryConfirmEnteredAndRefundAbsent("run-free", RaidTier.TIER_1, List.of(P1)));
        assertEquals(1, stats.snapshot(P1).runsStarted(), "re-confirmation must not re-record stats");
        assertEquals(0, gateway.chargePostCount);
        assertEquals(0, gateway.refundPostCount);
        restarted.shutdown();
    }

    @Test
    void freeEntryDefiniteTeleportFailureResolvesWithoutRefundAndAllowsRetry(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(false, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                billingWithJournal(
                        cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"));

        assertTrue(billing.beginFreeEntry("run-free-fail", RaidTier.TIER_1, P1));
        assertTrue(billing.abortEntering("run-free-fail", P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.CANCELLED_NO_CHARGE,
                billing.attemptState("run-free-fail", P1).orElseThrow());
        billing.refundDirect("run-free-fail", P1, RaidTier.TIER_1, "test_must_not_refund_free");
        billing.refundRun("run-free-fail", "test_must_not_refund_free");
        assertEquals(0, gateway.refundPostCount, "free entry never creates a refund obligation");
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertFalse(billing.hasUnresolvedAttempt("run-free-fail", P1));

        // A fresh attempt id may be issued for a retry of the same run+player.
        assertTrue(billing.beginFreeEntry("run-free-fail", RaidTier.TIER_1, P1));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-free-fail", P1).orElseThrow());
        assertEquals(0, gateway.refundPostCount);
        billing.shutdown();
    }

    @Test
    void confirmEnteredPartialParticipantOutcomesAreHeldIndividually(@TempDir Path tempDir) {
        // Multi-participant matrix (§8.4 revised, 442df3e2): P1 entered+confirmed, P2
        // ENTERING held, P3 COMMITTED absent but UNPROVEN held (absence/partial success
        // never proves P3's non-entry), P4 UNKNOWN absent held — in one confirmation.
        // P3 is compensated only after its own durable non-entry proof is recorded.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        gateway.balancesMinor.put(P3, 500_000L);
        gateway.balancesMinor.put(P4, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        assertTrue(billing.chargeSingleForActiveJoinAsync("run-partial", RaidTier.TIER_1, P1).join().ok());
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-partial", RaidTier.TIER_1, P2).join().ok());
        assertTrue(billing.chargeSingleForActiveJoinAsync("run-partial", RaidTier.TIER_1, P3).join().ok());
        gateway.unknownOutcomeForPlayer = P4;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-partial", RaidTier.TIER_1, P4).join().ok());
        assertEquals(
                RaidEntryBillingService.AttemptState.UNKNOWN,
                billing.attemptState("run-partial", P4).orElseThrow());

        assertTrue(billing.beginEntering("run-partial", P1));
        assertTrue(billing.beginEntering("run-partial", P2));

        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-partial", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                billing.attemptState("run-partial", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-partial", P2).orElseThrow(),
                "absent ENTERING stays held, never blind-refunded");
        assertEquals(0, stats.snapshot(P2).runsStarted());
        // §8.4 (442df3e2): P3 has no authoritative non-entry proof (no definite-failure
        // rollback, no never-teleported record, no pre-entry cancel intent) — P1's success
        // and P3's absence must not determine P3, so P3 stays held COMMITTED, unrefunded.
        assertEquals(400_000L, gateway.balancesMinor.get(P3), "unproven absent COMMITTED is held, never auto-refunded");
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                billing.attemptState("run-partial", P3).orElseThrow());
        assertFalse(billing.isNonEntryProven("run-partial", P3));
        assertEquals(
                RaidEntryBillingService.AttemptState.UNKNOWN,
                billing.attemptState("run-partial", P4).orElseThrow(),
                "absent UNKNOWN stays held for reconciliation");
        assertTrue(billing.isCancellationRequested("run-partial", P4));
        assertEquals(0, gateway.refundPostCount, "no participant is compensated on list absence alone");
        assertTrue(gateway.refundKeys.isEmpty());
        assertEquals(0, billing.pendingRefundCount());

        // Once P3's own durable non-entry proof exists, re-confirmation compensates only
        // P3 (separate refund op, exactly once); P1 stays ENTERED, P2/P4 stay held.
        assertTrue(billing.recordAuthoritativeNonEntry("run-partial", P3));
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-partial", RaidTier.TIER_1, List.of(P1)));
        assertEquals(500_000L, gateway.balancesMinor.get(P3), "proven non-entry compensated exactly once");
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUNDED,
                billing.attemptState("run-partial", P3).orElseThrow());
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                billing.attemptState("run-partial", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted(), "entered stats are never re-recorded");
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-partial", P2).orElseThrow());
        assertEquals(
                RaidEntryBillingService.AttemptState.UNKNOWN,
                billing.attemptState("run-partial", P4).orElseThrow());
        assertEquals(1, gateway.refundPostCount, "only the proven COMMITTED participant is compensated");
        assertEquals(1, gateway.refundKeys.size());
        assertEquals(0, billing.pendingRefundCount());
    }

    @Test
    void refundPendingDistinguishesNotSentFromDispatchedUnresolved(@TempDir Path tempDir) {
        // §8.4 (revised): REFUND_PENDING must distinguish a confirmed-never-dispatched
        // obligation from one dispatched with an unresolved outcome. The latter stays
        // held (never reported refunded, never reissued under a new key); only an
        // identical-key replay (explicit retry) may reconcile it.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);

        // Definitive explicit rejection -> confirmed not-sent, retryable under same key.
        assertTrue(billing.preflightAndChargeAsync("run-dispatch-1", RaidTier.TIER_1, List.of(P1)).join().ok());
        gateway.refundFailureOutcomes.add(RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED);
        billing.refundRun("run-dispatch-1", "test_abort");
        assertEquals(1, billing.pendingRefundCount());
        assertEquals(
                RaidEntryBillingService.RefundDispatchState.NOT_SENT_CONFIRMED,
                billing.refundDispatchState("run-dispatch-1", P1).orElseThrow());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        billing.retryPendingRefundsNow();
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundKeys.size());

        // Credit-then-lost-response -> dispatched-unresolved held; no completion reported,
        // due-only retry does not re-dispatch before backoff, explicit same-key replay
        // reconciles without a second credit or a new key.
        assertTrue(billing.preflightAndChargeAsync("run-dispatch-2", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(400_000L, gateway.balancesMinor.get(P1));
        gateway.refundCreditThenUnknownOnce = true;
        billing.refundRun("run-dispatch-2", "test_abort");
        assertEquals(1, billing.pendingRefundCount());
        assertEquals(
                RaidEntryBillingService.RefundDispatchState.DISPATCHED_UNRESOLVED,
                billing.refundDispatchState("run-dispatch-2", P1).orElseThrow());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "Core credited despite lost response");
        assertFalse(
                billing.isCompletedRefundCached("raid:entry_refund:run-dispatch-2:" + P1 + "#a1"),
                "dispatched-unresolved must never be reported as refunded");
        int postsBefore = gateway.refundPostCount;
        billing.retryPendingRefunds();
        assertEquals(postsBefore, gateway.refundPostCount, "due-only retry must not re-dispatch before backoff");
        billing.retryPendingRefundsNow();
        assertEquals(0, billing.pendingRefundCount());
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "same-key replay must not double-credit");
        assertEquals(
                1,
                gateway.refundKeys.stream().filter(k -> k.contains("run-dispatch-2")).count(),
                "compensation is issued under exactly one fixed key");
        assertTrue(billing.isCompletedRefundCached("raid:entry_refund:run-dispatch-2:" + P1 + "#a1"));
    }

    @Test
    void nonEntryProofIsDurableAndSelectiveAcrossRestartAndLateEntryStillConfirmable(@TempDir Path tempDir) {
        // §8.4 (442df3e2): proof is per-attempt and durable (journal field 17). After a
        // restart, only the proven participant (P2) is compensated; the unproven absent
        // participant (P3) stays held and a late-arriving entry confirmation for P3 still
        // confirms normally — absence/partial results never pre-decided P3.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        gateway.balancesMinor.put(P3, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.preflightAndChargeAsync("run-proof", RaidTier.TIER_1, List.of(P1, P2, P3)).join().ok());
        assertTrue(billing.recordAuthoritativeNonEntry("run-proof", P2), "only P2 carries a definite never-teleported record");
        assertTrue(billing.isNonEntryProven("run-proof", P2));
        assertFalse(billing.isNonEntryProven("run-proof", P3));
        assertFalse(billing.isNonEntryProven("run-proof", P1), "no proof without the explicit record call");
        billing.shutdown();

        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertTrue(restarted.isNonEntryProven("run-proof", P2), "non-entry proof must survive restart (field 17)");
        assertFalse(restarted.isNonEntryProven("run-proof", P3), "unproven stays unproven across restart");

        assertTrue(restarted.tryConfirmEnteredAndRefundAbsent("run-proof", RaidTier.TIER_1, List.of(P1)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                restarted.attemptState("run-proof", P1).orElseThrow());
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(500_000L, gateway.balancesMinor.get(P2), "only the proven participant is compensated");
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUNDED,
                restarted.attemptState("run-proof", P2).orElseThrow());
        assertEquals(400_000L, gateway.balancesMinor.get(P3), "unproven absent participant stays charged and held");
        assertEquals(
                RaidEntryBillingService.AttemptState.COMMITTED,
                restarted.attemptState("run-proof", P3).orElseThrow());
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).contains(P2.toString()));

        // Late result for P3 (teleport actually happened after the partial confirmation):
        // it confirms per participant instead of having been refunded sight-unseen.
        assertTrue(restarted.beginEntering("run-proof", P3));
        assertTrue(restarted.tryConfirmEnteredAndRefundAbsent("run-proof", RaidTier.TIER_1, List.of(P3)));
        assertEquals(
                RaidEntryBillingService.AttemptState.ENTERED,
                restarted.attemptState("run-proof", P3).orElseThrow());
        assertEquals(1, stats.snapshot(P3).runsStarted());
        assertEquals(400_000L, gateway.balancesMinor.get(P3), "late-confirmed entry is never also refunded");
        assertEquals(1, gateway.refundKeys.size(), "no second compensation after late entry confirmation");
        restarted.shutdown();
    }

    @Test
    void provenNonEntryCompensationIsSeparateDurableOpAndRefundedOnlyAfterConfirm(@TempDir Path tempDir) {
        // §8.4 (442df3e2) / §8.1: refund is a separate compensation op (fixed refund key,
        // durable REFUND_PENDING before dispatch). While its outcome is dispatched-
        // unresolved the attempt is NOT refunded (no completed signal); only the durable
        // REFUNDED state after a same-key CONFIRMED counts as refunded.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.preflightAndChargeAsync("run-comp", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.recordAuthoritativeNonEntry("run-comp", P1));
        gateway.refundCreditThenUnknownOnce = true; // dispatched, outcome lost
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-comp", RaidTier.TIER_1, List.of()));

        String refundKey = "raid:entry_refund:run-comp:" + P1 + "#a1";
        assertEquals(1, billing.pendingRefundCount(), "separate compensation op stays pending until CONFIRMED");
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUND_PENDING,
                billing.attemptState("run-comp", P1).orElseThrow(),
                "dispatched-unresolved must never read as refunded before CONFIRMED");
        assertEquals(
                RaidEntryBillingService.RefundDispatchState.DISPATCHED_UNRESOLVED,
                billing.refundDispatchState("run-comp", P1).orElseThrow());
        assertFalse(billing.isCompletedRefundCached(refundKey), "no refunded completion before the compensation op confirms");
        assertTrue(
                gateway.chargeKeys.stream().anyMatch(k -> k.contains("raid:entry:run-comp:" + P1 + "#a1")));
        assertEquals(1, gateway.refundKeys.size());
        assertTrue(gateway.refundKeys.get(0).contains(refundKey), "compensation uses its own fixed refund key");
        billing.shutdown();

        // The durable REFUND_PENDING (PROCESSING) obligation survives restart still
        // unconfirmed; a same-key replay then reaches CONFIRMED exactly once.
        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertEquals(1, restarted.pendingRefundCount(), "durable compensation op must survive restart");
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUND_PENDING,
                restarted.attemptState("run-comp", P1).orElseThrow());
        assertFalse(restarted.isCompletedRefundCached(refundKey));
        restarted.retryPendingRefundsNow();
        assertEquals(0, restarted.pendingRefundCount());
        assertEquals(
                RaidEntryBillingService.AttemptState.REFUNDED,
                restarted.attemptState("run-comp", P1).orElseThrow(),
                "refunded only after the compensation op's CONFIRMED is durable");
        assertTrue(restarted.isCompletedRefundCached(refundKey));
        assertEquals(500_000L, gateway.balancesMinor.get(P1), "same-key replay never double-credits");
        assertEquals(1, gateway.refundKeys.size(), "exactly one compensation credit under the fixed key");
        restarted.shutdown();
    }

    // ---------------------------------------------------------------------------------------------
    // Dot revised §8.1/§8.4/§8.7 (e292afeb): ENTERING=intent -> PROCESSING dispatch marker ->
    // effect ENTERED (WAL) -> stats confirm -> parent confirm; separate paid/free cases for
    // no move / move+stats only / move+WAL only / both confirmed / stale old attempt, plus
    // the pre-publication gate. Parent op = the billing attempt (run+participant+seq).
    // ---------------------------------------------------------------------------------------------

    @Test
    void headVoidBillingSignaturesArePreservedByReflection() throws Exception {
        // Root cause: HEAD (eafb3052) declared these public void; boolean returns broke
        // compatibility. Void delegates are restored; try* are the internal result boundaries.
        assertEquals(void.class,
                RaidEntryBillingService.class.getMethod("confirmEnteredAndRefundAbsent", String.class, RaidTier.class, List.class).getReturnType());
        assertEquals(void.class,
                RaidEntryBillingService.class.getMethod("recordJoinedPlayerEntered", UUID.class, String.class, RaidTier.class).getReturnType());
        assertEquals(boolean.class,
                RaidEntryBillingService.class.getDeclaredMethod("tryConfirmEnteredAndRefundAbsent", String.class, RaidTier.class, List.class).getReturnType());
        assertEquals(boolean.class,
                RaidEntryBillingService.class.getDeclaredMethod("tryRecordJoinedPlayerEntered", UUID.class, String.class, RaidTier.class).getReturnType());
    }

    @Test
    void paidEnteringIntentAloneCannotHandOverOrConfirmParent(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.preflightAndChargeAsync("run-intent", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-intent", P1));
        // No move / no dispatch: intent alone authorizes nothing.
        assertFalse(billing.isTeleportDispatchRecorded("run-intent", P1));
        assertFalse(billing.tryHandoverTeleport(
                new RaidEntryBillingService.TeleportDispatch("run-intent", P1, 1), () -> true),
                "ENTERING intent without the PROCESSING marker must not hand over");
        assertFalse(billing.isEntryParentConfirmed("run-intent", P1));
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-intent", RaidTier.TIER_1, List.of()));
        assertEquals(0, gateway.refundPostCount, "absent ENTERING is never blind-refunded");
        assertEquals(0, stats.snapshot(P1).runsStarted());
        billing.shutdown();

        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertEquals(RaidEntryBillingService.AttemptState.ENTERING,
                restarted.attemptState("run-intent", P1).orElseThrow());
        assertFalse(restarted.isTeleportDispatchRecorded("run-intent", P1), "no dispatch marker across restart");
        assertFalse(restarted.isEntryParentConfirmed("run-intent", P1));
        restarted.shutdown();
    }

    @Test
    void paidDispatchPersistFailureBlocksHandoverThenAbortRefundsOnce(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        RaidEntryBillingService billing =
                billingWithJournalOps(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"), ops);

        assertTrue(billing.preflightAndChargeAsync("run-dispatch-fail", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-dispatch-fail", P1));
        ops.failAppend = true;
        assertTrue(billing.beginTeleportDispatch("run-dispatch-fail", P1).isEmpty(),
                "PROCESSING marker not durable -> no dispatch token, no teleport");
        assertFalse(billing.isTeleportDispatchRecorded("run-dispatch-fail", P1),
                "in-memory marker must roll back when its journal persist fails");
        assertEquals(RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-dispatch-fail", P1).orElseThrow());
        ops.failAppend = false;
        // B-271: no probe auto-recovery — explicit operator recovery first.
        assertTrue(billing.isJournalDegraded());
        assertTrue(billing.recoverJournalAfterOperatorRepair());
        // Definite never-attempted boundary: rollback records non-entry proof, existing WAL
        // compensation then refunds exactly once (B-230 path unchanged).
        assertTrue(billing.abortEntering("run-dispatch-fail", P1));
        assertTrue(billing.isNonEntryProven("run-dispatch-fail", P1));
        billing.refundDirect("run-dispatch-fail", P1, RaidTier.TIER_1, "test_dispatch_failed");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundPostCount);
        assertEquals(0, stats.snapshot(P1).runsStarted());
        billing.shutdown();
    }

    @Test
    void paidMovePlusStatsOnlyDoesNotConfirmParent(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                billingWithJournal(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"));

        assertTrue(billing.preflightAndChargeAsync("run-stats-only", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-stats-only", P1));
        var dispatch = billing.beginTeleportDispatch("run-stats-only", P1).orElseThrow();
        assertTrue(billing.tryHandoverTeleport(dispatch, () -> true));
        // Stats ledger confirmed directly (move+stats only, no WAL ENTERED yet): not success.
        assertTrue(stats.tryRecordEnteredBatch(
                Map.of(P1, "Alpha"), RaidTier.TIER_1, clock.get(), true));
        assertEquals(1, stats.snapshot(P1).runsStarted());
        assertEquals(RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-stats-only", P1).orElseThrow());
        assertFalse(billing.isEntryStatsRecorded("run-stats-only", P1), "WAL stats marker not yet journaled");
        assertFalse(billing.isEntryParentConfirmed("run-stats-only", P1),
                "stats alone never confirms the parent op");
        billing.shutdown();
    }

    @Test
    void paidMovePlusWalGateStatsFailureNeverEnters(@TempDir Path tempDir) throws IOException {
        RaidConfig cfg = configWithBilling(true, true);
        Path journal = tempDir.resolve("journal.tsv");
        FailingStatsFileOps statsOps = new FailingStatsFileOps();
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"),
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                statsOps);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.preflightAndChargeAsync("run-wal-gate", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-wal-gate", P1));
        var dispatch = billing.beginTeleportDispatch("run-wal-gate", P1).orElseThrow();
        assertTrue(billing.tryHandoverTeleport(dispatch, () -> true), "move handed over");
        // Move+WAL side only: stats save fails, so ENTERED is never journaled and the parent
        // op stays unconfirmed (stats are confirmed before the ENTERED transition).
        statsOps.failMove = true;
        assertFalse(billing.tryConfirmEnteredAndRefundAbsent("run-wal-gate", RaidTier.TIER_1, List.of(P1)));
        assertEquals(RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-wal-gate", P1).orElseThrow());
        assertFalse(billing.isEntryStatsRecorded("run-wal-gate", P1));
        assertFalse(billing.isEntryParentConfirmed("run-wal-gate", P1));
        assertEquals(0, stats.snapshot(P1).runsStarted());
        assertEquals(0, gateway.refundPostCount, "teleported participant is never blind-refunded");
        for (String line : Files.readAllLines(journal, StandardCharsets.UTF_8)) {
            assertFalse(line.contains("\tENTERED\t"), "WAL must not claim ENTERED without stats: " + line);
        }
        billing.shutdown();
    }

    @Test
    void paidBothLedgersPlusDispatchConfirmParentAcrossRestart(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.preflightAndChargeAsync("run-both", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-both", P1));
        var dispatch = billing.beginTeleportDispatch("run-both", P1).orElseThrow();
        assertTrue(billing.beginTeleportDispatch("run-both", P1).isEmpty(), "exactly one dispatch per attempt");
        assertTrue(billing.tryHandoverTeleport(dispatch, () -> true));
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-both", RaidTier.TIER_1, List.of(P1)));
        assertEquals(RaidEntryBillingService.AttemptState.ENTERED,
                billing.attemptState("run-both", P1).orElseThrow());
        assertTrue(billing.isTeleportDispatchRecorded("run-both", P1));
        assertTrue(billing.isEntryStatsRecorded("run-both", P1));
        assertTrue(billing.isEntryParentConfirmed("run-both", P1),
                "move + WAL ENTERED + stats + dispatch on the same attempt confirms the parent");
        assertEquals(1, stats.snapshot(P1).runsStarted());
        billing.shutdown();

        RaidEntryBillingService restarted = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertTrue(restarted.isTeleportDispatchRecorded("run-both", P1), "PROCESSING marker is durable");
        assertTrue(restarted.isEntryParentConfirmed("run-both", P1));
        restarted.shutdown();
    }

    @Test
    void paidHandoverGateClosedIsNeverAttemptedAndRefundsOnceAfterAbort(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                billingWithJournal(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"));

        assertTrue(billing.preflightAndChargeAsync("run-handover-gate", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-handover-gate", P1));
        var dispatch = billing.beginTeleportDispatch("run-handover-gate", P1).orElseThrow();
        // Stop/generation adjudication at the serial boundary refuses the handover.
        assertFalse(billing.tryHandoverTeleport(dispatch, () -> false));
        assertEquals(RaidEntryBillingService.AttemptState.ENTERING,
                billing.attemptState("run-handover-gate", P1).orElseThrow());
        assertFalse(billing.isEntryParentConfirmed("run-handover-gate", P1));
        // Never attempted: rollback + existing compensation refunds exactly once.
        assertTrue(billing.abortEntering("run-handover-gate", P1));
        assertFalse(billing.isTeleportDispatchRecorded("run-handover-gate", P1));
        billing.refundDirect("run-handover-gate", P1, RaidTier.TIER_1, "test_gate_closed");
        assertEquals(500_000L, gateway.balancesMinor.get(P1));
        assertEquals(1, gateway.refundPostCount);
        assertEquals(0, stats.snapshot(P1).runsStarted());
        billing.shutdown();
    }

    @Test
    void freeEntryDispatchLifecycleAndNoMoveAbort(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(false, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                billingWithJournal(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"));

        // Free + both confirmed: intent -> dispatch -> handover -> ENTERED+stats -> parent.
        assertTrue(billing.beginFreeEntry("run-free-parent", RaidTier.TIER_1, P1));
        var dispatch = billing.beginTeleportDispatch("run-free-parent", P1).orElseThrow();
        assertTrue(billing.tryHandoverTeleport(dispatch, () -> true));
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-free-parent", RaidTier.TIER_1, List.of(P1)));
        assertTrue(billing.isEntryParentConfirmed("run-free-parent", P1));
        assertEquals(1, stats.snapshot(P1).runsStarted());

        // Free + no move: intent only, never dispatched; abort resolves without charge/stats.
        assertTrue(billing.beginFreeEntry("run-free-nomove", RaidTier.TIER_1, P2));
        assertFalse(billing.isTeleportDispatchRecorded("run-free-nomove", P2));
        assertFalse(billing.isEntryParentConfirmed("run-free-nomove", P2));
        assertTrue(billing.abortEntering("run-free-nomove", P2));
        assertEquals(RaidEntryBillingService.AttemptState.CANCELLED_NO_CHARGE,
                billing.attemptState("run-free-nomove", P2).orElseThrow());
        assertEquals(0, stats.snapshot(P2).runsStarted());
        assertEquals(0, gateway.chargePostCount);
        assertEquals(0, gateway.refundPostCount);
        billing.shutdown();
    }

    @Test
    void oldAttemptDispatchTokenCannotHandOverNewAttempt(@TempDir Path tempDir) {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing =
                billingWithJournal(cfg, stats, gateway, clock, tempDir.resolve("journal.tsv"));

        // Attempt seq1: dispatched, handed over, definite teleport failure rolled back + refunded.
        assertTrue(billing.preflightAndChargeAsync("run-oldseq", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-oldseq", P1));
        var stale = billing.beginTeleportDispatch("run-oldseq", P1).orElseThrow();
        assertEquals(1, stale.attemptSeq());
        assertTrue(billing.tryHandoverTeleport(stale, () -> true));
        assertTrue(billing.abortEntering("run-oldseq", P1));
        billing.refundDirect("run-oldseq", P1, RaidTier.TIER_1, "test_oldseq_fail");
        assertEquals(RaidEntryBillingService.AttemptState.REFUNDED,
                billing.attemptState("run-oldseq", P1).orElseThrow());

        // Attempt seq2 (fresh id): the late seq1 token must not hand over or confirm it.
        assertTrue(billing.preflightAndChargeAsync("run-oldseq", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertTrue(billing.beginEntering("run-oldseq", P1));
        var current = billing.beginTeleportDispatch("run-oldseq", P1).orElseThrow();
        assertEquals(2, current.attemptSeq());
        assertFalse(billing.isTeleportDispatchCurrent(stale), "superseded attempt token is stale");
        assertFalse(billing.tryHandoverTeleport(stale, () -> true), "late old-attempt handover refused");
        assertTrue(billing.tryHandoverTeleport(current, () -> true));
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-oldseq", RaidTier.TIER_1, List.of(P1)));
        assertTrue(billing.isEntryParentConfirmed("run-oldseq", P1));
        assertEquals(1, stats.snapshot(P1).runsStarted(), "only the current attempt records stats");
        billing.shutdown();
    }

    @Test
    void enteredWithoutDispatchMarkerIsNotParentConfirmed(@TempDir Path tempDir) throws IOException {
        // Legacy ENTERED line (17 fields, statsRecorded=1, no field-18 dispatch marker):
        // ENTERED+stats alone is not parent confirmation and must not drive a success notice.
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        Path journal = tempDir.resolve("journal.tsv");
        java.util.function.Function<String, String> b64 = s -> java.util.Base64.getUrlEncoder()
                .withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
        String legacy = String.join("\t", "A", "run-legacy", P1.toString(), "1", "ENTERED", "0",
                b64.apply("TIER_1"), b64.apply("coins"), "100000", b64.apply("raid_entry_charge"),
                b64.apply(""), "0", "0", "0", "0", "1", "0");
        Files.writeString(journal, "FUBJ1\n" + legacy + "\n", StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertEquals(RaidEntryBillingService.AttemptState.ENTERED,
                billing.attemptState("run-legacy", P1).orElseThrow());
        assertTrue(billing.isEntryStatsRecorded("run-legacy", P1));
        assertFalse(billing.isTeleportDispatchRecorded("run-legacy", P1));
        assertFalse(billing.isEntryParentConfirmed("run-legacy", P1),
                "ENTERED alone (no PROCESSING marker) is never parent confirmation");
        assertTrue(billing.tryConfirmEnteredAndRefundAbsent("run-legacy", RaidTier.TIER_1, List.of(P1)),
                "legacy idempotent re-confirm still succeeds as an effect record");
        assertFalse(billing.isEntryParentConfirmed("run-legacy", P1));
        billing.shutdown();
    }

    @Test
    void publicationGateMissingJournalBesideLoadedStatsDegradesWithoutRecreation(@TempDir Path tempDir)
            throws IOException {
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile,
                "version: 1\nplayers:\n  " + P1 + ":\n    name: Alpha\n    runsStarted: 1\n",
                StandardCharsets.UTF_8);
        RaidStatsStore stats = new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertEquals(1, stats.lastLoadReport().acceptedCount());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        Path journal = tempDir.resolve("journal.tsv");
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);

        assertTrue(billing.isJournalDegraded(), "unproven journal loss beside loaded stats is degraded");
        assertFalse(billing.isPublicationReady());
        assertFalse(billing.canStartNewCharge());
        assertFalse(billing.preflightAndChargeAsync("run-pubgate", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(0, gateway.chargePostCount);
        assertFalse(Files.exists(journal), "empty journal recreation is prohibited while held");
        billing.shutdown();

        // Genuine first run (no stats rows, no journal): publication is ready and the journal
        // may be created durably on first use.
        RaidStatsStore freshStats = new RaidStatsStore(
                tempDir.resolve("fresh-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        freshStats.load();
        RaidEntryBillingService fresh =
                billingWithJournal(cfg, freshStats, gateway, clock, tempDir.resolve("fresh-journal.tsv"));
        assertTrue(fresh.isPublicationReady());
        fresh.shutdown();
    }

    @Test
    void publicationGateClosedWhileStatsDegraded(@TempDir Path tempDir) throws IOException {
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore stats = new RaidStatsStore(statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.isDegraded());
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RaidEntryBillingService billing = billingWith(cfg, stats, gateway, clock);
        assertFalse(billing.isPublicationReady(), "degraded stats ledger holds publication");
        billing.shutdown();
    }

    // ---------------------------------------------------------------------------------------------
    // B-271 runtime integrity: established-journal deletion / empty truncation / same-size
    // replacement must refuse every later append without recreating or overwriting the file,
    // and a restart must never silently treat the loss as a genuine first run.
    // ---------------------------------------------------------------------------------------------

    @Test
    void runtimeJournalDeletionTruncationAndSameSizeReplacementBlockAppends(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        RaidStatsStore stats = new RaidStatsStore(
                statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.tryRecordRunStarted(P1, "Alpha"), "stats row gives restart-side loss evidence");
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        gateway.balancesMinor.put(P2, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);

        // --- runtime deletion ---
        Path journal = tempDir.resolve("journal.tsv");
        RaidEntryBillingService billing = billingWithJournal(cfg, stats, gateway, clock, journal);
        assertTrue(billing.preflightAndChargeAsync("run-rt-del", RaidTier.TIER_1, List.of(P1)).join().ok());
        Files.delete(journal);
        int posts = gateway.chargePostCount;
        assertFalse(billing.chargeSingleForActiveJoinAsync("run-rt-del-2", RaidTier.TIER_1, P2).join().ok());
        assertEquals(posts, gateway.chargePostCount, "no charge may post against a deleted journal");
        assertEquals(500_000L, gateway.balancesMinor.get(P2));
        assertTrue(billing.isJournalDegraded());
        assertFalse(Files.exists(journal), "deleted journal must never be recreated by an append/probe");
        assertFalse(billing.recoverJournalAfterOperatorRepair(), "missing file cannot match the verified generation");
        billing.shutdown();
        assertFalse(Files.exists(journal), "shutdown compaction must not recreate a deleted journal");
        RaidStatsStore restartedStats = new RaidStatsStore(
                statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restartedStats.load();
        RaidEntryBillingService restarted = billingWithJournal(cfg, restartedStats, gateway, clock, journal);
        assertTrue(restarted.isJournalDegraded(), "restart beside loaded stats keeps the loss degraded");
        assertFalse(restarted.isPublicationReady());
        assertFalse(Files.exists(journal), "restart must not recreate an empty journal over lost history");
        restarted.shutdown();

        // --- runtime empty truncation ---
        Path journal2 = tempDir.resolve("journal2.tsv");
        RaidEntryBillingService billing2 = billingWithJournal(cfg, stats, gateway, clock, journal2);
        assertTrue(billing2.preflightAndChargeAsync("run-rt-trunc", RaidTier.TIER_1, List.of(P1)).join().ok());
        Files.write(journal2, new byte[0]);
        int posts2 = gateway.chargePostCount;
        assertFalse(billing2.chargeSingleForActiveJoinAsync("run-rt-trunc-2", RaidTier.TIER_1, P2).join().ok());
        assertEquals(posts2, gateway.chargePostCount);
        assertTrue(billing2.isJournalDegraded());
        assertEquals(0L, Files.size(journal2), "truncated journal must stay empty (no header recreation)");
        assertFalse(billing2.recoverJournalAfterOperatorRepair());
        billing2.shutdown();
        assertEquals(0L, Files.size(journal2));
        RaidEntryBillingService restarted2 = billingWithJournal(cfg, restartedStats, gateway, clock, journal2);
        assertTrue(restarted2.isJournalDegraded(), "empty journal beside loaded stats is unproven loss");
        assertEquals(0L, Files.size(journal2));
        restarted2.shutdown();

        // --- runtime same-size replacement ---
        Path journal3 = tempDir.resolve("journal3.tsv");
        RaidEntryBillingService billing3 = billingWithJournal(cfg, stats, gateway, clock, journal3);
        assertTrue(billing3.preflightAndChargeAsync("run-rt-replace", RaidTier.TIER_1, List.of(P1)).join().ok());
        String original = Files.readString(journal3, StandardCharsets.UTF_8);
        String replaced = original.replace("COMMITTED", "COMMITTEX");
        assertEquals(original.length(), replaced.length());
        assertFalse(original.equals(replaced));
        Files.writeString(journal3, replaced, StandardCharsets.UTF_8);
        int posts3 = gateway.chargePostCount;
        assertFalse(billing3.chargeSingleForActiveJoinAsync("run-rt-replace-2", RaidTier.TIER_1, P2).join().ok());
        assertEquals(posts3, gateway.chargePostCount, "same-size replacement must refuse appends (SHA-256)");
        assertTrue(billing3.isJournalDegraded());
        assertEquals(replaced, Files.readString(journal3, StandardCharsets.UTF_8),
                "the replaced file must be left exactly as found (no append/compaction)");
        assertFalse(billing3.recoverJournalAfterOperatorRepair());
        billing3.shutdown();
        assertEquals(replaced, Files.readString(journal3, StandardCharsets.UTF_8));
        // Restart sees a malformed generation: degraded + preserved, never resumed silently.
        RaidEntryBillingService restarted3 = billingWithJournal(cfg, restartedStats, gateway, clock, journal3);
        assertTrue(restarted3.isJournalDegraded(), "replaced malformed generation stays degraded after restart");
        assertEquals(replaced, Files.readString(journal3, StandardCharsets.UTF_8));
        restarted3.shutdown();
    }

    @Test
    void malformedBackupVerificationFailureStaysDegraded(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        Path journal = tempDir.resolve("journal.tsv");
        Files.writeString(journal,
                "FUBJ1\n" + journalAttemptLine("run-badbackup", P1, 1, "COMMITTED", false, 100_000L)
                        + "\nGARBAGE NOT A RECORD\n",
                StandardCharsets.UTF_8);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);
        FailingJournalFileOps ops = new FailingJournalFileOps();
        ops.tamperCopy = true; // backup bytes diverge -> NOT a successful preservation

        RaidEntryBillingService billing = billingWithJournalOps(cfg, stats, gateway, clock, journal, ops);
        assertTrue(billing.isJournalDegraded(), "unverified backup must never count as preserved/resumed");
        assertFalse(billing.isPublicationReady());
        assertFalse(billing.canStartNewCharge());
        assertFalse(billing.recoverJournalAfterOperatorRepair());
        assertFalse(billing.preflightAndChargeAsync("run-badbackup-new", RaidTier.TIER_1, List.of(P1)).join().ok());
        assertEquals(0, gateway.chargePostCount);
        billing.shutdown();
    }

    @Test
    void startupMissingJournalWithTracesOrDegradedStatsStaysDegraded(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        StubBillingGateway gateway = new StubBillingGateway();
        gateway.balancesMinor.put(P1, 500_000L);
        AtomicLong clock = new AtomicLong(1_000_000L);

        // Degraded stats ledger + missing journal: unproven loss, no recreation.
        Path degradedDir = Files.createDirectories(tempDir.resolve("degraded-stats"));
        Path degradedStatsFile = degradedDir.resolve("raid-stats.yml");
        Files.writeString(degradedStatsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore degradedStats = new RaidStatsStore(
                degradedStatsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        degradedStats.load();
        assertTrue(degradedStats.isDegraded());
        Path degradedJournal = degradedDir.resolve("journal.tsv");
        RaidEntryBillingService degradedBilling =
                billingWithJournal(cfg, degradedStats, gateway, clock, degradedJournal);
        assertTrue(degradedBilling.isJournalDegraded());
        assertFalse(degradedBilling.isPublicationReady());
        assertFalse(Files.exists(degradedJournal));
        degradedBilling.shutdown();
        assertFalse(Files.exists(degradedJournal));

        // Healthy empty stats + .corrupt-* sibling trace: a generation existed before.
        Path corruptDir = Files.createDirectories(tempDir.resolve("corrupt-trace"));
        RaidStatsStore corruptStats = new RaidStatsStore(
                corruptDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        corruptStats.load();
        assertFalse(corruptStats.isDegraded());
        Path corruptJournal = corruptDir.resolve("journal.tsv");
        Files.writeString(corruptDir.resolve("journal.tsv.corrupt-123"), "stale", StandardCharsets.UTF_8);
        RaidEntryBillingService corruptBilling =
                billingWithJournal(cfg, corruptStats, gateway, clock, corruptJournal);
        assertTrue(corruptBilling.isJournalDegraded(), ".corrupt-* trace proves a prior journal generation");
        assertFalse(corruptBilling.isPublicationReady());
        assertFalse(Files.exists(corruptJournal));
        corruptBilling.shutdown();

        // Healthy empty stats + .tmp sibling trace (interrupted compaction evidence).
        Path tmpDir = Files.createDirectories(tempDir.resolve("tmp-trace"));
        RaidStatsStore tmpStats = new RaidStatsStore(
                tmpDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        tmpStats.load();
        Path tmpJournal = tmpDir.resolve("journal.tsv");
        Files.writeString(tmpDir.resolve("journal.tsv.tmp"), "partial", StandardCharsets.UTF_8);
        RaidEntryBillingService tmpBilling = billingWithJournal(cfg, tmpStats, gateway, clock, tmpJournal);
        assertTrue(tmpBilling.isJournalDegraded(), ".tmp trace proves a prior journal generation");
        assertFalse(tmpBilling.isPublicationReady());
        assertFalse(Files.exists(tmpJournal));
        tmpBilling.shutdown();
        assertEquals(0, gateway.chargePostCount, "no charge side effects in any held startup case");
    }

    @Test
    void coreBridgeSynchronousFailuresAreOutcomeUnknown(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        var logger = RaidLootTagVanillaTest.PaperRuntime.silentLogger();
        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), logger);
        AtomicLong clock = new AtomicLong(1_000_000L);
        AtomicBoolean registered = new AtomicBoolean(true);

        dev.fugu.contracts.control.ControlContext context =
                new dev.fugu.contracts.control.ControlContext(
                        new dev.fugu.contracts.ids.DeploymentId("test-deployment"), 1L);
        dev.fugu.api.control.ControlPlaneService ctl = BukkitServerTestSupport.proxy(
                dev.fugu.api.control.ControlPlaneService.class,
                (m, a) -> "status".equals(m.getName())
                        ? new dev.fugu.api.control.ControlPlaneService.StatusResult(
                                dev.fugu.contracts.error.FuguErrorCode.OK,
                                dev.fugu.contracts.state.CoreLocalState.ACTIVE,
                                java.util.Optional.of(context))
                        : null);
        dev.fugu.api.currency.CurrencyService currency = BukkitServerTestSupport.proxy(
                dev.fugu.api.currency.CurrencyService.class,
                (m, a) -> switch (m.getName()) {
                    case "postSinkChargeAsync" -> throw new IllegalStateException("injected sync sink failure");
                    case "postSourceRewardAsync" -> null; // null future after dispatch began
                    default -> null;
                });
        org.bukkit.plugin.ServicesManager servicesManager = BukkitServerTestSupport.proxy(
                org.bukkit.plugin.ServicesManager.class,
                (m, a) -> {
                    if (!"getRegistration".equals(m.getName()) || !registered.get()) return null;
                    Class<?> type = (Class<?>) a[0];
                    if (type == dev.fugu.api.control.ControlPlaneService.class) {
                        return new org.bukkit.plugin.RegisteredServiceProvider<>(
                                dev.fugu.api.control.ControlPlaneService.class, ctl,
                                org.bukkit.plugin.ServicePriority.Normal, plugin);
                    }
                    if (type == dev.fugu.api.currency.CurrencyService.class) {
                        return new org.bukkit.plugin.RegisteredServiceProvider<>(
                                dev.fugu.api.currency.CurrencyService.class, currency,
                                org.bukkit.plugin.ServicePriority.Normal, plugin);
                    }
                    return null;
                });
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getServicesManager" -> servicesManager;
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);
        RaidEntryBillingService billing = null;
        try {
            // Synchronous throw / null future after service+context were obtained: UNKNOWN.
            assertEquals(
                    RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN,
                    RaidEntryBillingService.postSinkViaCoreBridgeForTest(P1, "coins", 100_000L, "k-sink", "r", logger).join(),
                    "sync throw from the sink provider must be outcome-unknown, never a definitive reject");
            assertEquals(
                    RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN,
                    RaidEntryBillingService.postRefundViaCoreBridgeForTest(P1, "coins", 100_000L, "k-refund", "r", logger).join(),
                    "null refund future must be outcome-unknown");
            // executeSinkChargeAsync must likewise never map the CoreBridge sync failure to
            // EXPLICIT_REJECTED (gateway == null selects the production CoreBridge path).
            billing = new RaidEntryBillingService(cfg, stats, logger, null, clock::get);
            java.lang.reflect.Method execute = RaidEntryBillingService.class.getDeclaredMethod(
                    "executeSinkChargeAsync", UUID.class, String.class, long.class, String.class, String.class);
            execute.setAccessible(true);
            @SuppressWarnings("unchecked")
            CompletableFuture<RaidEntryBillingService.PostingOutcome> execFut =
                    (CompletableFuture<RaidEntryBillingService.PostingOutcome>) execute.invoke(
                            billing, P1, "coins", 100_000L, "k-exec", "r");
            assertEquals(RaidEntryBillingService.PostingOutcome.OUTCOME_UNKNOWN, execFut.join());

            // Pre-send absence (no service registration) stays the safe-side explicit reject.
            registered.set(false);
            assertEquals(
                    RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED,
                    RaidEntryBillingService.postSinkViaCoreBridgeForTest(P1, "coins", 100_000L, "k-absent", "r", logger).join());
            assertEquals(
                    RaidEntryBillingService.PostingOutcome.EXPLICIT_REJECTED,
                    RaidEntryBillingService.postRefundViaCoreBridgeForTest(P1, "coins", 100_000L, "k-absent-r", "r", logger).join());
        } finally {
            if (billing != null) {
                billing.shutdown();
            }
            BukkitServerTestSupport.restore(prev);
        }
    }
}
