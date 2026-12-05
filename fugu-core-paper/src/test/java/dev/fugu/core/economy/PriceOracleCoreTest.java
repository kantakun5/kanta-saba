package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.core.FuguCore;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    @Test
    void rejectsDuplicateProposalIdFromApplyLog() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            var first =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p-dup-1",
                                    "deploy-x",
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:diamond", 375.0, 380.0))));
            assertTrue(first.ok(), first.detail());

            var replay =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p-dup-1",
                                    "deploy-x",
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:emerald", 80.0, 81.0))));
            assertFalse(replay.ok());
            assertEquals("DUPLICATE_PROPOSAL", replay.code());
            assertEquals(80.0, oracle.getQuote("minecraft:emerald").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void readyDirtyTargetsRespectsPassedNowEpochSecForCooldown() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            ItemTradeLogService log = core.itemTradeLog();
            log.record("minecraft:diamond", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 1, 375L);
            core.engine().submitAndJoin(() -> null);

            var applied =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p-cd-arg",
                                    "deploy-x",
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:diamond", 375.0, 380.0))));
            assertTrue(applied.ok(), applied.detail());
            long updated = oracle.getQuote("minecraft:diamond").orElseThrow().updatedEpochSec();

            assertFalse(oracle.readyDirtyTargets(updated + 10L).contains("minecraft:diamond"));
            assertTrue(
                    oracle.readyDirtyTargets(updated + PriceOracleCore.COOLDOWN_SEC + 1L)
                            .contains("minecraft:diamond"));
        }
    }

    @Test
    void baseTableIncludesFullCsvCatalogAndUpdatesCacheOnWrite() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            List<PriceOracleService.BasePrice> table = oracle.baseTable();
            assertTrue(table.size() >= 1_400, "size=" + table.size());
            assertTrue(table.stream().anyMatch(b -> "minecraft:acacia_boat".equals(b.targetId())));
            assertEquals(
                    375.0,
                    table.stream()
                            .filter(b -> "minecraft:diamond".equals(b.targetId()))
                            .findFirst()
                            .orElseThrow()
                            .price(),
                    1e-9);

            var applied =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "p-cache-1",
                                    "deploy-x",
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:diamond", 375.0, 382.0))));
            assertTrue(applied.ok());
            assertEquals(382.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);

            oracle.resetToTable("minecraft:diamond");
            assertEquals(375.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
        }
    }

    @Test
    void oracleBaseCsvPricesAreSaneAndSynchronized() throws Exception {
        String classpathCsv;
        try (InputStream in = PriceOracleCore.class.getResourceAsStream("/prices/oracle-base.csv")) {
            assertTrue(in != null, "missing /prices/oracle-base.csv");
            classpathCsv = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Path distCsvPath =
                Files.exists(Path.of("distribution/prices/oracle-base.csv"))
                        ? Path.of("distribution/prices/oracle-base.csv")
                        : Path.of("../distribution/prices/oracle-base.csv");
        assertTrue(Files.exists(distCsvPath), "missing distribution/prices/oracle-base.csv");
        String distCsv = Files.readString(distCsvPath, StandardCharsets.UTF_8);
        assertEquals(
                classpathCsv.replace("\r\n", "\n"),
                distCsv.replace("\r\n", "\n"),
                "distribution/prices/oracle-base.csv must match fugu-core-paper resource CSV");

        Map<String, Double> prices = new LinkedHashMap<>();
        String[] lines = classpathCsv.split("\r?\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",", -1);
            String id = parts[0].trim();
            double price = Double.parseDouble(parts[1].trim());
            assertTrue(Double.isFinite(price) && price > 0.0, () -> "bad price for " + id + ": " + price);
            prices.put(id, price);
        }

        assertTrue(prices.size() >= 1_400);
        assertTrue(
                prices.get("minecraft:snow_block") > 4.0 * prices.get("minecraft:snowball"),
                "snow_block must exceed 4x snowball");
        assertTrue(prices.get("minecraft:snow") < prices.get("minecraft:snowball"));
        assertTrue(prices.get("minecraft:enchanted_book") <= 20.0);

        for (Map.Entry<String, Double> entry : prices.entrySet()) {
            if (entry.getKey().endsWith("_leaves")) {
                assertTrue(entry.getValue() <= 1.0, () -> entry.getKey() + "=" + entry.getValue());
            }
        }
        for (String lowFlora : List.of(
                "minecraft:short_grass",
                "minecraft:tall_grass",
                "minecraft:short_dry_grass",
                "minecraft:tall_dry_grass",
                "minecraft:fern",
                "minecraft:large_fern",
                "minecraft:seagrass",
                "minecraft:dead_bush",
                "minecraft:vine",
                "minecraft:dandelion",
                "minecraft:poppy",
                "minecraft:blue_orchid",
                "minecraft:allium",
                "minecraft:azure_bluet",
                "minecraft:red_tulip",
                "minecraft:orange_tulip",
                "minecraft:white_tulip",
                "minecraft:pink_tulip",
                "minecraft:oxeye_daisy",
                "minecraft:cornflower",
                "minecraft:lily_of_the_valley",
                "minecraft:sunflower",
                "minecraft:lilac",
                "minecraft:rose_bush",
                "minecraft:peony",
                "minecraft:pink_petals",
                "minecraft:wildflowers",
                "minecraft:leaf_litter",
                "minecraft:bush",
                "minecraft:firefly_bush")) {
            double price = prices.get(lowFlora);
            assertTrue(price <= 1.0, () -> lowFlora + "=" + price);
        }

        // P1-1: Flower -> Dye conversions must never profit (output_sum <= 1.2 * input).
        Map<String, String> singleFlowerToDye = Map.ofEntries(
                Map.entry("minecraft:dandelion", "minecraft:yellow_dye"),
                Map.entry("minecraft:wildflowers", "minecraft:yellow_dye"),
                Map.entry("minecraft:orange_tulip", "minecraft:orange_dye"),
                Map.entry("minecraft:open_eyeblossom", "minecraft:orange_dye"),
                Map.entry("minecraft:poppy", "minecraft:red_dye"),
                Map.entry("minecraft:red_tulip", "minecraft:red_dye"),
                Map.entry("minecraft:blue_orchid", "minecraft:light_blue_dye"),
                Map.entry("minecraft:allium", "minecraft:magenta_dye"),
                Map.entry("minecraft:azure_bluet", "minecraft:light_gray_dye"),
                Map.entry("minecraft:oxeye_daisy", "minecraft:light_gray_dye"),
                Map.entry("minecraft:white_tulip", "minecraft:light_gray_dye"),
                Map.entry("minecraft:pink_tulip", "minecraft:pink_dye"),
                Map.entry("minecraft:cactus_flower", "minecraft:pink_dye"),
                Map.entry("minecraft:pink_petals", "minecraft:pink_dye"),
                Map.entry("minecraft:cornflower", "minecraft:blue_dye"),
                Map.entry("minecraft:lily_of_the_valley", "minecraft:white_dye"),
                Map.entry("minecraft:closed_eyeblossom", "minecraft:gray_dye"));
        for (var e : singleFlowerToDye.entrySet()) {
            double inP = prices.get(e.getKey());
            double outP = prices.get(e.getValue());
            assertTrue(outP <= 1.2 * inP + 1e-9, () -> e.getKey() + "=" + inP + " -> " + e.getValue() + "=" + outP);
        }
        Map<String, String> tallFlowerToTwoDyes = Map.of(
                "minecraft:sunflower", "minecraft:yellow_dye",
                "minecraft:lilac", "minecraft:magenta_dye",
                "minecraft:peony", "minecraft:pink_dye",
                "minecraft:rose_bush", "minecraft:red_dye");
        for (var e : tallFlowerToTwoDyes.entrySet()) {
            double inP = prices.get(e.getKey());
            double outSum = 2.0 * prices.get(e.getValue());
            assertTrue(outSum <= 1.2 * inP + 1e-9, () -> e.getKey() + "=" + inP + " -> 2x " + e.getValue() + "=" + outSum);
        }

        // P1-1: Resin conversions must not invert.
        assertTrue(9.0 * prices.get("minecraft:resin_clump") <= prices.get("minecraft:resin_block") + 1e-9);
        assertTrue(4.0 * prices.get("minecraft:resin_brick") <= prices.get("minecraft:resin_bricks") + 1e-9);

        // P1-1: Oxidized / weathered / exposed & waxed copper stonecutter 1 -> 4 inversions.
        for (String stage : List.of("exposed", "weathered", "oxidized")) {
            for (String prefix : List.of("", "waxed_")) {
                double block = prices.get("minecraft:" + prefix + stage + "_copper");
                for (String shape : List.of("cut_copper", "copper_grate", "chiseled_copper", "cut_copper_stairs")) {
                    String id = "minecraft:" + prefix + stage + "_" + shape;
                    double outSum = 4.0 * prices.get(id);
                    assertTrue(outSum <= 1.2 * block + 1e-9, () -> id + " 4x=" + outSum + " > 1.2*" + block);
                }
                String slab = "minecraft:" + prefix + stage + "_cut_copper_slab";
                assertTrue(8.0 * prices.get(slab) <= 1.2 * block + 1e-9);
            }
        }

        // P1-1: Colored shulker boxes match uncolored shulker_box (no cauldron bleach profit).
        double plainShulker = prices.get("minecraft:shulker_box");
        List<String> colors = List.of(
                "black", "blue", "brown", "cyan", "gray", "green", "light_blue", "light_gray",
                "lime", "magenta", "orange", "pink", "purple", "red", "white", "yellow");
        double minWool = Double.POSITIVE_INFINITY;
        double maxWool = 0.0;
        double minCarpet = Double.POSITIVE_INFINITY;
        double maxCarpet = 0.0;
        for (String color : colors) {
            assertEquals(
                    plainShulker,
                    prices.get("minecraft:" + color + "_shulker_box"),
                    1e-9,
                    () -> color + "_shulker_box mismatch");
            double dye = prices.get("minecraft:" + color + "_dye");
            assertTrue(dye <= 0.50, () -> color + "_dye=" + dye);
            double wool = prices.get("minecraft:" + color + "_wool");
            double carpet = prices.get("minecraft:" + color + "_carpet");
            minWool = Math.min(minWool, wool);
            maxWool = Math.max(maxWool, wool);
            minCarpet = Math.min(minCarpet, carpet);
            maxCarpet = Math.max(maxCarpet, carpet);
            double concrete = prices.get("minecraft:" + color + "_concrete");
            double powder = prices.get("minecraft:" + color + "_concrete_powder");
            assertTrue(
                    concrete <= 1.2 * powder + 1e-9,
                    () -> color + "_concrete=" + concrete + " > 1.2*" + powder);
            double pane = prices.get("minecraft:" + color + "_stained_glass_pane");
            double glass = prices.get("minecraft:" + color + "_stained_glass");
            assertTrue(
                    16.0 * pane <= 1.2 * 6.0 * glass + 1e-9,
                    () -> color + "_stained_glass_pane 16x=" + (16.0 * pane) + " > 1.2*6*" + glass);
            double harness = prices.get("minecraft:" + color + "_harness");
            double maxHarness = 1.25 * (3.0 * prices.get("minecraft:leather") + 2.0 * prices.get("minecraft:glass") + wool);
            assertTrue(
                    harness <= maxHarness + 1e-9,
                    () -> color + "_harness=" + harness + " > " + maxHarness);
        }
        double woolRatio = maxWool / minWool;
        double carpetRatio = maxCarpet / minCarpet;
        assertTrue(woolRatio < 1.5, () -> "wool ratio=" + woolRatio);
        assertTrue(carpetRatio < 1.5, () -> "carpet ratio=" + carpetRatio);

        // Round 2: Banners (16 colors), dyed bundles (16 colors), and slab 2x <= 1.2 * base.
        double stick = prices.get("minecraft:stick");
        double plainBundle = prices.get("minecraft:bundle");
        for (String color : colors) {
            double wool = prices.get("minecraft:" + color + "_wool");
            double banner = prices.get("minecraft:" + color + "_banner");
            double maxBanner = 1.2 * (6.0 * wool + stick);
            assertTrue(
                    banner <= maxBanner + 1e-9,
                    () -> color + "_banner=" + banner + " > " + maxBanner);
            double bundle = prices.get("minecraft:" + color + "_bundle");
            double maxBundle = 1.2 * (plainBundle + prices.get("minecraft:" + color + "_dye"));
            assertTrue(
                    bundle <= maxBundle + 1e-9,
                    () -> color + "_bundle=" + bundle + " > " + maxBundle);
        }
        Map<String, String> slabToBase = Map.ofEntries(
                Map.entry("minecraft:resin_brick_slab", "minecraft:resin_bricks"),
                Map.entry("minecraft:tuff_slab", "minecraft:tuff"),
                Map.entry("minecraft:polished_tuff_slab", "minecraft:polished_tuff"),
                Map.entry("minecraft:tuff_brick_slab", "minecraft:tuff_bricks"),
                Map.entry("minecraft:blackstone_slab", "minecraft:blackstone"),
                Map.entry("minecraft:polished_blackstone_slab", "minecraft:polished_blackstone"),
                Map.entry("minecraft:polished_blackstone_brick_slab", "minecraft:polished_blackstone_bricks"),
                Map.entry("minecraft:mossy_cobblestone_slab", "minecraft:mossy_cobblestone"),
                Map.entry("minecraft:mossy_stone_brick_slab", "minecraft:mossy_stone_bricks"),
                Map.entry("minecraft:mud_brick_slab", "minecraft:mud_bricks"),
                Map.entry("minecraft:cinnabar_brick_slab", "minecraft:cinnabar_bricks"),
                Map.entry("minecraft:sulfur_brick_slab", "minecraft:sulfur_bricks"));
        for (var e : slabToBase.entrySet()) {
            double slab = prices.get(e.getKey());
            double base = prices.get(e.getValue());
            assertTrue(
                    2.0 * slab <= 1.2 * base + 1e-9,
                    () -> e.getKey() + " 2x=" + (2.0 * slab) + " > 1.2*" + e.getValue() + "(" + base + ")");
        }
    }

    @Test
    void baseTableReturnsSameCachedInstanceAndWarmGetQuoteDoesNotHitWriter() throws Exception {
        try (FuguCore core = FuguCore.openInMemory(1)) {
            PriceOracleService oracle = core.priceOracle();
            assertSame(oracle.baseTable(), oracle.baseTable());
            assertEquals(375.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);

            // Block the single writer queue completely; warm getQuote must still succeed lock-free.
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread blocker = new Thread(() -> {
                try {
                    core.engine().submitAndJoin(() -> {
                        entered.countDown();
                        release.await(5, TimeUnit.SECONDS);
                        return null;
                    });
                } catch (Exception ignored) {
                }
            });
            blocker.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try {
                var filler = core.engine().submit(() -> null);
                assertEquals(375.0, oracle.getQuote("minecraft:diamond").orElseThrow().price(), 1e-9);
                assertTrue(oracle.getQuote("minecraft:not_a_real_item").isEmpty());
                release.countDown();
                filler.get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
                blocker.join(5_000);
            }
        }
    }
}
