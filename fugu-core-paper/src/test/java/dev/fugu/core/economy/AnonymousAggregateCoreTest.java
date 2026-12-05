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

    @Test
    void snapshotExcludesSystemPseudoPlayersOtherCurrenciesAndHeldOrReleasedTransfers() throws Exception {
        try (dev.fugu.core.FuguCore core = dev.fugu.core.FuguCore.openInMemory()) {
            var ctx = activate(core, 1L);
            var coin = new dev.fugu.contracts.ids.CurrencyId("fugu_coin");
            var otherCoin = new dev.fugu.contracts.ids.CurrencyId("other_coin");
            var p1 = new dev.fugu.contracts.ids.PlayerId("agg-p1");
            var p2 = new dev.fugu.contracts.ids.PlayerId("agg-p2");
            var treasury = new dev.fugu.contracts.ids.PlayerId(dev.fugu.core.currency.CurrencyCore.SYSTEM_TREASURY_PLAYER_ID);
            var escrow = new dev.fugu.contracts.ids.PlayerId(dev.fugu.core.currency.CurrencyCore.SYSTEM_MARKET_ESCROW_PLAYER_ID);
            var unused = new dev.fugu.contracts.ids.AccountId("unused:sink");

            core.engine().submitAndJoin(() -> {
                try (var ps = core.engine().connection().prepareStatement(
                        "INSERT INTO currencies(currency_id, scale, amount_contract_version) VALUES (?, 2, 1)")) {
                    ps.setString(1, otherCoin.value());
                    ps.executeUpdate();
                }
                return null;
            });

            // Mint player funds + treasury + escrow + non-fugu_coin funds
            core.currency().postSourceReward(new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-p1"), p1, unused, dev.fugu.contracts.money.Money.ofMinor(coin, 1_000), ctx, "src"));
            core.currency().postSourceReward(new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-tr"), treasury, unused, dev.fugu.contracts.money.Money.ofMinor(coin, 50_000), ctx, "tr"));
            core.currency().postSourceReward(new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-es"), escrow, unused, dev.fugu.contracts.money.Money.ofMinor(coin, 20_000), ctx, "es"));
            core.currency().postSourceReward(new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-other"), p2, unused, dev.fugu.contracts.money.Money.ofMinor(otherCoin, 9_999), ctx, "other"));

            // Even if legacy DB had account_kind = 'PLAYER' on treasury, snapshot excludes it.
            core.engine().submitAndJoin(() -> {
                try (var st = core.engine().connection().createStatement()) {
                    st.executeUpdate("UPDATE accounts SET account_kind = 'PLAYER' WHERE player_id = '00000000-0000-0000-0000-000000000001'");
                }
                return null;
            });

            // Direct transfer (100) -> counted once
            core.currency().transfer(new dev.fugu.api.currency.CurrencyService.TransferRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-xfer"), p1, p2, dev.fugu.contracts.money.Money.ofMinor(coin, 100), ctx, "xfer"));
            // Open hold (250) -> NOT counted
            core.currency().holdFunds(new dev.fugu.api.currency.CurrencyService.HoldRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-hold-open"), p1, p2, dev.fugu.contracts.money.Money.ofMinor(coin, 250), ctx, "open"));
            // Captured hold (300) -> counted ONCE (not 600)
            var capHold = core.currency().holdFunds(new dev.fugu.api.currency.CurrencyService.HoldRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-hold-cap"), p1, p2, dev.fugu.contracts.money.Money.ofMinor(coin, 300), ctx, "cap"));
            core.currency().captureHold(new dev.fugu.api.currency.CurrencyService.CaptureRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-cap"), capHold.operationId().orElseThrow(), ctx));
            // Released hold (200) -> NOT counted
            var relHold = core.currency().holdFunds(new dev.fugu.api.currency.CurrencyService.HoldRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-hold-rel"), p1, p2, dev.fugu.contracts.money.Money.ofMinor(coin, 200), ctx, "rel"));
            core.currency().releaseHold(new dev.fugu.api.currency.CurrencyService.ReleaseRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey("agg2-rel"), relHold.operationId().orElseThrow(), ctx));

            AnonymousAggregateSnapshot snap = core.anonymousAggregates().snapshot("dep-agg-filter");
            assertEquals(2, snap.playerCount());
            // p1 = 1000 - 100 - 250 - 300 = 350, p2 = 100 + 300 = 400 -> total fugu_coin supply = 750
            assertEquals(750L, snap.totalSupplyMinor());
            // source = 1000 + 50000 + 20000 = 71000 (otherCoin 9999 excluded)
            assertEquals(71_000L, snap.sourceVolumeMinor());
            // transfer = 100 (direct) + 300 (captured hold once) = 400
            assertEquals(400L, snap.transferVolumeMinor());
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
