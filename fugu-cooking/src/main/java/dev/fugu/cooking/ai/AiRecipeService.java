package dev.fugu.cooking.ai;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Orchestrates AI creative recipe lookup/caching, 10s CD & 30/day rate limiting,
 * deterministic safe buff assignment clamped via {@link CookingBuffCaps}, and fallback.
 */
public final class AiRecipeService {
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingAiClient aiClient;
    private final Clock clock;

    public AiRecipeService(CookingConfig config, CookingDatabase database, CookingAiClient aiClient) {
        this(config, database, aiClient, Clock.system(DailySpecial.JST));
    }

    public AiRecipeService(
            CookingConfig config, CookingDatabase database, CookingAiClient aiClient, Clock clock) {
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.aiClient = Objects.requireNonNull(aiClient, "aiClient");
        this.clock = clock == null ? Clock.system(DailySpecial.JST) : clock;
    }

    public CompletableFuture<AiRecipeRecord> getOrGenerateAsync(
            UUID playerUuid, String playerName, AiRecipeRequest request) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(request, "request");
        String safePlayerName = (playerName == null || playerName.isBlank()) ? "名もなき料理人" : playerName.strip();

        try {
            Optional<AiRecipeRecord> cached = database.findAiRecipe(request.comboHash());
            if (cached.isPresent()) {
                int count = database.incrementAiCookCount(request.comboHash());
                return CompletableFuture.completedFuture(cached.get().withFromCache(count));
            }
        } catch (SQLException ignored) {
        }

        long nowMs = clock.millis();
        if (!config.aiEnabled()) {
            CookingAiClient.GeneratedDraft draft = FallbackRecipeGenerator.generateRecipe(request);
            return CompletableFuture.completedFuture(
                    finalizeRecord(request, draft, playerUuid, safePlayerName, nowMs, false));
        }

        String dayKey = DailySpecial.dayKey(clock);
        CookingDatabase.QuotaCheckResult quota;
        try {
            quota = database.tryConsumeAiQuota(
                    playerUuid, dayKey, nowMs, config.aiCooldownMs(), config.aiDailyLimit());
        } catch (SQLException ex) {
            quota = new CookingDatabase.QuotaCheckResult(
                    false, CookingDatabase.QuotaDenyReason.DAILY_LIMIT, 0, 0, 0L);
        }

        if (!quota.allowed()) {
            CookingAiClient.GeneratedDraft draft = FallbackRecipeGenerator.generateRecipe(request);
            AiRecipeRecord fallbackRecord = finalizeRecord(
                    request, draft, playerUuid, safePlayerName, nowMs, false);
            return CompletableFuture.completedFuture(fallbackRecord);
        }

        return aiClient.generateRecipeAsync(request).thenApply(optDraft -> {
            boolean fromAi = optDraft.isPresent();
            CookingAiClient.GeneratedDraft draft = optDraft.orElseGet(
                    () -> FallbackRecipeGenerator.generateRecipe(request));
            AiRecipeRecord record = finalizeRecord(
                    request, draft, playerUuid, safePlayerName, nowMs, fromAi);
            if (fromAi) {
                try {
                    boolean inserted = database.insertAiRecipeIfAbsent(record);
                    if (!inserted) {
                        Optional<AiRecipeRecord> winner = database.findAiRecipe(request.comboHash());
                        if (winner.isPresent()) {
                            int count = database.incrementAiCookCount(request.comboHash());
                            return winner.get().withFromCache(count);
                        }
                    }
                } catch (SQLException ignored) {
                }
            }
            return record;
        });
    }

    public CompletableFuture<AiChefSuggestion> suggestChefAsync(
            UUID playerUuid, List<IngredientToken> heldTokens) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        List<IngredientToken> safeTokens = heldTokens == null ? List.of() : List.copyOf(heldTokens);
        if (!config.aiEnabled() || safeTokens.isEmpty()) {
            return CompletableFuture.completedFuture(FallbackRecipeGenerator.suggest(safeTokens));
        }
        long nowMs = clock.millis();
        String dayKey = DailySpecial.dayKey(clock);
        CookingDatabase.QuotaCheckResult quota;
        try {
            quota = database.tryConsumeAiQuota(
                    playerUuid, dayKey, nowMs, config.aiCooldownMs(), config.aiDailyLimit());
        } catch (SQLException ex) {
            quota = new CookingDatabase.QuotaCheckResult(
                    false, CookingDatabase.QuotaDenyReason.DAILY_LIMIT, 0, 0, 0L);
        }
        if (!quota.allowed()) {
            return CompletableFuture.completedFuture(FallbackRecipeGenerator.suggest(safeTokens));
        }
        return aiClient.suggestChefAsync(safeTokens)
                .thenApply(opt -> opt.orElseGet(() -> FallbackRecipeGenerator.suggest(safeTokens)));
    }

    public static List<BuffSpec> computeDeterministicBuffs(
            AiRecipeRequest request, int synergy, boolean bizarre) {
        if (bizarre || (request != null && request.bizarreDetected())) {
            return List.of(CookingBuffCaps.clampBizarre(BuffSpec.potion("NAUSEA", 0, 8)).orElseThrow());
        }
        int boundedSynergy = Math.max(1, Math.min(5, synergy));
        int baseSec = 180 + (boundedSynergy * 30);
        boolean hasFish = false;
        boolean hasMeat = false;
        boolean hasVeggieOrMushroom = false;
        boolean hasSweet = false;
        boolean hasSpice = false;
        boolean hasHerb = false;

        if (request != null) {
            for (IngredientToken token : request.ingredients()) {
                if (token.isFishLike()) hasFish = true;
                if (token.isBeefLike() || "PORKCHOP".equals(token.id())
                        || "CHICKEN".equals(token.id()) || "MUTTON".equals(token.id())
                        || "tonkotsu_bacon".equals(token.id())) hasMeat = true;
                if (token.isMushroomLike() || "CARROT".equals(token.id())
                        || "POTATO".equals(token.id()) || "tomato".equals(token.id())
                        || "onion".equals(token.id())) hasVeggieOrMushroom = true;
                if ("SUGAR".equals(token.id()) || "HONEY_BOTTLE".equals(token.id())
                        || "SWEET_BERRIES".equals(token.id()) || "GLOW_BERRIES".equals(token.id())
                        || "APPLE".equals(token.id()) || "GOLDEN_APPLE".equals(token.id())) hasSweet = true;
                if ("chili".equals(token.id())) hasSpice = true;
                if ("herb".equals(token.id()) || "tea_leaf".equals(token.id())) hasHerb = true;
                if (token.asIngredient().isPresent()) {
                    IngredientId ing = token.asIngredient().get();
                    if (ing == IngredientId.DASHI_KOMBU) hasFish = true;
                    if (ing == IngredientId.AGED_CHEESE) hasVeggieOrMushroom = true;
                }
            }
        }

        List<BuffSpec> raw = new ArrayList<>();
        if (hasFish) {
            raw.add(BuffSpec.potion("LUCK", boundedSynergy >= 4 ? 1 : 0, baseSec));
            raw.add(BuffSpec.potion("WATER_BREATHING", 0, baseSec));
        }
        if (hasMeat) {
            raw.add(BuffSpec.withSatiety("STRENGTH", 0, baseSec));
            if (boundedSynergy >= 4) {
                raw.add(BuffSpec.potion("HEALTH_BOOST", 0, baseSec));
            }
        }
        if (hasVeggieOrMushroom) {
            raw.add(BuffSpec.potion("REGENERATION", 0, baseSec));
        }
        if (hasSweet) {
            raw.add(BuffSpec.potion("SPEED", boundedSynergy >= 4 ? 1 : 0, baseSec));
            if (boundedSynergy >= 3) {
                raw.add(BuffSpec.potion("JUMP_BOOST", 0, baseSec));
            }
        }
        if (hasSpice) {
            raw.add(BuffSpec.potion("HASTE", boundedSynergy >= 4 ? 1 : 0, baseSec));
        }
        if (hasHerb && raw.size() < 3) {
            raw.add(BuffSpec.potion("HASTE", 0, baseSec));
        }
        if (request != null && !request.fishEvaluation().bonusBuffs().isEmpty()) {
            raw.addAll(request.fishEvaluation().bonusBuffs());
        }
        if (raw.isEmpty()) {
            raw.add(BuffSpec.withSatiety("SPEED", 0, baseSec));
            raw.add(BuffSpec.potion("REGENERATION", 0, baseSec));
        }
        List<BuffSpec> clamped = CookingBuffCaps.clampAll(raw);
        return clamped.size() <= 3 ? clamped : clamped.subList(0, 3);
    }

    private static AiRecipeRecord finalizeRecord(
            AiRecipeRequest req,
            CookingAiClient.GeneratedDraft draft,
            UUID playerUuid,
            String playerName,
            long nowMs,
            boolean fromAi) {
        boolean bizarre = req.bizarreDetected() || draft.bizarre();
        AiVesselType vessel = bizarre ? AiVesselType.BIZARRE : draft.vessel();
        int synergy = bizarre ? 1 : draft.synergy();
        List<BuffSpec> buffs = computeDeterministicBuffs(req, synergy, bizarre);
        List<String> tokens = req.ingredients().stream().map(IngredientToken::canonical).toList();
        return new AiRecipeRecord(
                req.comboHash(),
                req.station(),
                tokens,
                draft.displayName(),
                draft.comment(),
                synergy,
                vessel,
                bizarre,
                buffs,
                playerUuid.toString(),
                playerName,
                1,
                nowMs,
                false,
                fromAi);
    }
}
