package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.core.FuguCore;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PriceOracleCoreTest {
    @Test
    void seedCatalog_andCooldown() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            assertTrue(oracle.getQuote("minecraft:diamond").isPresent());
            assertEquals(100.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
            var first =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p1",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 100.0, 102.0))));
            assertTrue(first.ok(), first.detail());
            var second =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p2",
                                    "deploy-x",
                                    "test",
                                    List.of(
                                            new PriceOracleService.PriceChange(
                                                    "minecraft:diamond", 102.0, 104.0))));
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
                                                    "minecraft:diamond", 100.0, 103.0))));
            assertTrue(r.ok(), r.detail());
            assertEquals(103.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void seedIncludesBasketEnderPearl() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            assertTrue(oracle.getQuote("minecraft:ender_pearl").isPresent());
            assertEquals(50.0, oracle.getQuote("minecraft:ender_pearl").orElseThrow().price(), 1e-9);
            assertTrue(oracle.listQuotes().size() >= 20);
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
}
