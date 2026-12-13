package dev.fugu.lounge.cointoss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.cointoss.CoinTossManager.PendingInvite;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoinTossManagerTest {

    @SuppressWarnings("unchecked")
    private static Map<UUID, PendingInvite> invitesOf(CoinTossManager manager) throws Exception {
        Field field = CoinTossManager.class.getDeclaredField("outgoingInvites");
        field.setAccessible(true);
        return (Map<UUID, PendingInvite>) field.get(manager);
    }

    private static Ledger stubLedger() {
        return new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return CompletableFuture.completedFuture(1_000_000L);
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
                return CompletableFuture.completedFuture(Pay.good("h-" + opId));
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
                return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
            }
        };
    }

    private static CoinTossManager newManager(LoungeDatabase db) {
        WagerEscrowCoordinator escrow = new WagerEscrowCoordinator(stubLedger(), db);
        return new CoinTossManager(LoungeConfig.defaults(), db, escrow);
    }

    private abstract static class BaseLedger implements Ledger {
        final AtomicInteger releaseHoldCalls = new AtomicInteger();
        final AtomicInteger captureHoldCalls = new AtomicInteger();

        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(1_000_000L);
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
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            captureHoldCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            releaseHoldCalls.incrementAndGet();
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(HoldLookup.NOT_FOUND);
        }
    }

    private static final class CountingLedger extends BaseLedger {
        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            return CompletableFuture.completedFuture(Pay.good("h-" + opId + ":" + step));
        }
    }

    private static final class GatedLedger extends BaseLedger {
        final CompletableFuture<Pay> holdGate = new CompletableFuture<>();

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            return holdGate;
        }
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
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }

    private static Server stubServer(Map<UUID, Player> playersById) {
        return (Server) Proxy.newProxyInstance(
                CoinTossManagerTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> {
                    Object result = switch (method.getName()) {
                        case "getPlayer" -> args != null && args.length == 1 && args[0] instanceof UUID id
                                ? playersById.get(id)
                                : null;
                        case "isPrimaryThread" -> true;
                        case "toString" -> "StubServer";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        default -> null;
                    };
                    return result != null ? result : defaultValue(method.getReturnType());
                });
    }

    private static World stubWorld(String name) {
        return (World) Proxy.newProxyInstance(
                CoinTossManagerTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                    case "hashCode" -> name.hashCode();
                    case "toString" -> "StubWorld[" + name + "]";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Player stubPlayer(UUID id, String name, World world, Location location) {
        return (Player) Proxy.newProxyInstance(
                CoinTossManagerTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    Object result = switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> name;
                        case "isOnline" -> true;
                        case "getWorld" -> world;
                        case "getLocation", "getEyeLocation" -> location;
                        case "equals" -> args != null && args.length == 1 && proxy == args[0];
                        case "hashCode" -> id.hashCode();
                        case "toString" -> "StubPlayer[" + name + "]";
                        default -> null;
                    };
                    return result != null ? result : defaultValue(method.getReturnType());
                });
    }

    private static boolean awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10L);
        }
        return condition.getAsBoolean();
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> activeDuelsOf(CoinTossManager manager) throws Exception {
        Field field = CoinTossManager.class.getDeclaredField("activeDuelsByMatchId");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(manager);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, UUID> playerToMatchOf(CoinTossManager manager) throws Exception {
        Field field = CoinTossManager.class.getDeclaredField("playerToMatchId");
        field.setAccessible(true);
        return (Map<UUID, UUID>) field.get(manager);
    }

    private static PendingInvite invite(UUID challenger, String challengerName, UUID target, String targetName) {
        return new PendingInvite(
                challenger, challengerName, target, targetName, 1_000L,
                CoinSide.HEADS, CoinTossFormat.BO1, System.currentTimeMillis() + 30_000L);
    }

    @Test
    void cancelPendingChallengeRemovesOutgoingAndIncomingInvites(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("coin-cancel.db"), 0)) {
            CoinTossManager manager = newManager(db);
            UUID challenger = UUID.randomUUID();
            UUID target = UUID.randomUUID();
            UUID otherChallenger = UUID.randomUUID();

            invitesOf(manager).put(challenger, invite(challenger, "Alice", target, "Bob"));
            assertTrue(manager.cancelPendingChallenge(challenger));
            assertTrue(invitesOf(manager).isEmpty());
            assertFalse(manager.cancelPendingChallenge(challenger));

            invitesOf(manager).put(otherChallenger, invite(otherChallenger, "Carol", target, "Bob"));
            assertTrue(manager.cancelPendingChallenge(target));
            assertTrue(invitesOf(manager).isEmpty());
            assertFalse(manager.cancelPendingChallenge(target));
            assertFalse(manager.cancelPendingChallenge(null));
        }
    }

    @Test
    void matchStatsAreRecordedAsynchronouslyOnDbLane(@TempDir Path tempDir) throws Exception {
        UUID winner = UUID.randomUUID();
        UUID loser = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("coin-stats.db"), 0)) {
            CoinTossManager.recordMatchStatsAsync(
                    db, null, winner, "Alice", loser, "Bob", 25_000L, 1000L).join();
            var winnerStats = db.getStats(winner).orElseThrow();
            assertEquals(1, winnerStats.cointossGames());
            assertEquals(1, winnerStats.cointossWins());
            assertEquals(25_000L, winnerStats.cointossNetMinor());
            var loserStats = db.getStats(loser).orElseThrow();
            assertEquals(1, loserStats.cointossGames());
            assertEquals(0, loserStats.cointossWins());
            assertEquals(-25_000L, loserStats.cointossNetMinor());
        }
    }

    @Test
    void shutdownDoesNotReleaseEscrowHoldsForInFlightDuel(@TempDir Path tempDir) throws Exception {
        CountingLedger ledger = new CountingLedger();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("coin-shutdown.db"), 0)) {
            db.completeStartupRecovery();
            CoinTossManager manager =
                    new CoinTossManager(LoungeConfig.defaults(), db, new WagerEscrowCoordinator(ledger, db));
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            manager.setParticipationRegistry(registry);

            UUID challenger = UUID.randomUUID();
            UUID opponent = UUID.randomUUID();
            UUID matchId = UUID.randomUUID();
            CoinTossMatchEngine engine = new CoinTossMatchEngine(
                    matchId, challenger, opponent, CoinSide.HEADS, CoinTossFormat.BO1, 10_000L, () -> true);
            engine.flipNextRound();
            assertEquals(challenger, engine.winner(), "winner is already determined during the flight");

            Class<?> duelType = Class.forName("dev.fugu.lounge.cointoss.CoinTossManager$ActiveDuel");
            Constructor<?> ctor = duelType.getDeclaredConstructor(
                    CoinTossMatchEngine.class, String.class, String.class, CoinTossVisuals.class);
            ctor.setAccessible(true);
            Object duel = ctor.newInstance(
                    engine, "Alice", "Bob", new CoinTossVisuals(new Location(null, 0.0, 65.0, 0.0), 0.0f));
            activeDuelsOf(manager).put(matchId, duel);
            playerToMatchOf(manager).put(challenger, matchId);
            playerToMatchOf(manager).put(opponent, matchId);
            long now = System.currentTimeMillis();
            registry.tryReserve(challenger, LoungeParticipationRegistry.GameKind.COINTOSS, "",
                    matchId, LoungeParticipationRegistry.State.ACTIVE_MATCH, now);
            registry.tryReserve(opponent, LoungeParticipationRegistry.GameKind.COINTOSS, "",
                    matchId, LoungeParticipationRegistry.State.ACTIVE_MATCH, now);

            manager.shutdown();

            assertEquals(0, ledger.releaseHoldCalls.get(), "shutdown must never release escrow holds");
            assertEquals(0, ledger.captureHoldCalls.get(), "shutdown must never capture escrow holds");
            assertEquals(0, manager.activeDuelCount());
            assertFalse(manager.isPlayerInMatch(challenger));
            assertFalse(manager.isPlayerInMatch(opponent));
            assertTrue(registry.reservationOf(challenger).isEmpty(),
                    "non-settlement reservation is released on shutdown");
            assertTrue(registry.reservationOf(opponent).isEmpty(),
                    "non-settlement reservation is released on shutdown");
        }
    }

    @Test
    void acceptChallengeReservesLockingHoldDuringAsyncEscrowLock(@TempDir Path tempDir) throws Exception {
        GatedLedger ledger = new GatedLedger();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("coin-locking.db"), 0)) {
            db.completeStartupRecovery();
            CoinTossManager manager =
                    new CoinTossManager(LoungeConfig.defaults(), db, new WagerEscrowCoordinator(ledger, db));
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            manager.setParticipationRegistry(registry);

            UUID challenger = UUID.randomUUID();
            UUID target = UUID.randomUUID();
            World world = stubWorld("world");
            Player challengerPlayer =
                    stubPlayer(challenger, "Alice", world, new Location(world, 0.0, 64.0, 0.0));
            Player targetPlayer =
                    stubPlayer(target, "Bob", world, new Location(world, 1.0, 64.0, 0.0));
            Map<UUID, Player> players = new HashMap<>();
            players.put(challenger, challengerPlayer);
            players.put(target, targetPlayer);
            invitesOf(manager).put(challenger, invite(challenger, "Alice", target, "Bob"));

            Object previousServer = installBukkitServer(stubServer(players));
            try {
                assertTrue(manager.acceptChallenge(targetPlayer, "Alice"));
                assertTrue(awaitTrue(() -> registry.reservationOf(challenger)
                                .map(res -> res.state() == LoungeParticipationRegistry.State.LOCKING_HOLD)
                                .orElse(false)
                        && registry.reservationOf(target)
                                .map(res -> res.state() == LoungeParticipationRegistry.State.LOCKING_HOLD)
                                .orElse(false)),
                        "both players must hold LOCKING_HOLD while the async escrow lock is pending");

                ledger.holdGate.complete(Pay.bad(true));

                assertTrue(awaitTrue(() -> registry.reservationOf(challenger).isEmpty()
                                && registry.reservationOf(target).isEmpty()
                                && !manager.isPlayerInMatch(challenger)
                                && !manager.isPlayerInMatch(target)),
                        "LOCKING_HOLD reservations must be released when the lock fails");
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }
}
