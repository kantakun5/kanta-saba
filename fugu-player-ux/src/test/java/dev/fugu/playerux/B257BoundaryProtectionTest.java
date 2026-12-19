package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * B-257 regression coverage for the player-ux boundary lane: protected-world guard, pet
 * call/revive and auto-collect denial, and RTP/mirror pre-charge + post-charge decisions
 * (G5-M18-03 / G5-M18-05).
 */
class B257BoundaryProtectionTest {

    private static Object defaultReturn(Class<?> type) {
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
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static Player playerInWorld(UUID playerId, String worldName) {
        World world =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getName" -> worldName;
                                            case "getEnvironment" -> World.Environment.NORMAL;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getWorld" -> world;
                                    case "getUniqueId" -> playerId;
                                    case "isOnline" -> true;
                                    case "isDead" -> false;
                                    case "getName" -> "Tester";
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    @Test
    void protectedWorldNamesFailClosedOnUnknownWorlds() {
        assertTrue(BoundaryWorldGuard.isProtectedWorldName("fugu_raid"));
        assertTrue(BoundaryWorldGuard.isProtectedWorldName("FUGU_RAID"));
        assertTrue(BoundaryWorldGuard.isProtectedWorldName("fugu_hunt_arena"));
        assertFalse(BoundaryWorldGuard.isProtectedWorldName("world"));
        assertFalse(BoundaryWorldGuard.isProtectedWorldName("fugu_hunt_arena_2"));
        assertTrue(BoundaryWorldGuard.isProtectedWorldName(null));
        assertTrue(BoundaryWorldGuard.isProtectedWorldName("  "));
        assertTrue(BoundaryWorldGuard.isBoundaryBlocked(null));
    }

    @Test
    void rtpPostChargeBoundaryChangeRefundsInsteadOfTeleporting() {
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_BOUNDARY,
                RtpService.decidePostCharge(true, true, false, false, true, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_BOUNDARY,
                RtpService.decidePostCharge(true, true, false, false, true, true, false));
        assertEquals(
                RtpService.PostChargeOutcome.FAILED_CHARGE,
                RtpService.decidePostCharge(false, true, false, false, true, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_OFFLINE,
                RtpService.decidePostCharge(true, false, false, false, true, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.TELEPORT,
                RtpService.decidePostCharge(true, true, false, false, false, true, true));
        // Legacy overload keeps its previous meaning (no boundary information).
        assertEquals(
                RtpService.PostChargeOutcome.TELEPORT,
                RtpService.decidePostCharge(true, true, false, false, true, true));
    }

    @Test
    void mirrorPostChargeBoundaryChangeRefundsInsteadOfTeleporting() {
        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_BOUNDARY,
                MirrorService.decidePostCharge(true, true, false, false, true, false, true));
        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_BOUNDARY,
                MirrorService.decidePostCharge(true, true, false, false, true, true, true));
        assertEquals(
                MirrorService.PostChargeOutcome.FAILED_CHARGE,
                MirrorService.decidePostCharge(false, true, false, false, true, false, true));
        assertEquals(
                MirrorService.PostChargeOutcome.TELEPORT,
                MirrorService.decidePostCharge(true, true, false, false, false, false, true));
        assertEquals(
                MirrorService.PostChargeOutcome.TELEPORT,
                MirrorService.decidePostCharge(true, true, false, false, false, true));
    }

    @Test
    void autoCollectAllowsOnlyLegitimateOverworldDrops() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        assertTrue(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, null, null, true, 0, Set.of(), Set.of()));
        assertTrue(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, owner, owner, true, 15, Set.of(), Set.of()));
        assertTrue(
                PetRpgService.isAutoCollectAllowed(
                        "world",
                        owner,
                        null,
                        null,
                        true,
                        0,
                        Set.of("fugu_raid:artifact_id"),
                        Set.of()),
                "an extracted artifact on the ground is a legitimate overworld recovery");

        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "fugu_raid", owner, null, null, true, 0, Set.of(), Set.of()),
                "nothing auto-collects inside the raid (unstamped loot must stay on ground)");
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "fugu_hunt_arena", owner, null, null, true, 0, Set.of(), Set.of()));
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        null, owner, null, null, true, 0, Set.of(), Set.of()));
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world",
                        owner,
                        null,
                        null,
                        true,
                        0,
                        Set.of("fugu_raid:raid_loot"),
                        Set.of()),
                "unsettled raid loot must never auto-collect");
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world",
                        owner,
                        null,
                        null,
                        true,
                        0,
                        Set.of("fugu_raid:raid_run_id"),
                        Set.of()),
                "another run's loot must never auto-collect");
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world",
                        owner,
                        null,
                        null,
                        true,
                        0,
                        Set.of(),
                        Set.of("fugu_raid:raid_drop_owner")),
                "raid self-drop ownership on the entity must never auto-collect");
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, other, null, true, 0, Set.of(), Set.of()));
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, null, other, true, 0, Set.of(), Set.of()));
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, null, null, false, 0, Set.of(), Set.of()));
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, null, null, true, 16, Set.of(), Set.of()));
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, null, null, true, 0, null, Set.of()),
                "unconfirmable stack protection data must fail closed");
        assertFalse(
                PetRpgService.isAutoCollectAllowed(
                        "world", owner, null, null, true, 0, Set.of(), null));
    }

    @Test
    void petCallAndReviveDeniedInProtectedWorlds() {
        PetRpgService service = new PetRpgService(null, null, null, null, null, null, null);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();

        Player raidPlayer = playerInWorld(ownerId, "fugu_raid");
        PetRpgService.ActionResult call = service.callPet(raidPlayer, petId);
        assertFalse(call.success());
        assertEquals(BoundaryWorldGuard.PET_CALL_DENIED, call.message());

        PetRpgService.ActionResult revive = service.revivePet(raidPlayer, petId);
        assertFalse(revive.success());
        assertEquals(BoundaryWorldGuard.PET_REVIVE_DENIED, revive.message());

        Player arenaPlayer = playerInWorld(ownerId, "fugu_hunt_arena");
        assertEquals(BoundaryWorldGuard.PET_CALL_DENIED, service.callPet(arenaPlayer, petId).message());
    }

    private static final class StubRuntime implements PlayerUxHubPanelProvider.RuntimePort {
        boolean raidBlocked = false;
        final AtomicInteger rtpExecs = new AtomicInteger();
        final AtomicInteger mirrorExecs = new AtomicInteger();

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isPrimaryThread() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public PlayerUxHubPanelProvider.Access checkAccess(UUID playerId, String permission) {
            return PlayerUxHubPanelProvider.Access.ALLOWED;
        }

        @Override
        public String playerWorldName(UUID playerId) {
            return "world";
        }

        @Override
        public org.bukkit.Location playerLocation(UUID playerId) {
            return null;
        }

        @Override
        public List<DeathLocationStore.Entry> recentDeaths(UUID playerId) {
            return List.of();
        }

        @Override
        public void sendDeathCopyLine(
                UUID playerId, int index, DeathLocationStore.Entry entry, long nowMs) {}

        @Override
        public boolean openDeathKeep(UUID playerId) {
            return false;
        }

        @Override
        public PlayerUxHubPanelProvider.RtpSnapshot captureRtp(UUID playerId) {
            return new PlayerUxHubPanelProvider.RtpSnapshot(
                    250_000L, 500_000L, 0L, true, "Overworld", false, raidBlocked, 500, 3000);
        }

        @Override
        public void executeRtp(UUID playerId) {
            rtpExecs.incrementAndGet();
        }

        @Override
        public PlayerUxHubPanelProvider.MirrorSnapshot captureMirror(UUID playerId) {
            return new PlayerUxHubPanelProvider.MirrorSnapshot(
                    150_000L,
                    500_000L,
                    0L,
                    3000L,
                    true,
                    "Overworld",
                    10,
                    64,
                    -20,
                    false,
                    raidBlocked);
        }

        @Override
        public void executeMirror(UUID playerId) {
            mirrorExecs.incrementAndGet();
        }

        @Override
        public String formatCoin(long minor) {
            return CoinText.format(minor, 2);
        }
    }

    @Test
    void hubPanelRtpDriftReportsStartNotSuccessAndBoundaryBlocksExecution() throws Exception {
        StubRuntime runtime = new StubRuntime();
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(runtime);
        UUID playerId = UUID.randomUUID();

        HubPanelView started =
                provider
                        .act(HubPanelRequest.action(playerId, "Taro", "rtp", "exec_rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, runtime.rtpExecs.get());
        assertTrue(started.notice().contains("開始"), started.notice());
        assertFalse(started.notice().contains("実行しました"), started.notice());

        runtime.raidBlocked = true;
        HubPanelView blocked =
                provider
                        .act(HubPanelRequest.action(playerId, "Taro", "rtp", "exec_rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, runtime.rtpExecs.get(), "a blocked panel must not reach RTP/charge");
        assertEquals(HubPanelView.TONE_DANGER, blocked.noticeTone());
        assertTrue(blocked.notice().contains("レイド"), blocked.notice());

        HubPanelView mirrorBlocked =
                provider
                        .act(HubPanelRequest.action(playerId, "Taro", "mirror", "exec_mirror"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(0, runtime.mirrorExecs.get());
        assertTrue(mirrorBlocked.notice().contains("レイド"), mirrorBlocked.notice());
    }
}
