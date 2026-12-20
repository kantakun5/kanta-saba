package dev.fugu.lounge.cointoss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSink;
import dev.fugu.api.guide.AdventureGuideSteps;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-287 guide hook: solo/duel coin-toss decisions mark {@code ch6/lounge}; unfinished rounds do not. */
class CoinTossGuideHookTest {

    private static final class RecordingSink implements AdventureGuideSink {
        final List<String> events = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void markStep(UUID playerId, String stepId) {
            events.add(playerId + "|" + stepId);
        }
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

    private static Server stubServer(AdventureGuideSink sink) {
        ServicesManager servicesManager =
                (ServicesManager)
                        Proxy.newProxyInstance(
                                CoinTossGuideHookTest.class.getClassLoader(),
                                new Class<?>[] {ServicesManager.class},
                                (proxy, method, args) -> {
                                    Object result =
                                            switch (method.getName()) {
                                                case "load" -> args != null
                                                        && args.length >= 1
                                                        && args[0] == AdventureGuideSink.class
                                                        ? sink
                                                        : null;
                                                case "toString" -> "StubServicesManager";
                                                case "hashCode" -> System.identityHashCode(proxy);
                                                case "equals" -> args != null
                                                        && args.length == 1
                                                        && proxy == args[0];
                                                default -> null;
                                            };
                                    return result != null
                                            ? result
                                            : defaultValue(method.getReturnType());
                                });
        return (Server)
                Proxy.newProxyInstance(
                        CoinTossGuideHookTest.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        (proxy, method, args) -> {
                            Object result =
                                    switch (method.getName()) {
                                        case "getServicesManager" -> servicesManager;
                                        case "isPrimaryThread" -> true;
                                        case "toString" -> "StubServer";
                                        case "hashCode" -> System.identityHashCode(proxy);
                                        case "equals" -> args != null
                                                && args.length == 1
                                                && proxy == args[0];
                                        default -> null;
                                    };
                            return result != null ? result : defaultValue(method.getReturnType());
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
    private static Map<UUID, Object> mapField(CoinTossManager manager, String name) throws Exception {
        Field field = CoinTossManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(manager);
    }

    @Test
    void soloDecisionMarksLoungeStepOnce(@TempDir Path tempDir) throws Exception {
        RecordingSink sink = new RecordingSink();
        UUID playerId = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("guide-solo.db"), 0)) {
            CoinTossManager manager =
                    new CoinTossManager(
                            LoungeConfig.defaults(), db, new WagerEscrowCoordinator(stubLedger(), db));

            Class<?> soloType =
                    Class.forName("dev.fugu.lounge.cointoss.CoinTossManager$ActiveSoloToss");
            Constructor<?> ctor =
                    soloType.getDeclaredConstructor(
                            UUID.class, String.class, CoinSide.class, CoinSide.class, CoinTossVisuals.class);
            ctor.setAccessible(true);
            Object solo =
                    ctor.newInstance(
                            playerId,
                            "Alice",
                            CoinSide.HEADS,
                            CoinSide.TAILS,
                            new CoinTossVisuals(new Location(null, 0.0, 65.0, 0.0), 0.0f));
            mapField(manager, "activeSolosByPlayer").put(playerId, solo);
            Field phaseTick = soloType.getDeclaredField("phaseTick");
            phaseTick.setAccessible(true);

            Object previousServer = installBukkitServer(stubServer(sink));
            try {
                manager.tick();
                assertTrue(sink.events.isEmpty(), "unfinished solo flight must not mark the guide step");

                phaseTick.setInt(solo, CoinTossVisuals.FLIGHT_TICKS - 1);
                manager.tick();
                assertEquals(
                        List.of(playerId + "|" + AdventureGuideSteps.CH6_LOUNGE),
                        sink.events,
                        "solo landing must mark the executing player");

                manager.tick();
                assertEquals(1, sink.events.size(), "reveal ticks must not mark again");
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }

    @Test
    void duelDecisionMarksBothPlayersOnlyWhenMatchFinishes(@TempDir Path tempDir) throws Exception {
        RecordingSink sink = new RecordingSink();
        UUID challenger = UUID.randomUUID();
        UUID opponent = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("guide-duel.db"), 0)) {
            CoinTossManager manager =
                    new CoinTossManager(
                            LoungeConfig.defaults(), db, new WagerEscrowCoordinator(stubLedger(), db));
            CoinTossMatchEngine engine =
                    new CoinTossMatchEngine(
                            matchId, challenger, opponent, CoinSide.HEADS, CoinTossFormat.BO3, 0L, () -> true);

            Class<?> duelType = Class.forName("dev.fugu.lounge.cointoss.CoinTossManager$ActiveDuel");
            Constructor<?> ctor =
                    duelType.getDeclaredConstructor(
                            CoinTossMatchEngine.class, String.class, String.class, CoinTossVisuals.class);
            ctor.setAccessible(true);
            Object duel =
                    ctor.newInstance(
                            engine,
                            "Alice",
                            "Bob",
                            new CoinTossVisuals(new Location(null, 0.0, 65.0, 0.0), 0.0f));
            mapField(manager, "activeDuelsByMatchId").put(matchId, duel);
            Field currentRound = duelType.getDeclaredField("currentRound");
            currentRound.setAccessible(true);
            Method onRoundLanded =
                    CoinTossManager.class.getDeclaredMethod("onRoundLanded", duelType);
            onRoundLanded.setAccessible(true);

            Object previousServer = installBukkitServer(stubServer(sink));
            try {
                currentRound.set(duel, engine.flipNextRound());
                onRoundLanded.invoke(manager, duel);
                assertTrue(sink.events.isEmpty(), "a non-final round must not mark the guide step");

                currentRound.set(duel, engine.flipNextRound());
                onRoundLanded.invoke(manager, duel);
                assertEquals(
                        List.of(
                                challenger + "|" + AdventureGuideSteps.CH6_LOUNGE,
                                opponent + "|" + AdventureGuideSteps.CH6_LOUNGE),
                        sink.events,
                        "match decision must mark both participants");

                onRoundLanded.invoke(manager, duel);
                assertEquals(2, sink.events.size(), "already-settled duels must not mark again");
                assertTrue(
                        awaitTrue(
                                () -> {
                                    try {
                                        return db.getStats(challenger).isPresent();
                                    } catch (Exception ex) {
                                        return false;
                                    }
                                }),
                        "settlement stats should drain on the DB lane before close");
            } finally {
                restoreBukkitServer(previousServer);
            }
        }
    }
}
