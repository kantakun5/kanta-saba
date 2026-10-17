package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.AnonymousAggregateSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

final class AnonymousAggregateCoreTest {
    @Test
    void gini_equalBalances_isZero() {
        assertEquals(0.0, AnonymousAggregateCore.gini(List.of(100L, 100L, 100L)), 1e-9);
    }

    @Test
    void gini_empty_isZero() {
        assertEquals(0.0, AnonymousAggregateCore.gini(List.of()), 1e-9);
    }

    @Test
    void gini_unequal_isPositive() {
        double g = AnonymousAggregateCore.gini(List.of(0L, 0L, 100L));
        assertTrue(g > 0.5, "expected high inequality, got " + g);
    }

    @Test
    void percentile_p50() {
        assertEquals(20L, AnonymousAggregateCore.percentile(List.of(10L, 20L, 30L), 0.50));
    }

    @Test
    void basketIndex_atSeed_isOne() {
        var catalog =
                List.of(
                        new AnonymousAggregateSnapshot.CatalogQuote("minecraft:bread", 3.0, 0),
                        new AnonymousAggregateSnapshot.CatalogQuote("minecraft:oak_log", 4.0, 0),
                        new AnonymousAggregateSnapshot.CatalogQuote("minecraft:iron_ingot", 10.0, 0),
                        new AnonymousAggregateSnapshot.CatalogQuote("minecraft:coal", 2.0, 0),
                        new AnonymousAggregateSnapshot.CatalogQuote("minecraft:ender_pearl", 125.0, 0));
        assertEquals(1.0, AnonymousAggregateCore.basketIndex(catalog), 1e-9);
    }

    @Test
    void snapshotMintBurnAndCatalogArePositive() {
        try (dev.fugu.core.FuguCore core = dev.fugu.core.FuguCore.openInMemory()) {
            var ctx = activate(core, 1L);
            var coin = new dev.fugu.contracts.ids.CurrencyId("fugu_coin");
            var player = new dev.fugu.contracts.ids.PlayerId("agg-player");
            var unused = new dev.fugu.contracts.ids.AccountId("unused:sink");
            assertEquals(
                    dev.fugu.contracts.error.FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new dev.fugu.api.currency.CurrencyService.PostingRequest(
                                            new dev.fugu.contracts.ids.IdempotencyKey("agg-src"),
                                            player,
                                            unused,
                                            dev.fugu.contracts.money.Money.ofMinor(coin, 1_000),
                                            ctx,
                                            "jobs_pay"))
                            .errorCode());
            assertEquals(
                    dev.fugu.contracts.error.FuguErrorCode.OK,
                    core.currency()
                            .postSinkCharge(
                                    new dev.fugu.api.currency.CurrencyService.PostingRequest(
                                            new dev.fugu.contracts.ids.IdempotencyKey("agg-sink"),
                                            player,
                                            unused,
                                            dev.fugu.contracts.money.Money.ofMinor(coin, 200),
                                            ctx,
                                            "server_shop_buy"))
                            .errorCode());
            AnonymousAggregateSnapshot snap = core.anonymousAggregates().snapshot("dep-agg");
            assertTrue(snap.sourceVolumeMinor() >= 1_000L, "mint=" + snap.sourceVolumeMinor());
            assertTrue(snap.sinkVolumeMinor() >= 200L, "burn=" + snap.sinkVolumeMinor());
            assertTrue(snap.catalog().size() >= 20);
            assertTrue(snap.toJson().contains("\"catalog\":["));
            assertEquals(4, snap.schemaVersion());
            assertEquals(AnonymousAggregateSnapshot.SCHEMA_VERSION, snap.schemaVersion());
            assertEquals(snap.catalog().size(), snap.itemFlows().size());
            assertEquals(snap.catalog().size(), snap.itemHoldings().size());
            assertTrue(snap.itemFlows().stream().allMatch(f -> f.trades() == 0));
            assertTrue(
                    snap.itemHoldings()
                            .stream()
                            .allMatch(h -> h.players() == 0 && h.bags() == 0 && h.containers() == 0 && h.holders() == 0));
            String json = snap.toJson();
            assertTrue(json.contains("\"schemaVersion\":4"));
            assertTrue(json.indexOf("\"catalog\":") < json.indexOf("\"holdVolumeByReason\":"));
            assertTrue(json.indexOf("\"holdVolumeByReason\":") < json.indexOf("\"operationCountByStatus\":"));
            assertTrue(json.indexOf("\"operationCountByStatus\":") < json.indexOf("\"itemFlows\":"));
            assertTrue(json.indexOf("\"itemFlows\":") < json.indexOf("\"itemHoldings\":"));
        }
    }

    private static dev.fugu.contracts.control.ControlContext activate(
            dev.fugu.core.FuguCore core, long epoch) {
        var adopted =
                core.controlPlane()
                        .adoptContract(
                                new dev.fugu.api.control.ControlPlaneService.AdoptRequest(
                                        new dev.fugu.contracts.ids.DeploymentId("dep-agg-1"),
                                        epoch,
                                        true));
        assertEquals(dev.fugu.contracts.error.FuguErrorCode.OK, adopted.errorCode());
        return adopted.adoptedContext();
    }
}
