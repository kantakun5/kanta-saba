package dev.fugu.cooking.ai;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingOperationJournal;
import dev.fugu.cooking.db.DurabilityJournal;
import dev.fugu.cooking.economy.CookingEconomy;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingAiAndServiceTest {
    @TempDir
    Path temp;

    private static final String SUCCESS_JSON =
            "{\"choices\":[{\"message\":{\"content\":\"{\\\"name\\\":\\\"§e特製トリュフ雑炊\\\",\\\"comment\\\":\\\"芳醇な香りが広がる絶品\\\",\\\"synergy\\\":5,\\\"vessel\\\":\\\"donabe\\\",\\\"bizarre\\\":false}\"}}]}";

    @Test
    void vesselTypesAndPlatterDecayModels() {
        assertEquals(9, AiVesselType.values().length);
        assertEquals("vessel_platter", AiVesselType.PLATTER.feastModelId(6, 6));
        assertEquals("vessel_platter_mid", AiVesselType.PLATTER.feastModelId(3, 6));
        assertEquals("vessel_platter_low", AiVesselType.PLATTER.feastModelId(1, 6));
        assertEquals("vessel_ramen", AiVesselType.RAMEN.feastModelId(1, 6));
    }

    @Test
    void apiKeyParserAndThinkingModelGuard() throws Exception {
        Path keyFile = temp.resolve("sarashina-api-key.txt");
        Files.writeString(keyFile, "# comment\nexport SARASHINA_API_KEY=\"secret-token==\"\n", StandardCharsets.UTF_8);
        assertEquals("secret-token==", CookingAiClient.readApiKey(keyFile).orElseThrow());

        String nanoReq = CookingAiClient.buildRequestJson("sarashina3-nano", "sys", "usr", 384, "low");
        assertFalse(nanoReq.contains("reasoning_effort"));
        String thinkingReq = CookingAiClient.buildRequestJson("sarashina3.2-mini-thinking", "sys", "usr", 384, "low");
        assertTrue(thinkingReq.contains("reasoning_effort"));
    }

    @Test
    void mockHttpSuccessCachesAndRespectsQuotaAndCooldown() throws Exception {
        Path keyFile = temp.resolve("sarashina-api-key.txt");
        Files.writeString(keyFile, "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = new CookingConfig(
                "fugu_coin", 2, true, "pack.zip", 0, "/pack.zip", "", "prompt", false, true,
                true, "https://api.sarashina.ai/v1", "sarashina3-nano", keyFile.toString(),
                "SARASHINA_API_KEY", "", 384, 5, 2, 30, 10,
                4, 4, 64, 6, 8, 120, 180, 100, 200, 500, 500, 1000, 3000, 10000, 20000, "三ツ星");

        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> lastBody = new AtomicReference<>();
        CookingAiClient.Transport mockTransport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            lastBody.set(body);
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };

        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("cooking.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, mockTransport, null);) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock);

            AiRecipeRequest req1 = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.TRUFFLE)),
                    null);
            AiRecipeRecord first = service.getOrGenerateAsync(player, "ChefA", req1).join();
            assertTrue(first.fromAi());
            assertFalse(first.fromCache());
            assertFalse(first.paidOverflow());
            assertEquals(0L, first.paidCoins());
            assertEquals("特製トリュフ雑炊", first.displayName()); // §e stripped
            assertEquals(AiVesselType.DONABE, first.vessel());
            assertEquals(1, calls.get());
            assertFalse(lastBody.get().contains("ChefA")); // no player text in prompt
            for (BuffSpec b : first.buffs()) {
                assertTrue(CookingBuffCaps.clamp(b).isPresent());
            }

            // Second call with same ingredients (even reversed order) hits cache immediately with 0 cooldown impact
            AiRecipeRequest req1Dup = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.TRUFFLE),
                            IngredientToken.ofIngredient(IngredientId.RICE)),
                    null);
            AiRecipeRecord cached = service.getOrGenerateAsync(UUID.randomUUID(), "ChefB", req1Dup).join();
            assertTrue(cached.fromCache());
            assertEquals(2, cached.timesCooked());
            assertEquals("ChefA", cached.discovererName());
            assertEquals(1, calls.get());

            // Different new combo within 10s cooldown -> denied quota -> local fallback without HTTP call
            clock.advanceMillis(3_000L);
            AiRecipeRequest req2 = AiRecipeRequest.from(
                    DishStation.SKILLET,
                    List.of(IngredientToken.ofIngredient(IngredientId.CHILI),
                            IngredientToken.ofMaterial("EGG")),
                    null);
            AiRecipeRecord cdFallback = service.getOrGenerateAsync(player, "ChefA", req2).join();
            assertFalse(cdFallback.fromAi());
            assertEquals(1, calls.get());

            // Advance 11s -> succeeds
            clock.advanceMillis(11_000L);
            AiRecipeRecord afterCd = service.getOrGenerateAsync(player, "ChefA", req2).join();
            assertTrue(afterCd.fromAi());
            assertEquals(2, calls.get());
        }
    }

    @Test
    void http429AndMalformedJsonTriggerFallbackAndBizarreForcesSafeGagOnly() throws Exception {
        Path keyFile = temp.resolve("sarashina-api-key.txt");
        Files.writeString(keyFile, "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = new CookingConfig(
                "fugu_coin", 2, true, "pack.zip", 0, "/pack.zip", "", "prompt", false, true,
                true, "https://api.sarashina.ai/v1", "sarashina3-nano", keyFile.toString(),
                "SARASHINA_API_KEY", "", 384, 5, 2, 30, 1,
                4, 4, 64, 6, 8, 120, 180, 100, 200, 500, 500, 1000, 3000, 10000, 20000, "三ツ星");

        CookingAiClient.Transport broken = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(429, "rate limited", "5");
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        try (CookingDatabase db = new CookingDatabase(temp.resolve("cooking2.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, broken, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock);
            AiRecipeRequest bizarreReq = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofMaterial("ROTTEN_FLESH"),
                            IngredientToken.ofMaterial("DIRT")),
                    null);
            assertTrue(bizarreReq.bizarreDetected());
            AiRecipeRecord rec = service.getOrGenerateAsync(UUID.randomUUID(), "Bot", bizarreReq).join();
            assertTrue(rec.bizarre());
            assertFalse(rec.fromAi());
            assertEquals(AiVesselType.BIZARRE, rec.vessel());
            assertEquals(1, rec.buffs().size());
            assertTrue(CookingBuffCaps.isAllowedBizarre(rec.buffs().get(0).effectType()));
            assertTrue(rec.buffs().get(0).durationSeconds() <= 15);
            // Temporary API failure fallback must NOT pollute persistent ai_recipes cache.
            assertTrue(db.findAiRecipe(bizarreReq.comboHash()).isEmpty());
        }
        assertTrue(CookingAiClient.parseRecipeJson("not valid json {{{").isEmpty());
        assertFalse(AiRecipeRequest.from(DishStation.CAULDRON,
                List.of(IngredientToken.ofMaterial("PUFFERFISH")), null).bizarreDetected());
    }

    @Test
    void daily30LimitEnforcedAtomically() throws Exception {
        CookingConfig cfg = new CookingConfig(
                "fugu_coin", 2, true, "pack.zip", 0, "/pack.zip", "", "prompt", false, true,
                false, "https://api.sarashina.ai/v1", "sarashina3-nano", "missing.txt",
                "SARASHINA_API_KEY", "", 384, 5, 2, 30, 1,
                4, 4, 64, 6, 8, 120, 180, 100, 200, 500, 500, 1000, 3000, 10000, 20000, "三ツ星");
        UUID p = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("quota.db"))) {
            long now = 1_000_000L;
            for (int i = 0; i < 30; i++) {
                CookingDatabase.QuotaCheckResult ok = db.tryConsumeAiQuota(
                        p, "2026-12-06", now, cfg.aiCooldownMs(), cfg.aiDailyLimit());
                assertTrue(ok.allowed(), "call #" + (i + 1) + " should succeed");
                now += 2_000L;
            }
            CookingDatabase.QuotaCheckResult denied = db.tryConsumeAiQuota(
                    p, "2026-12-06", now, cfg.aiCooldownMs(), cfg.aiDailyLimit());
            assertFalse(denied.allowed());
            assertEquals(CookingDatabase.QuotaDenyReason.DAILY_LIMIT, denied.denyReason());
        }
    }

    @Test
    void chefConsultEnforcesDailyLimitAndCooldownAndDisabledAiSkipsQuota() throws Exception {
        Path keyFile = temp.resolve("sarashina-api-key.txt");
        Files.writeString(keyFile, "dummy-key", StandardCharsets.UTF_8);
        CookingConfig enabledCfg = new CookingConfig(
                "fugu_coin", 2, true, "pack.zip", 0, "/pack.zip", "", "prompt", false, true,
                true, "https://api.sarashina.ai/v1", "sarashina3-nano", keyFile.toString(),
                "SARASHINA_API_KEY", "", 384, 5, 2, 30, 10,
                4, 4, 64, 6, 8, 120, 180, 100, 200, 500, 500, 1000, 3000, 10000, 20000, "三ツ星");
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            String json = "{\"choices\":[{\"message\":{\"content\":\"{\\\"title\\\":\\\"和風ランチ提案\\\",\\\"advice\\\":\\\"だし昆布と鮭で旨味を引き出そう\\\",\\\"target_dish_id\\\":\\\"\\\"}\"}}]}";
            return new CookingAiClient.Result(200, json);
        };
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID p = UUID.randomUUID();
        List<IngredientToken> held = List.of(IngredientToken.ofIngredient(IngredientId.RICE));
        try (CookingDatabase db = new CookingDatabase(temp.resolve("chef.db"));
             CookingAiClient client = new CookingAiClient(enabledCfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(enabledCfg, db, client, clock);
            for (int i = 0; i < 30; i++) {
                AiChefSuggestion s = service.suggestChefAsync(p, held).join();
                assertTrue(s.fromAi());
                clock.advanceMillis(11_000L);
            }
            assertEquals(30, calls.get());
            // 31st call exceeds daily limit -> local fallback without HTTP call
            AiChefSuggestion overLimit = service.suggestChefAsync(p, held).join();
            assertFalse(overLimit.fromAi());
            assertEquals(30, calls.get());
        }

        CookingConfig disabledCfg = new CookingConfig(
                "fugu_coin", 2, true, "pack.zip", 0, "/pack.zip", "", "prompt", false, true,
                false, "https://api.sarashina.ai/v1", "sarashina3-nano", keyFile.toString(),
                "SARASHINA_API_KEY", "", 384, 5, 2, 30, 10,
                4, 4, 64, 6, 8, 120, 180, 100, 200, 500, 500, 1000, 3000, 10000, 20000, "三ツ星");
        UUID p2 = UUID.randomUUID();
        try (CookingDatabase db2 = new CookingDatabase(temp.resolve("disabled.db"));
             CookingAiClient client2 = new CookingAiClient(disabledCfg, temp, null, transport, null)) {
            AiRecipeService service2 = new AiRecipeService(disabledCfg, db2, client2, clock);
            AiRecipeRequest req = AiRecipeRequest.from(DishStation.CAULDRON, held, null);
            AiRecipeRecord rec = service2.getOrGenerateAsync(p2, "Tester", req).join();
            assertFalse(rec.fromAi());
            assertTrue(db2.findAiRecipe(req.comboHash()).isEmpty());
            assertTrue(db2.getAiUsage(p2, "2026-12-06").isEmpty());
        }
    }

    @Test
    void paidOverflowAfterFreeQuotaCharges100AndCacheHitIsFree() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L); // 1,000 coins
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            String dayKey = DailySpecial.dayKey(clock);
            exhaustFreeQuota(db, player, dayKey, clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.TRUFFLE)),
                    null);
            AiRecipeRecord paid = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertTrue(paid.fromAi());
            assertTrue(paid.paidOverflow(), "31st generation is a paid overflow");
            assertEquals(100L, paid.paidCoins());
            assertFalse(paid.fromCache());
            assertEquals(1, calls.get());
            assertEquals(90_000L, currency.balanceMinor, "100C SINK deducted exactly once");
            assertEquals(31, db.getAiUsage(player, dayKey).orElseThrow().count(),
                    "paid usage is recorded on top of the 30 free uses");

            // Cache hit for the same combo is free: no charge, no HTTP call, not flagged paid.
            AiRecipeRecord cached = service.getOrGenerateAsync(UUID.randomUUID(), "ChefB", req).join();
            assertTrue(cached.fromCache());
            assertFalse(cached.paidOverflow());
            assertEquals(0L, cached.paidCoins());
            assertEquals(1, calls.get());
            assertEquals(90_000L, currency.balanceMinor);
        }
    }

    @Test
    void paidOverflowAiFailureAutomaticallyRefunds() throws Exception {
        // 受付e1916442: 自動返金は権威的なNOT_GENERATED（未送信証明済み）の場合のみ。
        // 従来このテストが使っていた非2xx=AI_FAILED返金の期待は新契約ではUNKNOWN（返金なし）であり、
        // 非2xxの有料チェーンは b271_paidNon2xxGenerationRetainsChargeUnknownWithoutRefund で固定する。
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-refund.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            service.setPaidGenerationForTest(req -> {
                calls.incrementAndGet();
                return CompletableFuture.completedFuture(
                        CookingAiClient.GenerationResult.notGenerated("NOT_CONFIGURED"));
            });
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.SKILLET,
                    List.of(IngredientToken.ofIngredient(IngredientId.CHILI),
                            IngredientToken.ofMaterial("EGG")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "AI failure falls back deterministically");
            assertFalse(rec.paidOverflow());
            assertEquals(0L, rec.paidCoins());
            assertEquals(1, calls.get(), "AI was attempted after the charge");
            assertEquals(100_000L, currency.balanceMinor, "charge fully refunded automatically");
            assertTrue(currency.ops.stream().anyMatch(k -> k.startsWith("cook-sink-ai_overflow-")));
            assertTrue(currency.ops.stream().anyMatch(k -> k.startsWith("cook-refund-ai_overflow-")));
            assertTrue(db.listAllPendingRefunds().isEmpty(), "successful refund leaves no pending row");
            // B-271 revised §8.3: the REFUND compensation sub-operation is CONFIRMED and
            // the parent charge op records COMPENSATED (§8.1) before the fallback record
            // is returned. Expectation updated from "both CONFIRMED" on those grounds:
            // COMPENSATED marks the parent result without erasing the original charge.
            String refundKey = currency.ops.stream()
                    .filter(k -> k.startsWith("cook-refund-ai_overflow-"))
                    .findFirst().orElseThrow();
            var refundOps = db.operationJournal().findOperationsByRefundKey(refundKey);
            assertEquals(2, refundOps.size(), "charge op + refund sub-op share the refund key");
            assertTrue(refundOps.stream().anyMatch(op ->
                    op.status() == dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.CONFIRMED),
                    "refund compensation child is CONFIRMED: " + refundOps);
            assertTrue(refundOps.stream().anyMatch(op ->
                    op.status() == dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.COMPENSATED),
                    "parent charge op records COMPENSATED after the child confirms: " + refundOps);
        }
    }

    @Test
    void paidOverflowRefundFailurePersistsPendingRefundForRetry() throws Exception {
        // 受付e1916442: pendingRefundはNOT_GENERATED（未送信証明済み）でのみ書かれる。
        // 非2xxはUNKNOWNとなりpendingRefundを書かないため、返金リトライ経路はシームで駆動する。
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.failSource = true; // refunds fail, sink charges still succeed
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-pending.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            service.setPaidGenerationForTest(req -> CompletableFuture.completedFuture(
                    CookingAiClient.GenerationResult.notGenerated("NOT_CONFIGURED")));
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi());
            assertEquals(90_000L, currency.balanceMinor, "charge stands until the refund succeeds");
            List<CookingDatabase.PendingRefundRow> pending = db.listAllPendingRefunds();
            assertEquals(1, pending.size(), "failed refund is durably persisted");
            assertEquals(player.toString(), pending.get(0).playerUuid());
            assertEquals(100L, pending.get(0).coins());
            assertTrue(pending.get(0).idempotencyKey().startsWith("cook-refund-ai_overflow-"));
            assertEquals(CookingEconomy.AI_OVERFLOW_REFUND_REASON, pending.get(0).reason());

            // Ledger recovers: same-key retry drains the persisted obligation.
            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor);
            assertTrue(db.listAllPendingRefunds().isEmpty());
        }
    }

    @Test
    void paidOverflowInsufficientBalanceAndCooldownGateFallBackWithoutCharge() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };

        // Insufficient balance: deterministic fallback, AI never called, nothing charged.
        FakeCurrencyService poor = new FakeCurrencyService(5_000L); // 50 coins < 100C overflow
        CookingEconomy poorEconomy = economyWith(poor, cfg);
        MutableClock clock1 = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player1 = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-poor.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock1, poorEconomy);
            exhaustFreeQuota(db, player1, DailySpecial.dayKey(clock1), clock1, cfg);
            clock1.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.ONION)),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player1, "ChefA", req).join();
            assertFalse(rec.fromAi());
            assertFalse(rec.paidOverflow());
            assertEquals(0, calls.get(), "unpaid overflow must not call the AI");
            assertEquals(5_000L, poor.balanceMinor);
            assertTrue(db.listAllPendingRefunds().isEmpty());
        }

        // Inside the cooldown after the daily limit: never charge, deterministic fallback.
        FakeCurrencyService rich = new FakeCurrencyService(100_000L);
        CookingEconomy richEconomy = economyWith(rich, cfg);
        MutableClock clock2 = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player2 = UUID.randomUUID();
        try (CookingDatabase db2 = new CookingDatabase(temp.resolve("paid-cooldown.db"));
             CookingAiClient client2 = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service2 = new AiRecipeService(cfg, db2, client2, clock2, richEconomy);
            exhaustFreeQuota(db2, player2, DailySpecial.dayKey(clock2), clock2, cfg);
            clock2.advanceMillis(1_000L); // well within the 10s cooldown
            AiRecipeRequest req2 = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.ONION)),
                    null);
            AiRecipeRecord rec2 = service2.getOrGenerateAsync(player2, "ChefA", req2).join();
            assertFalse(rec2.fromAi());
            assertFalse(rec2.paidOverflow());
            assertEquals(0, calls.get());
            assertEquals(100_000L, rich.balanceMinor, "cooldown overflow is never charged");
        }
    }

    @Test
    void parallelPaidOverflowRequestsOnlyFirstChargesWhileChargeFutureIsHeld() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.holdSinkAsync = true; // charge futures stay incomplete until the test releases them
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-parallel.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            String dayKey = DailySpecial.dayKey(clock);
            exhaustFreeQuota(db, player, dayKey, clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req1 = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.TRUFFLE)),
                    null);
            AiRecipeRequest req2 = AiRecipeRequest.from(
                    DishStation.SKILLET,
                    List.of(IngredientToken.ofIngredient(IngredientId.CHILI),
                            IngredientToken.ofMaterial("EGG")),
                    null);

            // First request reserves the paid-overflow cooldown slot, then waits on its charge.
            CompletableFuture<AiRecipeRecord> firstFuture =
                    service.getOrGenerateAsync(player, "ChefA", req1);
            assertFalse(firstFuture.isDone(), "first request is still waiting on the held charge future");
            assertEquals(1, currency.sinkChargeCalls, "first request issued exactly one charge");

            // Second parallel request (different uncached combo) hits the atomic reservation
            // and falls back immediately: no second charge, no AI call.
            CompletableFuture<AiRecipeRecord> secondFuture =
                    service.getOrGenerateAsync(player, "ChefA", req2);
            assertTrue(secondFuture.isDone(), "second request falls back without waiting on any charge");
            assertEquals(1, currency.heldSinkFutures.size(), "only the first charge future is held");
            AiRecipeRecord second = secondFuture.join();
            assertFalse(second.fromAi(), "second request falls back deterministically");
            assertFalse(second.paidOverflow());
            assertEquals(1, currency.sinkChargeCalls, "atomic CD reservation prevents a second charge");
            assertEquals(0, calls.get(), "AI is not called for the rejected parallel request");
            assertFalse(firstFuture.isDone(), "first request is still held");

            // Release the held charge: the ledger commits now and the first request proceeds.
            currency.completeHeldSinks();
            AiRecipeRecord first = firstFuture.join();
            assertTrue(first.fromAi());
            assertTrue(first.paidOverflow());
            assertEquals(100L, first.paidCoins());
            assertEquals(1, calls.get());
            assertEquals(1, currency.sinkChargeCalls, "still exactly one charge overall");
            assertEquals(90_000L, currency.balanceMinor, "100C deducted exactly once");
            assertEquals(31, db.getAiUsage(player, dayKey).orElseThrow().count());
        }
    }

    @Test
    void paidOverflowCommitUnknownAfterCommitRequeriesSameKeyAndSucceeds() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.commitUnknownResponsesRemaining = 1; // first sink response is lost after commit
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-unknown-requery.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.TRUFFLE)),
                    null);
            AiRecipeRecord paid = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertTrue(paid.fromAi(), "same-key re-query confirms the committed charge and generation proceeds");
            assertTrue(paid.paidOverflow());
            assertEquals(100L, paid.paidCoins());
            assertEquals(1, calls.get());
            assertEquals(2, currency.sinkChargeCalls, "initial charge plus one same-key re-query");
            assertEquals(90_000L, currency.balanceMinor, "no double charge on re-query");
            assertEquals(1, currency.ops.stream().filter(k -> k.startsWith("cook-sink-ai_overflow-")).count(),
                    "ledger posted the sink exactly once");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "confirmed charge is not persisted as pending");
            assertTrue(db.listAllPendingRefunds().isEmpty());
        }
    }

    @Test
    void paidOverflowDoubleCommitUnknownPersistsPendingChargeThenReconcileRefunds() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.alwaysUnknownAfterCommit = true; // commits silently, always reports COMMIT_UNKNOWN
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-unknown-persist.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            String dayKey = DailySpecial.dayKey(clock);
            exhaustFreeQuota(db, player, dayKey, clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "unresolved charge falls back without calling the AI");
            assertFalse(rec.paidOverflow());
            assertEquals(0, calls.get());
            assertEquals(2, currency.sinkChargeCalls, "initial charge plus one same-key re-query");
            assertEquals(90_000L, currency.balanceMinor, "the silently committed charge stands exactly once");
            assertEquals(30, db.getAiUsage(player, dayKey).orElseThrow().count(),
                    "unconfirmed charge does not record paid usage");

            List<CookingDatabase.PendingAiChargeRow> pending = db.listAllPendingAiCharges();
            assertEquals(1, pending.size(), "unresolved charge is durably persisted");
            CookingDatabase.PendingAiChargeRow row = pending.get(0);
            assertTrue(row.chargeKey().startsWith("cook-sink-ai_overflow-"));
            assertTrue(row.refundKey().startsWith("cook-refund-ai_overflow-"));
            assertEquals("cook-refund-ai_overflow-" + row.chargeKey().substring("cook-sink-ai_overflow-".length()),
                    row.refundKey(), "refund key derives from the same nonce as the charge key");
            assertEquals(player.toString(), row.playerUuid());
            assertEquals(100L, row.coins());
            assertEquals(CookingEconomy.AI_OVERFLOW_REFUND_REASON, row.reason());
            assertTrue(db.listPendingAiChargesForPlayer(player).size() == 1);
            // B-271 §8.3: the still-unconfirmed charge operation is retained UNKNOWN.
            var unknownOps = db.operationJournal().findOperationsByChargeKey(row.chargeKey());
            assertEquals(1, unknownOps.size());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN, unknownOps.get(0).status());
            assertEquals("COMMIT_UNKNOWN", unknownOps.get(0).reasonCode());

            // B-271追加修正: ledger reports truthfully again and the same-key replay is OK,
            // but no GENERATE DENIED/AI_FAILED proof exists yet (generation outcome was never
            // authoritatively resolved), so reconciliation must NOT auto-refund: the pending
            // charge row and UNKNOWN op are retained and no refund is posted.
            currency.alwaysUnknownAfterCommit = false;
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "no AI_FAILED proof: confirmed charge alone never refunds");
            assertEquals(90_000L, currency.balanceMinor, "charge stands; no speculative refund");
            assertEquals(1, db.listAllPendingAiCharges().size(), "pending charge retained UNKNOWN");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertFalse(currency.ops.contains(row.refundKey()), "no refund posted without proof");
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN,
                    db.operationJournal().findOperationsByChargeKey(row.chargeKey()).get(0).status());

            // Authoritative AI_FAILED resolution recorded: now reconciliation replays the same
            // charge key (OK), refunds exactly once, and deletes the persisted row.
            seedAiFailedGeneration(db, row);
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "reconciled charge is refunded to net zero");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "pending charge row deleted after refund");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertEquals(1, currency.ops.stream().filter(k -> k.startsWith("cook-sink-ai_overflow-")).count(),
                    "sink posted exactly once across the whole incident");
            assertEquals(1, currency.ops.stream().filter(row.refundKey()::equals).count(),
                    "refund posted exactly once");
            // B-271 revised §8.3: same-key reconciliation refunds via a separate CONFIRMED
            // compensation child, which records COMPENSATED on the parent charge op (§8.1:
            // COMPENSATED never erases the original charge effect). Expectation updated
            // from CONFIRMED on this grounds alone.
            var confirmedOps = db.operationJournal().findOperationsByChargeKey(row.chargeKey());
            assertEquals(1, confirmedOps.size());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.COMPENSATED, confirmedOps.get(0).status());
        }
    }

    @Test
    void paidOverflowRefundCommitUnknownHoldsPendingWithoutSecondRefundAttempt() throws Exception {
        // B-271 §8.3/§8.7 boundary (c): AI fails after a confirmed charge; the refund
        // commits at the ledger but its response is COMMIT_UNKNOWN. The pending refund
        // and both operations are retained (UNKNOWN/REFUND_UNKNOWN), the fallback record
        // is not a paid success, and no second refund posting is attempted automatically.
        // 受付e1916442: REFUND_UNKNOWN保持はNOT_GENERATED時のみ。非2xxはUNKNOWNで返金に進まないためシーム駆動。
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.sourceUnknownAfterCommit = true;
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-refund-unknown.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            service.setPaidGenerationForTest(req -> CompletableFuture.completedFuture(
                    CookingAiClient.GenerationResult.notGenerated("NOT_CONFIGURED")));
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();

            assertFalse(rec.fromAi());
            assertFalse(rec.paidOverflow());
            assertEquals(0L, rec.paidCoins());
            assertEquals(1, currency.sourceRefundCalls, "exactly one refund attempt was made");
            assertEquals(1, db.listAllPendingRefunds().size(),
                    "commit-unknown refund obligation is retained pending");
            String refundKey = db.listAllPendingRefunds().get(0).idempotencyKey();
            var ops = db.operationJournal().findOperationsByRefundKey(refundKey);
            assertEquals(2, ops.size(), "charge op + refund sub-op");
            assertTrue(ops.stream().allMatch(op ->
                    op.status() == dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN
                            && "REFUND_UNKNOWN".equals(op.reasonCode())),
                    "both operations retained UNKNOWN/REFUND_UNKNOWN: " + ops);

            int refundCallsBefore = currency.sourceRefundCalls;
            assertEquals(0, economy.retryPendingRefundsAsync(db, player).join(),
                    "held commit-unknown refund is not re-issued or counted as refunded");
            assertEquals(refundCallsBefore, currency.sourceRefundCalls);
            assertEquals(1, db.listAllPendingRefunds().size());
        }
    }

    @Test
    void paidOverflowChargeUnknownSurvivesRestartAndReconcilesBySameKeyOnly() throws Exception {
        // B-271 §8.7 boundary (c)+(d): charge committed but always reported unknown;
        // the pending charge + OP_UNKNOWN survive a restart, and reconciliation after
        // the restart replays only the same charge key (no new charge, refunded once).
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.alwaysUnknownAfterCommit = true;
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();
        Path dbPath = temp.resolve("paid-unknown-restart.db");
        String chargeKey;
        CookingDatabase.PendingAiChargeRow pendingRow;

        try (CookingDatabase db = new CookingDatabase(dbPath);
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.paidOverflow(), "unconfirmed charge never reports paid success");
            pendingRow = db.listAllPendingAiCharges().get(0);
            chargeKey = pendingRow.chargeKey();
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    db.operationJournal().findOperationsByChargeKey(chargeKey).get(0).status());
        }

        currency.alwaysUnknownAfterCommit = false;
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    reopened.operationJournal().findOperationsByChargeKey(chargeKey).get(0).status(),
                    "OP_UNKNOWN is retained across restart");
            // B-271追加修正: replay OKでもGENERATE DENIED/AI_FAILED証明なしでは自動返金しない。
            assertEquals(0, economy.reconcilePendingChargesAsync(reopened, player).join(),
                    "no AI_FAILED proof after restart: no auto refund");
            assertEquals(90_000L, currency.balanceMinor, "charge stands pending authoritative resolution");
            assertEquals(1, reopened.listAllPendingAiCharges().size(), "pending charge retained");
            assertFalse(currency.ops.contains(pendingRow.refundKey()));
            seedAiFailedGeneration(reopened, pendingRow);
            assertEquals(1, economy.reconcilePendingChargesAsync(reopened, player).join());
            assertEquals(100_000L, currency.balanceMinor, "reconciled charge refunded to net zero");
            assertTrue(reopened.listAllPendingAiCharges().isEmpty());
            assertEquals(1, currency.ops.stream().filter(chargeKey::equals).count(),
                    "sink posted exactly once across the restart");
            // Revised §8.1 grounds (as above): COMPENSATED, not CONFIRMED, after the
            // confirmed compensation child refunds the reconciled charge.
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.COMPENSATED,
                    reopened.operationJournal().findOperationsByChargeKey(chargeKey).get(0).status());
            assertTrue(reopened.operationJournal().findOperationsByChargeKey(chargeKey).stream()
                    .allMatch(op -> op.chargeKey().equals(chargeKey)),
                    "no second charge operation was minted");
        }
    }

    @Test
    void fallbackRecipeGeneratorCoversAllSixStations() {
        // CAULDRON + wheat + fish -> ramen vessel.
        CookingAiClient.GeneratedDraft ramen = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.CAULDRON,
                List.of(IngredientToken.ofMaterial("WHEAT"), IngredientToken.ofCustomFish("torafugu")),
                null));
        assertEquals(AiVesselType.RAMEN, ramen.vessel());
        assertFalse(ramen.bizarre());

        // SKILLET -> skillet plate.
        CookingAiClient.GeneratedDraft skillet = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.SKILLET,
                List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                        IngredientToken.ofIngredient(IngredientId.CHILI)),
                null));
        assertEquals(AiVesselType.SKILLET_PLATE, skillet.vessel());

        // CUTTING_BOARD + fish -> funamori.
        CookingAiClient.GeneratedDraft board = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.CUTTING_BOARD,
                List.of(IngredientToken.ofCustomFish("madai"), IngredientToken.ofIngredient(IngredientId.HERB)),
                null));
        assertEquals(AiVesselType.FUNAMORI, board.vessel());

        // STONE_OVEN + sweet, no fish/meat -> dessert.
        CookingAiClient.GeneratedDraft oven = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.STONE_OVEN,
                List.of(IngredientToken.ofMaterial("WHEAT"), IngredientToken.ofMaterial("SUGAR")),
                null));
        assertEquals(AiVesselType.DESSERT, oven.vessel());

        // CAFE_COUNTER: liquid without egg/berries -> drink; with egg -> dessert.
        CookingAiClient.GeneratedDraft drink = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.CAFE_COUNTER,
                List.of(IngredientToken.ofMaterial("MILK_BUCKET"), IngredientToken.ofIngredient(IngredientId.TEA_LEAF)),
                null));
        assertEquals(AiVesselType.DRINK, drink.vessel());
        CookingAiClient.GeneratedDraft cafeDessert = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.CAFE_COUNTER,
                List.of(IngredientToken.ofMaterial("EGG"), IngredientToken.ofMaterial("MILK_BUCKET")),
                null));
        assertEquals(AiVesselType.DESSERT, cafeDessert.vessel());

        // SMOKER_HEARTH: small -> skillet plate, feast-sized -> platter.
        CookingAiClient.GeneratedDraft smokerSmall = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.SMOKER_HEARTH,
                List.of(IngredientToken.ofIngredient(IngredientId.TONKOTSU_BACON),
                        IngredientToken.ofIngredient(IngredientId.ROCK_SALT)),
                null));
        assertEquals(AiVesselType.SKILLET_PLATE, smokerSmall.vessel());
        CookingAiClient.GeneratedDraft smokerLarge = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                DishStation.SMOKER_HEARTH,
                List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                        IngredientToken.ofIngredient(IngredientId.ROCK_SALT),
                        IngredientToken.ofIngredient(IngredientId.HERB),
                        IngredientToken.ofCustomFish("king_salmon")),
                null));
        assertEquals(AiVesselType.PLATTER, smokerLarge.vessel());

        for (DishStation station : DishStation.values()) {
            CookingAiClient.GeneratedDraft draft = FallbackRecipeGenerator.generateRecipe(AiRecipeRequest.from(
                    station,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.ONION)),
                    null));
            assertFalse(draft.displayName().isBlank(), station.name());
            assertFalse(draft.comment().isBlank(), station.name());
            assertTrue(draft.synergy() >= 1 && draft.synergy() <= 5, station.name());
            assertFalse(draft.bizarre(), station.name());
            assertNotNull(draft.vessel(), station.name());
        }

        AiChefSuggestion empty = FallbackRecipeGenerator.suggest(List.of());
        assertFalse(empty.fromAi());
        for (String stationName : List.of("大釜", "フライパン", "まな板", "石窯", "喫茶台", "囲炉裏")) {
            assertTrue(empty.advice().contains(stationName), "empty-hands advice mentions " + stationName);
        }
    }

    @Test
    void pendingChargeInsertFailureFallsBackToJournalThenReconcilesAfterRestart() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.alwaysUnknownAfterCommit = true; // charge commits, response always lost
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-journal-charge.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            String dayKey = DailySpecial.dayKey(clock);
            exhaustFreeQuota(db, player, dayKey, clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            // Real-DB fault injection: the pending_ai_charges INSERT itself fails (disk full).
            executeSql(db, "CREATE TRIGGER fail_pending_charge_insert BEFORE INSERT "
                    + "ON pending_ai_charges BEGIN SELECT RAISE(ABORT, 'disk full (injected)'); END");

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "unresolved charge falls back without calling the AI");
            assertEquals(0, calls.get());
            assertEquals(90_000L, currency.balanceMinor, "the silently committed charge stands");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "DB INSERT really failed");

            // R2-P1-3: the obligation must survive in the durability journal instead.
            List<CookingDatabase.PendingAiChargeRow> journaled =
                    db.durabilityJournal().readUnresolvedAiCharges();
            assertEquals(1, journaled.size(), "charge retired to the durability journal");
            CookingDatabase.PendingAiChargeRow row = journaled.get(0);
            assertTrue(row.chargeKey().startsWith("cook-sink-ai_overflow-"));
            assertTrue(row.refundKey().startsWith("cook-refund-ai_overflow-"));
            assertEquals(player.toString(), row.playerUuid());
            assertEquals(100L, row.coins());
            // A fresh journal instance (simulated restart) recovers the same obligation.
            assertEquals(List.of(row),
                    new DurabilityJournal(db.durabilityJournal().journalPath()).readUnresolvedAiCharges());

            // Fault clears and the ledger reports truthfully, but without GENERATE
            // DENIED/AI_FAILED proof reconciliation must still not auto-refund (追加修正):
            // the journaled pending charge stays unresolved and no refund is posted.
            executeSql(db, "DROP TRIGGER IF EXISTS fail_pending_charge_insert");
            currency.alwaysUnknownAfterCommit = false;
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "no AI_FAILED proof: journaled charge retained, never speculatively refunded");
            assertEquals(90_000L, currency.balanceMinor);
            assertEquals(1, db.durabilityJournal().readUnresolvedAiCharges().size(),
                    "journaled pending charge retained");
            assertFalse(currency.ops.contains(row.refundKey()));
            seedAiFailedGeneration(db, row);
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "journaled charge refunded to net zero");
            assertTrue(db.listAllPendingAiCharges().isEmpty());
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertTrue(db.durabilityJournal().readUnresolvedAiCharges().isEmpty(),
                    "journal charge marked resolved");
            assertTrue(new DurabilityJournal(db.durabilityJournal().journalPath())
                    .readUnresolvedAiCharges().isEmpty(), "resolution survives restart");
            assertEquals(1, currency.ops.stream().filter(row.chargeKey()::equals).count(),
                    "sink posted exactly once across the whole incident");
            assertEquals(1, currency.ops.stream().filter(row.refundKey()::equals).count(),
                    "refund posted exactly once");
        }
    }

    @Test
    void pendingRefundInsertFailureFallsBackToJournalThenRetryDrains() throws Exception {
        // 受付e1916442: pendingRefund永続化はNOT_GENERATED時のみ。非2xxはUNKNOWNのためシーム駆動。
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.failSource = true; // the immediate refund fails too
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-journal-refund.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            service.setPaidGenerationForTest(req -> CompletableFuture.completedFuture(
                    CookingAiClient.GenerationResult.notGenerated("NOT_CONFIGURED")));
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            // Real-DB fault injection: the pending_refunds INSERT itself fails (disk full).
            executeSql(db, "CREATE TRIGGER fail_pending_refund_insert BEFORE INSERT "
                    + "ON pending_refunds BEGIN SELECT RAISE(ABORT, 'disk full (injected)'); END");

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi());
            assertEquals(90_000L, currency.balanceMinor, "charge stands until the refund succeeds");
            assertTrue(db.listAllPendingRefunds().isEmpty(), "DB INSERT really failed");

            // R2-P1-3: the refund obligation must survive in the durability journal instead.
            List<CookingDatabase.PendingRefundRow> journaled =
                    db.durabilityJournal().readUnresolvedRefunds();
            assertEquals(1, journaled.size(), "refund retired to the durability journal");
            assertTrue(journaled.get(0).idempotencyKey().startsWith("cook-refund-ai_overflow-"));
            assertEquals(player.toString(), journaled.get(0).playerUuid());
            assertEquals(100L, journaled.get(0).coins());
            assertEquals(journaled,
                    new DurabilityJournal(db.durabilityJournal().journalPath()).readUnresolvedRefunds(),
                    "journal survives a simulated restart");

            // Fault clears: retry drains the journaled obligation under the same key.
            executeSql(db, "DROP TRIGGER IF EXISTS fail_pending_refund_insert");
            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "journaled refund completes exactly once");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertTrue(db.durabilityJournal().readUnresolvedRefunds().isEmpty(),
                    "journal refund marked resolved");
            assertEquals(1, currency.ops.stream().filter(journaled.get(0).idempotencyKey()::equals).count());
        }
    }

    @Test
    void paidOverflowRefusedBeforeChargeWhenJournalIncomplete() throws Exception {
        // B-271 (LCO01): seed a corrupt journal line before the DB opens; the paid-overflow
        // path must then stop before the cooldown reservation, the SINK charge, and the AI
        // call, returning only the local fallback record.
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        Path caseDir = temp.resolve("paid-overflow-incomplete-journal");
        Files.createDirectories(caseDir);
        Files.writeString(caseDir.resolve("cooking-durability-journal.jsonl"), "UNKNOWN_TYPE\tfoo\n",
                StandardCharsets.UTF_8);

        CookingConfig cfg = CookingConfig.defaults();
        AtomicInteger calls = new AtomicInteger();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) -> {
            calls.incrementAndGet();
            return new CookingAiClient.Result(200, SUCCESS_JSON);
        };
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(caseDir.resolve("cooking.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            assertTrue(db.durabilityJournal().isLoadIncomplete());
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();

            assertFalse(rec.fromAi(), "incomplete journal falls back without the AI call");
            assertFalse(rec.paidOverflow());
            assertEquals(0, calls.get(), "no AI generation may be attempted");
            assertEquals(0, currency.sinkChargeCalls, "no SINK charge may be attempted");
            assertTrue(currency.ops.isEmpty());
            assertEquals(100_000L, currency.balanceMinor, "no charge may be taken");
            assertTrue(db.listAllPendingAiCharges().isEmpty(),
                    "no pending charge may be persisted for a refused generation");
        }
    }

    @Test
    void persistPendingObligationsReturnFalseWhenDbAndJournalBothFail() throws Exception {
        // B-271 (§7.2): the journal path is a directory (all journal appends fail) and the
        // DB is closed before the failing calls, so neither store can persist. The
        // package-private persist helpers must report false instead of swallowing it.
        Path caseDir = temp.resolve("persist-both-fail");
        Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
        Files.createDirectories(journalPath);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(caseDir.resolve("cooking.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, null);
            UUID okNonce = UUID.randomUUID();
            assertTrue(service.persistPendingRefund(player, okNonce, 100L),
                    "DB persistence succeeds while the DB is open");
            assertEquals(1, db.listAllPendingRefunds().size());

            db.close();
            assertFalse(service.persistPendingRefund(player, UUID.randomUUID(), 100L),
                    "closed DB + blocked journal must report the refund as not durable");
            assertFalse(service.persistPendingAiCharge(
                    "cook-sink-b271", "cook-refund-b271", player, 100L),
                    "closed DB + blocked journal must report the charge as not durable");
        }
    }

    @Test
    void b271_paidSyncGenerationThrowRetainsPendingChargeAndUnknown() throws Exception {
        // B-271 P2-4: a synchronous throw from the paid AI call must retain the confirmed
        // charge as a pending row + UNKNOWN ops and fall back — never strand bare
        // PROCESSING operations with no reconcilable record.
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-sync-gen-throw.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            service.setPaidGenerationForTest(req -> {
                throw new IllegalStateException("sync generation failure");
            });

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "sync generation failure falls back deterministically");
            assertFalse(rec.paidOverflow());
            assertEquals(90_000L, currency.balanceMinor,
                    "charge stands; an unknown generation outcome is never blindly refunded");
            assertEquals(1, db.listAllPendingAiCharges().size(),
                    "pending charge retained for same-key reconciliation");
            String chargeKey = db.listAllPendingAiCharges().get(0).chargeKey();
            String nonce = chargeKey.substring("cook-sink-ai_overflow-".length());
            var chargeOp = db.operationJournal().readOperation(nonce).orElseThrow();
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    chargeOp.status(), "charge op retained UNKNOWN, not bare PROCESSING");
            var generateOp = db.operationJournal().readOperation(
                    dev.fugu.cooking.db.CookingOperationJournal.stageOpId(nonce, "GENERATE")).orElseThrow();
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    generateOp.status(), "GENERATE op retained UNKNOWN, not bare PROCESSING");
            // B-271追加修正: 例外時は返金義務を永続化しない（この経路では返金しない）。
            assertTrue(db.listAllPendingRefunds().isEmpty(),
                    "unknown generation outcome must not persist a speculative refund");
            // Reconciliation now replays the charge OK, but GENERATE is UNKNOWN/AI_PATH_FAILED
            // (no DENIED/AI_FAILED proof), so it must still not auto-refund.
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "AI_PATH_FAILED unknown: no auto refund on reconcile");
            assertEquals(90_000L, currency.balanceMinor, "charge stands; refund never issued");
            assertEquals(1, db.listAllPendingAiCharges().size(), "pending charge retained");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            // Only the authoritative AI_FAILED resolution unlocks the refund.
            seedAiFailedGeneration(db, db.listAllPendingAiCharges().get(0));
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "refunded only after AI_FAILED proof");
        }
    }

    @Test
    void b271_paidUsageRuntimeThrowRetainsPendingChargeAndUnknown() throws Exception {
        // B-271 P2-4: a RuntimeException from paid-usage recording likewise retains the
        // confirmed charge (pending row + UNKNOWN ops) and falls back without attempting
        // generation. SQLException keeps the legacy log-and-continue behavior.
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-usage-runtime-throw.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            AtomicInteger generationCalls = new AtomicInteger();
            service.setPaidUsageRecorderForTest((uuid, dayKey) -> {
                throw new IllegalStateException("usage recording failure");
            });
            service.setPaidGenerationForTest(req -> {
                generationCalls.incrementAndGet();
                return CompletableFuture.completedFuture(
                        CookingAiClient.GenerationResult.notGenerated("AI_FAILED"));
            });

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "runtime usage failure falls back deterministically");
            assertFalse(rec.paidOverflow());
            assertEquals(0, generationCalls.get(),
                    "generation must not be attempted after a runtime usage failure");
            assertEquals(90_000L, currency.balanceMinor, "charge stands pending reconciliation");
            assertEquals(1, db.listAllPendingAiCharges().size(),
                    "pending charge retained for same-key reconciliation");
            String chargeKey = db.listAllPendingAiCharges().get(0).chargeKey();
            String nonce = chargeKey.substring("cook-sink-ai_overflow-".length());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    db.operationJournal().readOperation(nonce).orElseThrow().status(),
                    "charge op retained UNKNOWN, not bare PROCESSING");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    db.operationJournal().readOperation(
                            dev.fugu.cooking.db.CookingOperationJournal.stageOpId(nonce, "GENERATE"))
                            .orElseThrow().status(),
                    "GENERATE op retained UNKNOWN, not bare PROCESSING");
            // B-271追加修正: usage例外でも返金義務は永続化せず、reconcileも自動返金しない。
            assertTrue(db.listAllPendingRefunds().isEmpty(),
                    "no speculative refund persisted on usage failure");
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "generation unknown: no auto refund on reconcile");
            assertEquals(90_000L, currency.balanceMinor);
            assertEquals(1, db.listAllPendingAiCharges().size(), "pending charge retained");
        }
    }

    @Test
    void b271_paidGenerationChainExceptionDoesNotPersistRefund() throws Exception {
        // B-271追加修正: the paid-generation chain's exceptionally handler must never persist
        // a speculative refund (この経路では返金しない). A draft that fails record
        // finalization (null display name) throws inside thenCompose, escaping the chain:
        // the confirmed charge is retained as pendingAiCharge + UNKNOWN ops (AI_PATH_FAILED),
        // no pending refund is written, and reconcile does not auto-refund until GENERATE is
        // authoritatively DENIED/AI_FAILED.
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-chain-exception.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            service.setPaidGenerationForTest(req -> CompletableFuture.completedFuture(
                    CookingAiClient.GenerationResult.generated(new CookingAiClient.GeneratedDraft(
                            null, "comment", 3, AiVesselType.BOWL, false))));

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "chain exception falls back deterministically");
            assertFalse(rec.paidOverflow());
            assertEquals(90_000L, currency.balanceMinor,
                    "charge stands; the exceptional path never refunds speculatively");
            assertTrue(db.listAllPendingRefunds().isEmpty(),
                    "exceptionally must not persist a pending refund（この経路では返金しない）");
            assertEquals(1, db.listAllPendingAiCharges().size(),
                    "confirmed charge retained as pendingAiCharge");
            CookingDatabase.PendingAiChargeRow row = db.listAllPendingAiCharges().get(0);
            String nonce = row.chargeKey().substring("cook-sink-ai_overflow-".length());
            var generateOp = db.operationJournal().readOperation(
                    CookingOperationJournal.stageOpId(nonce, "GENERATE")).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, generateOp.status(),
                    "GENERATE retained UNKNOWN, not bare PROCESSING");
            assertEquals("AI_PATH_FAILED", generateOp.reasonCode());
            var chargeOp = db.operationJournal().readOperation(nonce).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, chargeOp.status());
            assertEquals("AI_PATH_FAILED", chargeOp.reasonCode());

            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "GENERATION_UNKNOWN/AI_PATH_FAILED: no auto refund");
            assertEquals(90_000L, currency.balanceMinor);
            assertEquals(1, db.listAllPendingAiCharges().size(), "pendingAiCharge retained");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertFalse(currency.ops.contains(row.refundKey()), "no refund posted");

            seedAiFailedGeneration(db, row);
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join(),
                    "refund only after GENERATE DENIED/AI_FAILED proof");
            assertEquals(100_000L, currency.balanceMinor);
            assertTrue(db.listAllPendingAiCharges().isEmpty());
        }
    }

    @Test
    void b271_paidGenerationConfirmFailureRetainsPendingChargeAndUnknownEffective() throws Exception {
        // P2: when the GENERATE/charge CONFIRMED cannot be persisted after a draft was
        // produced, paid success must not be reported, the confirmed charge is retained
        // as a pending row, and GENERATE/charge must not strand as bare PROCESSING
        // (effective UNKNOWN). No speculative refund is persisted on this path. The
        // degraded journal refuses the UNKNOWN appends themselves, so the recorded
        // PROCESSING basis is preserved for retention (same both-fail boundary as the
        // operation-journal fsync tests).
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("b271-confirm-fail.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            // Fault injection through the prod paid-generation seam: the draft is produced,
            // then the operation journal degrades before GENERATE/charge CONFIRMED can land.
            service.setPaidGenerationForTest(req -> {
                db.operationJournal().degradeWithReason("test-confirm-failed");
                return CompletableFuture.completedFuture(CookingAiClient.GenerationResult.generated(
                        new CookingAiClient.GeneratedDraft(
                                "特製雑炊", "香り高い一品", 3, AiVesselType.BOWL, false)));
            });

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                            IngredientToken.ofMaterial("POTATO")),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "confirm failure must not report paid success");
            assertFalse(rec.paidOverflow());
            assertEquals(90_000L, currency.balanceMinor, "charge stands exactly once; no refund");
            assertFalse(currency.ops.stream().anyMatch(k -> k.startsWith("cook-refund-ai_overflow-")),
                    "no refund posted on the confirm-failure path");
            assertEquals(1, db.listAllPendingAiCharges().size(),
                    "confirmed charge retained pending for same-key reconciliation");
            assertTrue(db.listAllPendingRefunds().isEmpty(),
                    "no speculative refund persisted on confirm failure");
            String chargeKey = db.listAllPendingAiCharges().get(0).chargeKey();
            String nonce = chargeKey.substring("cook-sink-ai_overflow-".length());
            var chargeOp = db.operationJournal().readOperation(nonce).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, chargeOp.status(),
                    "charge reads effective UNKNOWN, not bare PROCESSING");
            var generateOp = db.operationJournal().readOperation(
                    CookingOperationJournal.stageOpId(nonce, "GENERATE")).orElseThrow();
            assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, generateOp.status(),
                    "GENERATE reads effective UNKNOWN, not stranded PROCESSING");
            assertEquals(CookingOperationJournal.OperationStatus.PROCESSING,
                    db.operationJournal().readRecordedOperation(generateOp.opId()).orElseThrow().status(),
                    "recorded basis preserved: the degraded journal refused the UNKNOWN append itself");
        }
    }

    @Test
    void typedGenerationDistinguishesGeneratedRejectedAndUnknown() throws Exception {
        // 受付f9492460: 有料経路は空Optionalへ畳まれた結果でAI_FAILEDを自作できないよう、
        // クライアントが生成成功/明示的拒否/結果不明を判別可能に返す。
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();

        CookingAiClient.GenerationResult generated = typedOutcome(cfg,
                (url, bearer, body, timeout) -> new CookingAiClient.Result(200, SUCCESS_JSON));
        assertEquals(CookingAiClient.GenerationOutcome.GENERATED, generated.outcome());
        assertTrue(generated.isGenerated());
        assertTrue(generated.draft().isPresent());

        // 受付e1916442: 非2xxは中継の障害応答であり外部生成の有無を確定できないためUNKNOWN。
        // 4xxはHTTP_REJECTED_UNKNOWN、5xxはHTTP_ERROR_UNKNOWN（いずれも返金確定の根拠にしない）。
        for (int status : new int[] {400, 401, 429}) {
            final int httpStatus = status;
            CookingAiClient.GenerationResult rejected = typedOutcome(cfg,
                    (url, bearer, body, timeout) -> new CookingAiClient.Result(httpStatus, "relay error"));
            assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, rejected.outcome(),
                    "status " + httpStatus);
            assertEquals("HTTP_REJECTED_UNKNOWN", rejected.reasonCode(), "status " + httpStatus);
            assertTrue(rejected.draft().isEmpty(), "status " + httpStatus);
            assertFalse(rejected.isDefinitivelyNotGenerated(), "status " + httpStatus);
        }
        CookingAiClient.GenerationResult serverError = typedOutcome(cfg,
                (url, bearer, body, timeout) -> new CookingAiClient.Result(500, "boom"));
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, serverError.outcome());
        assertEquals("HTTP_ERROR_UNKNOWN", serverError.reasonCode());
        assertTrue(serverError.draft().isEmpty());

        // 送信後例外・タイムアウト・null結果・解析不能は、生成有無を確定できないためUNKNOWN。
        CookingAiClient.Transport ioFailure = (url, bearer, body, timeout) -> {
            throw new IOException("simulated post-send failure");
        };
        CookingAiClient.GenerationResult unknownIo = typedOutcome(cfg, ioFailure);
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, unknownIo.outcome());
        assertTrue(unknownIo.isUnknown());
        assertTrue(unknownIo.draft().isEmpty());
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, typedOutcome(cfg,
                (url, bearer, body, timeout) -> {
                    throw new HttpTimeoutException("simulated timeout");
                }).outcome());
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, typedOutcome(cfg,
                (url, bearer, body, timeout) -> null).outcome());
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, typedOutcome(cfg,
                (url, bearer, body, timeout) -> new CookingAiClient.Result(200, "not json")).outcome());
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, typedOutcome(cfg,
                (url, bearer, body, timeout) -> new CookingAiClient.Result(200, "")).outcome());

        // 旧無料APIは互換維持: UNKNOWNも空Optional（正常完了）へ写像される。
        try (CookingAiClient client = new CookingAiClient(cfg, temp, null, ioFailure, null)) {
            assertTrue(client.generateRecipeAsync(onionPotatoRequest()).join().isEmpty());
        }

        // 設定未構成（キー解決不可・送信前）とAI無効は権威的な未生成。
        try (CookingAiClient client = new CookingAiClient(cfg, temp.resolve("no-key-dir"), null,
                (url, bearer, body, timeout) -> new CookingAiClient.Result(200, SUCCESS_JSON), null,
                name -> null)) {
            assertEquals(CookingAiClient.GenerationOutcome.NOT_GENERATED,
                    client.generateRecipeTypedAsync(onionPotatoRequest()).join().outcome());
        }
        CookingConfig disabledCfg = new CookingConfig(
                "fugu_coin", 2, true, "pack.zip", 0, "/pack.zip", "", "prompt", false, true,
                false, "https://api.sarashina.ai/v1", "sarashina3-nano", temp.resolve("sarashina-api-key.txt").toString(),
                "SARASHINA_API_KEY", "", 384, 5, 2, 30, 10,
                4, 4, 64, 6, 8, 120, 180, 100, 200, 500, 500, 1000, 3000, 10000, 20000, "三ツ星");
        assertEquals(CookingAiClient.GenerationOutcome.NOT_GENERATED, typedOutcome(disabledCfg,
                (url, bearer, body, timeout) -> new CookingAiClient.Result(200, SUCCESS_JSON)).outcome());

        // 中断もUNKNOWN（ワーカーへの割り込みフラグが残るため最後に1回だけ検証する）。
        assertEquals(CookingAiClient.GenerationOutcome.UNKNOWN, typedOutcome(cfg,
                (url, bearer, body, timeout) -> {
                    throw new InterruptedException("simulated interrupt");
                }).outcome());
    }

    @Test
    void b271_paidTransportFailuresRetainChargeUnknownWithoutRefund() throws Exception {
        // 受付f9492460: transportの送信後例外/タイムアウトはGENERATE/charge UNKNOWNを維持し、
        // pendingAiChargeのみ残す。pendingRefund・返金投稿・reconcile自動返金はいずれも0。
        runPaidTransportFailureScenario("b271-transport-io.db",
                (url, bearer, body, timeout) -> {
                    throw new IOException("simulated post-send failure");
                });
        runPaidTransportFailureScenario("b271-transport-timeout.db",
                (url, bearer, body, timeout) -> {
                    throw new HttpTimeoutException("simulated timeout");
                });
    }

    @Test
    void b271_paidNon2xxGenerationRetainsChargeUnknownWithoutRefund() throws Exception {
        // 受付e1916442: 中継の非2xx（4xx/5xx）は外部生成有無を確定できないためUNKNOWN。
        // 有料チェーンでは返金されずpendingAiCharge/UNKNOWNを保持し、reconcile自動返金も0
        // （assertPaidUnknownRetainedがpendingRefundなし・返金投稿なし・残高据置まで固定する）。
        for (int status : new int[] {400, 401, 429, 500}) {
            final int httpStatus = status;
            runPaidTransportFailureScenario("b271-http-" + httpStatus + ".db",
                    (url, bearer, body, timeout) ->
                            new CookingAiClient.Result(httpStatus, "relay error"));
        }
    }

    @Test
    void b271_paidUnknownGenerationOutcomesRetainChargeWithoutRefund() throws Exception {
        // 受付f9492460: future例外完了・null結果・null future(欠落)・UNKNOWN結果でも
        // 空Optionalへの畳み込みは行わず、返金へ進めない。
        runPaidUnknownScenario("b271-unknown-future-exception.db",
                req -> CompletableFuture.failedFuture(new RuntimeException("simulated future failure")),
                "GENERATION_UNKNOWN");
        runPaidUnknownScenario("b271-unknown-null-result.db",
                req -> CompletableFuture.completedFuture(null),
                "GENERATION_UNKNOWN");
        runPaidUnknownScenario("b271-unknown-null-future.db",
                req -> null,
                "AI_PATH_FAILED");
        runPaidUnknownScenario("b271-unknown-result.db",
                req -> CompletableFuture.completedFuture(
                        CookingAiClient.GenerationResult.unknown("TRANSPORT_FAILED")),
                "GENERATION_UNKNOWN");
        runPaidUnknownScenario("b271-unknown-cancelled.db",
                req -> {
                    CompletableFuture<CookingAiClient.GenerationResult> future = new CompletableFuture<>();
                    future.cancel(false);
                    return future;
                },
                "GENERATION_UNKNOWN");
    }

    @Test
    void b271_persistFailureLogsCarryNoIdentifiers() throws Exception {
        // B-271 §8.1(9): failure logs carry only fixed reason codes + exception type
        // names — no charge/refund keys, player UUIDs, journal paths, exception
        // messages, or attached throwables (whose stack traces would leak them).
        Path caseDir = temp.resolve("b271-logcheck");
        Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
        Files.createDirectories(journalPath);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();
        String chargeMarker = "cook-sink-B271CHARGEMARKER";
        String refundMarker = "cook-refund-B271REFUNDMARKER";

        List<java.util.logging.LogRecord> records = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        java.util.logging.Logger svcLogger =
                java.util.logging.Logger.getLogger(AiRecipeService.class.getName());
        java.util.logging.Logger journalLogger =
                java.util.logging.Logger.getLogger(DurabilityJournal.class.getName());
        boolean svcUseParent = svcLogger.getUseParentHandlers();
        boolean journalUseParent = journalLogger.getUseParentHandlers();
        svcLogger.setUseParentHandlers(false);
        journalLogger.setUseParentHandlers(false);
        svcLogger.addHandler(handler);
        journalLogger.addHandler(handler);
        try {
            try (CookingDatabase db = new CookingDatabase(caseDir.resolve("cooking.db"));
                 CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
                AiRecipeService service = new AiRecipeService(cfg, db, client, clock, null);
                db.close();
                assertFalse(service.persistPendingAiCharge(chargeMarker, refundMarker, player, 100L),
                        "closed DB + blocked journal must report the charge as not durable");
                assertFalse(service.persistPendingRefund(player, UUID.randomUUID(), 100L),
                        "closed DB + blocked journal must report the refund as not durable");
            }
        } finally {
            svcLogger.removeHandler(handler);
            journalLogger.removeHandler(handler);
            svcLogger.setUseParentHandlers(svcUseParent);
            journalLogger.setUseParentHandlers(journalUseParent);
            handler.close();
        }

        assertFalse(records.isEmpty(), "persist failures must log with fixed reason codes");
        for (java.util.logging.LogRecord record : records) {
            String message = record.getMessage();
            assertNull(record.getThrown(),
                    "no throwable may be attached (its message/stack trace can leak identifiers)");
            assertFalse(message.contains("B271CHARGEMARKER"), message);
            assertFalse(message.contains("B271REFUNDMARKER"), message);
            assertFalse(message.contains(player.toString()), message);
            assertFalse(message.contains(journalPath.toString()), message);
            assertFalse(message.contains(caseDir.toString()), message);
        }
        assertTrue(records.stream().anyMatch(r -> r.getMessage().contains("reason=")),
                "logs must carry fixed reason codes");
    }

    @Test
    void paidOverflowReleaseFailureStillReturnsFallbackSafely() throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService poor = new FakeCurrencyService(5_000L); // 50 coins < 100C overflow
        CookingEconomy economy = economyWith(poor, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("paid-release-fail.db"));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            // The reservation restore (last_used_ms moving backwards) aborts inside the DB.
            executeSql(db, "CREATE TRIGGER fail_release_update BEFORE UPDATE ON ai_daily_usage "
                    + "WHEN NEW.last_used_ms < OLD.last_used_ms "
                    + "BEGIN SELECT RAISE(ABORT, 'injected release failure'); END");

            AiRecipeRequest req = AiRecipeRequest.from(
                    DishStation.CAULDRON,
                    List.of(IngredientToken.ofIngredient(IngredientId.RICE),
                            IngredientToken.ofIngredient(IngredientId.ONION)),
                    null);
            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", req).join();
            assertFalse(rec.fromAi(), "definitively uncharged overflow falls back safely");
            assertFalse(rec.paidOverflow());
            assertEquals(1, poor.sinkChargeCalls,
                    "charge was attempted, so the failing reservation release really ran");
            assertEquals(5_000L, poor.balanceMinor, "no charge, no refund, no minting");

            executeSql(db, "DROP TRIGGER IF EXISTS fail_release_update");
        }
    }

    private static AiRecipeRequest onionPotatoRequest() {
        return AiRecipeRequest.from(
                DishStation.CAULDRON,
                List.of(IngredientToken.ofIngredient(IngredientId.ONION),
                        IngredientToken.ofMaterial("POTATO")),
                null);
    }

    private CookingAiClient.GenerationResult typedOutcome(
            CookingConfig cfg, CookingAiClient.Transport transport) {
        try (CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            return client.generateRecipeTypedAsync(onionPotatoRequest()).join();
        }
    }

    /**
     * 受付f9492460の共通検証: 結果不明では確定済み課金がpendingAiChargeとして残り、
     * GENERATE/chargeがUNKNOWNのまま、pendingRefund・返金API呼び出し・返金投稿・
     * reconcile自動返金がすべて0であること。
     */
    private static void assertPaidUnknownRetained(
            CookingDatabase db, FakeCurrencyService currency, CookingEconomy economy,
            UUID player, String expectedReason) throws Exception {
        assertEquals(90_000L, currency.balanceMinor,
                "charge stands; unknown generation must never be refunded speculatively");
        assertEquals(0, currency.sourceRefundCalls,
                "refund API must not be called when the generation outcome is unknown");
        assertFalse(currency.ops.stream().anyMatch(k -> k.startsWith("cook-refund-ai_overflow-")),
                "no refund posted for unknown generation");
        assertEquals(1, db.listAllPendingAiCharges().size(),
                "pendingAiCharge retained for same-key reconciliation");
        assertTrue(db.listAllPendingRefunds().isEmpty(),
                "no pendingRefund written for unknown generation");
        CookingDatabase.PendingAiChargeRow row = db.listAllPendingAiCharges().get(0);
        String nonce = row.chargeKey().substring("cook-sink-ai_overflow-".length());
        var generateOp = db.operationJournal().readOperation(
                CookingOperationJournal.stageOpId(nonce, "GENERATE")).orElseThrow();
        assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, generateOp.status(),
                "GENERATE retained UNKNOWN, not DENIED/AI_FAILED");
        assertEquals(expectedReason, generateOp.reasonCode());
        var chargeOp = db.operationJournal().readOperation(nonce).orElseThrow();
        assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN, chargeOp.status(),
                "charge op retained UNKNOWN");
        assertEquals(expectedReason, chargeOp.reasonCode());

        assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                "reconcile must not auto-refund an unknown generation outcome");
        assertEquals(90_000L, currency.balanceMinor, "no refund via reconcile either");
        assertEquals(0, currency.sourceRefundCalls, "still no refund API call after reconcile");
        assertFalse(currency.ops.stream().anyMatch(k -> k.startsWith("cook-refund-ai_overflow-")),
                "still no refund posted after reconcile");
        assertEquals(1, db.listAllPendingAiCharges().size(), "pendingAiCharge retained after reconcile");
        assertTrue(db.listAllPendingRefunds().isEmpty(), "still no pendingRefund after reconcile");
    }

    private void runPaidTransportFailureScenario(
            String dbFile, CookingAiClient.Transport transport) throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve(dbFile));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);

            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", onionPotatoRequest()).join();
            assertFalse(rec.fromAi(), "unknown generation falls back deterministically");
            assertFalse(rec.paidOverflow());
            assertEquals(0L, rec.paidCoins());
            assertPaidUnknownRetained(db, currency, economy, player, "GENERATION_UNKNOWN");
        }
    }

    private void runPaidUnknownScenario(
            String dbFile,
            Function<AiRecipeRequest, CompletableFuture<CookingAiClient.GenerationResult>> seam,
            String expectedReason) throws Exception {
        Files.writeString(temp.resolve("sarashina-api-key.txt"), "dummy-key", StandardCharsets.UTF_8);
        CookingConfig cfg = CookingConfig.defaults();
        CookingAiClient.Transport transport = (url, bearer, body, timeout) ->
                new CookingAiClient.Result(200, SUCCESS_JSON);
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency, cfg);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-06T03:00:00Z"));
        UUID player = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve(dbFile));
             CookingAiClient client = new CookingAiClient(cfg, temp, null, transport, null)) {
            AiRecipeService service = new AiRecipeService(cfg, db, client, clock, economy);
            exhaustFreeQuota(db, player, DailySpecial.dayKey(clock), clock, cfg);
            clock.advanceMillis(cfg.aiCooldownMs() + 5_000L);
            service.setPaidGenerationForTest(seam);

            AiRecipeRecord rec = service.getOrGenerateAsync(player, "ChefA", onionPotatoRequest()).join();
            assertFalse(rec.fromAi(), "unknown generation falls back deterministically");
            assertFalse(rec.paidOverflow());
            assertEquals(0L, rec.paidCoins());
            assertPaidUnknownRetained(db, currency, economy, player, expectedReason);
        }
    }

    /**
     * B-271追加修正: authoritative resolution that generation definitively failed
     * (GENERATE child of the charge parent recorded DENIED/{@code AI_FAILED}). An existing
     * GENERATE record (e.g. retained UNKNOWN) is denied directly; otherwise the staged
     * child is begun/processed first, mirroring {@code AiRecipeService}.
     */
    private static void seedAiFailedGeneration(
            CookingDatabase db, CookingDatabase.PendingAiChargeRow row) {
        String nonce = row.chargeKey().substring("cook-sink-ai_overflow-".length());
        CookingOperationJournal journal = db.operationJournal();
        String generateOpId = CookingOperationJournal.stageOpId(nonce, "GENERATE");
        if (journal.readRecordedOperation(generateOpId).isEmpty()) {
            assertTrue(journal.beginOperation(generateOpId, nonce, "GENERATE", "GENERATE",
                    "-", "-", nonce, row.playerUuid(), CookingEconomy.AI_OVERFLOW_ITEM_KEY,
                    row.coins(), row.createdAtMs()));
            assertTrue(journal.markOperationProcessing(generateOpId));
        }
        assertTrue(journal.markOperationDenied(generateOpId, "AI_FAILED"));
    }

    /** Runs DDL (triggers) on a second connection to the same DB file, like an external fault. */
    private static void executeSql(CookingDatabase db, String sql) throws Exception {
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db.dbFile());
             java.sql.Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    /** Seeds exactly the free daily quota (30) for {@code player} on {@code dayKey} ending near the clock. */
    private static void exhaustFreeQuota(
            CookingDatabase db, UUID player, String dayKey, MutableClock clock, CookingConfig cfg) throws Exception {
        long step = cfg.aiCooldownMs() + 1_000L;
        long base = clock.millis();
        for (int i = 0; i < cfg.aiDailyLimit(); i++) {
            CookingDatabase.QuotaCheckResult res = db.tryConsumeAiQuota(
                    player, dayKey, base + i * step, cfg.aiCooldownMs(), cfg.aiDailyLimit());
            assertTrue(res.allowed(), "free quota seed #" + (i + 1));
        }
        clock.advanceMillis((cfg.aiDailyLimit() - 1L) * step);
    }

    private static CookingEconomy economyWith(FakeCurrencyService currency, CookingConfig cfg) {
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
        return new CookingEconomy(cfg, gateway);
    }

    private static final class FakeCurrencyService implements CurrencyService {
        long balanceMinor;
        boolean failSource;
        boolean holdSinkAsync;
        boolean alwaysUnknownAfterCommit;
        /** B-271 §8.7: commit the source refund but report COMMIT_UNKNOWN (response loss). */
        boolean sourceUnknownAfterCommit;
        int sourceRefundCalls;
        int commitUnknownResponsesRemaining;
        int sinkChargeCalls;
        final List<CompletableFuture<PostingResult>> heldSinkFutures = new ArrayList<>();
        final List<PostingRequest> heldSinkRequests = new ArrayList<>();
        final Map<String, PostingResult> seen = new HashMap<>();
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
            sourceRefundCalls++;
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            if (failSource) {
                return PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED);
            }
            balanceMinor += request.amount().amountMinor();
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            if (sourceUnknownAfterCommit) {
                return PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN);
            }
            return res;
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkChargeCalls++;
            String key = request.idempotencyKey().value();
            if (holdSinkAsync) {
                CompletableFuture<PostingResult> held = new CompletableFuture<>();
                heldSinkFutures.add(held);
                heldSinkRequests.add(request);
                return held;
            }
            if (alwaysUnknownAfterCommit) {
                if (!seen.containsKey(key)) {
                    postSinkCharge(request); // commit silently, then report unknown
                }
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
            }
            if (commitUnknownResponsesRemaining > 0 && !seen.containsKey(key)) {
                commitUnknownResponsesRemaining--;
                postSinkCharge(request); // commit, then lose the response
                return CompletableFuture.failedFuture(
                        new RuntimeException("simulated response loss after commit"));
            }
            return CompletableFuture.completedFuture(postSinkCharge(request));
        }

        /** Commits every held sink request through the sync ledger path and completes its future. */
        void completeHeldSinks() {
            List<CompletableFuture<PostingResult>> futures = new ArrayList<>(heldSinkFutures);
            List<PostingRequest> requests = new ArrayList<>(heldSinkRequests);
            heldSinkFutures.clear();
            heldSinkRequests.clear();
            for (int i = 0; i < futures.size(); i++) {
                futures.get(i).complete(postSinkCharge(requests.get(i)));
            }
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            long amt = request.amount().amountMinor();
            if (balanceMinor < amt) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balanceMinor -= amt;
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advanceMillis(long ms) {
            current = current.plusMillis(ms);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Tokyo");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
