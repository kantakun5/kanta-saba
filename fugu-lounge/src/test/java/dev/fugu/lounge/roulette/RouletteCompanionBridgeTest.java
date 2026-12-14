package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouletteCompanionBridgeTest {

    @Test
    void closeSubscriptionOnlyForCurrentGenerationInstall() {
        assertTrue(RouletteCompanionBridge.shouldCloseSubscription("tbl-1", "tbl-1"));
        assertTrue(RouletteCompanionBridge.shouldCloseSubscription("tbl-1", ""));
        assertTrue(RouletteCompanionBridge.shouldCloseSubscription("tbl-1", null));
        assertTrue(RouletteCompanionBridge.shouldCloseSubscription(null, ""));
        assertFalse(RouletteCompanionBridge.shouldCloseSubscription("tbl-2", "tbl-1"));
        assertFalse(RouletteCompanionBridge.shouldCloseSubscription(null, "tbl-1"));
    }

    @Test
    void staleUiGenerationCloseNeverTouchesReservation() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        UUID matchId = UUID.randomUUID();
        var reservation = registry.tryReserve(
                player, GameKind.ROULETTE, "tbl-1", matchId, State.ACTIVE_MATCH, 1000L).orElseThrow();
        var screen = registry.subscribeUi(player, GameKind.ROULETTE, "tbl-1");

        // Stale generation close is a no-op for both subscription and reservation.
        assertFalse(registry.closeUi(player, screen.generation() + 99L));
        assertTrue(registry.isUiSubscribed(player, screen.generation()));
        assertTrue(registry.isParticipating(player));

        // Current generation close ends only the subscription.
        assertTrue(registry.closeUi(player, screen.generation()));
        assertFalse(registry.hasUiSubscription(player));
        assertTrue(registry.isParticipating(player));
        assertEquals(State.ACTIVE_MATCH, registry.reservationOf(player).orElseThrow().state());
        assertEquals(reservation.generation(), registry.reservationOf(player).orElseThrow().generation());
    }

    private static org.bukkit.World stubWorld(String name) {
        return (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.World.class.getClassLoader(),
                new Class<?>[] {org.bukkit.World.class},
                (w, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args != null && args.length == 1 && w == args[0];
                    case "hashCode" -> name.hashCode();
                    case "toString" -> "StubWorld[" + name + "]";
                    default -> null;
                });
    }

    private static dev.fugu.lounge.economy.LoungeEconomy.Ledger stubLedger() {
        return new dev.fugu.lounge.economy.LoungeEconomy.Ledger() {
            @Override
            public java.util.concurrent.CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return java.util.concurrent.CompletableFuture.completedFuture(5_000_000L);
            }

            @Override
            public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> sinkCharge(
                    UUID opId, String step, UUID player, long minor) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> sourceRefund(
                    UUID opId, String step, UUID player, long minor) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> holdFunds(
                    UUID opId, String step, UUID from, UUID to, long minor) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        dev.fugu.lounge.economy.LoungeEconomy.Pay.good("h-1"));
            }

            @Override
            public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> captureHold(
                    UUID opId, String step, String holdOperationId) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
            }

            @Override
            public java.util.concurrent.CompletableFuture<dev.fugu.lounge.economy.LoungeEconomy.Pay> releaseHold(
                    UUID opId, String step, String holdOperationId) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        dev.fugu.lounge.economy.LoungeEconomy.Pay.good());
            }
        };
    }

    @org.junit.jupiter.api.Test
    void realOpenPathCloseGenerationFollowsSentSnapshotSeq(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        UUID playerId = UUID.randomUUID();
        dev.fugu.lounge.db.LoungeDatabase.InstallationRecord rec =
                new dev.fugu.lounge.db.LoungeDatabase.InstallationRecord(
                        "tbl-1", dev.fugu.lounge.core.LoungeType.ROULETTE_TABLE, UUID.randomUUID(),
                        "world", 10, 64, 20, dev.fugu.lounge.core.LoungeGeometry.Facing.SOUTH,
                        dev.fugu.lounge.core.FeltTheme.GREEN, true, 1_000L, 1_000L);
        var center = dev.fugu.lounge.core.LoungeGeometry.rouletteTableCenter(rec.origin(), rec.facing());
        org.bukkit.World world = stubWorld("world");
        org.bukkit.Location loc = new org.bukkit.Location(world, center.x(), center.y(), center.z());
        java.util.List<byte[]> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.bukkit.entity.Player player = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[] {org.bukkit.entity.Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> "Alice";
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getGameMode" -> org.bukkit.GameMode.SURVIVAL;
                    case "getLocation", "getEyeLocation" -> loc;
                    case "getWorld" -> world;
                    case "getListeningPluginChannels" -> Set.of(RouletteWireCodec.S2C_CHANNEL);
                    case "hasPermission" -> false;
                    case "sendPluginMessage" -> {
                        if (args != null && args.length == 3 && args[2] instanceof byte[] payload) {
                            sent.add(payload);
                        }
                        yield null;
                    }
                    case "equals" -> args != null && args.length == 1 && p == args[0];
                    case "hashCode" -> playerId.hashCode();
                    case "toString" -> "StubPlayer[Alice]";
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) {
                            yield false;
                        }
                        if (rt == int.class) {
                            yield 0;
                        }
                        if (rt == long.class) {
                            yield 0L;
                        }
                        if (rt == double.class) {
                            yield 0.0;
                        }
                        if (rt == float.class) {
                            yield 0.0f;
                        }
                        yield null;
                    }
                });

        try (dev.fugu.lounge.db.LoungeDatabase db =
                new dev.fugu.lounge.db.LoungeDatabase(tempDir.resolve("bridge-real.db"), 0)) {
            RouletteManager manager = new RouletteManager(
                    null, dev.fugu.lounge.core.LoungeConfig.defaults(), db, stubLedger(), new java.util.Random(3L));
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            RouletteCompanionBridge bridge = new RouletteCompanionBridge(null, manager, null);
            bridge.setParticipationRegistry(registry);

            UUID matchId = UUID.randomUUID();
            registry.tryReserve(playerId, GameKind.ROULETTE, "tbl-1", matchId, State.ACTIVE_MATCH, 1000L);

            // First open: the bridge must base its accepted CLOSE generations on the seq
            // of the snapshot it actually sent (captured from the wire payload).
            assertTrue(bridge.openForPlayer(player, rec));
            assertEquals(1, sent.size());
            int seq1 = RouletteWireCodec.decodeSnapshotS2C(sent.get(0)).statusBannerSeq();
            assertTrue(seq1 > 0);
            assertTrue(registry.hasUiSubscription(playerId));

            // Reopen the same table: a newer snapshot (higher seq) becomes the new base.
            sent.clear();
            assertTrue(bridge.openForPlayer(player, rec));
            assertEquals(1, sent.size());
            int seq2 = RouletteWireCodec.decodeSnapshotS2C(sent.get(0)).statusBannerSeq();
            assertTrue(seq2 > seq1);

            // Delayed CLOSE from the previous screen (old generation) is rejected.
            assertFalse(bridge.handleCloseAction(playerId, "tbl-1", seq1));
            assertTrue(registry.hasUiSubscription(playerId));
            assertTrue(registry.isParticipating(playerId));

            // Empty install id never force-closes.
            assertFalse(bridge.handleCloseAction(playerId, "", seq2 + 99L));
            assertTrue(registry.hasUiSubscription(playerId));

            // Current-generation CLOSE (latest sent seq) closes only the UI subscription.
            assertTrue(bridge.handleCloseAction(playerId, "tbl-1", seq2));
            assertFalse(registry.hasUiSubscription(playerId));
            assertTrue(registry.isParticipating(playerId));
            assertEquals(State.ACTIVE_MATCH, registry.reservationOf(playerId).orElseThrow().state());
        }
    }

    @Test
    void worldChangeClosesUiSubscriptionAndNeverReopensInOtherWorld(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        UUID playerId = UUID.randomUUID();
        dev.fugu.lounge.db.LoungeDatabase.InstallationRecord rec =
                new dev.fugu.lounge.db.LoungeDatabase.InstallationRecord(
                        "tbl-1", dev.fugu.lounge.core.LoungeType.ROULETTE_TABLE, UUID.randomUUID(),
                        "world", 10, 64, 20, dev.fugu.lounge.core.LoungeGeometry.Facing.SOUTH,
                        dev.fugu.lounge.core.FeltTheme.GREEN, true, 1_000L, 1_000L);
        var center = dev.fugu.lounge.core.LoungeGeometry.rouletteTableCenter(rec.origin(), rec.facing());
        org.bukkit.World world = stubWorld("world");
        org.bukkit.World nether = stubWorld("world_nether");
        java.util.concurrent.atomic.AtomicReference<org.bukkit.Location> locRef =
                new java.util.concurrent.atomic.AtomicReference<>(
                        new org.bukkit.Location(world, center.x(), center.y(), center.z()));
        java.util.List<byte[]> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.bukkit.entity.Player player = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[] {org.bukkit.entity.Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> "Alice";
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getGameMode" -> org.bukkit.GameMode.SURVIVAL;
                    case "getLocation", "getEyeLocation" -> locRef.get();
                    case "getWorld" -> locRef.get().getWorld();
                    case "getListeningPluginChannels" -> Set.of(RouletteWireCodec.S2C_CHANNEL);
                    case "hasPermission" -> false;
                    case "sendPluginMessage" -> {
                        if (args != null && args.length == 3 && args[2] instanceof byte[] payload) {
                            sent.add(payload);
                        }
                        yield null;
                    }
                    case "equals" -> args != null && args.length == 1 && p == args[0];
                    case "hashCode" -> playerId.hashCode();
                    case "toString" -> "StubPlayer[Alice]";
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) {
                            yield false;
                        }
                        if (rt == int.class) {
                            yield 0;
                        }
                        if (rt == long.class) {
                            yield 0L;
                        }
                        if (rt == double.class) {
                            yield 0.0;
                        }
                        if (rt == float.class) {
                            yield 0.0f;
                        }
                        yield null;
                    }
                });

        try (dev.fugu.lounge.db.LoungeDatabase db =
                new dev.fugu.lounge.db.LoungeDatabase(tempDir.resolve("bridge-world.db"), 0)) {
            RouletteManager manager = new RouletteManager(
                    null, dev.fugu.lounge.core.LoungeConfig.defaults(), db, stubLedger(), new java.util.Random(3L));
            LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
            RouletteCompanionBridge bridge = new RouletteCompanionBridge(null, manager, null);
            bridge.setParticipationRegistry(registry);
            registry.tryReserve(playerId, GameKind.ROULETTE, "tbl-1", UUID.randomUUID(),
                    State.ACTIVE_MATCH, 1000L);

            // Pure push decision + same-world entry allowed.
            assertTrue(RouletteCompanionBridge.shouldPushViewerSnapshot(true, true));
            assertFalse(RouletteCompanionBridge.shouldPushViewerSnapshot(true, false));
            assertFalse(RouletteCompanionBridge.shouldPushViewerSnapshot(false, true));
            assertTrue(manager.isTableEntryAllowed(player, rec));

            assertTrue(bridge.openForPlayer(player, rec));
            assertEquals(1, sent.size());
            assertTrue(RouletteWireCodec.decodeSnapshotS2C(sent.get(0)).open(),
                    "initial open snapshot must be open=true");
            assertTrue(registry.hasUiSubscription(playerId));

            // Move to another dimension: entry no longer allowed, world-change
            // handler ends the UI subscription and sends only a close snapshot.
            locRef.set(new org.bukkit.Location(nether, center.x(), center.y(), center.z()));
            assertFalse(manager.isTableEntryAllowed(player, rec));
            bridge.handlePlayerChangedWorld(player);

            assertEquals(2, sent.size());
            assertFalse(RouletteWireCodec.decodeSnapshotS2C(sent.get(1)).open(),
                    "world-change reply must be a close snapshot, never open=true");
            assertFalse(registry.hasUiSubscription(playerId), "UI subscription ended on world change");
            assertTrue(registry.isParticipating(playerId), "seat/reservation untouched by world change");
            assertEquals(State.ACTIVE_MATCH, registry.reservationOf(playerId).orElseThrow().state());

            // Reopening from the other world is refused and sends nothing.
            assertFalse(bridge.openForPlayer(player, rec),
                    "reopen from another world must be refused (entry not allowed)");
            assertEquals(2, sent.size(), "refused reopen sends nothing");

            // No open snapshot may be (re)sent after the move.
            for (int i = 1; i < sent.size(); i++) {
                assertFalse(RouletteWireCodec.decodeSnapshotS2C(sent.get(i)).open());
            }
        }
    }
}
