package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.core.FuguCore;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PriceOracleCoreTest {
    @Test
    void seedCatalog_andCooldown() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            assertTrue(oracle.getQuote("minecraft:diamond").isPresent());
            assertEquals(375.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
            var first =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p1",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 375.0, 382.5))));
            assertTrue(first.ok(), first.detail());
            var second =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p2",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 382.5, 386.25))));
            assertFalse(second.ok());
            assertEquals("COOLDOWN", second.code());
        }
    }

    @Test
    void applyWithinGuardrail_persists() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            var r =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p1",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 375.0, 386.25))));
            assertTrue(r.ok(), r.detail());
            assertEquals(386.25, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void failedMultiChangeDoesNotCommitEarlierChanges() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            var first =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p1",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 375.0, 382.5))));
            assertTrue(first.ok(), first.detail());

            double emeraldBefore = oracle.getQuote("minecraft:emerald").orElseThrow().price();
            var mixed =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p2",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:emerald",
                                                    emeraldBefore,
                                                    emeraldBefore + 1.0),
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 382.5, 386.25))));
            assertFalse(mixed.ok());
            assertEquals("COOLDOWN", mixed.code());
            assertEquals(
                    emeraldBefore,
                    oracle.getQuote("minecraft:emerald").orElseThrow().price(),
                    1e-9);
        }
    }

    @Test
    void resetAllWritesFullReviewedCatalog() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            var reset = oracle.resetToTable("--all");
            assertTrue(reset.written() >= 1_400, () -> "written=" + reset.written());
            assertTrue(oracle.getQuote("minecraft:acacia_boat").isPresent());
        }
    }

    @Test
    void applyDuringResetPauseIsRejected() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            oracle.resetToTable("minecraft:diamond");
            var result =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p-pause",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:emerald", 80.0, 82.0))));
            assertFalse(result.ok());
            assertEquals("PAUSED", result.code());
            assertEquals(80.0, oracle.getQuote("minecraft:emerald").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void seedIncludesBasketEnderPearl() {        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            assertTrue(oracle.getQuote("minecraft:ender_pearl").isPresent());
            assertEquals(125.0, oracle.getQuote("minecraft:ender_pearl").orElseThrow().price(), 1e-9);
            assertEquals(2500.0, oracle.getQuote("minecraft:netherite_scrap").orElseThrow().price(), 1e-9);
            assertEquals(15000.0, oracle.getQuote("minecraft:elytra").orElseThrow().price(), 1e-9);
            assertEquals(10.0, oracle.getQuote("minecraft:iron_ingot").orElseThrow().price(), 1e-9);
            assertEquals(80.0, oracle.getQuote("minecraft:emerald").orElseThrow().price(), 1e-9);
            assertTrue(oracle.listQuotes().size() >= 40);
        }
    }

    @Test
    void rejectOverGuardrail() {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                Instant.now().isBefore(PriceOracleCore.BOOTSTRAP_UNTIL),
                "±% guardrail off during bootstrap");
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            var r =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p2",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:iron_ingot", 10.0, 12.0))));
            assertFalse(r.ok());
            assertEquals("GUARDRAIL", r.code());
        }
    }

    @Test
    void seedDoesNotOverwriteStoredPrice() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleCore oracle = (PriceOracleCore) core.priceOracle();
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (var ps =
                                        core.engine()
                                                .connection()
                                                .prepareStatement(
                                                        "UPDATE price_oracle_catalog SET price = 50 WHERE target_id = ?")) {
                                    ps.setString(1, "minecraft:diamond");
                                    ps.executeUpdate();
                                }
                                return null;
                            });
            oracle.ensureSeedCatalog();
            assertEquals(50.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void seedCoversTheFullGachaItemPool() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleCore oracle = (PriceOracleCore) core.priceOracle();
            oracle.ensureSeedCatalog();
            assertTrue(oracle.listQuotes().size() >= 1_400);
            assertTrue(oracle.getQuote("minecraft:quartz").isPresent());
            assertTrue(oracle.getQuote("minecraft:grass_block").isPresent());
            assertEquals(6.0, oracle.getQuote("minecraft:quartz").orElseThrow().price(), 1e-9);
            assertEquals(375.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void resetToTableOverwritesAndPausesUntilNextTokyoBoundary() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (var ps =
                                        core.engine()
                                                .connection()
                                                .prepareStatement(
                                                        "UPDATE price_oracle_catalog SET price = 50, version = 4 WHERE target_id = ?")) {
                                    ps.setString(1, "minecraft:diamond");
                                    ps.executeUpdate();
                                }
                                return null;
                            });
            long before = oracle.getQuote("minecraft:diamond").orElseThrow().version();
            // The test writes straight to SQLite; refresh the in-memory catalog first.
            oracle.listQuotes();
            before = oracle.getQuote("minecraft:diamond").orElseThrow().version();
            var one = oracle.resetToTable("diamond");
            assertEquals(1, one.written());
            assertEquals(375.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
            assertEquals(before, oracle.getQuote("minecraft:diamond").orElseThrow().version());
            long until = one.pausedUntilEpochSec();
            ZonedDateTime boundary = Instant.ofEpochSecond(until).atZone(ZoneId.of("Asia/Tokyo"));
            assertEquals(2, boundary.getHour());
            assertEquals(0, boundary.getMinute());
            assertTrue(Instant.now().isBefore(Instant.ofEpochSecond(until)));
            assertEquals(until, oracle.jevPausedUntilEpochSec());
            assertEquals(0, oracle.resetToTable("not_a_real_item").written());
            var all = oracle.resetToTable("--all");
            assertTrue(
                    all.written() >= 1_400,
                    () -> "expected full catalog, written=" + all.written());
            assertEquals(2500.0, oracle.getQuote("minecraft:netherite_scrap").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void tradeMarksDirtyUntilCooldownOrPause() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            ItemTradeLogService log = core.itemTradeLog();
            log.record(
                    "minecraft:iron_ingot",
                    ItemTradeLogService.MINION,
                    ItemTradeLogService.SELL,
                    16,
                    800L);
            core.engine().submitAndJoin(() -> null);
            long now = Instant.now().getEpochSecond();
            assertTrue(oracle.readyDirtyTargets(now).contains("minecraft:iron_ingot"));
            var applied =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p1",
                                    "deploy-x",
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:iron_ingot", 10.0, 10.2))));
            assertTrue(applied.ok(), applied.detail());
            log.record(
                    "minecraft:iron_ingot",
                    ItemTradeLogService.SERVER_SHOP,
                    ItemTradeLogService.SELL,
                    16,
                    800L);
            core.engine().submitAndJoin(() -> null);
            assertFalse(oracle.readyDirtyTargets(Instant.now().getEpochSecond()).contains("minecraft:iron_ingot"));
            oracle.resetToTable("minecraft:elytra");
            log.record(
                    "minecraft:elytra", ItemTradeLogService.SIGN_SHOP, ItemTradeLogService.SELL, 1, 1L);
            core.engine().submitAndJoin(() -> null);
            assertTrue(oracle.readyDirtyTargets(Instant.now().getEpochSecond()).isEmpty());
        }
    }

    @Test
    void nextBoundaryIsUpcomingTokyoTwo() {
        Instant morning =
                ZonedDateTime.of(2026, 10, 18, 1, 19, 0, 0, PriceOracleCore.TOKYO).toInstant();
        assertEquals(
                ZonedDateTime.of(2026, 10, 18, 2, 0, 0, 0, PriceOracleCore.TOKYO).toEpochSecond(),
                PriceOracleCore.nextTokyoBoundaryEpoch(morning));
        Instant exactly =
                ZonedDateTime.of(2026, 10, 18, 2, 0, 0, 0, PriceOracleCore.TOKYO).toInstant();
        assertEquals(
                ZonedDateTime.of(2026, 10, 19, 2, 0, 0, 0, PriceOracleCore.TOKYO).toEpochSecond(),
                PriceOracleCore.nextTokyoBoundaryEpoch(exactly));
    }
}
