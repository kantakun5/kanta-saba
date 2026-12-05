package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import dev.fugu.proposal.ProposalVerifier;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

class FuguAiCommandBridgeTest {
    private static final String SECRET = "test-secret-0123456789";
    private static final String DEPLOY = "deploy-s3-paper-26.2-87";

    @Test
    void pendingProposalDoesNotClearDirty() {
        long now = Instant.now().getEpochSecond();
        OracleApplierTest.FakeOracle oracle = new OracleApplierTest.FakeOracle();
        oracle.put("minecraft:diamond", 100.0);
        ProposalDocument doc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        now,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        List.of(
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:diamond", 100.0, 102.0, "low")),
                        List.of(),
                        "");
        ProposalInbox inbox = new ProposalInbox();
        ProposalVerifier verifier = new ProposalVerifier(SECRET, DEPLOY);

        FuguAiCommand.ScheduledIngestOutcome dualPending =
                FuguAiCommand.ingestScheduled(
                        doc.toJson(),
                        verifier,
                        inbox,
                        oracle,
                        true,
                        true,
                        Logger.getLogger("test"));
        assertFalse(dualPending.clearDirty(), "PENDING under dual approve must not clear dirty");
        assertEquals(
                ProposalInbox.Status.PENDING,
                inbox.get(doc.proposalId()).orElseThrow().status());
        assertFalse(oracle.clearAllDirtyCalled);
        assertTrue(oracle.clearedDirtyCalls.isEmpty());
        assertTrue(oracle.appliedRequests.isEmpty());

        ProposalInbox inbox2 = new ProposalInbox();
        FuguAiCommand.ScheduledIngestOutcome autoOffPending =
                FuguAiCommand.ingestScheduled(
                        doc.toJson(),
                        verifier,
                        inbox2,
                        oracle,
                        false,
                        false,
                        Logger.getLogger("test"));
        assertFalse(autoOffPending.clearDirty(), "PENDING with autoApply=false must not clear dirty");
    }

    @Test
    void autoApplyClearsOnlyEvaluatedAndPreservesCutByTop12() {
        long now = Instant.now().getEpochSecond();
        OracleApplierTest.FakeOracle oracle = new OracleApplierTest.FakeOracle();
        oracle.put("minecraft:diamond", 100.0);
        oracle.put("minecraft:dirt", 0.2);
        ProposalDocument noChangeDoc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        now,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        List.of(),
                        List.of(),
                        "few-trades");
        ProposalInbox inbox = new ProposalInbox();
        ProposalVerifier verifier = new ProposalVerifier(SECRET, DEPLOY);
        FuguAiCommand.ScheduledIngestOutcome noChangeOutcome =
                FuguAiCommand.ingestScheduled(
                        noChangeDoc.toJson(),
                        verifier,
                        inbox,
                        oracle,
                        false,
                        true,
                        Logger.getLogger("test"));
        assertTrue(noChangeOutcome.clearDirty());
        assertEquals(
                List.of("minecraft:diamond", "minecraft:dirt"),
                FuguAiCommand.dirtyTargetsToClear(
                        List.of("minecraft:diamond", "minecraft:dirt"), noChangeOutcome.doc()));

        List<ProposalDocument.PriceProposal> twelve = new ArrayList<>();
        List<String> evaluated = new ArrayList<>();
        for (int i = 0; i < ProposalSchemaValidator.MAX_PROPS; i++) {
            String id = "minecraft:item_" + i;
            twelve.add(new ProposalDocument.PriceProposal("price", id, 100.0, 102.0, "low"));
            evaluated.add(id);
        }
        evaluated.add("minecraft:cut_item");
        ProposalDocument cappedDoc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        now,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        twelve,
                        List.of(),
                        "");
        List<String> cleared = FuguAiCommand.dirtyTargetsToClear(evaluated, cappedDoc);
        assertEquals(ProposalSchemaValidator.MAX_PROPS, cleared.size());
        assertFalse(cleared.contains("minecraft:cut_item"));

        // Heuristic fallback warnings must only clear proposed targets even when < MAX_PROPS.
        for (String warning : List.of("jev-fallback-heuristic", "deterministic-heuristic")) {
            ProposalDocument fallbackDoc =
                    ProposalDocument.fromAnalysisSigned(
                            SECRET,
                            DEPLOY,
                            now,
                            "test-day",
                            List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                            List.of(
                                    new ProposalDocument.PriceProposal(
                                            "price", "minecraft:diamond", 100.0, 102.0, "low")),
                            List.of(warning),
                            "");
            List<String> fallbackCleared =
                    FuguAiCommand.dirtyTargetsToClear(
                            List.of("minecraft:diamond", "minecraft:emerald"), fallbackDoc);
            assertEquals(List.of("minecraft:diamond"), fallbackCleared);
        }
    }

    @Test
    void applyToOracleReopensWhenPausedAndAllowsRetryLater() {
        long now = Instant.now().getEpochSecond();
        OracleApplierTest.FakeOracle oracle = new OracleApplierTest.FakeOracle();
        oracle.put("minecraft:diamond", 100.0);
        oracle.pausedUntilEpochSec = now + 3_600L;
        ProposalDocument doc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        now,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        List.of(
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:diamond", 100.0, 102.0, "low")),
                        List.of(),
                        "");
        ProposalInbox inbox = new ProposalInbox();
        ProposalVerifier verifier = new ProposalVerifier(SECRET, DEPLOY);
        inbox.putPending(doc.proposalId(), doc.toJson());
        UUID admin = UUID.randomUUID();
        ProposalInbox.Entry approved = inbox.approve(doc.proposalId(), admin, 1).orElseThrow();
        assertEquals(ProposalInbox.Status.ACCEPTED_STUB, approved.status());

        List<String> messages = new ArrayList<>();
        CommandSender sender = capturingSender(messages);
        FuguAiCommand.applyToOracle(sender, approved, "admin", verifier, inbox, oracle, 1);

        assertEquals(
                ProposalInbox.Status.APPROVED_PARTIAL,
                inbox.get(doc.proposalId()).orElseThrow().status());
        assertTrue(messages.stream().anyMatch(m -> m.contains("停止中")));

        // Lift pause and test PAUSED response from oracle.apply too
        oracle.pausedUntilEpochSec = 0L;
        oracle.forcedApplyFailure = PriceOracleService.ApplyResult.fail("PAUSED", "until=1");
        ProposalInbox.Entry reApproved = inbox.approve(doc.proposalId(), admin, 1).orElseThrow();
        assertEquals(ProposalInbox.Status.ACCEPTED_STUB, reApproved.status());
        FuguAiCommand.applyToOracle(sender, reApproved, "admin", verifier, inbox, oracle, 1);
        assertEquals(
                ProposalInbox.Status.APPROVED_PARTIAL,
                inbox.get(doc.proposalId()).orElseThrow().status());

        // Now allow apply to succeed
        oracle.forcedApplyFailure = null;
        ProposalInbox.Entry finalApprove = inbox.approve(doc.proposalId(), admin, 1).orElseThrow();
        FuguAiCommand.applyToOracle(sender, finalApprove, "admin", verifier, inbox, oracle, 1);
        assertEquals(
                ProposalInbox.Status.APPLIED,
                inbox.get(doc.proposalId()).orElseThrow().status());
        assertEquals(102.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
    }

    @Test
    void approvePromptClickEventKeepsLeadingSlash() {
        Component comp = FuguAiCommand.buildApprovePromptComponent("prop-123");
        ClickEvent click = comp.clickEvent();
        assertNotNull(click);
        assertEquals(ClickEvent.Action.RUN_COMMAND, click.action());
        assertEquals(ClickEvent.runCommand("/fuguai approve prop-123"), click);
    }

    @Test
    void workerClientExtractObjectHandlesBracesAndEscapedQuotesInStrings() {
        String payload =
                "{\"ok\":true,\"proposal\":{\"proposalId\":\"p1\",\"warnings\":[\"{fake}\",\"a\\\"}\\b\"],\"sig\":\"ok\"},\"extra\":1}";
        int start = payload.indexOf('{', payload.indexOf("\"proposal\":"));
        String extracted = WorkerClient.extractObject(payload, start);
        assertEquals(
                "{\"proposalId\":\"p1\",\"warnings\":[\"{fake}\",\"a\\\"}\\b\"],\"sig\":\"ok\"}",
                extracted);
    }

    private static CommandSender capturingSender(List<String> out) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> {
                    if ("sendMessage".equals(method.getName()) && args != null && args.length > 0) {
                        if (args[0] instanceof String s) {
                            out.add(s);
                        }
                    }
                    return null;
                });
    }
}
