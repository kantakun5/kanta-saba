package dev.fugu.lounge.chinchiro;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.FuguLoungePlugin;
import dev.fugu.lounge.chinchiro.ChinchiroMatchEngine.DuelOutcome;
import dev.fugu.lounge.chinchiro.ChinchiroMatchEngine.TurnResult;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChinchiroManagerTest {

    private static final class FakeLedger implements Ledger {
        record Hold(UUID from, UUID to, long minor, String status) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, Hold> holds = new HashMap<>();
        final Map<String, Pay> cache = new HashMap<>();
        final AtomicInteger seq = new AtomicInteger();

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(balances.getOrDefault(playerId, 0L));
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            String key = opId + ":" + step;
            if (cache.containsKey(key)) {
                return CompletableFuture.completedFuture(cache.get(key));
            }
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            String id = "h-" + seq.incrementAndGet();
            holds.put(id, new Hold(from, to, minor, "HELD"));
            Pay res = Pay.good(id);
            cache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            String key = opId + ":" + step;
            if (cache.containsKey(key)) {
                return CompletableFuture.completedFuture(cache.get(key));
            }
            Hold h = holds.get(holdOperationId);
            if (h == null || !"HELD".equals(h.status())) {
                return CompletableFuture.completedFuture(Pay.bad(false));
            }
            holds.put(holdOperationId, new Hold(h.from(), h.to(), h.minor(), "COMMITTED"));
            balances.put(h.to(), balances.getOrDefault(h.to(), 0L) + h.minor());
            Pay res = Pay.good(holdOperationId);
            cache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            String key = opId + ":" + step;
            if (cache.containsKey(key)) {
                return CompletableFuture.completedFuture(cache.get(key));
            }
            Hold h = holds.get(holdOperationId);
            if (h == null || !"HELD".equals(h.status())) {
                return CompletableFuture.completedFuture(Pay.bad(false));
            }
            holds.put(holdOperationId, new Hold(h.from(), h.to(), h.minor(), "RELEASED"));
            balances.put(h.from(), balances.getOrDefault(h.from(), 0L) + h.minor());
            Pay res = Pay.good(holdOperationId);
            cache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<Pay> transfer(UUID opId, String step, UUID from, UUID to, long minor, String reason) {
            String key = opId + ":" + step;
            if (cache.containsKey(key)) {
                return CompletableFuture.completedFuture(cache.get(key));
            }
            long bal = balances.getOrDefault(from, 0L);
            if (bal < minor) {
                return CompletableFuture.completedFuture(Pay.bad(true));
            }
            balances.put(from, bal - minor);
            balances.put(to, balances.getOrDefault(to, 0L) + minor);
            Pay res = Pay.good("tx-" + seq.incrementAndGet());
            cache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            Hold h = holds.get(holdOperationId);
            if (h == null) {
                return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
            }
            return CompletableFuture.completedFuture(switch (h.status()) {
                case "HELD" -> HoldLookup.HELD;
                case "COMMITTED" -> HoldLookup.COMMITTED;
                case "RELEASED" -> HoldLookup.RELEASED;
                default -> HoldLookup.UNKNOWN;
            });
        }
    }

    private static LoungeDatabase openDb(Path path) throws Exception {
        LoungeDatabase db = new LoungeDatabase(path, 0);
        db.completeStartupRecovery();
        return db;
    }

    private static DuelOutcome duel(UUID c, UUID o, int dc1, int dc2, int dc3, int do1, int do2, int do3) {
        return ChinchiroMatchEngine.resolveDuel(
                c, ChinchiroHand.evaluate(dc1, dc2, dc3, false),
                o, ChinchiroHand.evaluate(do1, do2, do3, false), 10_000L);
    }

    @Test
    void groupPayoutsMapPinzoroArashiShigoroAndTieExactly() {
        UUID c = UUID.randomUUID();
        UUID o = UUID.randomUUID();
        long base = 10_000L;

        DuelOutcome pin = duel(c, o, 1, 1, 1, 6, 6, 6);
        assertEquals(5, pin.multiplier());
        Map<UUID, Long> pinPayouts = ChinchiroManager.groupPayoutsMinor(pin, c, o, base);
        assertEquals(100_000L, pinPayouts.get(c));
        assertEquals(0L, pinPayouts.get(o));

        DuelOutcome arashi = duel(c, o, 3, 3, 3, 4, 5, 6);
        assertEquals(3, arashi.multiplier());
        Map<UUID, Long> arashiPayouts = ChinchiroManager.groupPayoutsMinor(arashi, c, o, base);
        assertEquals(80_000L, arashiPayouts.get(c));
        assertEquals(20_000L, arashiPayouts.get(o));

        DuelOutcome shigoro = duel(c, o, 4, 5, 6, 1, 2, 3);
        assertEquals(2, shigoro.multiplier());
        Map<UUID, Long> shigoroPayouts = ChinchiroManager.groupPayoutsMinor(shigoro, c, o, base);
        assertEquals(70_000L, shigoroPayouts.get(c));
        assertEquals(30_000L, shigoroPayouts.get(o));

        DuelOutcome tie = duel(c, o, 2, 2, 5, 3, 5, 3);
        assertTrue(tie.tie());
        Map<UUID, Long> tiePayouts = ChinchiroManager.groupPayoutsMinor(tie, c, o, base);
        assertEquals(50_000L, tiePayouts.get(c));
        assertEquals(50_000L, tiePayouts.get(o));

        for (Map<UUID, Long> payouts : java.util.List.of(pinPayouts, arashiPayouts, shigoroPayouts, tiePayouts)) {
            assertEquals(100_000L, payouts.values().stream().mapToLong(Long::longValue).sum());
        }
    }

    @Test
    void stakeLimitFollowsConfigMaxWager() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("wager.max-wager-coins", 1_000L);
        LoungeConfig cfg = LoungeConfig.from(yaml);
        assertEquals(1_000L, ChinchiroManager.maxStakeCoins(cfg));
        assertTrue(ChinchiroManager.isStakeWithinLimit(cfg, 0L));
        assertTrue(ChinchiroManager.isStakeWithinLimit(cfg, 1_000L));
        assertFalse(ChinchiroManager.isStakeWithinLimit(cfg, 1_001L));
        assertFalse(ChinchiroManager.isStakeWithinLimit(cfg, -1L));
        assertEquals(50_000L, ChinchiroManager.maxStakeCoins(LoungeConfig.defaults()));
    }

    @Test
    void disallowedWorldBlocksChallengePaths() {
        LoungeConfig cfg = LoungeConfig.defaults();
        assertFalse(ChinchiroManager.isWorldAllowed(cfg, "fugu_raid_zone"));
        assertTrue(ChinchiroManager.isWorldAllowed(cfg, "world"));
        assertFalse(ChinchiroManager.isWorldAllowed(cfg, null));
        assertFalse(ChinchiroManager.isWorldAllowed(null, "world"));
    }

    @Test
    void recordedOutcomeSettlesPartialPayoutAndDisconnectCannotRefund(@TempDir Path tempDir) throws Exception {
        UUID challenger = UUID.randomUUID();
        UUID opponent = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        ledger.balances.put(challenger, 100_000L);
        ledger.balances.put(opponent, 100_000L);

        try (LoungeDatabase db = openDb(tempDir.resolve("chinchiro-recorded.db"))) {
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            UUID matchId = UUID.randomUUID();
            long baseMinor = 10_000L;

            // Manager flow at duel start: group-lock 5x, compute outcome, record decision first.
            assertTrue(escrow.lockGroup(
                    matchId, java.util.List.of(challenger, opponent), baseMinor * 5L, 1000L).join().ok());
            assertEquals(50_000L, ledger.balances.get(challenger));
            DuelOutcome outcome = duel(challenger, opponent, 4, 5, 6, 1, 2, 3);
            assertEquals(2, outcome.multiplier());
            Map<UUID, Long> payouts = ChinchiroManager.groupPayoutsMinor(
                    outcome, challenger, opponent, baseMinor);
            boolean recorded = escrow.recordDecisionAndSettle(matchId, payouts, "mult=2", 2000L)
                    .join().ok();
            assertTrue(recorded);
            assertEquals(120_000L, ledger.balances.get(challenger));
            assertEquals(80_000L, ledger.balances.get(opponent));

            // Simulated mid-animation disconnect: blanket cancel is refused for a decided match,
            // and resuming the recorded decision never double-pays.
            var cancel = escrow.cancelAndReleaseGroup(matchId, 3000L).join();
            assertFalse(cancel.ok());
            assertTrue(cancel.queuedRetry());
            assertTrue(escrow.resumeRecordedSettlement(matchId, 4000L).join().ok());
            assertEquals(120_000L, ledger.balances.get(challenger));
            assertEquals(80_000L, ledger.balances.get(opponent));
            assertEquals(0L, ledger.balances.getOrDefault(WagerEscrowCoordinator.DEFAULT_ESCROW_ACCOUNT, 0L));
        }
    }

    private static FuguLoungePlugin enabledPluginStub() throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
        FuguLoungePlugin plugin = (FuguLoungePlugin) allocate.invoke(unsafe, FuguLoungePlugin.class);
        // Set the flag directly: setEnabled(true) would dispatch to FuguLoungePlugin.onEnable().
        Field enabled = org.bukkit.plugin.java.JavaPlugin.class.getDeclaredField("isEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(plugin, true);
        return plugin;
    }

    private static Player stubPlayer(UUID id, String name, boolean online) {
        return (Player) Proxy.newProxyInstance(
                ChinchiroManagerTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> name;
                    case "isOnline" -> online;
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    case "toString" -> "StubPlayer[" + name + "]";
                    default -> null;
                });
    }

    private static Server stubServer(Map<UUID, Player> playersById) {
        BukkitScheduler scheduler = (BukkitScheduler) Proxy.newProxyInstance(
                ChinchiroManagerTest.class.getClassLoader(),
                new Class<?>[] {BukkitScheduler.class},
                (proxy, method, args) -> {
                    if (method.getName().startsWith("runTask") && args != null && args.length >= 2
                            && args[1] instanceof Runnable runnable) {
                        runnable.run();
                    }
                    return null;
                });
        return (Server) Proxy.newProxyInstance(
                ChinchiroManagerTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPlayer" -> args != null && args.length == 1 && args[0] instanceof UUID id
                            ? playersById.get(id)
                            : null;
                    case "getScheduler" -> scheduler;
                    case "isPrimaryThread" -> true;
                    case "toString" -> "StubServer";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    default -> null;
                });
    }

    private static Object installBukkitServer(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Object previous = field.get(null);
        field.set(null, server);
        return previous;
    }

    private static void restoreBukkitServer(Object previous) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, previous);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> activeDuelsOf(ChinchiroManager manager) throws Exception {
        Field field = ChinchiroManager.class.getDeclaredField("activeDuelsById");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(manager);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, UUID> activeDuelByPlayerOf(ChinchiroManager manager) throws Exception {
        Field field = ChinchiroManager.class.getDeclaredField("activeDuelByPlayer");
        field.setAccessible(true);
        return (Map<UUID, UUID>) field.get(manager);
    }

    @Test
    void playerQuitDuringRevealRecordsStatsExactlyOnce(@TempDir Path tempDir) throws Exception {
        UUID challenger = UUID.randomUUID();
        UUID opponent = UUID.randomUUID();
        FakeLedger ledger = new FakeLedger();
        try (LoungeDatabase db = openDb(tempDir.resolve("chinchiro-quit-stats.db"))) {
            WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(ledger, db);
            ChinchiroManager manager =
                    new ChinchiroManager(enabledPluginStub(), LoungeConfig.defaults(), db, escrow);

            UUID matchId = UUID.randomUUID();
            long baseMinor = 10_000L;
            ChinchiroHand challengerHand = ChinchiroHand.evaluate(4, 5, 6, false);
            ChinchiroHand opponentHand = ChinchiroHand.evaluate(1, 2, 3, false);
            DuelOutcome outcome = ChinchiroMatchEngine.resolveDuel(
                    challenger, challengerHand, opponent, opponentHand, baseMinor);
            assertEquals(2, outcome.multiplier());
            assertEquals(20_000L, outcome.payoutMinor());
            Map<UUID, Long> payouts = ChinchiroManager.groupPayoutsMinor(
                    outcome, challenger, opponent, baseMinor);
            TurnResult challengerTurn = new TurnResult(java.util.List.of(challengerHand), challengerHand);
            TurnResult opponentTurn = new TurnResult(java.util.List.of(opponentHand), opponentHand);

            Class<?> duelType = Class.forName("dev.fugu.lounge.chinchiro.ChinchiroManager$ActiveDuel");
            Constructor<?> ctor = duelType.getDeclaredConstructor(
                    UUID.class, UUID.class, String.class, UUID.class, String.class,
                    long.class, long.class, Map.class, TurnResult.class, TurnResult.class,
                    DuelOutcome.class, ChinchiroVisuals.class);
            ctor.setAccessible(true);
            Object duel = ctor.newInstance(
                    matchId, challenger, "Alice", opponent, "Bob",
                    baseMinor / 100L, baseMinor, payouts, challengerTurn, opponentTurn, outcome, null);
            activeDuelsOf(manager).put(matchId, duel);
            activeDuelByPlayerOf(manager).put(challenger, matchId);
            activeDuelByPlayerOf(manager).put(opponent, matchId);

            Map<UUID, Player> players = new HashMap<>();
            players.put(challenger, stubPlayer(challenger, "Alice", false));
            players.put(opponent, stubPlayer(opponent, "Bob", true));
            Object previousServer = installBukkitServer(stubServer(players));
            try {
                manager.onPlayerQuit(challenger);
                manager.onPlayerQuit(challenger);
            } finally {
                restoreBukkitServer(previousServer);
            }

            var challengerStats = db.getStats(challenger).orElseThrow();
            assertEquals(1, challengerStats.chinchiroGames(), "quit during reveal still records the game");
            assertEquals(1, challengerStats.chinchiroWins());
            assertEquals(20_000L, challengerStats.chinchiroNetMinor());
            var opponentStats = db.getStats(opponent).orElseThrow();
            assertEquals(1, opponentStats.chinchiroGames(), "stats are recorded exactly once");
            assertEquals(0, opponentStats.chinchiroWins());
            assertEquals(-20_000L, opponentStats.chinchiroNetMinor());
            assertFalse(manager.isPlayerInMatch(challenger));
            assertFalse(manager.isPlayerInMatch(opponent));
        }
    }
}
