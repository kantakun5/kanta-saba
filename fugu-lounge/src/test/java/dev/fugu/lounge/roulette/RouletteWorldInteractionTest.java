package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.roulette.RouletteManager.TableRuntime;
import dev.fugu.lounge.roulette.RouletteTableEngine.Phase;
import dev.fugu.lounge.roulette.RouletteTableEngine.PlayerSeat;
import dev.fugu.lounge.roulette.RouletteWorldGeometry.AimResult;
import dev.fugu.lounge.roulette.RouletteWorldGeometry.HitZone;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RouletteWorldInteractionTest {

    private static Ledger stubLedger() {
        return new Ledger() {
            @Override
            public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
                return CompletableFuture.completedFuture(5_000_000L);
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
                return CompletableFuture.completedFuture(Pay.good("hold-" + opId));
            }

            @Override
            public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good());
            }

            @Override
            public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(Pay.good());
            }
        };
    }

    private static InstallationRecord sampleRoulette(String id, int x, int z) {
        return new InstallationRecord(
                id,
                LoungeType.ROULETTE_TABLE,
                UUID.randomUUID(),
                "world",
                x,
                64,
                z,
                Facing.SOUTH,
                FeltTheme.GREEN,
                true,
                1_000L,
                1_000L);
    }

    private record StubPlayer(Player player, List<String> actionBars, AtomicInteger particleCount) {
        String lastActionBar() {
            return actionBars.isEmpty() ? "" : actionBars.get(actionBars.size() - 1);
        }
    }

    private static World createStubWorld(String name) {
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

    private static StubPlayer createStubPlayer(UUID id, String name, Location eyeLocation) {
        return createStubPlayer(id, name, eyeLocation, GameMode.SURVIVAL, false);
    }

    private static StubPlayer createStubPlayer(
            UUID id, String name, Location eyeLocation, GameMode gameMode, boolean dead) {
        List<String> actionBars = new ArrayList<>();
        AtomicInteger particleCount = new AtomicInteger();
        World world = eyeLocation != null ? eyeLocation.getWorld() : null;
        Player proxy = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, method, args) -> {
                    String m = method.getName();
                    return switch (m) {
                        case "getUniqueId" -> id;
                        case "getName" -> name;
                        case "isOnline" -> true;
                        case "isDead" -> dead;
                        case "getGameMode" -> gameMode;
                        case "getWorld" -> world;
                        case "getEyeLocation", "getLocation" -> eyeLocation;
                        case "sendActionBar" -> {
                            if (args != null && args.length > 0 && args[0] instanceof Component c) {
                                actionBars.add(PlainTextComponentSerializer.plainText().serialize(c));
                            }
                            yield null;
                        }
                        case "spawnParticle" -> {
                            particleCount.incrementAndGet();
                            yield null;
                        }
                        case "hasPermission" -> false;
                        case "equals" -> args != null && args.length == 1 && p == args[0];
                        case "hashCode" -> id.hashCode();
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
                    };
                });
        return new StubPlayer(proxy, actionBars, particleCount);
    }

    @Test
    void chipDenominationCyclesThroughAllFiveAndResetsOnQuit(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("roulette-chip.db"), 0)) {
            RouletteManager manager = new RouletteManager(null, LoungeConfig.defaults(), db, stubLedger(), new Random(1L));
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();

            assertEquals(100L, manager.selectedChipCoins(null));
            assertEquals(100L, manager.cycleChipDenomination(null));
            assertEquals(100L, manager.selectedChipCoins(alice));
            assertEquals(100L, manager.selectedChipCoins(bob));

            assertEquals(500L, manager.cycleChipDenomination(alice));
            assertEquals(500L, manager.selectedChipCoins(alice));
            assertEquals(100L, manager.selectedChipCoins(bob));

            assertEquals(1_000L, manager.cycleChipDenomination(alice));
            assertEquals(5_000L, manager.cycleChipDenomination(alice));
            assertEquals(10_000L, manager.cycleChipDenomination(alice));
            assertEquals(100L, manager.cycleChipDenomination(alice));

            assertEquals(500L, manager.cycleChipDenomination(alice));
            manager.handlePlayerQuit(alice);
            assertEquals(100L, manager.selectedChipCoins(alice));
        }
    }

    @Test
    void aggregateSpotTotalsSumsAcrossAllSeatsAndHandlesNullOrEmpty() {
        assertTrue(RouletteManager.aggregateSpotTotals(null).isEmpty());

        RouletteTableEngine engine = new RouletteTableEngine();
        assertTrue(RouletteManager.aggregateSpotTotals(engine).isEmpty());

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        assertTrue(engine.seatPlayer(p1, "Alice", true, 50_000L).ok());
        assertTrue(engine.seatPlayer(p2, "Bob", true, 50_000L).ok());

        assertTrue(engine.placeBet(p1, "RED", 1_000L, 0L, 0L).ok());
        assertTrue(engine.placeBet(p1, "S_17", 500L, 0L, 0L).ok());
        assertTrue(engine.placeBet(p2, "RED", 5_000L, 0L, 0L).ok());
        assertTrue(engine.placeBet(p2, "BLACK", 100L, 0L, 0L).ok());

        Map<String, Long> totals = RouletteManager.aggregateSpotTotals(engine);
        assertEquals(3, totals.size());
        assertEquals(6_000L, totals.get("RED"));
        assertEquals(500L, totals.get("S_17"));
        assertEquals(100L, totals.get("BLACK"));
    }

    @Test
    void worldInteractSupportsFeltBetRemoveChipCycleWheelSpinUndoRebetAndModeToggle(@TempDir Path tempDir)
            throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("roulette-world.db"), 0)) {
            RouletteManager manager = new RouletteManager(null, LoungeConfig.defaults(), db, stubLedger(), new Random(42L));
            InstallationRecord table = sampleRoulette("rl-1", 10, 20);
            UUID aliceId = UUID.randomUUID();
            StubPlayer alice = createStubPlayer(aliceId, "Alice", new Location(null, 10.5, 66.5, 22.0, 180f, 45f));

            RouletteBetSpot spot17 = RouletteBetSpot.requireById("S_17");
            AimResult aimFelt17 = new AimResult(HitZone.FELT, 0.55, -0.12, spot17, 1.8);
            AimResult aimChipRack = new AimResult(HitZone.CHIP_RACK, 0.50, -0.55, null, 1.9);
            AimResult aimWheel = new AimResult(HitZone.WHEEL, -0.90, 0.0, null, 2.0);
            AimResult aimNone = new AimResult(HitZone.NONE, 0.0, 0.0, null, Double.POSITIVE_INFINITY);

            // Right-click FELT while unseated -> auto-seat in safe practice mode + place 100C bet
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimFelt17, false));
            TableRuntime rt = manager.runtimeForInstall(table.id()).orElseThrow();
            PlayerSeat seat = rt.engine().seat(aliceId).orElseThrow();
            assertTrue(seat.practiceMode());
            assertEquals(100L, seat.stagedBets().get("S_17"));

            // Right-click CHIP_RACK -> cycle 100 -> 500
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimChipRack, false));
            assertEquals(500L, manager.selectedChipCoins(aliceId));

            // Right-click FELT again -> adds 500C (total 600C)
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimFelt17, false));
            assertEquals(600L, seat.stagedBets().get("S_17"));

            // Left-click FELT -> removes selected 500C (remaining 100C)
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimFelt17, true));
            assertEquals(100L, seat.stagedBets().get("S_17"));

            // Left-click WHEEL with staged bets > 0 -> undoBet restores 600C
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimWheel, true));
            assertEquals(600L, seat.stagedBets().get("S_17"));

            // Right-click WHEEL while seated with bets -> starts spin
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimWheel, false));
            assertEquals(Phase.SPINNING, rt.engine().phase());

            // Advance ticks until spin finishes
            int totalTicks = rt.spinTotalTicks();
            for (int i = 0; i < totalTicks; i++) {
                manager.tick();
            }
            assertEquals(Phase.RESULT, rt.engine().phase());
            assertEquals(0L, seat.totalStagedCoins());

            // Left-click WHEEL with 0 staged bets -> rebet restores 600C
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimWheel, true));
            assertEquals(Phase.BETTING, rt.engine().phase());
            assertEquals(600L, seat.stagedBets().get("S_17"));

            // Left-click CHIP_RACK while seated -> toggles practiceMode (true -> false -> true)
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimChipRack, true));
            assertFalse(seat.practiceMode());
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimChipRack, true));
            assertTrue(seat.practiceMode());

            // NONE zone guidance (right click mentions Shift+右クリックでテーブル設定, left click mentions Shift+左クリック)
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimNone, false));
            assertTrue(alice.lastActionBar().contains("Shift+右クリックでテーブル設定"));
            assertFalse(alice.lastActionBar().contains("2D画面"));
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimNone, true));
            assertTrue(alice.lastActionBar().contains("Shift+左クリック"));
        }
    }

    @Test
    void worldInteractHandlesUnseatedWheelAndChipRackAndEnforcesCrossTableExclusion(@TempDir Path tempDir)
            throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("roulette-excl.db"), 0)) {
            RouletteManager manager = new RouletteManager(null, LoungeConfig.defaults(), db, stubLedger(), new Random(7L));
            InstallationRecord table1 = sampleRoulette("rl-1", 10, 20);
            InstallationRecord table2 = sampleRoulette("rl-2", 30, 40);

            UUID p1Id = UUID.randomUUID();
            UUID p2Id = UUID.randomUUID();
            StubPlayer p1 = createStubPlayer(p1Id, "P1", new Location(null, 10.5, 66.5, 22.0));
            StubPlayer p2 = createStubPlayer(p2Id, "P2", new Location(null, 10.5, 66.5, 22.0));

            AimResult aimWheel = new AimResult(HitZone.WHEEL, -0.90, 0.0, null, 2.0);
            AimResult aimChipRack = new AimResult(HitZone.CHIP_RACK, 0.50, -0.55, null, 1.9);
            AimResult aimFeltRed = new AimResult(HitZone.FELT, 0.50, 0.30, RouletteBetSpot.requireById("RED"), 1.8);

            // Unseated right-click WHEEL -> seats in practice mode with guidance (does not spin)
            assertTrue(manager.handleWorldInteractWithAim(p1.player(), table1, aimWheel, false));
            TableRuntime rt1 = manager.runtimeForInstall(table1.id()).orElseThrow();
            assertTrue(rt1.engine().isSeated(p1Id));
            assertTrue(rt1.engine().seat(p1Id).orElseThrow().practiceMode());
            assertEquals(Phase.BETTING, rt1.engine().phase());
            assertTrue(p1.lastActionBar().contains("スピン開始"));

            // Unseated left-click CHIP_RACK -> seats in practice mode with guidance
            assertTrue(manager.handleWorldInteractWithAim(p2.player(), table1, aimChipRack, true));
            assertTrue(rt1.engine().isSeated(p2Id));
            assertTrue(rt1.engine().seat(p2Id).orElseThrow().practiceMode());

            // Cross-table exclusion on both right-click and left-click
            assertTrue(manager.handleWorldInteractWithAim(p1.player(), table2, aimFeltRed, false));
            assertTrue(manager.runtimeForInstall(table2.id()).isEmpty());
            assertTrue(p1.lastActionBar().contains("別のルーレットテーブルに着席中"));

            assertTrue(manager.handleWorldInteractWithAim(p1.player(), table2, aimChipRack, true));
            assertTrue(manager.runtimeForInstall(table2.id()).isEmpty());
            assertTrue(p1.lastActionBar().contains("別のルーレットテーブルに着席中"));

            assertNotNull(manager.activeInstallIdForPlayer(p1Id));
            assertEquals(table1.id(), manager.activeInstallIdForPlayer(p1Id));
        }
    }

    @Test
    void tickAimHudSkipsExternalMatchSpectatorAndDeadPlayers(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("roulette-hud-filter.db"), 0)) {
            RouletteManager manager = new RouletteManager(null, LoungeConfig.defaults(), db, stubLedger(), new Random(11L));
            InstallationRecord table = sampleRoulette("rl-hud-1", 10, 20);
            World world = createStubWorld("world");
            Vec3 feltPoint = LoungeGeometry.rouletteLocalToWorld(table.origin(), table.facing(), 0.55, 0.0, 0.0);
            Location lookingAtFelt = new Location(world, feltPoint.x(), feltPoint.y() + 1.5, feltPoint.z(), 0f, 90f);

            UUID normalId = UUID.randomUUID();
            UUID externalId = UUID.randomUUID();
            UUID spectatorId = UUID.randomUUID();
            UUID deadId = UUID.randomUUID();

            StubPlayer normal = createStubPlayer(normalId, "Normal", lookingAtFelt, GameMode.SURVIVAL, false);
            StubPlayer external = createStubPlayer(externalId, "BilliardPlayer", lookingAtFelt, GameMode.SURVIVAL, false);
            StubPlayer spectator = createStubPlayer(spectatorId, "Spectator", lookingAtFelt, GameMode.SPECTATOR, false);
            StubPlayer dead = createStubPlayer(deadId, "Dead", lookingAtFelt, GameMode.SURVIVAL, true);

            // Register table runtime & aim cache via seatOrOpen
            assertTrue(manager.seatOrOpen(normal.player(), table, true).ok());
            manager.setExternalMatchCheck(id -> externalId.equals(id));

            manager.tickAimHudForPlayers(
                    List.of(normal.player(), external.player(), spectator.player(), dead.player()),
                    true);

            // Normal player receives both ActionBar and particle highlight
            assertEquals(1, normal.actionBars().size());
            assertTrue(normal.lastActionBar().contains("右:ベット"));
            assertEquals(1, normal.particleCount().get());

            // P1-2: External match participant receives neither ActionBar nor particle
            assertTrue(external.actionBars().isEmpty());
            assertEquals(0, external.particleCount().get());

            // P1-3: Spectator and dead players receive neither ActionBar nor particle
            assertTrue(spectator.actionBars().isEmpty());
            assertEquals(0, spectator.particleCount().get());
            assertTrue(dead.actionBars().isEmpty());
            assertEquals(0, dead.particleCount().get());
        }
    }

    @Test
    void tickAimHudSuppressesActionBarAfterInteractWhileKeepingParticlesAndResultPhaseParticles(@TempDir Path tempDir)
            throws Exception {
        try (LoungeDatabase db = new LoungeDatabase(tempDir.resolve("roulette-hud-suppress.db"), 0)) {
            RouletteManager manager = new RouletteManager(null, LoungeConfig.defaults(), db, stubLedger(), new Random(19L));
            InstallationRecord table = sampleRoulette("rl-hud-2", 10, 20);
            World world = createStubWorld("world");
            Vec3 feltPoint = LoungeGeometry.rouletteLocalToWorld(table.origin(), table.facing(), 0.55, 0.0, 0.0);
            Location lookingAtFelt = new Location(world, feltPoint.x(), feltPoint.y() + 1.5, feltPoint.z(), 0f, 90f);

            UUID aliceId = UUID.randomUUID();
            StubPlayer alice = createStubPlayer(aliceId, "Alice", lookingAtFelt, GameMode.SURVIVAL, false);
            AimResult aimFelt = new AimResult(HitZone.FELT, 0.55, 0.0, RouletteBetSpot.requireById("S_17"), 1.5);
            AimResult aimWheel = new AimResult(HitZone.WHEEL, -0.90, 0.0, null, 1.8);

            // P2-1: Right-click FELT sends feedback ActionBar and starts 1800ms suppression window
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimFelt, false));
            assertEquals(1, alice.actionBars().size());
            String feedbackBar = alice.lastActionBar();

            // Immediately ticking aim HUD must NOT overwrite ActionBar, but MUST still spawn felt particle
            manager.tickAimHudForPlayers(List.of(alice.player()), true);
            assertEquals(1, alice.actionBars().size());
            assertEquals(feedbackBar, alice.lastActionBar());
            assertEquals(1, alice.particleCount().get());

            // P2-2: Spin to Phase.RESULT and verify particle guide still spawns in Phase.RESULT
            assertTrue(manager.handleWorldInteractWithAim(alice.player(), table, aimWheel, false));
            TableRuntime rt = manager.runtimeForInstall(table.id()).orElseThrow();
            int totalTicks = rt.spinTotalTicks();
            for (int i = 0; i < totalTicks; i++) {
                manager.tick();
            }
            assertEquals(Phase.RESULT, rt.engine().phase());

            int particlesBeforeResult = alice.particleCount().get();
            manager.tickAimHudForPlayers(List.of(alice.player()), true);
            assertEquals(particlesBeforeResult + 1, alice.particleCount().get());

            // handlePlayerQuit clears suppression state cleanly
            manager.handlePlayerQuit(aliceId);
            int barsBeforeAfterQuit = alice.actionBars().size();
            manager.tickAimHudForPlayers(List.of(alice.player()), false);
            assertEquals(barsBeforeAfterQuit + 1, alice.actionBars().size());
        }
    }
}
