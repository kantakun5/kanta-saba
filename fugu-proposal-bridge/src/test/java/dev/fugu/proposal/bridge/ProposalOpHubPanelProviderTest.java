package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.proposal.ProposalDocument;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProposalOpHubPanelProviderTest {
    @Test
    void buildViewSupportsInboxPricesExportTabsAndTwoStepActions() {
        ProposalDocument doc =
                new ProposalDocument(
                        1,
                        "prop_1234567890",
                        "deploy-test",
                        1_700_000_000L,
                        1_700_086_400L,
                        "24h",
                        List.of(),
                        List.of(
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:diamond", 400.0, 440.0, "low")),
                        List.of("spread_notice"),
                        "",
                        "sig");
        ProposalInbox inbox = new ProposalInbox();
        inbox.putPending(doc.proposalId(), doc.toJson());

        HubPanelView inboxView =
                ProposalOpHubPanelProvider.buildView(
                        new ProposalOpHubPanelProvider.WorkerHealth(true, "claude-sonnet"),
                        ProposalOpHubPanelProvider.Tab.INBOX,
                        inbox.list(),
                        doc.proposalId(),
                        List.of(),
                        null,
                        null,
                        true,
                        true,
                        1);
        assertEquals("op_ai", inboxView.entryId());
        assertTrue(inboxView.title().contains("OP専用"));
        assertEquals("UP", inboxView.metrics().get(0).value());
        assertEquals("select_prop_0", inboxView.sections().get(0).rows().get(0).actionId());
        assertEquals(2, inboxView.sections().size());
        assertTrue(
                inboxView.sections().get(1).rows().stream()
                        .anyMatch(r -> r.label().equals("minecraft:diamond")));
        assertEquals(5, inboxView.actions().size());

        HubPanelView pricesView =
                ProposalOpHubPanelProvider.buildView(
                        new ProposalOpHubPanelProvider.WorkerHealth(false, "DOWN"),
                        ProposalOpHubPanelProvider.Tab.PRICES,
                        inbox.list(),
                        doc.proposalId(),
                        List.of(new PriceOracleService.Quote("minecraft:diamond", 420.0, 5L, 1_700_000_000L, "p1")),
                        null,
                        null,
                        false,
                        false,
                        2);
        assertEquals("DOWN", pricesView.metrics().get(0).value());
        assertEquals("minecraft:diamond", pricesView.sections().get(0).rows().get(0).label());

        HubPanelView exportView =
                ProposalOpHubPanelProvider.buildView(
                        new ProposalOpHubPanelProvider.WorkerHealth(true, "heuristic"),
                        ProposalOpHubPanelProvider.Tab.EXPORT,
                        inbox.list(),
                        doc.proposalId(),
                        List.of(),
                        new ProposalOpHubPanelProvider.ExportSummary(true, "players=5", 512, ""),
                        new ProposalOpHubPanelProvider.PendingConfirm(
                                ProposalOpHubPanelProvider.PendingOp.PULL, doc.proposalId()),
                        true,
                        true,
                        1);
        assertEquals("512 bytes", exportView.sections().get(0).rows().get(0).value());
        assertEquals(2, exportView.actions().size());
        assertEquals(ProposalOpHubPanelProvider.ACTION_CONFIRM_PULL, exportView.actions().get(0).id());
        assertEquals(ProposalOpHubPanelProvider.ACTION_CANCEL_OP, exportView.actions().get(1).id());

        HubPanelView denied = ProposalOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.ai.use", denied.sections().get(0).rows().get(0).value());
    }
}
