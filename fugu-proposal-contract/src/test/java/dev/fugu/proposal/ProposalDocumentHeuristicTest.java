package dev.fugu.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ProposalDocumentHeuristicTest {
    @Test
    void mildTrimSignal_requiresSourceDominanceAndWealth() {
        assertFalse(ProposalDocument.mildTrimSignal(100, 100, 500_000, 2));
        assertFalse(ProposalDocument.mildTrimSignal(300, 100, 50_000, 2));
        assertTrue(ProposalDocument.mildTrimSignal(300, 100, 400_000, 2));
    }

    @Test
    void heuristicUsesLiveCatalogPrices() {
        ProposalDocument doc =
                ProposalDocument.fromAggregateSigned(
                        "secret",
                        "deploy-x",
                        1_700_000_000L,
                        0.4,
                        3,
                        400_000L,
                        50_000L,
                        10_000L,
                        1.0,
                        List.of(
                                new ProposalDocument.CatalogPrice("minecraft:diamond", 200.0, 3),
                                new ProposalDocument.CatalogPrice("minecraft:iron_ingot", 20.0, 2),
                                new ProposalDocument.CatalogPrice("minecraft:coal", 4.0, 1)),
                        "test",
                        List.of());
        assertTrue(
                doc.proposals().stream()
                        .anyMatch(
                                p ->
                                        "minecraft:diamond".equals(p.targetId())
                                                && Math.abs(p.current() - 200.0) < 1e-9));
        assertTrue(
                doc.proposals().stream()
                        .anyMatch(
                                p ->
                                        "minecraft:iron_ingot".equals(p.targetId())
                                                && Math.abs(p.current() - 20.0) < 1e-9));
    }

    @Test
    void parseCatalog_readsCompactArray() {
        String json =
                "{\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":102.5,\"v\":1},"
                        + "{\"id\":\"minecraft:bread\",\"p\":3.0,\"v\":0}]}";
        var cat = ProposalDocument.parseCatalog(json);
        assertEquals(2, cat.size());
        assertEquals("minecraft:diamond", cat.get(0).targetId());
        assertEquals(102.5, cat.get(0).price(), 1e-9);
    }

    @Test
    void heuristicBootstrapBiasesUp() {
        ProposalDocument doc =
                ProposalDocument.fromAggregateSigned(
                        "secret",
                        "deploy-x",
                        1_700_000_000L,
                        0.25,
                        3,
                        100_000L,
                        0L,
                        0L,
                        "test",
                        List.of());
        assertTrue(
                doc.proposals().stream().allMatch(p -> p.proposed() >= p.current() - 1e-9),
                "bootstrap should not propose broad deflation");
    }

    @Test
    void heuristicSkipsItemsThatMissTheTradeMinimum() {
        ProposalDocument doc =
                ProposalDocument.fromAggregateSigned(
                        "secret",
                        "deploy-x",
                        1_700_000_000L,
                        0.4,
                        3,
                        400_000L,
                        50_000L,
                        10_000L,
                        1.0,
                        List.of(
                                new ProposalDocument.CatalogPrice("minecraft:diamond", 200.0, 3),
                                new ProposalDocument.CatalogPrice("minecraft:iron_ingot", 20.0, 2),
                                new ProposalDocument.CatalogPrice("minecraft:netherite_scrap", 2500.0, 0)),
                        Map.of(
                                "minecraft:diamond", new long[] {3, 16},
                                "minecraft:iron_ingot", new long[] {1, 20},
                                "minecraft:netherite_scrap", new long[] {9, 64}),
                        PriceTradeRules.COMMON_MIN_TRADES,
                        PriceTradeRules.COMMON_MIN_QTY,
                        "test",
                        List.of());
        assertTrue(doc.proposals().stream().anyMatch(p -> "minecraft:diamond".equals(p.targetId())));
        assertTrue(doc.proposals().stream().noneMatch(p -> "minecraft:iron_ingot".equals(p.targetId())));
        assertTrue(doc.proposals().stream().noneMatch(p -> "minecraft:netherite_scrap".equals(p.targetId())));
        assertEquals("", doc.noChangeReason());
    }

    @Test
    void knownTradesDoNotInventStandInPrices() {
        ProposalDocument doc =
                ProposalDocument.fromAggregateSigned(
                        "secret",
                        "deploy-x",
                        1_700_000_000L,
                        0.4,
                        3,
                        400_000L,
                        0L,
                        0L,
                        1.0,
                        List.of(new ProposalDocument.CatalogPrice("minecraft:coal", 2.0, 0)),
                        Map.of(),
                        3,
                        16,
                        "test",
                        List.of());
        assertTrue(doc.proposals().isEmpty());
        assertEquals("few-trades", doc.noChangeReason());
    }
}
