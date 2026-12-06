package dev.fugu.jukebox.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.jukebox.cmd.JukeboxCommand;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

final class JukeboxHubPanelProviderTest {
    private static final Pattern SAFE_WIRE_ACTION_ID = Pattern.compile("^[a-z0-9_]{1,32}$");

    private static final class StubRuntime implements JukeboxHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwScheduler;
        boolean throwInSnapshot;
        boolean online = true;
        boolean hasUsePerm = true;
        boolean adminOrOp = true;
        boolean allowSync = true;
        boolean openUiSuccess = true;

        UUID syncHostUuid;
        String syncHostName = "";
        String syncTrackTitle = "";
        String syncTrackArtist = "";
        String syncSpatialMode = JukeboxProtocol.SPATIAL_MODE_NONE;
        boolean syncPaused;
        int myListenersCount;
        List<JukeboxProtocol.SyncTarget> targets = new ArrayList<>();

        List<JukeboxHubPanelProvider.OpSessionRow> opSessions = new ArrayList<>();
        int registeredCount = 3;
        List<String> activeJobIds = new ArrayList<>();
        String mediaModeLabel = "GATEWAY";
        long totalUsedBytes = 12_582_912L;
        List<JukeboxHubPanelProvider.OpRecoveryRow> recoveryList = new ArrayList<>();

        final List<String> openedTabs = new ArrayList<>();
        int reloadCalls;
        int cleanupCalls;
        int cleanupReturnCount = 4;
        final List<String> cancelledJobs = new ArrayList<>();
        boolean rejectNextListen;

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            if (throwScheduler) {
                throw new IllegalStateException("scheduler unavailable");
            }
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public boolean hasUsePermission(UUID playerId) {
            return hasUsePerm;
        }

        @Override
        public boolean isAdminOrOp(UUID playerId) {
            return adminOrOp;
        }

        @Override
        public boolean openUi(UUID playerId, String tab) {
            if (!openUiSuccess) {
                return false;
            }
            openedTabs.add(tab);
            return true;
        }

        @Override
        public JukeboxHubPanelProvider.SyncStartOutcome startSyncListen(UUID playerId, UUID hostUuid) {
            if (rejectNextListen) {
                return new JukeboxHubPanelProvider.SyncStartOutcome(false, "", "相手プレイヤーは同期聴取を許可していません");
            }
            for (JukeboxProtocol.SyncTarget target : targets) {
                if (target.playerUuid().equals(hostUuid.toString())
                        || target.ownerUuid().equals(hostUuid.toString())) {
                    syncHostUuid = UUID.fromString(target.ownerUuid());
                    syncHostName = target.ownerName();
                    syncTrackTitle = target.title();
                    syncTrackArtist = target.artist();
                    syncSpatialMode = target.inRange3d()
                            ? JukeboxProtocol.SPATIAL_MODE_3D
                            : JukeboxProtocol.SPATIAL_MODE_2D;
                    return new JukeboxHubPanelProvider.SyncStartOutcome(true, syncHostName, "");
                }
            }
            return new JukeboxHubPanelProvider.SyncStartOutcome(false, "", "相手プレイヤーは現在ジュークボックスを再生していません");
        }

        @Override
        public boolean stopSyncListen(UUID playerId) {
            if (syncHostUuid == null) {
                return false;
            }
            syncHostUuid = null;
            syncHostName = "";
            syncTrackTitle = "";
            syncTrackArtist = "";
            syncSpatialMode = JukeboxProtocol.SPATIAL_MODE_NONE;
            return true;
        }

        @Override
        public boolean toggleAllowSyncListen(UUID playerId) {
            allowSync = !allowSync;
            return allowSync;
        }

        @Override
        public JukeboxHubPanelProvider.SyncSnapshot readSyncSnapshot(UUID playerId) {
            if (throwInSnapshot) {
                throw new IllegalStateException("boom");
            }
            return new JukeboxHubPanelProvider.SyncSnapshot(
                    allowSync,
                    syncHostUuid,
                    syncHostName,
                    syncTrackTitle,
                    syncTrackArtist,
                    syncSpatialMode,
                    syncPaused,
                    null,
                    myListenersCount,
                    List.copyOf(targets));
        }

        @Override
        public void reloadConfig() {
            reloadCalls++;
        }

        @Override
        public int cleanupDisplays() {
            cleanupCalls++;
            return cleanupReturnCount;
        }

        @Override
        public boolean cancelJob(String jobId) {
            cancelledJobs.add(jobId);
            return activeJobIds.remove(jobId);
        }

        @Override
        public JukeboxHubPanelProvider.OpSnapshot readOpSnapshot() {
            if (throwInSnapshot) {
                throw new IllegalStateException("boom");
            }
            return new JukeboxHubPanelProvider.OpSnapshot(
                    List.copyOf(opSessions),
                    registeredCount,
                    List.copyOf(activeJobIds),
                    mediaModeLabel,
                    totalUsedBytes,
                    List.copyOf(recoveryList));
        }
    }

    private static Player stubPlayer(UUID uuid) {
        return (Player) Proxy.newProxyInstance(
                JukeboxHubPanelProviderTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> "TestPlayer";
                    default -> method.getReturnType() == boolean.class ? false : null;
                });
    }

    @Test
    void jukeboxSyncInspectListenStopToggleOpenUiAndPermissionDenial() {
        StubRuntime rt = new StubRuntime();
        UUID hostId = UUID.randomUUID();
        UUID farId = UUID.randomUUID();
        UUID otherWorldId = UUID.randomUUID();
        rt.targets.add(new JukeboxProtocol.SyncTarget(
                hostId.toString(), "fugubot1", "s1", hostId.toString(), "fugubot1",
                "t1", "Neon Drift", "Synth", "", 180_000L, 5_000L, 18.4, true, true, 1));
        rt.targets.add(new JukeboxProtocol.SyncTarget(
                farId.toString(), "Alice", "s2", farId.toString(), "Alice",
                "t2", "Far Horizon", "", "", 120_000L, 10_000L, 84.2, true, false, 0));
        rt.targets.add(new JukeboxProtocol.SyncTarget(
                otherWorldId.toString(), "Bob", "s3", otherWorldId.toString(), "Bob",
                "t3", "Nether Beat", "", "", 90_000L, 2_000L, -1.0, false, false, 0));

        JukeboxHubPanelProvider provider = new JukeboxHubPanelProvider(rt);
        assertEquals(Set.of("jukebox_sync", "op_jukebox"), provider.supportedEntryIds());

        UUID viewer = UUID.randomUUID();
        HubPanelView initial = provider.inspect(HubPanelRequest.inspect(viewer, "Viewer", "jukebox_sync")).join();
        assertEquals("待機中", initial.statusBadge());
        assertEquals(4, initial.metrics().size());
        assertEquals("未同期", initial.metrics().get(0).value());
        assertEquals("ON", initial.metrics().get(1).value());
        assertEquals("3人", initial.metrics().get(2).value());
        assertEquals("0人", initial.metrics().get(3).value());
        assertEquals(2, initial.sections().size());
        List<HubPanelView.Row> targetRows = initial.sections().get(1).rows();
        assertEquals(3, targetRows.size());
        assertEquals("3D 18m", targetRows.get(0).value());
        assertEquals("listen_0", targetRows.get(0).actionId());
        assertEquals("2D 84m", targetRows.get(1).value());
        assertEquals("listen_1", targetRows.get(1).actionId());
        assertEquals("2D 別世界", targetRows.get(2).value());
        assertEquals("listen_2", targetRows.get(2).actionId());
        assertFalse(initial.actions().get(2).enabled()); // stop_sync disabled when idle
        assertAllWireActionIdsValid(initial);

        HubPanelView listened = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "listen_0", "")).join();
        assertEquals("同期中 (3D)", listened.statusBadge());
        assertEquals(HubPanelView.TONE_OK, listened.noticeTone());
        assertTrue(listened.notice().contains("fugubot1"));
        assertTrue(listened.actions().get(2).enabled());
        assertEquals("stop_sync", listened.sections().get(1).rows().get(0).actionId());
        assertEquals("listen_0", listened.sections().get(1).rows().get(1).actionId());
        assertAllWireActionIdsValid(listened);

        HubPanelView staleSlot = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "listen_99", "")).join();
        assertEquals(HubPanelView.TONE_WARN, staleSlot.noticeTone());
        assertTrue(staleSlot.notice().contains("同期候補"));

        HubPanelView stopped = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "stop_sync", "")).join();
        assertEquals("待機中", stopped.statusBadge());
        assertEquals(HubPanelView.TONE_OK, stopped.noticeTone());
        assertFalse(stopped.actions().get(2).enabled());
        assertAllWireActionIdsValid(stopped);

        HubPanelView toggled = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "toggle_allow", "")).join();
        assertEquals("OFF", toggled.metrics().get(1).value());
        assertEquals("許可ON", toggled.actions().get(3).label());
        assertAllWireActionIdsValid(toggled);

        HubPanelView openSync = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "open_sync_ui", "")).join();
        HubPanelView openLib = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "open_library_ui", "")).join();
        assertEquals(HubPanelView.TONE_OK, openSync.noticeTone());
        assertEquals(HubPanelView.TONE_OK, openLib.noticeTone());
        assertEquals(List.of("sync", "library"), rt.openedTabs);

        rt.hasUsePerm = false;
        HubPanelView denied = provider.act(
                HubPanelRequest.action(viewer, "Viewer", "jukebox_sync", "open_sync_ui", "")).join();
        assertEquals("権限なし", denied.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals(2, rt.openedTabs.size());
        assertEquals(0, provider.trackedListenPlayerCount());
    }

    @Test
    void opJukeboxInspectReloadCleanupCancelJobStaleSlotAndNonOpDenial() {
        StubRuntime rt = new StubRuntime();
        rt.opSessions.add(new JukeboxHubPanelProvider.OpSessionRow("fugubot1", "BACKPACK", "Neon Drift", false, 2));
        rt.activeJobIds.add("Job-Stuck:Alpha-01");
        rt.activeJobIds.add("job_stuck_2");
        rt.recoveryList.add(new JukeboxHubPanelProvider.OpRecoveryRow("Alice", "12345678", 3L));
        JukeboxHubPanelProvider provider = new JukeboxHubPanelProvider(rt);

        UUID opId = UUID.randomUUID();
        HubPanelView view = provider.inspect(HubPanelRequest.inspect(opId, "Admin", "op_jukebox")).join();
        assertEquals(4, view.metrics().size());
        assertEquals("1件", view.metrics().get(0).value());
        assertEquals("3台", view.metrics().get(1).value());
        assertEquals("2件", view.metrics().get(2).value());
        assertTrue(view.metrics().get(3).value().startsWith("GATEWAY / "));
        assertEquals(3, view.sections().size());
        assertEquals("cancel_job_0", view.sections().get(1).rows().get(0).actionId());
        assertEquals("cancel_job_1", view.sections().get(1).rows().get(1).actionId());
        assertEquals(4, view.actions().size());
        assertAllWireActionIdsValid(view);

        HubPanelView reloaded = provider.act(
                HubPanelRequest.action(opId, "Admin", "op_jukebox", "reload", "")).join();
        assertEquals(1, rt.reloadCalls);
        assertEquals(HubPanelView.TONE_OK, reloaded.noticeTone());

        HubPanelView cleaned = provider.act(
                HubPanelRequest.action(opId, "Admin", "op_jukebox", "cleanup", "")).join();
        assertEquals(1, rt.cleanupCalls);
        assertTrue(cleaned.notice().contains("4件"));

        HubPanelView staleJob = provider.act(
                HubPanelRequest.action(opId, "Admin", "op_jukebox", "cancel_job_99", "")).join();
        assertEquals(HubPanelView.TONE_WARN, staleJob.noticeTone());
        assertTrue(rt.cancelledJobs.isEmpty());

        HubPanelView cancelled = provider.act(
                HubPanelRequest.action(opId, "Admin", "op_jukebox", "cancel_job_0", "")).join();
        assertEquals(List.of("Job-Stuck:Alpha-01"), rt.cancelledJobs);
        assertEquals(HubPanelView.TONE_OK, cancelled.noticeTone());
        assertEquals("1件", cancelled.metrics().get(2).value());
        assertEquals("cancel_job_0", cancelled.sections().get(1).rows().get(0).actionId());
        assertAllWireActionIdsValid(cancelled);

        rt.adminOrOp = false;
        HubPanelView denied = provider.act(
                HubPanelRequest.action(opId, "Player", "op_jukebox", "reload", "")).join();
        assertEquals("権限なし", denied.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals(1, rt.reloadCalls);
        assertEquals(0, provider.trackedCancelJobPlayerCount());
    }

    @Test
    void playerQuitAndClearStateReleaseTrackedSlotMaps() {
        StubRuntime rt = new StubRuntime();
        UUID hostId = UUID.randomUUID();
        rt.targets.add(new JukeboxProtocol.SyncTarget(
                hostId.toString(), "fugubot1", "s1", hostId.toString(), "fugubot1",
                "t1", "Track", "Artist", "", 60_000L, 1_000L, 10.0, true, true, 0));
        rt.activeJobIds.add("job-1");
        JukeboxHubPanelProvider provider = new JukeboxHubPanelProvider(rt);

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        provider.inspect(HubPanelRequest.inspect(p1, "P1", "jukebox_sync")).join();
        provider.inspect(HubPanelRequest.inspect(p1, "P1", "op_jukebox")).join();
        provider.inspect(HubPanelRequest.inspect(p2, "P2", "jukebox_sync")).join();
        assertEquals(2, provider.trackedListenPlayerCount());
        assertEquals(1, provider.trackedCancelJobPlayerCount());

        provider.onPlayerQuit(new PlayerQuitEvent(stubPlayer(p1), Component.empty()));
        assertEquals(1, provider.trackedListenPlayerCount());
        assertEquals(0, provider.trackedCancelJobPlayerCount());

        // Stale listen_0 after quit must fail closed without calling startSyncListen.
        HubPanelView afterQuit = provider.act(
                HubPanelRequest.action(p1, "P1", "jukebox_sync", "listen_0", "")).join();
        assertEquals(HubPanelView.TONE_WARN, afterQuit.noticeTone());
        assertTrue(afterQuit.notice().contains("同期候補"));

        provider.clearState();
        assertEquals(0, provider.trackedListenPlayerCount());
        assertEquals(0, provider.trackedCancelJobPlayerCount());
    }

    @Test
    void schedulerAndHandlerFailuresCompleteFutureWithStoppedView() {
        StubRuntime rt = new StubRuntime();
        JukeboxHubPanelProvider provider = new JukeboxHubPanelProvider(rt);
        UUID pid = UUID.randomUUID();

        rt.primaryThread = false;
        rt.throwScheduler = true;
        var schedFuture = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "jukebox_sync"));
        assertTrue(schedFuture.isDone());
        assertEquals("停止中", schedFuture.join().statusBadge());

        rt.throwScheduler = false;
        rt.throwInSnapshot = true;
        var errFuture = provider.act(HubPanelRequest.action(pid, "Taro", "op_jukebox", "refresh", ""));
        assertTrue(errFuture.isDone());
        assertEquals("停止中", errFuture.join().statusBadge());
    }

    @Test
    void normalizeUiTabMapsAllAliasesAndFallsBackToLibrary() {
        assertEquals("library", JukeboxCommand.normalizeUiTab(null));
        assertEquals("library", JukeboxCommand.normalizeUiTab(""));
        assertEquals("library", JukeboxCommand.normalizeUiTab("library"));
        assertEquals("library", JukeboxCommand.normalizeUiTab("LIB"));
        assertEquals("library", JukeboxCommand.normalizeUiTab("0"));
        assertEquals("library", JukeboxCommand.normalizeUiTab("unknown"));
        assertEquals("album", JukeboxCommand.normalizeUiTab("album"));
        assertEquals("album", JukeboxCommand.normalizeUiTab("1"));
        assertEquals("eq", JukeboxCommand.normalizeUiTab("eq"));
        assertEquals("eq", JukeboxCommand.normalizeUiTab("Equalizer"));
        assertEquals("eq", JukeboxCommand.normalizeUiTab("2"));
        assertEquals("sync", JukeboxCommand.normalizeUiTab("sync"));
        assertEquals("sync", JukeboxCommand.normalizeUiTab(" settings "));
        assertEquals("sync", JukeboxCommand.normalizeUiTab("3"));
    }

    private static void assertAllWireActionIdsValid(HubPanelView view) {
        assertTrue(SAFE_WIRE_ACTION_ID.matcher(view.entryId()).matches(), "invalid entryId: " + view.entryId());
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(
                    SAFE_WIRE_ACTION_ID.matcher(action.id()).matches(),
                    "invalid action.id(): " + action.id());
        }
        for (HubPanelView.Section section : view.sections()) {
            for (HubPanelView.Row row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(
                            SAFE_WIRE_ACTION_ID.matcher(row.actionId()).matches(),
                            "invalid row.actionId(): " + row.actionId());
                }
            }
        }
    }
}
