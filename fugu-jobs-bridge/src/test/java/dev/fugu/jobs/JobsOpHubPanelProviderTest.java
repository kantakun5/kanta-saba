package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class JobsOpHubPanelProviderTest {
    @Test
    void buildViewShowsLogsSelectablePlayersInputAndTwoStepGrant() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        List<JobsOpHubPanelProvider.OnlinePlayerOption> online =
                List.of(
                        new JobsOpHubPanelProvider.OnlinePlayerOption(p1, "Alice"),
                        new JobsOpHubPanelProvider.OnlinePlayerOption(p2, "Bob"));
        List<String> logs = List.of("Alice +50.00 (OK)", "Bob +120.00 (OK)");

        HubPanelView view =
                JobsOpHubPanelProvider.buildView(logs, online, p2, null, "100", true, 2);
        assertEquals("op_jobs", view.entryId());
        assertTrue(view.title().contains("OP専用"));
        assertEquals(HubPanelView.Input.MODE_NUMBER, view.input().mode());
        assertEquals(16, view.input().maxLength());
        assertEquals("100", view.input().value());
        assertEquals("select_p_0", view.sections().get(0).rows().get(0).actionId());
        assertEquals("select_p_1", view.sections().get(0).rows().get(1).actionId());
        assertEquals(HubPanelView.TONE_OK, view.sections().get(0).rows().get(1).tone());
        assertEquals("#2", view.sections().get(1).rows().get(0).label());
        assertEquals(JobsOpHubPanelProvider.ACTION_REQ_GRANT, view.actions().get(0).id());

        HubPanelView confirm =
                JobsOpHubPanelProvider.buildView(
                        logs,
                        online,
                        p2,
                        new JobsOpHubPanelProvider.PendingGrant(p2, "Bob", 10_000L, "100"),
                        "100",
                        true,
                        2);
        assertEquals(2, confirm.actions().size());
        assertEquals(JobsOpHubPanelProvider.ACTION_CONFIRM_GRANT, confirm.actions().get(0).id());
        assertEquals(JobsOpHubPanelProvider.ACTION_CANCEL_GRANT, confirm.actions().get(1).id());
    }

    @Test
    void parsePositiveMinorRejectsInvalidOrNonPositiveAmounts() {
        assertEquals(10_000L, JobsOpHubPanelProvider.parsePositiveMinor("100", 2));
        assertNull(JobsOpHubPanelProvider.parsePositiveMinor("0", 2));
        assertNull(JobsOpHubPanelProvider.parsePositiveMinor("-5", 2));
        assertNull(JobsOpHubPanelProvider.parsePositiveMinor("abc", 2));

        HubPanelView denied = JobsOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.jobs.admin", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void enforcesAdminPermissionFailClosedTwoStepGrantAndNoHang() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        StubRuntime rt = new StubRuntime();
        rt.online =
                List.of(
                        new JobsOpHubPanelProvider.OnlinePlayerOption(adminId, "Admin"),
                        new JobsOpHubPanelProvider.OnlinePlayerOption(targetId, "Bob"));
        JobsOpHubPanelProvider provider = new JobsOpHubPanelProvider(rt);
        assertEquals(Set.of("op_jobs"), provider.supportedEntryIds());

        // Non-admin fail-closed on inspect and act
        rt.adminAccess = false;
        HubPanelView inspectDenied =
                provider.inspect(HubPanelRequest.inspect(adminId, "User", "op_jobs"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_DANGER, inspectDenied.statusTone());
        assertEquals("OP専用・権限なし", inspectDenied.statusBadge());

        HubPanelView actDenied =
                provider.act(
                                HubPanelRequest.action(
                                        adminId,
                                        "User",
                                        "op_jobs",
                                        JobsOpHubPanelProvider.ACTION_REQ_GRANT,
                                        "100"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_DANGER, actDenied.statusTone());
        assertTrue(rt.granted.isEmpty());

        // Admin selects Bob (index 1), requests 250, confirms
        rt.adminAccess = true;
        provider.act(HubPanelRequest.action(adminId, "Admin", "op_jobs", "select_p_1"))
                .get(1, TimeUnit.SECONDS);
        HubPanelView reqView =
                provider.act(
                                HubPanelRequest.action(
                                        adminId,
                                        "Admin",
                                        "op_jobs",
                                        JobsOpHubPanelProvider.ACTION_REQ_GRANT,
                                        "250"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_WARN, reqView.noticeTone());
        assertEquals(JobsOpHubPanelProvider.ACTION_CONFIRM_GRANT, reqView.actions().get(0).id());
        assertTrue(rt.granted.isEmpty());

        // Revoking permission before confirm must fail closed and drop pending grant
        rt.adminAccess = false;
        HubPanelView revokedConfirm =
                provider.act(
                                HubPanelRequest.action(
                                        adminId,
                                        "Admin",
                                        "op_jobs",
                                        JobsOpHubPanelProvider.ACTION_CONFIRM_GRANT))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_DANGER, revokedConfirm.statusTone());
        assertTrue(rt.granted.isEmpty());

        // Re-grant permission: stale pending grant must have been cleared
        rt.adminAccess = true;
        HubPanelView staleConfirm =
                provider.act(
                                HubPanelRequest.action(
                                        adminId,
                                        "Admin",
                                        "op_jobs",
                                        JobsOpHubPanelProvider.ACTION_CONFIRM_GRANT))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_WARN, staleConfirm.noticeTone());
        assertTrue(rt.granted.isEmpty());

        // Fresh 2-step grant succeeds
        provider.act(HubPanelRequest.action(adminId, "Admin", "op_jobs", "select_p_1"))
                .get(1, TimeUnit.SECONDS);
        provider.act(
                        HubPanelRequest.action(
                                adminId,
                                "Admin",
                                "op_jobs",
                                JobsOpHubPanelProvider.ACTION_REQ_GRANT,
                                "250"))
                .get(1, TimeUnit.SECONDS);
        HubPanelView confirmed =
                provider.act(
                                HubPanelRequest.action(
                                        adminId,
                                        "Admin",
                                        "op_jobs",
                                        JobsOpHubPanelProvider.ACTION_CONFIRM_GRANT))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());
        assertTrue(confirmed.refreshDashboard());
        assertEquals(List.of("Bob:25000"), rt.granted);

        // Throwable inside handler completes instead of hanging
        rt.throwError = true;
        rt.primaryThread = false;
        HubPanelView asyncErr =
                provider.inspect(HubPanelRequest.inspect(adminId, "Admin", "op_jobs"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", asyncErr.statusBadge());

        rt.primaryThread = true;
        HubPanelView syncErr =
                provider.act(HubPanelRequest.action(adminId, "Admin", "op_jobs", "refresh"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", syncErr.statusBadge());
    }

    private static final class StubRuntime implements JobsOpHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean adminAccess = true;
        boolean throwError = false;
        List<JobsOpHubPanelProvider.OnlinePlayerOption> online = List.of();
        final List<String> granted = new ArrayList<>();
        final List<String> logs = new ArrayList<>();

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
            task.run();
        }

        @Override
        public boolean hasAdminAccess(UUID playerId) {
            if (throwError) {
                throw new AssertionError("boom");
            }
            return adminAccess;
        }

        @Override
        public List<JobsOpHubPanelProvider.OnlinePlayerOption> readOnlinePlayers() {
            return online;
        }

        @Override
        public JobsOpHubPanelProvider.OnlinePlayerOption findOnlinePlayer(UUID playerId) {
            return online.stream()
                    .filter(p -> p.playerId().equals(playerId))
                    .findFirst()
                    .orElse(null);
        }

        @Override
        public boolean grantFromPanel(UUID playerId, String playerName, long minor) {
            granted.add(playerName + ":" + minor);
            logs.add(playerName + " +" + minor);
            return true;
        }

        @Override
        public List<String> recentPaymentsSnapshot() {
            return List.copyOf(logs);
        }

        @Override
        public boolean taxEnabled() {
            return true;
        }

        @Override
        public int currencyScale() {
            return 2;
        }
    }
}
