package dev.fugu.cooking.ai;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.cooking.economy.CookingEconomy;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Orchestrates AI creative recipe lookup/caching, 10s CD & 30/day rate limiting,
 * deterministic safe buff assignment clamped via {@link CookingBuffCaps}, and fallback.
 * B-185 v2 §5: after the free daily limit, a configured economy may charge
 * {@code ai.overflow-cost-coins} (100C SINK) per generation, with a durable
 * same-key pending refund whenever the refund itself cannot complete.
 */
public final class AiRecipeService {
    private static final Logger LOGGER = Logger.getLogger(AiRecipeService.class.getName());

    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingAiClient aiClient;
    private final Clock clock;
    private final CookingEconomy economy;

    public AiRecipeService(CookingConfig config, CookingDatabase database, CookingAiClient aiClient) {
        this(config, database, aiClient, Clock.system(DailySpecial.JST), null);
    }

    public AiRecipeService(
            CookingConfig config, CookingDatabase database, CookingAiClient aiClient, Clock clock) {
        this(config, database, aiClient, clock, null);
    }

    public AiRecipeService(
            CookingConfig config, CookingDatabase database, CookingAiClient aiClient, CookingEconomy economy) {
        this(config, database, aiClient, Clock.system(DailySpecial.JST), economy);
    }

    public AiRecipeService(
            CookingConfig config,
            CookingDatabase database,
            CookingAiClient aiClient,
            Clock clock,
            CookingEconomy economy) {
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.aiClient = Objects.requireNonNull(aiClient, "aiClient");
        this.clock = clock == null ? Clock.system(DailySpecial.JST) : clock;
        this.economy = economy;
    }

    /** Economy bridge for paid overflow (§5), or {@code null} when overflow charging is disabled. */
    public CookingEconomy economy() {
        return economy;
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
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "AI recipe cache lookup failed for combo "
                    + request.comboHash() + "; continuing without cache", ex);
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
            // §5/P1-5: only DAILY_LIMIT may overflow into paid generation; COOLDOWN never charges.
            // The cooldown itself is enforced atomically by tryReservePaidOverflow before charging.
            if (quota.denyReason() == CookingDatabase.QuotaDenyReason.DAILY_LIMIT
                    && paidOverflowEnabled()) {
                return generatePaidOverflowAsync(playerUuid, safePlayerName, request, dayKey);
            }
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
                } catch (SQLException ex) {
                    LOGGER.log(Level.WARNING, "AI recipe cache insert failed for combo "
                            + request.comboHash() + "; returning uncached record", ex);
                }
            }
            return record;
        });
    }

    /**
     * §5/P1-5 gate (non-atomic precheck only): overflow cost enabled and a configured
     * economy + AI client present. The cooldown is <b>not</b> read here; it is enforced
     * atomically by {@link CookingDatabase#tryReservePaidOverflow} before any charge.
     */
    private boolean paidOverflowEnabled() {
        return config.aiOverflowCostCoins() > 0L && economy != null && aiClient.isConfigured();
    }

    private CompletableFuture<AiRecipeRecord> generatePaidOverflowAsync(
            UUID playerUuid, String safePlayerName, AiRecipeRequest request, String dayKey) {
        if (!paidOverflowEnabled()) {
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        long overflowCoins = config.aiOverflowCostCoins();
        long reserveNowMs = clock.millis();
        CookingDatabase.PaidOverflowReservation reservation;
        try {
            reservation = database.tryReservePaidOverflow(
                    playerUuid, dayKey, reserveNowMs, config.aiCooldownMs());
        } catch (SQLException | RuntimeException ex) {
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        if (reservation == null || !reservation.reserved()) {
            // Another paid generation already owns the cooldown slot: no charge, no AI call.
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        UUID operationNonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + operationNonce;
        String refundKey = "cook-refund-ai_overflow-" + operationNonce;

        return chargeAiOverflowOutcome(playerUuid, operationNonce)
                .thenCompose(chargeRes -> {
                    if (chargeRes != null && chargeRes.ok()) {
                        return proceedAfterChargeConfirmed(
                                playerUuid, safePlayerName, request, dayKey, operationNonce, overflowCoins);
                    }
                    if (chargeRes != null && chargeRes.isDefinitiveUncharged()) {
                        releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
                        return CompletableFuture.completedFuture(
                                fallbackRecord(request, playerUuid, safePlayerName));
                    }
                    // P1-6: COMMIT_UNKNOWN / MAINTENANCE (or a future exception, normalized by
                    // chargeAiOverflowOutcome): immediately re-query under the SAME charge key.
                    return chargeAiOverflowOutcome(playerUuid, operationNonce)
                            .thenCompose(requeryRes -> {
                                if (requeryRes != null && requeryRes.ok()) {
                                    return proceedAfterChargeConfirmed(playerUuid, safePlayerName,
                                            request, dayKey, operationNonce, overflowCoins);
                                }
                                if (requeryRes != null && requeryRes.isDefinitiveUncharged()) {
                                    releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
                                    return CompletableFuture.completedFuture(
                                            fallbackRecord(request, playerUuid, safePlayerName));
                                }
                                // Still unresolved: persist for startup/login reconciliation.
                                // The cooldown reservation intentionally remains in place.
                                persistPendingAiCharge(
                                        chargeKey, refundKey, playerUuid, overflowCoins);
                                return CompletableFuture.completedFuture(
                                        fallbackRecord(request, playerUuid, safePlayerName));
                            });
                })
                .exceptionally(ex -> fallbackRecord(request, playerUuid, safePlayerName));
    }

    /** Normalizes a synchronous throw / exceptional future to {@code COMMIT_UNKNOWN}. */
    private CompletableFuture<CookingEconomy.TxResult> chargeAiOverflowOutcome(
            UUID playerUuid, UUID operationNonce) {
        CompletableFuture<CookingEconomy.TxResult> future;
        try {
            future = economy.chargeAiOverflowAsync(playerUuid, operationNonce);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        }
        if (future == null) {
            return CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        }
        return future.handle((res, err) -> err != null || res == null
                ? CookingEconomy.TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : res);
    }

    private void releaseReservation(
            UUID playerUuid, String dayKey, long reserveNowMs,
            CookingDatabase.PaidOverflowReservation reservation) {
        try {
            database.releasePaidOverflowReservation(
                    playerUuid, dayKey, reserveNowMs, reservation.previousLastUsedMs());
        } catch (SQLException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to release paid-overflow reservation playerUuid="
                    + playerUuid + " dayKey=" + dayKey + " reserveNowMs=" + reserveNowMs
                    + " previousLastUsedMs=" + reservation.previousLastUsedMs()
                    + "; reservation remains until cooldown expiry", ex);
        }
    }

    private void persistPendingAiCharge(
            String chargeKey, String refundKey, UUID playerUuid, long coins) {
        CookingDatabase.PendingAiChargeRow row = new CookingDatabase.PendingAiChargeRow(
                chargeKey,
                refundKey,
                playerUuid.toString(),
                coins,
                CookingEconomy.AI_OVERFLOW_REFUND_REASON,
                clock.millis());
        try {
            database.insertPendingAiCharge(row);
        } catch (SQLException | RuntimeException ex) {
            // R2-P1-3: never lose the charge key silently. Retire the obligation to the
            // on-disk durability journal so reconcile can still find it after a restart.
            LOGGER.log(Level.SEVERE, "Failed to persist pending AI charge; falling back to "
                    + "durability journal chargeKey=" + chargeKey + " refundKey=" + refundKey
                    + " playerUuid=" + playerUuid + " coins=" + coins, ex);
            database.durabilityJournal().appendPendingAiCharge(row);
        }
    }

    /** Charge confirmed (first attempt or same-key re-query): record usage, then generate. */
    private CompletableFuture<AiRecipeRecord> proceedAfterChargeConfirmed(
            UUID playerUuid, String safePlayerName, AiRecipeRequest request, String dayKey,
            UUID operationNonce, long overflowCoins) {
        try {
            database.recordPaidAiUsage(playerUuid, dayKey, clock.millis());
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "Failed to record paid AI usage playerUuid=" + playerUuid
                    + " dayKey=" + dayKey + "; generation continues", ex);
        }
        return aiClient.generateRecipeAsync(request)
                .handle((optDraft, err) ->
                        err == null && optDraft != null ? optDraft : Optional.<CookingAiClient.GeneratedDraft>empty())
                .thenCompose(optDraft -> {
                    if (optDraft.isPresent()) {
                        return CompletableFuture.completedFuture(finalizePaidRecord(
                                request, optDraft.get(), playerUuid, safePlayerName,
                                clock.millis(), overflowCoins));
                    }
                    // AI failed after a successful charge: refund is mandatory.
                    return economy.refundAiOverflowAsync(playerUuid, operationNonce)
                            .handle((refundRes, refundErr) -> {
                                boolean refunded = refundErr == null
                                        && refundRes != null && refundRes.ok();
                                if (!refunded) {
                                    persistPendingRefund(playerUuid, operationNonce, overflowCoins);
                                }
                                return fallbackRecord(request, playerUuid, safePlayerName);
                            });
                })
                .exceptionally(ex -> {
                    // Last-resort durability: persist the refund obligation so the
                    // startup/login retry re-issues it under the same key.
                    persistPendingRefund(playerUuid, operationNonce, overflowCoins);
                    return fallbackRecord(request, playerUuid, safePlayerName);
                });
    }

    private void persistPendingRefund(UUID playerUuid, UUID operationNonce, long coins) {
        String idempotencyKey = "cook-refund-ai_overflow-" + operationNonce;
        CookingDatabase.PendingRefundRow row = new CookingDatabase.PendingRefundRow(
                idempotencyKey,
                playerUuid.toString(),
                coins,
                CookingEconomy.AI_OVERFLOW_REFUND_REASON,
                clock.millis());
        try {
            database.insertPendingRefund(row);
        } catch (SQLException | RuntimeException ex) {
            // R2-P1-3: never lose the refund key silently. Retire the obligation to the
            // on-disk durability journal so the retry path can still find it after a restart.
            LOGGER.log(Level.SEVERE, "Failed to persist pending refund; falling back to "
                    + "durability journal idempotencyKey=" + idempotencyKey
                    + " playerUuid=" + playerUuid + " coins=" + coins, ex);
            database.durabilityJournal().appendPendingRefund(row);
        }
    }

    private AiRecipeRecord fallbackRecord(
            AiRecipeRequest request, UUID playerUuid, String safePlayerName) {
        CookingAiClient.GeneratedDraft draft = FallbackRecipeGenerator.generateRecipe(request);
        return finalizeRecord(request, draft, playerUuid, safePlayerName, clock.millis(), false);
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
        // B-268: 対象プレイヤーの農林料理師レベルでロック済みボス料理を提案受理しない
        // （フォールバック提案は定番40種のみを対象とするため漏れなし）。
        int harvesterLevel = BossDishLevels.harvesterChefLevel(playerUuid);
        return aiClient.suggestChefAsync(safeTokens, harvesterLevel)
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

    /** Paid-overflow record: from AI, flagged paid, persisted to the AI cache like the free path. */
    private AiRecipeRecord finalizePaidRecord(
            AiRecipeRequest req,
            CookingAiClient.GeneratedDraft draft,
            UUID playerUuid,
            String playerName,
            long nowMs,
            long paidCoins) {
        AiRecipeRecord record = finalizeRecord(
                req, draft, playerUuid, playerName, nowMs, true, true, paidCoins);
        try {
            boolean inserted = database.insertAiRecipeIfAbsent(record);
            if (!inserted) {
                Optional<AiRecipeRecord> winner = database.findAiRecipe(req.comboHash());
                if (winner.isPresent()) {
                    int count = database.incrementAiCookCount(req.comboHash());
                    // Race loser: the cache winner was not paid for by this player this time,
                    // but the charge already succeeded; keep the paid flag on the returned copy.
                    return winner.get().withFromCache(count).withPaidOverflow(paidCoins);
                }
            }
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "Paid AI recipe cache insert failed for combo "
                    + req.comboHash() + "; returning uncached record", ex);
        }
        return record;
    }

    private static AiRecipeRecord finalizeRecord(
            AiRecipeRequest req,
            CookingAiClient.GeneratedDraft draft,
            UUID playerUuid,
            String playerName,
            long nowMs,
            boolean fromAi) {
        return finalizeRecord(req, draft, playerUuid, playerName, nowMs, fromAi, false, 0L);
    }

    private static AiRecipeRecord finalizeRecord(
            AiRecipeRequest req,
            CookingAiClient.GeneratedDraft draft,
            UUID playerUuid,
            String playerName,
            long nowMs,
            boolean fromAi,
            boolean paidOverflow,
            long paidCoins) {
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
                fromAi,
                paidOverflow,
                paidOverflow ? Math.max(0L, paidCoins) : 0L);
    }
}
