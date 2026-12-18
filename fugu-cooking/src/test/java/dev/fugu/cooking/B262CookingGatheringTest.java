package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientGuideCatalog;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.daily.DailyCookingRequestService;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DailyRequestClaimRow;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.gui.CookingGui;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-262: guide catalog, config defaults, daily selection, DB claims, seed/daily economy. */
class B262CookingGatheringTest {
    @TempDir
    Path temp;

    // ------------------------------------------------------------------ config

    @Test
    void configDefaultsAndYamlOverridesForB262Keys() {
        CookingConfig def = CookingConfig.defaults();
        assertEquals(100L, def.seedCoins());
        assertEquals(3, def.dailyRequestRequiredCount());
        assertEquals(250L, def.dailyRequestRewardCoins());

        // Legacy config without the new keys still gets the defaults.
        CookingConfig legacy = CookingConfig.fromConfig(new YamlConfiguration());
        assertEquals(100L, legacy.seedCoins());
        assertEquals(3, legacy.dailyRequestRequiredCount());
        assertEquals(250L, legacy.dailyRequestRewardCoins());

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("shop.seed-coins", 150);
        yaml.set("daily-request.required-count", 5);
        yaml.set("daily-request.reward-coins", 300);
        CookingConfig parsed = CookingConfig.fromConfig(yaml);
        assertEquals(150L, parsed.seedCoins());
        assertEquals(5, parsed.dailyRequestRequiredCount());
        assertEquals(300L, parsed.dailyRequestRewardCoins());

        // Clamps: required count at least 1, coins never negative.
        YamlConfiguration bad = new YamlConfiguration();
        bad.set("shop.seed-coins", -5);
        bad.set("daily-request.required-count", 0);
        bad.set("daily-request.reward-coins", -1);
        CookingConfig clamped = CookingConfig.fromConfig(bad);
        assertEquals(0L, clamped.seedCoins());
        assertEquals(1, clamped.dailyRequestRequiredCount());
        assertEquals(0L, clamped.dailyRequestRewardCoins());
    }

    @Test
    void seedPurchaseGateIsFailClosed() {
        CookingConfig gated = CookingConfig.defaults(); // require-food-trader-unlock = true
        assertTrue(gated.requireFoodTraderUnlock());
        assertFalse(DailyCookingRequestService.canPurchaseSeed(gated, null), "unknown verdict is locked");
        assertFalse(DailyCookingRequestService.canPurchaseSeed(gated, Boolean.FALSE), "locked verdict is locked");
        assertTrue(DailyCookingRequestService.canPurchaseSeed(gated, Boolean.TRUE));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("shop.require-food-trader-unlock", false);
        CookingConfig open = CookingConfig.fromConfig(yaml);
        assertFalse(open.requireFoodTraderUnlock());
        assertTrue(DailyCookingRequestService.canPurchaseSeed(open, null));
        assertTrue(DailyCookingRequestService.canPurchaseSeed(open, Boolean.FALSE));
        assertFalse(DailyCookingRequestService.canPurchaseSeed(null, Boolean.TRUE),
                "null config is fail-closed");
        assertFalse(DailyCookingRequestService.canPurchaseSeed(null, null));
    }

    // ------------------------------------------------------------------ catalog

    @Test
    void guideCatalogHas48EntriesInLegacyOrderWithConcreteSources() {
        List<IngredientGuideCatalog.GuideEntry> entries = IngredientGuideCatalog.guideEntries();
        assertEquals(48, entries.size());
        for (int i = 0; i < CropType.values().length; i++) {
            assertTrue(entries.get(i).crop(), "entry " + i + " is a crop");
            assertEquals(CropType.values()[i].id(), entries.get(i).id());
            assertEquals(CropType.values()[i].seedDisplayName(), entries.get(i).displayName());
        }
        assertEquals(IngredientGuideCatalog.nonCropIngredients(),
                entries.subList(12, 48).stream()
                        .map(IngredientGuideCatalog.GuideEntry::id)
                        .map(id -> IngredientId.byId(id).orElseThrow())
                        .toList());
        assertEquals(36, IngredientGuideCatalog.nonCropIngredients().size());
        assertTrue(IngredientGuideCatalog.nonCropIngredients().stream().noneMatch(IngredientId::isFromCrop));

        for (IngredientGuideCatalog.GuideEntry entry : entries) {
            String source = entry.crop()
                    ? IngredientGuideCatalog.seedSourceText(CropType.byId(entry.id()).orElseThrow())
                    : IngredientGuideCatalog.ingredientSourceText(IngredientId.byId(entry.id()).orElseThrow());
            assertFalse(source.isBlank(), "source for " + entry.id());
            assertFalse(source.contains("ワールド探索で採取"), "legacy fallback for " + entry.id() + ": " + source);
        }

        // GUI compatibility delegates to the catalog in the same order.
        List<CookingGui.GuideEntry> guiEntries = CookingGui.guideEntries();
        assertEquals(48, guiEntries.size());
        for (int i = 0; i < 48; i++) {
            assertEquals(entries.get(i).crop(), guiEntries.get(i).crop(), "gui entry " + i);
            assertEquals(entries.get(i).id(), guiEntries.get(i).id());
            assertEquals(entries.get(i).displayName(), guiEntries.get(i).displayName());
        }
        assertEquals(IngredientGuideCatalog.nonCropIngredients(), CookingGui.guideGatheredIngredients());
    }

    @Test
    void seedAndIngredientSourceTextsAreSpecific() {
        for (CropType crop : CropType.values()) {
            String seedText = IngredientGuideCatalog.seedSourceText(crop);
            assertTrue(seedText.contains("雑草"), crop.id());
            assertTrue(seedText.contains("8%"), crop.id());
            assertTrue(seedText.contains("15%"), crop.id());
            assertTrue(seedText.contains("100C"), crop.id());
            assertTrue(seedText.contains("マロン"), crop.id());
            String harvestText = IngredientGuideCatalog.ingredientSourceText(crop.harvestIngredient());
            assertTrue(harvestText.contains("栽培"), crop.id());
            assertTrue(harvestText.contains(crop.displayName()), crop.id());
        }
        assertEquals("入手: 大釜へ「牛乳バケツ + 岩塩」を投入（空バケツ返却）",
                IngredientGuideCatalog.ingredientSourceText(IngredientId.AGED_CHEESE));
        for (IngredientId crafted : List.of(
                IngredientId.FRESH_CREAM, IngredientId.BUTTER, IngredientId.YOGURT,
                IngredientId.SOY_SAUCE, IngredientId.MISO, IngredientId.MIRIN,
                IngredientId.TOFU, IngredientId.FLOUR, IngredientId.PANKO)) {
            assertTrue(IngredientGuideCatalog.ingredientSourceText(crafted).contains("大釜"),
                    crafted.id() + ": " + IngredientGuideCatalog.ingredientSourceText(crafted));
        }
        assertTrue(IngredientGuideCatalog.ingredientSourceText(IngredientId.WAGYU_SIRLOIN).contains("討伐"));
        assertTrue(IngredientGuideCatalog.ingredientSourceText(IngredientId.SESAME).contains("採取"));
    }

    @Test
    void tokenSourceTextsCoverFishTagsMaterialsAndSeasonings() {
        assertEquals(IngredientGuideCatalog.ingredientSourceText(IngredientId.WAGYU_SIRLOIN),
                IngredientGuideCatalog.tokenSourceText(IngredientToken.ofIngredient(IngredientId.WAGYU_SIRLOIN)));
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofCustomFish("torafugu")).contains("釣り"));
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofTag(IngredientToken.TAG_ANY_FISH)).contains("釣り"));
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofMaterial("COD")).contains("釣り"));
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofMaterial("SALMON")).contains("釣り"));
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofMaterial("WHEAT")).contains("小麦"));
        assertFalse(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofMaterial("SOMETHING_UNKNOWN")).isBlank());
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofSeasoning(SeasoningType.SECRET_DASHI)).contains("ショップ"));
        assertFalse(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofTag(IngredientToken.TAG_ANY_BEEF)).isBlank());
        assertFalse(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofTag(IngredientToken.TAG_ANY_MUSHROOM)).isBlank());
        assertFalse(IngredientGuideCatalog.tokenSourceText(null).isBlank());
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofMaterial("GOLDEN_APPLE")).contains("クラフト"));
        assertTrue(IngredientGuideCatalog.tokenSourceText(
                IngredientToken.ofMaterial("GLOW_BERRIES")).contains("採取"));
    }

    @Test
    void everyDishCatalogTokenHasConcreteSourceText() {
        assertEquals(40, dev.fugu.cooking.catalog.DishCatalog.allDishes().size());
        Set<String> seenMaterials = new HashSet<>();
        for (dev.fugu.cooking.catalog.DishDefinition dish
                : dev.fugu.cooking.catalog.DishCatalog.allDishes()) {
            for (IngredientToken token : dish.ingredients()) {
                String text = IngredientGuideCatalog.tokenSourceText(token);
                assertFalse(text.isBlank(), token.canonical() + " in " + dish.id());
                assertNotEquals("入手: 素材を集めて入手", text,
                        "generic fallback for " + token.canonical() + " in " + dish.id());
                if (token.kind() == IngredientToken.Kind.MATERIAL) {
                    seenMaterials.add(token.id());
                }
            }
        }
        assertTrue(seenMaterials.contains("GOLDEN_APPLE"), seenMaterials.toString());
        assertTrue(seenMaterials.contains("GLOW_BERRIES"), seenMaterials.toString());
    }

    @Test
    void planTakesCoversZeroShortExactPartialAndMultiStack() {
        // 0 held / insufficient: plan is all zeros (consumeHeld mutates nothing).
        assertArrayEquals(new int[] {0, 0}, DailyCookingRequestService.planTakes(new int[] {0, 0}, 0));
        assertArrayEquals(new int[] {0, 0}, DailyCookingRequestService.planTakes(new int[] {1, 1}, 3));
        assertArrayEquals(new int[] {0}, DailyCookingRequestService.planTakes(new int[] {2}, 3));
        // Exact amounts.
        assertArrayEquals(new int[] {3}, DailyCookingRequestService.planTakes(new int[] {3}, 3));
        assertArrayEquals(new int[] {1, 1, 1}, DailyCookingRequestService.planTakes(new int[] {1, 1, 1}, 3));
        // Single-stack partial: 4 held, take 3, leave 1.
        assertArrayEquals(new int[] {3}, DailyCookingRequestService.planTakes(new int[] {4}, 3));
        // Multi-stack partial consumption spans stacks left-to-right.
        assertArrayEquals(new int[] {2, 1}, DailyCookingRequestService.planTakes(new int[] {2, 2}, 3));
        assertArrayEquals(new int[] {1, 0, 2}, DailyCookingRequestService.planTakes(new int[] {1, 0, 5}, 3));
        assertArrayEquals(new int[] {0, 3}, DailyCookingRequestService.planTakes(new int[] {0, 4}, 3));
        // Degenerate inputs stay safe.
        assertArrayEquals(new int[] {0, 0}, DailyCookingRequestService.planTakes(new int[] {3, 3}, 0));
        assertArrayEquals(new int[0], DailyCookingRequestService.planTakes(null, 3));
        assertArrayEquals(new int[] {0}, DailyCookingRequestService.planTakes(new int[] {-2}, 1));
    }

    // ------------------------------------------------------------------ daily selection

    @Test
    void dailySelectionIsDeterministicNonCropAndNeverRepeatsPreviousDay() {
        assertEquals(36, DailyCookingRequest.candidates().size());
        assertTrue(DailyCookingRequest.candidates().stream().noneMatch(IngredientId::isFromCrop));
        LocalDate start = LocalDate.of(2026, 1, 1);
        Set<IngredientId> distinct = new HashSet<>();
        for (int i = 0; i < 365; i++) {
            LocalDate date = start.plusDays(i);
            IngredientId today = DailyCookingRequest.selectForDate(date);
            assertEquals(today, DailyCookingRequest.selectForDate(date), "deterministic " + date);
            assertNotEquals(DailyCookingRequest.selectForDate(date.minusDays(1)), today,
                    "previous day differs at " + date);
            assertFalse(today.isFromCrop());
            distinct.add(today);
        }
        assertTrue(distinct.size() >= 20, "365 days spread over candidates, got " + distinct.size());

        // Day-key boundary matches DailySpecial (02:00 JST).
        Clock beforeReset = Clock.fixed(Instant.parse("2026-12-05T16:59:00Z"), DailySpecial.JST);
        assertEquals("2026-12-05", DailySpecial.dayKey(beforeReset));
        DailyCookingRequest request = DailyCookingRequest.forToday(beforeReset, CookingConfig.defaults());
        assertEquals("2026-12-05", request.dayKey());
        assertEquals(DailyCookingRequest.selectForDate(LocalDate.of(2026, 12, 5)), request.ingredient());
        assertEquals(3, request.requiredCount());
        assertEquals(250L, request.rewardCoins());
        assertEquals(1, request.rewardSeedCount());
        assertEquals(1, DailyCookingRequest.REWARD_SEED_COUNT);
    }

    @Test
    void randomSeedCropCoversAllTwelveCrops() {
        RandomGenerator cycling = new RandomGenerator() {
            private long counter = 0;

            @Override
            public long nextLong() {
                return counter++;
            }

            @Override
            public int nextInt(int bound) {
                return (int) (counter++ % bound);
            }
        };
        Set<CropType> seen = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            seen.add(DailyCookingRequest.randomSeedCrop(cycling));
        }
        assertEquals(12, seen.size());

        Random real = new Random(42L);
        for (int i = 0; i < 100; i++) {
            assertNotNull(DailyCookingRequest.randomSeedCrop(real));
        }
    }

    // ------------------------------------------------------------------ database

    @Test
    void dailyRequestClaimLifecycleSurvivesRestart() throws Exception {
        Path dbPath = temp.resolve("daily-claims.db");
        UUID player = UUID.randomUUID();
        DailyRequestClaimRow pending = new DailyRequestClaimRow(
                "2026-12-19", player.toString(), "sesame", 3, 250L, "rice",
                DailyRequestClaimRow.STATUS_PENDING, 1_000L, 0L);
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertTrue(db.findDailyRequestClaim("2026-12-19", player).isEmpty());
            assertTrue(db.insertDailyRequestClaim(pending), "first reserve wins");
            assertFalse(db.insertDailyRequestClaim(pending), "duplicate reserve rejected");
            DailyRequestClaimRow found = db.findDailyRequestClaim("2026-12-19", player).orElseThrow();
            assertEquals("sesame", found.ingredientId());
            assertEquals(3, found.requiredCount());
            assertEquals(250L, found.rewardCoins());
            assertEquals("rice", found.rewardSeedId());
            assertFalse(found.completed());
            assertEquals(0L, found.completedAtMs());

            assertTrue(db.markDailyRequestCompleted("2026-12-19", player, 2_000L));
            assertFalse(db.markDailyRequestCompleted("2026-12-19", player, 3_000L), "already completed");
            assertTrue(db.findDailyRequestClaim("2026-12-19", player).orElseThrow().completed());
            assertEquals(2_000L, db.findDailyRequestClaim("2026-12-19", player).orElseThrow().completedAtMs());

            // Delete guard: COMPLETED rows are terminal records and cannot be deleted.
            assertFalse(db.deleteDailyRequestClaim("2026-12-19", player), "COMPLETED is never deleted");
            assertTrue(db.findDailyRequestClaim("2026-12-19", player).orElseThrow().completed());

            // REFUNDED transition: only PENDING -> REFUNDED; terminal afterwards.
            DailyRequestClaimRow pendingNextDay = new DailyRequestClaimRow(
                    "2026-12-20", player.toString(), "sesame", 3, 250L, "rice",
                    DailyRequestClaimRow.STATUS_PENDING, 1_500L, 0L);
            assertTrue(db.insertDailyRequestClaim(pendingNextDay));
            assertTrue(db.markDailyRequestRefunded("2026-12-20", player));
            DailyRequestClaimRow refunded = db.findDailyRequestClaim("2026-12-20", player).orElseThrow();
            assertTrue(refunded.refunded());
            assertTrue(refunded.pending() == false);
            assertFalse(refunded.completed());
            assertFalse(db.markDailyRequestRefunded("2026-12-20", player), "already refunded");
            assertFalse(db.markDailyRequestCompleted("2026-12-20", player, 5_000L),
                    "REFUNDED cannot later complete");
            assertEquals(DailyRequestClaimRow.STATUS_REFUNDED,
                    db.findDailyRequestClaim("2026-12-20", player).orElseThrow().status());
            assertFalse(db.deleteDailyRequestClaim("2026-12-20", player), "REFUNDED is never deleted");

            // Delete guard allows PENDING and REFUND_PENDING rows.
            DailyRequestClaimRow pendingDelete = new DailyRequestClaimRow(
                    "2026-12-21", player.toString(), "sesame", 3, 250L, "rice",
                    DailyRequestClaimRow.STATUS_PENDING, 1_600L, 0L);
            assertTrue(db.insertDailyRequestClaim(pendingDelete));
            assertTrue(db.deleteDailyRequestClaim("2026-12-21", player), "PENDING may be deleted");
            assertTrue(db.findDailyRequestClaim("2026-12-21", player).isEmpty());
            assertFalse(db.deleteDailyRequestClaim("2026-12-21", player));

            DailyRequestClaimRow refundPendingRow = new DailyRequestClaimRow(
                    "2026-12-22", player.toString(), "sesame", 3, 250L, "rice",
                    DailyRequestClaimRow.STATUS_PENDING, 1_700L, 0L);
            assertTrue(db.insertDailyRequestClaim(refundPendingRow));
            assertTrue(db.markDailyRequestRefundPending("2026-12-22", player));
            assertTrue(db.findDailyRequestClaim("2026-12-22", player).orElseThrow().refundPending());
            assertTrue(db.markDailyRequestRefunded("2026-12-22", player),
                    "REFUND_PENDING can still resolve to REFUNDED");
        }
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            DailyRequestClaimRow found = reopened.findDailyRequestClaim("2026-12-19", player).orElseThrow();
            assertTrue(found.completed(), "completed state survives restart");
            assertEquals(2_000L, found.completedAtMs());
            assertTrue(reopened.findDailyRequestClaim("2026-12-20", player).orElseThrow().refunded(),
                    "refunded state survives restart");
        }
    }

    // ------------------------------------------------------------------ economy

    private static CookingEconomy economyWith(FakeCurrencyService currency) {
        ControlContext ctx = new ControlContext(new DeploymentId("test-deploy"), 1L);
        CookingEconomy.LedgerGateway gateway = new CookingEconomy.LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                return Optional.of(currency);
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                return Optional.of(ctx);
            }
        };
        return new CookingEconomy(CookingConfig.defaults(), gateway);
    }

    @Test
    void chargeSeedCharges100CoinsUnderSeedKeyAndNeverDoubleCharges() {
        FakeCurrencyService currency = new FakeCurrencyService(1_000_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();

        CookingEconomy.TxResult res = economy.chargeSeedAsync(player, CropType.RICE, nonce).join();
        assertTrue(res.ok());
        assertEquals(990_000L, currency.balanceMinor, "100C seeded SINK");
        assertTrue(currency.ops.contains("cook-sink-seed_rice-" + nonce));

        // Same-nonce replay is idempotent at the ledger (no double charge).
        assertTrue(economy.chargeSeedAsync(player, CropType.RICE, nonce).join().ok());
        assertEquals(990_000L, currency.balanceMinor);

        // Every crop uses its own seed_<id> key at the same 100C price.
        UUID nonce2 = UUID.randomUUID();
        assertTrue(economy.chargeSeedAsync(player, CropType.GARLIC, nonce2).join().ok());
        assertEquals(980_000L, currency.balanceMinor);
        assertTrue(currency.ops.contains("cook-sink-seed_garlic-" + nonce2));

        // Insufficient funds: definitively uncharged, balance untouched.
        FakeCurrencyService poor = new FakeCurrencyService(5_000L); // 50C < 100C
        CookingEconomy.TxResult nsf = economyWith(poor).chargeSeedAsync(player, CropType.RICE, UUID.randomUUID()).join();
        assertFalse(nsf.ok());
        assertTrue(nsf.nsf());
        assertEquals(5_000L, poor.balanceMinor);
    }

    @Test
    void dailyRequestRewardAndRefundAreIdempotentPerDay() {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        String dayKey = "2026-12-19";

        assertTrue(economy.rewardDailyRequestAsync(player, dayKey, 250L).join().ok());
        assertEquals(125_000L, currency.balanceMinor, "250C reward credited");
        assertTrue(currency.ops.contains("cook-daily-request-" + dayKey + "-" + player));
        assertTrue(currency.reasons.containsKey("cook-daily-request-" + dayKey + "-" + player));
        assertEquals("cooking_daily_request",
                currency.reasons.get("cook-daily-request-" + dayKey + "-" + player));

        // Replay of the same day key never double-credits.
        assertTrue(economy.rewardDailyRequestAsync(player, dayKey, 250L).join().ok());
        assertEquals(125_000L, currency.balanceMinor);

        assertTrue(economy.refundDailyRequestAsync(player, dayKey, 250L).join().ok());
        assertEquals(100_000L, currency.balanceMinor, "250C refunded exactly once");
        assertTrue(currency.ops.contains("cook-daily-request-refund-" + dayKey + "-" + player));
        assertEquals("cooking_daily_request_refund",
                currency.reasons.get("cook-daily-request-refund-" + dayKey + "-" + player));
        assertTrue(economy.refundDailyRequestAsync(player, dayKey, 250L).join().ok());
        assertEquals(100_000L, currency.balanceMinor);

        assertFalse(economy.rewardDailyRequestAsync(player, " ", 250L).join().ok());
        assertFalse(economy.refundDailyRequestAsync(player, null, 250L).join().ok());
        assertEquals(100_000L, currency.balanceMinor);
    }

    // ------------------------------------------------------------------ command / gui helpers

    @Test
    void guidePageParsingClampsToOneThroughThree() {
        assertEquals(1, CookingCommand.guideUserPage("1", 3));
        assertEquals(2, CookingCommand.guideUserPage("2", 3));
        assertEquals(3, CookingCommand.guideUserPage("3", 3));
        assertEquals(1, CookingCommand.guideUserPage("0", 3));
        assertEquals(1, CookingCommand.guideUserPage("-2", 3));
        assertEquals(3, CookingCommand.guideUserPage("99", 3));
        assertEquals(1, CookingCommand.guideUserPage("abc", 3));
        assertEquals(1, CookingCommand.guideUserPage(null, 3));
        assertEquals(1, CookingCommand.guideUserPage(" ", 3));

        assertEquals(1, CookingGui.clampGuideUserPage(0));
        assertEquals(2, CookingGui.clampGuideUserPage(2));
        assertEquals(3, CookingGui.clampGuideUserPage(99));
        assertEquals(3, CookingGui.guidePageCount());
    }

    @Test
    void adminStatusDailyFragmentMatchesLiveTestFormat() {
        DailyCookingRequest today = DailyCookingRequest.forToday(CookingConfig.defaults());
        String line = CookingCommand.dailyRequestStatusLine(CookingConfig.defaults());
        assertEquals("daily_request=" + today.ingredientId() + " required=3 rewardCoins=250", line);
        assertFalse(line.contains("\n"));
    }

    @Test
    void dailyStatusTextCoversCompletedReadyAndShortage() {
        assertEquals("本日完了", DailyCookingRequestService.statusText(0, 3, true));
        assertEquals("納品できます", DailyCookingRequestService.statusText(3, 3, false));
        assertEquals("あと1個", DailyCookingRequestService.statusText(2, 3, false));
        assertEquals("あと3個", DailyCookingRequestService.statusText(0, 3, false));
    }

    @Test
    void pendingSeedRowsResolveSafelyAndReportAsShopPurchases() {
        UUID player = UUID.randomUUID();
        // Unknown crop ids never resolve to stacks (the row is kept for retry/inspection).
        CookingDatabase.PendingDeliveryRow unknownSeed = new CookingDatabase.PendingDeliveryRow(
                "seed-row-1", player.toString(), "seed", "no_such_crop", 1, 100L, 1_000L);
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(unknownSeed).isEmpty());
        assertTrue(FuguCookingPlugin.resolvePendingDeliveryStacks(null).isEmpty());

        CookingDatabase.PendingDeliveryRow validSeed = new CookingDatabase.PendingDeliveryRow(
                "seed-row-2", player.toString(), "seed", "rice", 1, 100L, 1_000L);
        String notice = FuguCookingPlugin.pendingDeliveryNotificationMessage(validSeed, "稲の種", false);
        assertTrue(notice.contains("ショップ購入品"), notice);
        assertTrue(notice.contains("稲の種"), notice);
    }

    /** Minimal in-memory ledger fake (mirrors CookingEconomyTest's contract). */
    static final class FakeCurrencyService implements CurrencyService {
        long balanceMinor;
        boolean failSource;
        boolean sinkUnknown;
        final Map<String, PostingResult> seen = new HashMap<>();
        final Map<String, String> reasons = new HashMap<>();
        final List<String> ops = new ArrayList<>();

        FakeCurrencyService(long initialMinor) {
            this.balanceMinor = initialMinor;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(dev.fugu.contracts.money.Money.ofMinor(new CurrencyId("fugu_coin"), balanceMinor));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                PostingResult original = seen.get(key);
                return PostingResult.ok(original.operationId().orElse(new OperationId("op-replay")),
                        dev.fugu.contracts.state.OperationStatus.COMMITTED, true);
            }
            if (failSource) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.MAINTENANCE_REQUIRED);
            }
            balanceMinor += request.amount().amountMinor();
            ops.add(key);
            reasons.put(key, request.reason());
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                PostingResult original = seen.get(key);
                return PostingResult.ok(original.operationId().orElse(new OperationId("op-replay")),
                        dev.fugu.contracts.state.OperationStatus.COMMITTED, true);
            }
            if (sinkUnknown) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN);
            }
            long amt = request.amount().amountMinor();
            if (balanceMinor < amt) {
                return PostingResult.error(dev.fugu.contracts.error.FuguErrorCode.VALIDATION_FAILED);
            }
            balanceMinor -= amt;
            ops.add(key);
            reasons.put(key, request.reason());
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }
    }
}
