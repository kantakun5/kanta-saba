package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

final class PlayerUxHubPanelProviderTest {
    private static final class FakeRuntime implements PlayerUxHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwOnSchedule = false;
        boolean throwOnCapture = false;
        PlayerUxHubPanelProvider.Access access = PlayerUxHubPanelProvider.Access.ALLOWED;
        final Map<String, PlayerUxHubPanelProvider.Access> permAccess = new HashMap<>();
        String worldName = "world";
        Location playerLoc;
        List<DeathLocationStore.Entry> deaths = new ArrayList<>();
        final List<Integer> sentCopyIndices = new ArrayList<>();
        boolean deathKeepOpenResult = true;
        final AtomicInteger openedDeathKeep = new AtomicInteger();
        PlayerUxHubPanelProvider.RtpSnapshot rtpSnap =
                new PlayerUxHubPanelProvider.RtpSnapshot(
                        250_000L, 500_000L, 0L, true, "Overworld", false, false, 500, 3000);
        final AtomicInteger rtpExecs = new AtomicInteger();
        PlayerUxHubPanelProvider.MirrorSnapshot mirrorSnap =
                new PlayerUxHubPanelProvider.MirrorSnapshot(
                        150_000L, 500_000L, 0L, 3000L, true, "Overworld", 10, 64, -20, false,
                        false);
        final AtomicInteger mirrorExecs = new AtomicInteger();

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void scheduleSync(Runnable task) {
            if (throwOnSchedule) {
                throw new IllegalStateException("scheduler stopped");
            }
            task.run();
        }

        @Override
        public PlayerUxHubPanelProvider.Access checkAccess(UUID playerId, String permission) {
            return permAccess.getOrDefault(permission, access);
        }

        @Override
        public String playerWorldName(UUID playerId) {
            return worldName;
        }

        @Override
        public Location playerLocation(UUID playerId) {
            return playerLoc;
        }

        @Override
        public List<DeathLocationStore.Entry> recentDeaths(UUID playerId) {
            return deaths;
        }

        @Override
        public void sendDeathCopyLine(
                UUID playerId, int index, DeathLocationStore.Entry entry, long nowMs) {
            sentCopyIndices.add(index);
        }

        @Override
        public boolean openDeathKeep(UUID playerId) {
            openedDeathKeep.incrementAndGet();
            return deathKeepOpenResult;
        }

        @Override
        public PlayerUxHubPanelProvider.RtpSnapshot captureRtp(UUID playerId) {
            if (throwOnCapture) {
                throw new AssertionError("unexpected error");
            }
            return rtpSnap;
        }

        @Override
        public void executeRtp(UUID playerId) {
            rtpExecs.incrementAndGet();
        }

        @Override
        public PlayerUxHubPanelProvider.MirrorSnapshot captureMirror(UUID playerId) {
            return mirrorSnap;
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

    private static void assertValidTokens(HubPanelView view) {
        for (var section : view.sections()) {
            for (var row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(
                            row.actionId().matches("[a-z0-9_]{1,32}"),
                            "bad row.actionId: " + row.actionId());
                }
            }
        }
        for (var action : view.actions()) {
            assertTrue(
                    action.id().matches("[a-z0-9_]{1,32}"), "bad action.id: " + action.id());
        }
    }

    @Test
    void providerSupportsOnlyDeathCoordsRtpMirrorAndExcludesPet() throws Exception {
        FakeRuntime rt = new FakeRuntime();
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        assertEquals(Set.of("deathcoords", "rtp", "mirror"), provider.supportedEntryIds());
        assertFalse(provider.supportedEntryIds().contains("pet"));

        UUID p = UUID.randomUUID();
        HubPanelView petView =
                provider.inspect(HubPanelRequest.inspect(p, "Taro", "pet"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("未対応", petView.statusBadge());

        for (String entry : provider.supportedEntryIds()) {
            rt.access = PlayerUxHubPanelProvider.Access.DENIED;
            HubPanelView denied =
                    provider.inspect(HubPanelRequest.inspect(p, "Taro", entry))
                            .get(1, TimeUnit.SECONDS);
            assertEquals("権限なし", denied.statusBadge());
            assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());

            rt.access = PlayerUxHubPanelProvider.Access.OFFLINE;
            HubPanelView offline =
                    provider.inspect(HubPanelRequest.inspect(p, "Taro", entry))
                            .get(1, TimeUnit.SECONDS);
            assertEquals("オフライン", offline.statusBadge());
        }

        rt.access = PlayerUxHubPanelProvider.Access.ALLOWED;
        rt.primaryThread = false;
        rt.throwOnSchedule = true;
        HubPanelView stopped =
                provider.inspect(HubPanelRequest.inspect(p, "Taro", "rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", stopped.statusBadge());

        // Throwable inside handler must complete instead of hanging (both async and primary)
        rt.throwOnSchedule = false;
        rt.throwOnCapture = true;
        HubPanelView asyncErr =
                provider.inspect(HubPanelRequest.inspect(p, "Taro", "rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", asyncErr.statusBadge());

        rt.primaryThread = true;
        HubPanelView syncErr =
                provider.act(HubPanelRequest.action(p, "Taro", "rtp", "exec_rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", syncErr.statusBadge());
    }

    @Test
    void deathCoordsCopyAndOpenDeathKeepActionsWork() throws Exception {
        FakeRuntime rt = new FakeRuntime();
        rt.deaths =
                List.of(
                        new DeathLocationStore.Entry(
                                "world",
                                "Overworld",
                                100.5,
                                64.0,
                                -40.2,
                                System.currentTimeMillis() - 60_000L),
                        new DeathLocationStore.Entry(
                                "world_nether",
                                "Nether",
                                12.0,
                                40.0,
                                8.0,
                                System.currentTimeMillis() - 120_000L));
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(p, "Taro", "deathcoords"))
                        .get(1, TimeUnit.SECONDS);
        assertValidTokens(view);
        assertFalse(view.refreshDashboard());
        assertEquals(2, view.sections().get(0).rows().size());
        assertEquals("copy_0", view.sections().get(0).rows().get(0).actionId());
        assertEquals("copy_1", view.sections().get(0).rows().get(1).actionId());

        HubPanelView afterCopy =
                provider.act(HubPanelRequest.action(p, "Taro", "deathcoords", "copy_1"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(List.of(1), rt.sentCopyIndices);
        assertEquals(HubPanelView.TONE_OK, afterCopy.noticeTone());

        // Missing fugu.deathkeep.use blocks open_deathkeep without invoking DeathKeepGui
        rt.permAccess.put(PlayerUxHubPanelProvider.PERM_DEATHKEEP, PlayerUxHubPanelProvider.Access.DENIED);
        HubPanelView deniedDk =
                provider.act(HubPanelRequest.action(p, "Taro", "deathcoords", "open_deathkeep"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(0, rt.openedDeathKeep.get());
        assertEquals(HubPanelView.TONE_DANGER, deniedDk.noticeTone());
        assertTrue(deniedDk.notice().contains(PlayerUxHubPanelProvider.PERM_DEATHKEEP));
        rt.permAccess.remove(PlayerUxHubPanelProvider.PERM_DEATHKEEP);

        HubPanelView opened =
                provider.act(HubPanelRequest.action(p, "Taro", "deathcoords", "open_deathkeep"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, rt.openedDeathKeep.get());
        assertEquals(HubPanelView.TONE_OK, opened.noticeTone());

        rt.deathKeepOpenResult = false;
        HubPanelView noEscrow =
                provider.act(HubPanelRequest.action(p, "Taro", "deathcoords", "open_deathkeep"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(2, rt.openedDeathKeep.get());
        assertEquals(HubPanelView.TONE_WARN, noEscrow.noticeTone());
    }

    @Test
    void rtpAndMirrorOnlyExecuteOnExplicitConfirmAction() throws Exception {
        FakeRuntime rt = new FakeRuntime();
        PlayerUxHubPanelProvider provider = new PlayerUxHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        HubPanelView rtpInspect =
                provider.inspect(HubPanelRequest.inspect(p, "Taro", "rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertValidTokens(rtpInspect);
        assertFalse(rtpInspect.refreshDashboard());
        assertEquals(0, rt.rtpExecs.get());
        assertTrue(
                rtpInspect.actions().stream()
                        .anyMatch(a -> "exec_rtp".equals(a.id()) && a.enabled()));
        HubPanelView rtpExecuted =
                provider.act(HubPanelRequest.action(p, "Taro", "rtp", "exec_rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, rt.rtpExecs.get());
        assertTrue(rtpExecuted.refreshDashboard());

        // Raid blocked -> disabled, does not execute, does not refresh dashboard
        rt.rtpSnap =
                new PlayerUxHubPanelProvider.RtpSnapshot(
                        250_000L, 500_000L, 0L, true, "Overworld", false, true, 500, 3000);
        HubPanelView rtpBlocked =
                provider.act(HubPanelRequest.action(p, "Taro", "rtp", "exec_rtp"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, rt.rtpExecs.get());
        assertFalse(rtpBlocked.refreshDashboard());
        assertEquals(HubPanelView.TONE_DANGER, rtpBlocked.noticeTone());

        HubPanelView mirrorInspect =
                provider.inspect(HubPanelRequest.inspect(p, "Taro", "mirror"))
                        .get(1, TimeUnit.SECONDS);
        assertValidTokens(mirrorInspect);
        assertFalse(mirrorInspect.refreshDashboard());
        assertEquals(0, rt.mirrorExecs.get());
        assertTrue(mirrorInspect.sections().get(0).rows().get(0).value().contains("ベッド"));
        HubPanelView mirrorExecuted =
                provider.act(HubPanelRequest.action(p, "Taro", "mirror", "exec_mirror"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, rt.mirrorExecs.get());
        assertTrue(mirrorExecuted.refreshDashboard());
    }

    @Test
    void safeBalanceMinorDegradesToUnknownOnExceptions() {
        assertEquals(123_456L, PlayerUxHubPanelProvider.safeBalanceMinor(() -> Optional.of(123_456L)));
        assertEquals(-1L, PlayerUxHubPanelProvider.safeBalanceMinor(Optional::empty));
        assertEquals(
                -1L,
                PlayerUxHubPanelProvider.safeBalanceMinor(
                        () -> {
                            throw new IllegalStateException("sqlite busy");
                        }));
        assertEquals(
                -1L,
                PlayerUxHubPanelProvider.safeBalanceMinor(
                        () -> {
                            throw new LinkageError("core api mismatch");
                        }));
    }
}
