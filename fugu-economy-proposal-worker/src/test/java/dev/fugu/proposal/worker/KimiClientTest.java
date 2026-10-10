package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class KimiClientTest {
    @Test
    void unwrapJsonFence() {
        String raw = "```json\n{\"analysisPeriod\":\"x\"}\n```";
        assertEquals("{\"analysisPeriod\":\"x\"}", KimiClient.unwrapJson(raw));
    }

    @Test
    void extractContent() {
        String resp =
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"a\\\":1}\"}}]}";
        assertEquals("{\"a\":1}", KimiClient.extractMessageContent(resp));
    }

    @Test
    void buildHeuristicWithoutKimi() throws Exception {
        String agg =
                "{\"playerCount\":3,\"totalSupplyMinor\":100,\"gini\":0.4}";
        var doc =
                EconomyProposalWorkerMain.buildProposal(
                        "secret", "deploy-s3-paper-26.2-87", agg, null, false);
        assertTrue(doc.warnings().stream().anyMatch(w -> w.contains("heuristic")));
        assertEquals("deploy-s3-paper-26.2-87", doc.deploymentId());
    }

    @Test
    void heuristicReadsLiveCatalogFromAggregate() throws Exception {
        String agg =
                "{\"playerCount\":3,\"totalSupplyMinor\":400000,\"gini\":0.4,"
                        + "\"sourceVolumeMinor\":50000,\"sinkVolumeMinor\":10000,\"basketIndex\":1.0,"
                        + "\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":200.0,\"v\":3},"
                        + "{\"id\":\"minecraft:iron_ingot\",\"p\":20.0,\"v\":2}]}";
        var doc =
                EconomyProposalWorkerMain.buildProposal(
                        "secret", "deploy-s3-paper-26.2-87", agg, null, false);
        assertTrue(
                doc.proposals().stream()
                        .anyMatch(
                                p ->
                                        "minecraft:diamond".equals(p.targetId())
                                                && Math.abs(p.current() - 200.0) < 1e-9));
    }
}
