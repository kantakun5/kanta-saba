package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OracleApplierTest {
    private static final String SECRET = "test-secret-0123456789";
    private static final String DEPLOY = "deploy-s3-paper-26.2-87";

    @Test
    void applyRoundsLowPriceItemsInsideGuardrailAndSkipsUnchanged() {
        FakeOracle oracle = new FakeOracle();
        oracle.put("minecraft:cobblestone", 0.5);
        oracle.put("minecraft:wheat", 1.5);
        oracle.put("minecraft:dirt", 0.2);
        oracle.put("minecraft:netherrack", 0.3);
        oracle.put("minecraft:glass", 1.2);

        // Propose +3% relative change (e.g. 100 -> 103) rebased onto live prices.
        ProposalDocument doc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        1_700_000_000L,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        List.of(
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:cobblestone", 100.0, 103.0, "low"),
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:wheat", 100.0, 103.0, "low"),
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:dirt", 100.0, 103.0, "low"),
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:netherrack", 100.0, 103.0, "low"),
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:glass", 100.0, 103.0, "low")),
                        List.of(),
                        "");

        PriceOracleService.ApplyResult result = OracleApplier.apply(doc, "test", oracle);
        assertTrue(result.ok(), result.code() + " " + result.detail());
        assertEquals(1, oracle.appliedRequests.size());
        List<PriceOracleService.PriceChange> changes = oracle.appliedRequests.get(0).changes();
        assertEquals(3, changes.size());
        assertEquals(0.51, oracle.getQuote("minecraft:cobblestone").orElseThrow().price(), 1e-9);
        assertEquals(1.54, oracle.getQuote("minecraft:wheat").orElseThrow().price(), 1e-9);
        assertEquals(1.23, oracle.getQuote("minecraft:glass").orElseThrow().price(), 1e-9);
        assertEquals(0.2, oracle.getQuote("minecraft:dirt").orElseThrow().price(), 1e-9);
        assertEquals(0.3, oracle.getQuote("minecraft:netherrack").orElseThrow().price(), 1e-9);
        for (PriceOracleService.PriceChange ch : changes) {
            double delta = Math.abs(ch.to() - ch.from()) / ch.from();
            assertTrue(
                    delta <= ProposalSchemaValidator.MAX_PRICE_DELTA_RATIO + 1e-9,
                    ch.targetId() + " delta=" + delta);
        }
    }

    @Test
    void applyReturnsNoChangeWhenOnlyLowPriceNoopItemsRemain() {
        FakeOracle oracle = new FakeOracle();
        oracle.put("minecraft:dirt", 0.2);
        oracle.put("minecraft:netherrack", 0.3);

        ProposalDocument doc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        1_700_000_000L,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        List.of(
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:dirt", 100.0, 103.0, "low"),
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:netherrack", 100.0, 97.0, "low")),
                        List.of(),
                        "");

        PriceOracleService.ApplyResult result = OracleApplier.apply(doc, "test", oracle);
        assertTrue(result.ok());
        assertTrue(result.detail().startsWith("NO_CHANGE:"));
        assertTrue(oracle.appliedRequests.isEmpty());
    }

    @Test
    void applyRejectsExtremeLivePrice() {
        FakeOracle oracle = new FakeOracle();
        oracle.put("minecraft:diamond", Double.MAX_VALUE);

        ProposalDocument doc =
                ProposalDocument.fromAnalysisSigned(
                        SECRET,
                        DEPLOY,
                        1_700_000_000L,
                        "test-day",
                        List.of(new ProposalDocument.Observation("gini", 0.4, 0.9)),
                        List.of(
                                new ProposalDocument.PriceProposal(
                                        "price", "minecraft:diamond", 100.0, 102.0, "low")),
                        List.of(),
                        "");

        PriceOracleService.ApplyResult result = OracleApplier.apply(doc, "test", oracle);
        assertFalse(result.ok());
        assertEquals("BAD_LIVE", result.code());
    }

    static final class FakeOracle implements PriceOracleService {
        final Map<String, Quote> quotes = new LinkedHashMap<>();
        final List<ApplyRequest> appliedRequests = new ArrayList<>();
        final List<List<String>> clearedDirtyCalls = new ArrayList<>();
        boolean clearAllDirtyCalled;
        long pausedUntilEpochSec;
        ApplyResult forcedApplyFailure;
        long versionSeq = 1;

        void put(String id, double price) {
            quotes.put(id, new Quote(id, price, 1L, 0L, "seed"));
        }

        @Override
        public List<Quote> listQuotes() {
            return List.copyOf(quotes.values());
        }

        @Override
        public Optional<Quote> getQuote(String targetId) {
            return Optional.ofNullable(quotes.get(targetId));
        }

        @Override
        public ApplyResult apply(ApplyRequest request) {
            if (forcedApplyFailure != null) {
                return forcedApplyFailure;
            }
            appliedRequests.add(request);
            long v = ++versionSeq;
            StringBuilder detail = new StringBuilder();
            for (PriceChange ch : request.changes()) {
                quotes.put(ch.targetId(), new Quote(ch.targetId(), ch.to(), v, 0L, request.proposalId()));
                if (detail.length() > 0) {
                    detail.append(';');
                }
                detail.append(ch.targetId()).append(':').append(ch.from()).append("->").append(ch.to());
            }
            return ApplyResult.ok(v, detail.toString());
        }

        @Override
        public List<BasePrice> baseTable() {
            return List.of();
        }

        @Override
        public TableReset resetToTable(String targetId) {
            return new TableReset(0, 0L);
        }

        @Override
        public long jevPausedUntilEpochSec() {
            return pausedUntilEpochSec;
        }

        @Override
        public List<String> readyDirtyTargets(long nowEpochSec) {
            return List.of();
        }

        @Override
        public void clearDirtyTargets(List<String> targetIds) {
            clearedDirtyCalls.add(List.copyOf(targetIds));
        }

        @Override
        public void clearAllDirty() {
            clearAllDirtyCalled = true;
        }
    }
}
