package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import dev.fugu.proposal.ProposalVerifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
