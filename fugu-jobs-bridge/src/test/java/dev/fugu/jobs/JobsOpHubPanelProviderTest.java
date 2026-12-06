package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import java.util.List;
import java.util.UUID;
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
}
