package dev.fugu.cooking.ai;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingAiAndServiceTest {
    @TempDir
    Path temp;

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
            String json = "{\"choices\":[{\"message\":{\"content\":\"{\\\"name\\\":\\\"§e特製トリュフ雑炊\\\",\\\"comment\\\":\\\"芳醇な香りが広がる絶品\\\",\\\"synergy\\\":5,\\\"vessel\\\":\\\"donabe\\\",\\\"bizarre\\\":false}\"}}]}";
            return new CookingAiClient.Result(200, json);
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
            // P1-9: temporary API failure fallback must NOT pollute persistent ai_recipes cache.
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
