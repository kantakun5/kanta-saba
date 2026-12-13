package dev.fugu.lounge.lifegame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldsQueryResult;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireSnapshot;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.CourseType;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeGameCompanionBridgeTest {

    private static World stubWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (w, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args != null && args.length == 1 && w == args[0];
                    case "hashCode" -> name.hashCode();
                    case "toString" -> "StubWorld[" + name + "]";
                    default -> null;
                });
    }

    private static Player stubPlayer(
            UUID playerId, String name, AtomicReference<Location> locRef, List<byte[]> sent) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getName" -> name;
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getGameMode" -> GameMode.SURVIVAL;
                    case "getLocation", "getEyeLocation" -> locRef.get();
                    case "getWorld" -> locRef.get().getWorld();
                    case "getListeningPluginChannels" -> Set.of(LifeGameWireCodec.S2C_CHANNEL);
                    case "sendPluginMessage" -> {
                        if (args != null && args.length == 3 && args[2] instanceof byte[] payload) {
                            sent.add(payload);
                        }
                        yield null;
                    }
                    case "equals" -> args != null && args.length == 1 && p == args[0];
                    case "hashCode" -> playerId.hashCode();
                    case "toString" -> "StubPlayer[" + name + "]";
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
                return CompletableFuture.completedFuture(Pay.good("h-1"));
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
                return CompletableFuture.completedFuture(HoldLookup.HELD);
            }

            @Override
            public CompletableFuture<OpenHoldsQueryResult> queryOpenHolds(UUID playerId, String reason) {
                return CompletableFuture.completedFuture(new OpenHoldsQueryResult.Confirmed(List.of()));
            }
        };
    }

    @Test
    void rejectsStaleCloseGenerationAndPreservesSeatAndReservation(@TempDir Path tempDir) throws Exception {
        UUID playerId = UUID.randomUUID();
        InstallationRecord wrongType = new InstallationRecord(
                "lg-wrong", LoungeType.ROULETTE_TABLE, playerId, "world", 10, 64, 20,
                Facing.SOUTH, FeltTheme.GREEN, true, 1_000L, 1_000L);
        InstallationRecord rec = new InstallationRecord(
                "lg-b1", LoungeType.LIFE_GAME_TABLE, playerId, "world", 10, 64, 20,
                Facing.SOUTH, FeltTheme.GREEN, true, 1_000L, 1_000L);
        var center = LoungeGeometry.billiardTableCenter(rec.origin(), rec.facing());
        World world = stubWorld("world");
        AtomicReference<Location> locRef = new AtomicReference<>(
                new Location(world, center.x(), center.y(), center.z()));
        List<byte[]> sent = new CopyOnWriteArrayList<>();
        Player player = stubPlayer(playerId, "Alice", locRef, sent);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bridge-close.db"), 0)) {
            db.completeStartupRecovery();
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), new WagerEscrowCoordinator(stubLedger(), db), reg, null);
            LifeGameCompanionBridge bridge = new LifeGameCompanionBridge(null, mgr);
            bridge.setParticipationRegistry(reg);

            // By default, non-life-game record is rejected
            assertFalse(bridge.openForPlayer(player, wrongType));

            UUID matchId = UUID.randomUUID();
            reg.tryReserve(playerId, GameKind.LIFE_GAME, "lg-b1", matchId, State.ACTIVE_MATCH, 1_000L);

            assertTrue(bridge.openForPlayer(player, rec));
            int seq1 = LifeGameWireCodec.decodeSnapshotS2C(sent.get(0)).statusBannerSeq();
            assertTrue(seq1 > 0);
            assertTrue(reg.hasUiSubscription(playerId));

            sent.clear();
            assertTrue(bridge.openForPlayer(player, rec));
            int seq2 = LifeGameWireCodec.decodeSnapshotS2C(sent.get(0)).statusBannerSeq();
            assertTrue(seq2 > seq1);

            // Stale screen generation CLOSE is rejected
            assertFalse(bridge.handleCloseAction(playerId, "lg-b1", seq1));
            assertTrue(reg.hasUiSubscription(playerId));
            assertTrue(reg.isParticipating(playerId));

            // Empty installId never closes
            assertFalse(bridge.handleCloseAction(playerId, "", seq2 + 10L));
            assertTrue(reg.hasUiSubscription(playerId));

            // Matching screen generation closes ONLY UI subscription, never seat/reservation
            assertTrue(bridge.handleCloseAction(playerId, "lg-b1", seq2));
            assertFalse(reg.hasUiSubscription(playerId));
            assertTrue(reg.isParticipating(playerId));
            assertEquals(State.ACTIVE_MATCH, reg.reservationOf(playerId).orElseThrow().state());
        }
    }

    @Test
    void worldChangeClosesUiAndBlocksReopenAndNodesIncludedTracksBoardRevision(@TempDir Path tempDir)
            throws Exception {
        UUID playerId = UUID.randomUUID();
        InstallationRecord rec = new InstallationRecord(
                "lg-b2", LoungeType.LIFE_GAME_TABLE, playerId, "world", 10, 64, 20,
                Facing.SOUTH, FeltTheme.WINE, true, 1_000L, 1_000L);
        var center = LoungeGeometry.billiardTableCenter(rec.origin(), rec.facing());
        World world = stubWorld("world");
        World nether = stubWorld("world_nether");
        AtomicReference<Location> locRef = new AtomicReference<>(
                new Location(world, center.x(), center.y(), center.z()));
        List<byte[]> sent = new CopyOnWriteArrayList<>();
        Player player = stubPlayer(playerId, "Alice", locRef, sent);

        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("bridge-nodes.db"), 0)) {
            db.completeStartupRecovery();
            LoungeParticipationRegistry reg = new LoungeParticipationRegistry();
            LifeGameManager mgr = new LifeGameManager(
                    null, LoungeConfig.defaults(), new WagerEscrowCoordinator(stubLedger(), db), reg, null);
            LifeGameCompanionBridge bridge = new LifeGameCompanionBridge(null, mgr);
            bridge.setParticipationRegistry(reg);

            assertTrue(mgr.joinSeat(player, rec, 0).ok());
            assertTrue(bridge.openForPlayer(player, rec));
            assertEquals(1, sent.size());

            WireSnapshot snapOpen = LifeGameWireCodec.decodeSnapshotS2C(sent.get(0));
            assertTrue(snapOpen.open());
            assertEquals("OPEN", snapOpen.lastEventKind());
            assertEquals(1, snapOpen.boardRevision());
            assertTrue(snapOpen.nodesIncluded());
            assertEquals(36, snapOpen.nodes().size());

            // Same course update -> nodesIncluded = false
            bridge.pushSnapshotToResolvedPlayer(player, rec, "lg-b2");
            assertEquals(2, sent.size());
            WireSnapshot snapUpdate = LifeGameWireCodec.decodeSnapshotS2C(sent.get(1));
            assertTrue(snapUpdate.open());
            assertEquals(1, snapUpdate.boardRevision());
            assertFalse(snapUpdate.nodesIncluded());
            assertEquals(0, snapUpdate.nodes().size());

            // Course switched to LONG_68 -> next push includes 68 nodes & boardRevision = 2
            assertTrue(mgr.setCourse(playerId, "lg-b2", CourseType.LONG_68.ordinal(), 2_000L).ok());
            bridge.pushSnapshotToResolvedPlayer(player, rec, "lg-b2");
            assertEquals(3, sent.size());
            WireSnapshot snapLong = LifeGameWireCodec.decodeSnapshotS2C(sent.get(2));
            assertEquals(2, snapLong.boardRevision());
            assertTrue(snapLong.nodesIncluded());
            assertEquals(68, snapLong.nodes().size());

            // Next push on LONG_68 omits nodes again
            bridge.pushSnapshotToResolvedPlayer(player, rec, "lg-b2");
            assertEquals(4, sent.size());
            WireSnapshot snapLong2 = LifeGameWireCodec.decodeSnapshotS2C(sent.get(3));
            assertEquals(2, snapLong2.boardRevision());
            assertFalse(snapLong2.nodesIncluded());
            assertEquals(0, snapLong2.nodes().size());

            // World change closes UI subscription, preserves seat reservation, blocks reopen/push
            locRef.set(new Location(nether, center.x(), center.y(), center.z()));
            bridge.handlePlayerChangedWorld(player);
            assertEquals(5, sent.size());
            assertFalse(LifeGameWireCodec.decodeSnapshotS2C(sent.get(4)).open());
            assertFalse(reg.hasUiSubscription(playerId));
            assertTrue(reg.isParticipating(playerId));

            assertFalse(bridge.openForPlayer(player, rec));
            bridge.pushSnapshotToResolvedPlayer(player, rec, "lg-b2");
            assertEquals(5, sent.size());
        }
    }
}
