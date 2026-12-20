package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import dev.fugu.proposal.ProposalVerifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class JevAssemblyTest {
    private static final String SECRET = "secret";
    private static final String DEPLOY = "deploy-s3-paper-26.2-87";

    @Test
    void confidenceMatchesPublishedFormula() {
        assertEquals(0.355, JevAssembly.scoreConfidence(new double[] {0, 0.57, 0.43}), 1e-12);
        assertEquals(0.25, JevAssembly.scoreConfidence(new double[] {0, 0.5, 0.5}), 1e-12);
        assertEquals(0.0, JevAssembly.scoreConfidence(new double[] {0.5, 0, 0.5}), 1e-12);
        assertEquals(1.0, JevAssembly.scoreConfidence(new double[] {0, 0, 1}), 1e-12);
        double[] peak = new double[JevAssembly.LEVELS];
        peak[5] = 1;
        assertEquals(1.0, JevAssembly.scoreConfidence(peak), 1e-12);
    }

    @Test
    void percentClampsOntoMinusThreeToPlusThree() {
        assertEquals(-3.0, JevAssembly.percentFromScore(0), 1e-12);
        assertEquals(0.0, JevAssembly.percentFromScore(3), 1e-12);
        assertEquals(3.0, JevAssembly.percentFromScore(6), 1e-12);
        assertEquals(0.25, JevAssembly.percentFromScore(3.25), 1e-12);
        assertEquals(3.0, JevAssembly.percentFromScore(9), 1e-12);
        assertEquals(-3.0, JevAssembly.percentFromScore(-1), 1e-12);
    }

    @Test
    void riskBoundaries() {
        assertEquals("low", JevAssembly.riskFor(0.75));
        assertEquals("low", JevAssembly.riskFor(1));
        assertEquals("medium", JevAssembly.riskFor(0.749));
        assertEquals("medium", JevAssembly.riskFor(0.45));
        assertNull(JevAssembly.riskFor(0.449));
        assertNull(JevAssembly.riskFor(0));
    }

    @Test
    void holdThresholdAndRoundedNoop() {
        ProposalDocument held =
                assemble(List.of(item("minecraft:diamond", 100)), Map.of("minecraft:diamond", answerForPercent(0.24)));
        assertTrue(held.proposals().isEmpty());
        assertEquals(JevAssembly.NO_CHANGE_REASON, held.noChangeReason());

        ProposalDocument kept =
                assemble(List.of(item("minecraft:diamond", 100)), Map.of("minecraft:diamond", answerForPercent(0.25)));
        assertEquals(1, kept.proposals().size());
        assertEquals(100.25, kept.proposals().get(0).proposed(), 1e-9);

        ProposalDocument cheap =
                assemble(List.of(item("minecraft:dirt", 0.2)), Map.of("minecraft:dirt", answerForPercent(2.0)));
        assertTrue(cheap.proposals().isEmpty(), "0.2 * 1.02 rounds back to 0.20");
    }

    @Test
    void outOfRangeScoreIsClampedInsideThreePercent() {
        assertEquals(1.54, JevAssembly.priceAfter(1.5, 3.0), 1e-9);
        double[] peakHigh = new double[JevAssembly.LEVELS];
        peakHigh[6] = 1;
        ProposalDocument high =
                assemble(
                        List.of(item("minecraft:diamond", 100)),
                        Map.of("minecraft:diamond", new JevAssembly.ScoreAnswer(9, peakHigh)));
        ProposalDocument.PriceProposal up = high.proposals().get(0);
        assertEquals(103.0, up.proposed(), 1e-9);
        assertTrue(Math.abs(up.proposed() - up.current()) / up.current() <= 0.03 + 1e-9);

        double[] peakLow = new double[JevAssembly.LEVELS];
        peakLow[0] = 1;
        ProposalDocument low =
                assemble(
                        List.of(item("minecraft:diamond", 100)),
                        Map.of("minecraft:diamond", new JevAssembly.ScoreAnswer(-4, peakLow)));
        assertEquals(97.0, low.proposals().get(0).proposed(), 1e-9);
    }

    @Test
    void lowConfidenceIsOmittedAndMediumIsKept() {
        double[] torn = new double[JevAssembly.LEVELS];
        torn[0] = 0.4;
        torn[6] = 0.6;
        ProposalDocument omitted =
                assemble(
                        List.of(item("minecraft:diamond", 100)),
                        Map.of("minecraft:diamond", new JevAssembly.ScoreAnswer(3.6, torn)));
        assertTrue(omitted.proposals().isEmpty());
        assertEquals(0.0, JevAssembly.scoreConfidence(torn), 1e-12);

        double[] mid = new double[JevAssembly.LEVELS];
        mid[3] = 0.45;
        mid[4] = 0.55;
        ProposalDocument medium =
                assemble(
                        List.of(item("minecraft:iron_ingot", 20)),
                        Map.of("minecraft:iron_ingot", new JevAssembly.ScoreAnswer(3.55, mid)));
        assertEquals("medium", medium.proposals().get(0).risk());
        assertEquals(0.7375, JevAssembly.scoreConfidence(mid), 1e-12);
    }

    @Test
    void largestMovesFirstThenCapAtTwelve() {
        List<ProposalDocument.CatalogPrice> catalog = new ArrayList<>();
        Map<String, JevAssembly.ScoreAnswer> answers = new LinkedHashMap<>();
        catalog.add(item("minecraft:small", 100));
        answers.put("minecraft:small", answerForPercent(2.0));
        catalog.add(item("minecraft:big", 100));
        answers.put("minecraft:big", split(5, 0.5));
        ProposalDocument ordered = assemble(catalog, answers);
        assertEquals("minecraft:big", ordered.proposals().get(0).targetId());
        assertEquals("minecraft:small", ordered.proposals().get(1).targetId());

        List<ProposalDocument.CatalogPrice> many = new ArrayList<>();
        Map<String, JevAssembly.ScoreAnswer> manyAnswers = new LinkedHashMap<>();
        for (int n = 0; n < 13; n++) {
            String id = String.format("minecraft:item_%02d", n);
            double percent = 0.5 + n * 0.1;
            many.add(item(id, 100));
            manyAnswers.put(id, answerForPercent(percent));
        }
        ProposalDocument capped = assemble(many, manyAnswers);
        assertEquals(12, capped.proposals().size());
        assertTrue(capped.proposals().stream().noneMatch(p -> "minecraft:item_00".equals(p.targetId())));
        assertEquals("minecraft:item_12", capped.proposals().get(0).targetId());
        ProposalSchemaValidator.Result schema = ProposalSchemaValidator.validateDocument(capped);
        assertTrue(schema.ok(), schema.code() + " " + schema.detail());
    }

    @Test
    void observationsMatchHeuristicPath() {
        JevAssembly.Metrics metrics = new JevAssembly.Metrics(0.4, 3, 400000, 50000, 10000, 1.0);
        ProposalDocument heuristic =
                ProposalDocument.fromAggregateSigned(
                        SECRET,
                        DEPLOY,
                        1_700_000_000L,
                        metrics.gini(),
                        metrics.playerCount(),
                        metrics.totalSupplyMinor(),
                        metrics.sourceVolumeMinor(),
                        metrics.sinkVolumeMinor(),
                        metrics.basketIndex(),
                        List.of(item("minecraft:diamond", 100)),
                        "live-2023-11-14",
                        List.of("deterministic-heuristic"));
        ProposalDocument jev =
                assemble(List.of(item("minecraft:diamond", 100)), Map.of("minecraft:diamond", answerForPercent(0)));
        assertEquals(heuristic.observations(), jev.observations());
        assertTrue(jev.warnings().contains("jev-1.13.0"));
        ProposalVerifier.Result verified = new ProposalVerifier(SECRET, DEPLOY).verify(jev, 1_700_000_000L);
        assertTrue(verified.ok(), verified.code() + " " + verified.detail());
    }

    @Test
    void classifyUsesTheSameHoldOrderAsAssemble() {
        double[] torn = new double[JevAssembly.LEVELS];
        torn[0] = 0.4;
        torn[6] = 0.6;
        List<ProposalDocument.CatalogPrice> catalog = new ArrayList<>();
        Map<String, JevAssembly.ScoreAnswer> answers = new LinkedHashMap<>();
        catalog.add(item("minecraft:quiet", 100));
        answers.put("minecraft:quiet", new JevAssembly.ScoreAnswer(3.2, torn));
        catalog.add(item("minecraft:unsure", 100));
        answers.put("minecraft:unsure", new JevAssembly.ScoreAnswer(6, torn));
        catalog.add(item("minecraft:dirt", 0.2));
        answers.put("minecraft:dirt", answerForPercent(1.0));
        catalog.add(item("minecraft:diamond", 100));
        answers.put("minecraft:diamond", answerForPercent(2.0));

        List<JevAssembly.Diagnosis> rows = JevAssembly.classify(catalog, answers);
        assertEquals("small_change", hold(rows, "minecraft:quiet"));
        assertEquals(0.0, row(rows, "minecraft:quiet").confidence(), 1e-12);
        assertEquals(7, row(rows, "minecraft:quiet").probabilities().length);
        assertEquals("low_confidence", hold(rows, "minecraft:unsure"));
        assertEquals("rounded_noop", hold(rows, "minecraft:dirt"));
        assertEquals("kept", hold(rows, "minecraft:diamond"));

        List<ProposalDocument.CatalogPrice> many = new ArrayList<>();
        Map<String, JevAssembly.ScoreAnswer> manyAnswers = new LinkedHashMap<>();
        for (int n = 0; n < 13; n++) {
            String id = String.format("minecraft:item_%02d", n);
            many.add(item(id, 100));
            manyAnswers.put(id, answerForPercent(0.5 + n * 0.1));
        }
        List<JevAssembly.Diagnosis> capped = JevAssembly.classify(many, manyAnswers);
        ProposalDocument doc = assemble(many, manyAnswers);
        assertEquals("cut_by_top12", hold(capped, "minecraft:item_00"));
        for (ProposalDocument.PriceProposal proposal : doc.proposals()) {
            assertEquals("kept", hold(capped, proposal.targetId()));
        }
        String json =
                EconomyProposalWorkerMain.diagnosisJson(
                        "jev-1.13.0", 10, 2, "src \"x\"", "v2", 1, capped);
        assertTrue(json.contains("\"cut_by_top12\": 1"));
        assertTrue(json.contains("\"kept\": 12"));
        assertTrue(json.contains("src \\\"x\\\""));
        assertFalse(json.contains("held_by_players"));
        assertFalse(json.contains("apiKey"));
        assertFalse(json.contains("Bearer"));
    }

    @Test
    void fewTradesGateMatchesThePlanTable() {
        List<ProposalDocument.CatalogPrice> catalog =
                List.of(
                        item("minecraft:coal", 2),
                        item("minecraft:bone", 2),
                        item("minecraft:pile", 100),
                        item("minecraft:rise", 100),
                        item("minecraft:solo", 100),
                        item("minecraft:quiet", 100),
                        item("minecraft:torn", 100),
                        item("minecraft:cheap", 1),
                        item("minecraft:deep", 100),
                        item("minecraft:edge", 100),
                        item("minecraft:short", 100),
                        item("minecraft:ghost", 100),
                        item("minecraft:flat", 100));
        Map<String, JevAssembly.ScoreAnswer> answers = new LinkedHashMap<>();
        answers.put("minecraft:coal", answerForPercent(0.48));
        answers.put("minecraft:bone", answerForPercent(-1));
        answers.put("minecraft:pile", answerForPercent(-2.5));
        answers.put("minecraft:rise", answerForPercent(2));
        answers.put("minecraft:solo", answerForPercent(-2.5));
        answers.put("minecraft:quiet", answerForPercent(-0.1));
        double[] torn = new double[JevAssembly.LEVELS];
        torn[0] = 0.4;
        torn[6] = 0.6;
        answers.put("minecraft:torn", new JevAssembly.ScoreAnswer(0, torn));
        answers.put("minecraft:cheap", answerForPercent(-0.4));
        answers.put("minecraft:deep", answerForPercent(-2.5));
        answers.put("minecraft:edge", answerForPercent(1));
        answers.put("minecraft:short", answerForPercent(2));
        answers.put("minecraft:ghost", answerForPercent(2));
        answers.put("minecraft:flat", answerForPercent(0));

        String json =
                aggregate(
                        String.join(
                                ",",
                                flow("minecraft:coal", 3, 3, 0),
                                flow("minecraft:bone", 3, 0, 192),
                                flow("minecraft:pile", 0, 0, 0),
                                flow("minecraft:rise", 0, 0, 0),
                                flow("minecraft:solo", 0, 0, 0),
                                flow("minecraft:quiet", 0, 0, 0),
                                flow("minecraft:torn", 0, 0, 0),
                                flow("minecraft:cheap", 0, 0, 0),
                                flow("minecraft:deep", 3, 10, 6),
                                flow("minecraft:edge", 3, 10, 5),
                                flow("minecraft:short", 2, 0, 100),
                                flow("minecraft:flat", 0, 0, 0)),
                        String.join(
                                ",",
                                holding("minecraft:coal", 0, 0, 0, 0),
                                holding("minecraft:bone", 64, 0, 0, 1),
                                holding("minecraft:pile", 100, 150, 50, 2),
                                holding("minecraft:rise", 100, 150, 50, 2),
                                holding("minecraft:solo", 300, 0, 0, 1),
                                holding("minecraft:quiet", 100, 150, 50, 2),
                                holding("minecraft:torn", 100, 150, 50, 2),
                                holding("minecraft:cheap", 100, 150, 50, 2),
                                holding("minecraft:deep", 1000, 0, 0, 9),
                                holding("minecraft:flat", 100, 150, 50, 2)));
        JevAssembly.TradeSignals signals = signalsOf(json);
        assertTrue(signals.holdingsKnown());
        assertEquals(300L, signals.byId().get("minecraft:pile").held());
        assertEquals(2L, signals.byId().get("minecraft:pile").holders());
        assertEquals(3L, signals.byId().get("minecraft:coal").trades());
        assertEquals(3L, signals.byId().get("minecraft:coal").buyQty());
        assertEquals(192L, signals.byId().get("minecraft:bone").sellQty());
        assertNull(signals.byId().get("minecraft:ghost"));

        List<JevAssembly.Diagnosis> rows = JevAssembly.classify(catalog, answers, signals);
        assertEquals("few_trades", hold(rows, "minecraft:coal"));
        assertEquals(0.48, row(rows, "minecraft:coal").percent(), 1e-12);
        assertEquals("kept", hold(rows, "minecraft:bone"));
        assertEquals(-1.0, row(rows, "minecraft:bone").percent(), 1e-12);
        assertEquals("kept", hold(rows, "minecraft:pile"));
        assertEquals(-1.0, row(rows, "minecraft:pile").percent(), 1e-12);
        assertEquals("few_trades", hold(rows, "minecraft:rise"));
        assertEquals("few_trades", hold(rows, "minecraft:solo"));
        assertEquals(-2.5, row(rows, "minecraft:solo").percent(), 1e-12);
        assertEquals("small_change", hold(rows, "minecraft:quiet"));
        assertEquals("low_confidence", hold(rows, "minecraft:torn"));
        assertEquals(-1.0, row(rows, "minecraft:torn").percent(), 1e-12);
        assertEquals("rounded_noop", hold(rows, "minecraft:cheap"));
        assertEquals("kept", hold(rows, "minecraft:deep"));
        assertEquals(-2.5, row(rows, "minecraft:deep").percent(), 1e-12);
        assertEquals("few_trades", hold(rows, "minecraft:edge"));
        assertEquals("few_trades", hold(rows, "minecraft:short"));
        assertEquals("few_trades", hold(rows, "minecraft:ghost"));
        assertEquals("few_trades", hold(rows, "minecraft:flat"));

        ProposalDocument doc = assemble(catalog, answers, signals);
        assertEquals(
                List.of("minecraft:deep", "minecraft:bone", "minecraft:pile"),
                doc.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList());
        assertEquals(97.5, doc.proposals().get(0).proposed(), 1e-9);
        assertEquals(1.98, doc.proposals().get(1).proposed(), 1e-9);
        assertEquals(99.0, doc.proposals().get(2).proposed(), 1e-9);
        assertEquals("medium", doc.proposals().get(2).risk());
        String report =
                EconomyProposalWorkerMain.diagnosisJson("jev-1.13.0", 1, 1, "gate", "v4", 1, rows);
        assertTrue(report.contains("\"few_trades\": 7"));
        assertTrue(report.contains("\"hold\": \"few_trades\""));
        ProposalSchemaValidator.Result schema = ProposalSchemaValidator.validateDocument(doc);
        assertTrue(schema.ok(), schema.code() + " " + schema.detail());
    }

    @Test
    void v2AggregateLeavesProposalsUnchanged() {
        List<ProposalDocument.CatalogPrice> catalog =
                List.of(item("minecraft:coal", 100), item("minecraft:pile", 100));
        Map<String, JevAssembly.ScoreAnswer> answers =
                Map.of(
                        "minecraft:coal", answerForPercent(0.48),
                        "minecraft:pile", answerForPercent(-2.5));
        ProposalDocument before = assemble(catalog, answers);
        assertNull(JevClient.tradeSignals("{\"schemaVersion\":2,\"playerCount\":1}", JevAssembly.TradeGate.DEFAULT));
        assertNull(JevClient.tradeSignals("{\"schemaVersion\":4,\"playerCount\":1}", JevAssembly.TradeGate.DEFAULT));
        assertNull(JevClient.tradeSignals("{\"playerCount\":1,\"itemFlows\":{\"trades\":1}}", JevAssembly.TradeGate.DEFAULT));
        String holdingsOnly =
                "{\"itemHoldings\":[{\"id\":\"minecraft:pile\",\"players\":300,\"bags\":0,\"containers\":0,\"holders\":2}]}";
        assertNull(JevClient.tradeSignals(holdingsOnly, JevAssembly.TradeGate.DEFAULT));
        ProposalDocument v2 =
                assemble(catalog, answers, JevClient.tradeSignals(holdingsOnly, JevAssembly.TradeGate.DEFAULT));
        assertEquals(before.proposals(), v2.proposals());
        assertEquals(
                List.of("minecraft:pile", "minecraft:coal"),
                before.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList());
        assertEquals(97.5, before.proposals().get(0).proposed(), 1e-9);
        assertEquals(100.48, before.proposals().get(1).proposed(), 1e-9);
    }

    @Test
    void v3KeepsTheGateWithoutTheHeavyException() {
        String v3 =
                aggregate(
                        String.join(",", flow("minecraft:pile", 0, 0, 0), flow("minecraft:bone", 3, 0, 192)),
                        null);
        JevAssembly.TradeSignals signals = signalsOf(v3);
        assertFalse(signals.holdingsKnown());
        assertNull(signals.byId().get("minecraft:pile").held());
        assertNull(signals.byId().get("minecraft:pile").holders());
        List<ProposalDocument.CatalogPrice> catalog =
                List.of(item("minecraft:pile", 100), item("minecraft:bone", 100));
        Map<String, JevAssembly.ScoreAnswer> answers =
                Map.of(
                        "minecraft:pile", answerForPercent(-2.5),
                        "minecraft:bone", answerForPercent(-1));
        List<JevAssembly.Diagnosis> rows = JevAssembly.classify(catalog, answers, signals);
        assertEquals("few_trades", hold(rows, "minecraft:pile"));
        assertEquals(-2.5, row(rows, "minecraft:pile").percent(), 1e-12);
        assertEquals("kept", hold(rows, "minecraft:bone"));
        ProposalDocument doc = assemble(catalog, answers, signals);
        assertEquals(
                List.of("minecraft:bone"),
                doc.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList());
        assertEquals(99.0, doc.proposals().get(0).proposed(), 1e-9);

        JevAssembly.TradeSignals forced =
                new JevAssembly.TradeSignals(
                        false,
                        Map.of("minecraft:pile", new JevAssembly.ItemSignals(0, 0, 0, 300L, 2L)),
                        JevAssembly.TradeGate.DEFAULT);
        assertEquals(
                "few_trades",
                hold(
                        JevAssembly.classify(
                                List.of(item("minecraft:pile", 100)),
                                Map.of("minecraft:pile", answerForPercent(-2.5)),
                                forced),
                        "minecraft:pile"));

        JevAssembly.TradeSignals knownZero =
                signalsOf(
                        "{\"itemFlows\":[{\"id\":\"minecraft:pile\",\"trades\":0,\"buyQty\":0,\"sellQty\":0}],\"itemHoldings\":[]}");
        assertTrue(knownZero.holdingsKnown());
        assertEquals(0L, knownZero.byId().get("minecraft:pile").held());
        assertEquals(
                "few_trades",
                hold(
                        JevAssembly.classify(
                                List.of(item("minecraft:pile", 100)),
                                Map.of("minecraft:pile", answerForPercent(-2.5)),
                                knownZero),
                        "minecraft:pile"));
    }

    @Test
    void gateArgsOverrideDefaultsAndRejectBadValues() throws Exception {
        JevAssembly.TradeGate defaults =
                EconomyProposalWorkerMain.parseTradeGate(new String[] {"--port", "1"});
        assertEquals(3, defaults.minTrades());
        assertEquals(16L, defaults.minQty());
        assertEquals(256L, defaults.heavyHeld());
        assertEquals(2, defaults.heavyHolders());
        assertEquals(1.0, defaults.heavyCutMax(), 0);
        assertEquals(
                3.0,
                EconomyProposalWorkerMain.parseTradeGate(new String[] {"--heavy-cut-max", "3"}).heavyCutMax(),
                0);
        assertEquals(
                0,
                EconomyProposalWorkerMain.parseTradeGate(
                                new String[] {
                                    "--min-trades", "0",
                                    "--min-qty", "0",
                                    "--heavy-held", "0",
                                    "--heavy-holders", "0"
                                })
                        .minTrades());

        JevAssembly.TradeGate looserQty =
                EconomyProposalWorkerMain.parseTradeGate(new String[] {"--min-qty", "3"});
        ProposalDocument coalPasses =
                assemble(
                        List.of(item("minecraft:coal", 2)),
                        Map.of("minecraft:coal", answerForPercent(0.48)),
                        JevClient.tradeSignals(aggregate(flow("minecraft:coal", 3, 3, 0), null), looserQty));
        assertEquals(2.01, coalPasses.proposals().get(0).proposed(), 1e-9);

        JevAssembly.TradeGate stricterTrades =
                EconomyProposalWorkerMain.parseTradeGate(new String[] {"--min-trades", "4"});
        List<JevAssembly.Diagnosis> boneHeld =
                JevAssembly.classify(
                        List.of(item("minecraft:bone", 2)),
                        Map.of("minecraft:bone", answerForPercent(-1)),
                        JevClient.tradeSignals(aggregate(flow("minecraft:bone", 3, 0, 192), null), stricterTrades));
        assertEquals("few_trades", hold(boneHeld, "minecraft:bone"));

        JevAssembly.TradeGate widerCut =
                EconomyProposalWorkerMain.parseTradeGate(
                        new String[] {
                            "--heavy-held", "300",
                            "--heavy-holders", "1",
                            "--heavy-cut-max", "2.5"
                        });
        ProposalDocument soloCut =
                assemble(
                        List.of(item("minecraft:solo", 100)),
                        Map.of("minecraft:solo", answerForPercent(-2.5)),
                        JevClient.tradeSignals(
                                aggregate(
                                        flow("minecraft:solo", 0, 0, 0),
                                        holding("minecraft:solo", 100, 100, 100, 1)),
                                widerCut));
        assertEquals(97.5, soloCut.proposals().get(0).proposed(), 1e-9);

        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--min-trades", "-1"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--min-qty", "-1"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--heavy-held", "-1"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--heavy-holders", "-1"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--heavy-cut-max", "0"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--heavy-cut-max", "3.01"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--heavy-cut-max", "nope"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.parseTradeGate(new String[] {"--min-trades"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.start(new String[] {"--heavy-cut-max", "4", "--port", "0"}));
    }

    @Test
    void fewTradesDoesNotConsumeATop12Slot() {
        List<ProposalDocument.CatalogPrice> catalog = new ArrayList<>();
        Map<String, JevAssembly.ScoreAnswer> answers = new LinkedHashMap<>();
        StringBuilder flows = new StringBuilder();
        for (int n = 0; n < 12; n++) {
            String id = String.format("minecraft:item_%02d", n);
            catalog.add(item(id, 100));
            answers.put(id, answerForPercent(0.5 + n * 0.1));
            if (n > 0) {
                flows.append(',');
            }
            flows.append(flow(id, 3, 16, 0));
        }
        catalog.add(item("minecraft:coal", 100));
        answers.put("minecraft:coal", answerForPercent(3));
        flows.append(',').append(flow("minecraft:coal", 0, 1, 0));
        JevAssembly.TradeSignals signals = signalsOf(aggregate(flows.toString(), null));

        List<JevAssembly.Diagnosis> open = JevAssembly.classify(catalog, answers);
        assertEquals("kept", hold(open, "minecraft:coal"));
        assertEquals("cut_by_top12", hold(open, "minecraft:item_00"));

        List<JevAssembly.Diagnosis> gated = JevAssembly.classify(catalog, answers, signals);
        assertEquals("few_trades", hold(gated, "minecraft:coal"));
        assertEquals("kept", hold(gated, "minecraft:item_00"));
        ProposalDocument doc = assemble(catalog, answers, signals);
        assertEquals(12, doc.proposals().size());
        assertTrue(doc.proposals().stream().noneMatch(p -> "minecraft:coal".equals(p.targetId())));
        assertTrue(doc.proposals().stream().anyMatch(p -> "minecraft:item_00".equals(p.targetId())));
    }

    @Test
    void diagnoseModeAcceptsGateArgsWithoutCallingJev() throws Exception {
        String env = System.getenv("TYPESAFE_API_KEY");
        Assumptions.assumeTrue(env == null || env.isBlank(), "TYPESAFE_API_KEY is set");
        Path aggregate = Files.createTempFile("fugu-agg", ".json");
        Path out = Files.createTempFile("fugu-diag", ".json");
        Path missingKey = aggregate.resolveSibling("no-such-jev-key.txt");
        Files.writeString(aggregate, "{\"playerCount\":1,\"catalog\":[{\"id\":\"minecraft:coal\",\"p\":2,\"v\":0}]}");
        try {
            IllegalStateException ex =
                    assertThrows(
                            IllegalStateException.class,
                            () ->
                                    EconomyProposalWorkerMain.runDiagnose(
                                            new String[] {
                                                "--jev-diagnose", out.toString(),
                                                "--aggregate-file", aggregate.toString(),
                                                "--jev-key-file", missingKey.toString(),
                                                "--min-trades", "4",
                                                "--min-qty", "8",
                                                "--heavy-held", "10",
                                                "--heavy-holders", "1",
                                                "--heavy-cut-max", "1.5"
                                            }));
            assertTrue(ex.getMessage().contains("API key"));
        } finally {
            Files.deleteIfExists(aggregate);
            Files.deleteIfExists(out);
        }
    }

    @Test
    void diagnose3ReplayHoldsCoalAndCobblestone() throws Exception {
        Path diagnosis = evidenceFile("jev-diagnose-3.json");
        Path aggregateFile = evidenceFile("jev-diagnose-3-aggregate.json");
        Assumptions.assumeTrue(
                diagnosis != null && aggregateFile != null, "diagnose 3 evidence absent");
        String aggregate = Files.readString(aggregateFile);
        Map<String, JevAssembly.ScoreAnswer> answers = answersFromDiagnosis(Files.readString(diagnosis));
        List<ProposalDocument.CatalogPrice> catalog = ProposalDocument.parseCatalog(aggregate);
        JevAssembly.TradeSignals signals =
                JevClient.tradeSignals(aggregate, JevAssembly.TradeGate.DEFAULT);
        assertTrue(signals != null && signals.holdingsKnown());
        List<JevAssembly.Diagnosis> before = JevAssembly.classify(catalog, answers);
        List<JevAssembly.Diagnosis> after =
                EconomyProposalWorkerMain.classifyAggregate(
                        aggregate, answers, JevAssembly.TradeGate.DEFAULT);
        assertEquals("kept", hold(before, "minecraft:coal"));
        assertEquals("few_trades", hold(after, "minecraft:coal"));
        assertEquals(row(before, "minecraft:coal").percent(), row(after, "minecraft:coal").percent(), 0);
        assertEquals("low_confidence", hold(before, "minecraft:bone"));
        assertEquals("low_confidence", hold(after, "minecraft:bone"));
        assertEquals(row(before, "minecraft:bone").percent(), row(after, "minecraft:bone").percent(), 0);
        assertEquals("rounded_noop", hold(before, "minecraft:cobblestone"));
        assertEquals("few_trades", hold(after, "minecraft:cobblestone"));
        assertEquals(
                row(before, "minecraft:cobblestone").percent(),
                row(after, "minecraft:cobblestone").percent(),
                0);
        ProposalDocument open = assemble(catalog, answers);
        ProposalDocument gated = assemble(catalog, answers, signals);
        assertEquals(
                List.of("minecraft:coal"),
                open.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList());
        assertTrue(gated.proposals().isEmpty());
    }

    @Test
    void rarePriceNeedsTenTradesAndIgnoresHoldingsCut() {
        JevAssembly.TradeSignals heavy =
                new JevAssembly.TradeSignals(
                        true,
                        Map.of("minecraft:elytra", new JevAssembly.ItemSignals(0, 0, 0, 500L, 3L)),
                        JevAssembly.TradeGate.DEFAULT);
        assertEquals(
                "few_trades",
                hold(
                        JevAssembly.classify(
                                List.of(item("minecraft:elytra", 15_000)),
                                Map.of("minecraft:elytra", answerForPercent(-2.5)),
                                heavy),
                        "minecraft:elytra"));
        JevAssembly.TradeSignals shortOfRare =
                signalsOf(aggregate(flow("minecraft:elytra", 9, 64, 0), null));
        assertEquals(
                "few_trades",
                hold(
                        JevAssembly.classify(
                                List.of(item("minecraft:elytra", 15_000)),
                                Map.of("minecraft:elytra", answerForPercent(1)),
                                shortOfRare),
                        "minecraft:elytra"));
        ProposalDocument enough =
                assemble(
                        List.of(item("minecraft:elytra", 15_000)),
                        Map.of("minecraft:elytra", answerForPercent(1)),
                        signalsOf(aggregate(flow("minecraft:elytra", 10, 64, 0), null)));
        assertEquals(
                List.of("minecraft:elytra"),
                enough.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList());
        ProposalDocument common =
                assemble(
                        List.of(item("minecraft:coal", 999)),
                        Map.of("minecraft:coal", answerForPercent(1)),
                        signalsOf(aggregate(flow("minecraft:coal", 3, 16, 0), null)));
        assertEquals(
                List.of("minecraft:coal"),
                common.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList());
    }

    @Test
    void priceAfterRejectsExceedingMaxPrice() {
        assertNull(JevAssembly.priceAfter(ProposalSchemaValidator.MAX_PRICE, 1.0));
        assertNull(JevAssembly.priceAfter(Double.MAX_VALUE, 1.0));
        assertNull(JevAssembly.priceAfter(Double.POSITIVE_INFINITY, 1.0));
    }

    @Test
    void saturatingMathSaturatesClampsAndNeverGoesNegative() {
        assertEquals(3L, SaturatingMath.saturatedAdd(1, 2));
        assertEquals(0L, SaturatingMath.saturatedAdd(0, 0));
        assertEquals(Long.MAX_VALUE, SaturatingMath.saturatedAdd(Long.MAX_VALUE, 1));
        assertEquals(Long.MAX_VALUE, SaturatingMath.saturatedAdd(Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, SaturatingMath.saturatedAdd(Long.MAX_VALUE - 1, 1));
        assertEquals(Long.MAX_VALUE - 1, SaturatingMath.saturatedAdd(Long.MAX_VALUE - 2, 1));
        assertEquals(10L, SaturatingMath.saturatedAdd(-5, 10));
        assertEquals(10L, SaturatingMath.saturatedAdd(10, -5));
        assertEquals(0L, SaturatingMath.saturatedAdd(-5, -7));
        assertEquals(Long.MAX_VALUE, SaturatingMath.saturatedAdd(Long.MAX_VALUE, 0));

        assertEquals(3, SaturatingMath.clampToNonNegativeInt(3.9));
        assertEquals(0, SaturatingMath.clampToNonNegativeInt(0));
        assertEquals(0, SaturatingMath.clampToNonNegativeInt(-1));
        assertEquals(0, SaturatingMath.clampToNonNegativeInt(Double.NaN));
        assertEquals(0, SaturatingMath.clampToNonNegativeInt(Double.POSITIVE_INFINITY));
        assertEquals(0, SaturatingMath.clampToNonNegativeInt(Double.NEGATIVE_INFINITY));
        assertEquals(Integer.MAX_VALUE, SaturatingMath.clampToNonNegativeInt(Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, SaturatingMath.clampToNonNegativeInt(3.0e9));

        assertEquals(123L, SaturatingMath.clampToNonNegativeLong(123.9));
        assertEquals(0L, SaturatingMath.clampToNonNegativeLong(0));
        assertEquals(0L, SaturatingMath.clampToNonNegativeLong(-1));
        assertEquals(0L, SaturatingMath.clampToNonNegativeLong(Double.NaN));
        assertEquals(0L, SaturatingMath.clampToNonNegativeLong(Double.POSITIVE_INFINITY));
        assertEquals(0L, SaturatingMath.clampToNonNegativeLong(Double.NEGATIVE_INFINITY));
        assertEquals(Long.MAX_VALUE, SaturatingMath.clampToNonNegativeLong((double) Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, SaturatingMath.clampToNonNegativeLong(1.0e30));
        assertEquals(9_000_000_000_000_000_000L, SaturatingMath.clampToNonNegativeLong(9.0e18));
    }

    @Test
    void maxQuantitiesPassTheGateInsteadOfWrappingNegative() {
        String json =
                aggregate(
                        flow("minecraft:bone", Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE),
                        holding(
                                "minecraft:bone",
                                Long.MAX_VALUE,
                                Long.MAX_VALUE,
                                Long.MAX_VALUE,
                                Long.MAX_VALUE));
        JevAssembly.TradeSignals signals = signalsOf(json);
        assertEquals(Long.MAX_VALUE, signals.byId().get("minecraft:bone").held());
        assertTrue(signals.byId().get("minecraft:bone").held() >= 0);

        // buyQty + sellQty would wrap to -2 with raw addition and fail the gate as few_trades.
        List<JevAssembly.Diagnosis> rows =
                JevAssembly.classify(
                        List.of(item("minecraft:bone", 100)),
                        Map.of("minecraft:bone", answerForPercent(1.0)),
                        signals);
        assertEquals("kept", hold(rows, "minecraft:bone"));
        ProposalDocument doc =
                assemble(
                        List.of(item("minecraft:bone", 100)),
                        Map.of("minecraft:bone", answerForPercent(1.0)),
                        signals);
        assertEquals(1, doc.proposals().size());
        assertEquals(101.0, doc.proposals().get(0).proposed(), 1e-9);
    }

    @Test
    void maxHoldingsStillTriggerTheHeavyHeldCut() {
        // players=Long.MAX_VALUE, bags/containers=1 would wrap held negative with raw addition.
        String json =
                aggregate(
                        flow("minecraft:pile", 0, 0, 0),
                        holding("minecraft:pile", Long.MAX_VALUE, 1, 1, 2));
        JevAssembly.TradeSignals signals = signalsOf(json);
        assertEquals(Long.MAX_VALUE, signals.byId().get("minecraft:pile").held());

        List<JevAssembly.Diagnosis> rows =
                JevAssembly.classify(
                        List.of(item("minecraft:pile", 100)),
                        Map.of("minecraft:pile", answerForPercent(-2.5)),
                        signals);
        assertEquals("kept", hold(rows, "minecraft:pile"));
        assertEquals(-1.0, row(rows, "minecraft:pile").percent(), 1e-12);
        ProposalDocument doc =
                assemble(
                        List.of(item("minecraft:pile", 100)),
                        Map.of("minecraft:pile", answerForPercent(-2.5)),
                        signals);
        assertEquals(1, doc.proposals().size());
        assertEquals(99.0, doc.proposals().get(0).proposed(), 1e-9);
    }

    private static String hold(List<JevAssembly.Diagnosis> rows, String id) {
        return row(rows, id).hold();
    }

    private static JevAssembly.Diagnosis row(List<JevAssembly.Diagnosis> rows, String id) {
        for (JevAssembly.Diagnosis row : rows) {
            if (id.equals(row.id())) {
                return row;
            }
        }
        throw new AssertionError(id);
    }

    private static ProposalDocument assemble(
            List<ProposalDocument.CatalogPrice> catalog, Map<String, JevAssembly.ScoreAnswer> answers) {
        return JevAssembly.assemble(
                SECRET,
                DEPLOY,
                1_700_000_000L,
                "live-2023-11-14",
                new JevAssembly.Metrics(0.4, 3, 400000, 50000, 10000, 1.0),
                catalog,
                "jev-1.13.0",
                answers);
    }

    private static ProposalDocument assemble(
            List<ProposalDocument.CatalogPrice> catalog,
            Map<String, JevAssembly.ScoreAnswer> answers,
            JevAssembly.TradeSignals signals) {
        return JevAssembly.assemble(
                SECRET,
                DEPLOY,
                1_700_000_000L,
                "live-2023-11-14",
                new JevAssembly.Metrics(0.4, 3, 400000, 50000, 10000, 1.0),
                catalog,
                "jev-1.13.0",
                answers,
                signals);
    }

    private static JevAssembly.TradeSignals signalsOf(String json) {
        JevAssembly.TradeSignals signals = JevClient.tradeSignals(json, JevAssembly.TradeGate.DEFAULT);
        if (signals == null) {
            throw new AssertionError("expected itemFlows");
        }
        return signals;
    }

    private static String aggregate(String flows, String holdings) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"playerCount\":1,\"itemFlows\":[").append(flows).append(']');
        if (holdings != null) {
            sb.append(",\"itemHoldings\":[").append(holdings).append(']');
        }
        sb.append('}');
        return sb.toString();
    }

    private static String flow(String id, long trades, long buyQty, long sellQty) {
        return "{\"id\":\""
                + id
                + "\",\"trades\":"
                + trades
                + ",\"buyQty\":"
                + buyQty
                + ",\"sellQty\":"
                + sellQty
                + "}";
    }

    private static String holding(String id, long players, long bags, long containers, long holders) {
        return "{\"id\":\""
                + id
                + "\",\"players\":"
                + players
                + ",\"bags\":"
                + bags
                + ",\"containers\":"
                + containers
                + ",\"holders\":"
                + holders
                + "}";
    }

    private static Path evidenceFile(String name) {
        Path dir = Path.of("").toAbsolutePath();
        for (int n = 0; n < 8 && dir != null; n++) {
            Path candidate = dir.resolve("distribution").resolve("spikes").resolve("evidence").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

    private static Map<String, JevAssembly.ScoreAnswer> answersFromDiagnosis(String json) {
        Map<String, JevAssembly.ScoreAnswer> answers = new LinkedHashMap<>();
        for (JsonMini.JsonValue item : JsonMini.parse(json).get("items").array()) {
            List<JsonMini.JsonValue> probs = item.get("probabilities").array();
            double[] levels = new double[JevAssembly.LEVELS];
            if (probs.size() != levels.length) {
                throw new AssertionError(item.get("id").string());
            }
            for (int i = 0; i < levels.length; i++) {
                levels[i] = probs.get(i).number();
            }
            answers.put(
                    item.get("id").string(), new JevAssembly.ScoreAnswer(item.get("score").number(), levels));
        }
        return answers;
    }

    private static ProposalDocument.CatalogPrice item(String id, double price) {
        return new ProposalDocument.CatalogPrice(id, price, 1);
    }

    /** Percent on the -3..+3 line, with probability only on the two surrounding levels. */
    private static JevAssembly.ScoreAnswer answerForPercent(double percent) {
        double score = percent + 3.0;
        int lo = (int) Math.floor(score + 1e-9);
        double frac = score - lo;
        double[] p = new double[JevAssembly.LEVELS];
        if (frac < 1e-9) {
            p[lo] = 1;
        } else {
            p[lo] = 1 - frac;
            p[lo + 1] = frac;
        }
        return new JevAssembly.ScoreAnswer(score, p);
    }

    /** Equal mass on {@code level} and the next level. Score sits halfway between them. */
    private static JevAssembly.ScoreAnswer split(int level, double highWeight) {
        double[] p = new double[JevAssembly.LEVELS];
        p[level] = 1 - highWeight;
        p[level + 1] = highWeight;
        return new JevAssembly.ScoreAnswer(level + highWeight, p);
    }
}
