package dev.fugu.cooking.ai;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingOperationJournal;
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
import java.util.function.BiConsumer;
import java.util.function.Function;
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
    // B-271 P2-4 test seams (package-private setters below; production defaults delegate
    // straight to the AI client / DB): tests install synchronously throwing hooks to prove
    // a confirmed charge is retained as a pending row + UNKNOWN ops instead of stranding
    // bare PROCESSING operations.
    private volatile Function<AiRecipeRequest, CompletableFuture<CookingAiClient.GenerationResult>>
            paidGenerationForTest;
    private volatile BiConsumer<UUID, String> paidUsageRecorderForTest;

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

    /** B-271 P2-4 test seam: replaces the paid-generation AI call; {@code null} restores the client. */
    void setPaidGenerationForTest(
            Function<AiRecipeRequest, CompletableFuture<CookingAiClient.GenerationResult>> override) {
        this.paidGenerationForTest = override;
    }

    /** B-271 P2-4 test seam: replaces paid-usage recording; {@code null} restores the DB call. */
    void setPaidUsageRecorderForTest(BiConsumer<UUID, String> recorder) {
        this.paidUsageRecorderForTest = recorder;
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
        // B-271 revised §8.3: a paid generation depends on durable quota/charge/refund
        // persistence in the separate operation journal. While the lifecycle is blocked
        // (legacy load incomplete or ops journal degraded), stop before the reservation,
        // any new charge, or the AI call, and fall back locally without charging.
        if (database.isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=PAID_GENERATION_BLOCKED "
                    + "lifecycle blocked; no reservation, charge, or AI generation attempted");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        long overflowCoins = config.aiOverflowCostCoins();
        long reserveNowMs = clock.millis();
        // B-271 revised §8.3: staged children under one parent opId (the nonce):
        // QUOTA -> CHARGE -> GENERATE -> (REFUND compensation). Each stage is durable
        // PROCESSING before its single send and re-checked for writability + same op +
        // current generation; a charge success alone never starts generation or refund.
        UUID operationNonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + operationNonce;
        String refundKey = "cook-refund-ai_overflow-" + operationNonce;
        String chargeOpId = operationNonce.toString();
        CookingOperationJournal journal = database.operationJournal();
        String quotaOpId = CookingOperationJournal.stageOpId(chargeOpId, "QUOTA");
        if (!journal.beginOperation(quotaOpId, chargeOpId, "QUOTA", "QUOTA", "-", "-",
                chargeOpId, playerUuid.toString(), CookingEconomy.AI_OVERFLOW_ITEM_KEY,
                overflowCoins, clock.millis())
                || !journal.markOperationProcessing(quotaOpId)) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=QUOTA_OP_PERSIST_FAILED "
                    + "no reservation, charge, or AI generation attempted");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        CookingDatabase.PaidOverflowReservation reservation;
        try {
            reservation = database.tryReservePaidOverflow(
                    playerUuid, dayKey, reserveNowMs, config.aiCooldownMs());
        } catch (SQLException | RuntimeException ex) {
            journal.markOperationUnknown(quotaOpId, "QUOTA_UNKNOWN");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        if (reservation == null || !reservation.reserved()) {
            // Another paid generation already owns the cooldown slot: no charge, no AI call.
            journal.markOperationDenied(quotaOpId, "QUOTA_DENIED");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        if (!journal.markOperationConfirmed(quotaOpId)) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=QUOTA_CONFIRM_FAILED "
                    + "reservation released; no charge attempted");
            journal.markOperationUnknown(quotaOpId, "QUOTA_CONFIRM_FAILED");
            releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        // The charge intent (fixed charge/refund keys) is fsynced before any charge side
        // effect, re-checked, then PROCESSING is fsynced immediately before the single
        // ledger charge. The nonce doubles as the durable parent/charge opId.
        if (!journal.beginOperation(chargeOpId, "AI_CHARGE", chargeKey, refundKey,
                playerUuid.toString(), CookingEconomy.AI_OVERFLOW_ITEM_KEY, overflowCoins, clock.millis())) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=CHARGE_BEGIN_PERSIST_FAILED "
                    + "no charge attempted");
            releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        if (database.isOperationLifecycleBlocked() || !journal.markOperationProcessing(chargeOpId)) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=CHARGE_PROCESSING_PERSIST_FAILED "
                    + "no charge attempted");
            journal.markOperationUnknown(chargeOpId, "JOURNAL_INCOMPLETE");
            releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }

        return chargeAiOverflowOutcome(playerUuid, operationNonce)
                .thenCompose(chargeRes -> {
                    if (chargeRes != null && chargeRes.ok()) {
                        return proceedAfterChargeConfirmed(
                                playerUuid, safePlayerName, request, dayKey, operationNonce, overflowCoins);
                    }
                    if (chargeRes != null && chargeRes.isDefinitiveUncharged()) {
                        journal.markOperationDenied(chargeOpId, "UNCHARGED");
                        releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
                        return CompletableFuture.completedFuture(
                                fallbackRecord(request, playerUuid, safePlayerName));
                    }
                    // P1-6: COMMIT_UNKNOWN / MAINTENANCE (or a future exception, normalized by
                    // chargeAiOverflowOutcome): immediately re-query under the SAME charge key.
                    // This replay is the authoritative same-key reconciliation (the ledger
                    // dedups on the key), never a new charge under a different key.
                    return chargeAiOverflowOutcome(playerUuid, operationNonce)
                            .thenCompose(requeryRes -> {
                                if (requeryRes != null && requeryRes.ok()) {
                                    return proceedAfterChargeConfirmed(playerUuid, safePlayerName,
                                            request, dayKey, operationNonce, overflowCoins);
                                }
                                if (requeryRes != null && requeryRes.isDefinitiveUncharged()) {
                                    journal.markOperationDenied(chargeOpId, "UNCHARGED");
                                    releaseReservation(playerUuid, dayKey, reserveNowMs, reservation);
                                    return CompletableFuture.completedFuture(
                                            fallbackRecord(request, playerUuid, safePlayerName));
                                }
                                // Still unresolved: persist for startup/login reconciliation
                                // and retain the operation as UNKNOWN. The cooldown reservation
                                // intentionally remains in place; no AI call, no re-charge.
                                boolean chargePersisted = persistPendingAiCharge(
                                        chargeKey, refundKey, playerUuid, overflowCoins);
                                if (!chargePersisted) {
                                    LOGGER.log(Level.SEVERE, "b271-ai reason=CHARGE_UNRESOLVED_UNPERSISTED "
                                            + "reconciliation cannot recover it");
                                }
                                journal.markOperationUnknown(chargeOpId, reasonCodeOf(requeryRes, "CHARGE_UNKNOWN"));
                                return CompletableFuture.completedFuture(
                                        fallbackRecord(request, playerUuid, safePlayerName));
                            });
                })
                .exceptionally(ex -> {
                    // B-271 P2-4 last resort: any failure escaping the paid path still
                    // tries to retain the charge + UNKNOWN ops before falling back, so a
                    // bare PROCESSING charge/GENERATE op is never stranded.
                    LOGGER.log(Level.WARNING, "b271-ai reason=PAID_PATH_FAILED ex="
                            + ex.getClass().getSimpleName() + "; charge retained UNKNOWN");
                    return retainChargeUnknownAndFallback(playerUuid, safePlayerName, request,
                            chargeKey, refundKey,
                            CookingOperationJournal.stageOpId(chargeOpId, "GENERATE"), chargeOpId,
                            overflowCoins, "AI_PATH_FAILED");
                });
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
            LOGGER.log(Level.WARNING, "b271-ai reason=RESERVATION_RELEASE_FAILED ex="
                    + ex.getClass().getSimpleName() + "; reservation remains until cooldown expiry");
        }
    }

    /**
     * B-271 (§7.2): package-private for tests. Returns {@code true} only when the obligation
     * is durable in the DB or the fsynced journal; {@code false} when both failed, so the
     * caller never mistakes an unpersisted charge key for a durable one.
     */
    boolean persistPendingAiCharge(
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
            return true;
        } catch (SQLException | RuntimeException ex) {
            // R2-P1-3: never lose the charge key silently. Retire the obligation to the
            // on-disk durability journal so reconcile can still find it after a restart.
            LOGGER.log(Level.SEVERE, "b271-ai reason=PENDING_CHARGE_PERSIST_FAILED ex="
                    + ex.getClass().getSimpleName() + "; journal fallback attempted");
            boolean journaled = database.durabilityJournal().appendPendingAiCharge(row);
            if (!journaled) {
                LOGGER.log(Level.SEVERE, "b271-ai reason=PENDING_CHARGE_UNPERSISTED "
                        + "the obligation is NOT durable");
            }
            return journaled;
        }
    }

    /**
     * B-271 P2-4: retains a confirmed charge for same-key reconciliation — best-effort
     * pending-charge row first, then UNKNOWN on the GENERATE stage (when given) and the
     * charge op — and only then falls back. A synchronous or asynchronous failure on the
     * paid path must never strand a bare PROCESSING operation; failures inside the
     * persist helpers already log fixed reason codes only.
     */
    private AiRecipeRecord retainChargeUnknownAndFallback(
            UUID playerUuid, String safePlayerName, AiRecipeRequest request,
            String chargeKey, String refundKey, String generateOpId, String chargeOpId,
            long overflowCoins, String reasonCode) {
        try {
            persistPendingAiCharge(chargeKey, refundKey, playerUuid, overflowCoins);
        } catch (RuntimeException ignored) {
            // Best-effort: still record UNKNOWN below so the op stays reconcilable.
        }
        CookingOperationJournal journal = database.operationJournal();
        try {
            if (generateOpId != null) {
                journal.markOperationUnknown(generateOpId, reasonCode);
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (chargeOpId != null) {
                journal.markOperationUnknown(chargeOpId, reasonCode);
            }
        } catch (RuntimeException ignored) {
        }
        return fallbackRecord(request, playerUuid, safePlayerName);
    }

    /** Charge confirmed (first attempt or same-key re-query): record usage, then generate. */
    private CompletableFuture<AiRecipeRecord> proceedAfterChargeConfirmed(
            UUID playerUuid, String safePlayerName, AiRecipeRequest request, String dayKey,
            UUID operationNonce, long overflowCoins) {
        String chargeOpId = operationNonce.toString();
        String chargeKey = "cook-sink-ai_overflow-" + operationNonce;
        String refundKey = "cook-refund-ai_overflow-" + operationNonce;
        CookingOperationJournal journal = database.operationJournal();
        // B-271 revised §8.1 rule 4: re-check on this async return before any further side
        // effect (same op + current generation). The charge is ledger-confirmed but the
        // durable boundary is gone, so the AI call must not fire: persist the pending
        // charge for same-key reconciliation and retain the operation as UNKNOWN. A charge
        // success alone never advances to generation, delivery, or refund.
        if (database.isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=GENERATION_BLOCKED_AFTER_CHARGE "
                    + "charge retained for same-key reconciliation; no AI call attempted");
            persistPendingAiCharge(chargeKey, refundKey, playerUuid, overflowCoins);
            journal.markOperationUnknown(chargeOpId, "JOURNAL_INCOMPLETE");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        // GENERATE stage: durable PROCESSING immediately before the single AI call.
        String generateOpId = CookingOperationJournal.stageOpId(chargeOpId, "GENERATE");
        if (!journal.beginOperation(generateOpId, chargeOpId, "GENERATE", "GENERATE", "-", "-",
                chargeOpId, playerUuid.toString(), CookingEconomy.AI_OVERFLOW_ITEM_KEY,
                overflowCoins, clock.millis())
                || database.isOperationLifecycleBlocked()
                || !journal.markOperationProcessing(generateOpId)) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=GENERATION_OP_PERSIST_FAILED "
                    + "charge retained for same-key reconciliation; no AI call attempted");
            if (!database.isOperationLifecycleBlocked()) {
                journal.markOperationUnknown(generateOpId, "JOURNAL_INCOMPLETE");
            }
            persistPendingAiCharge(chargeKey, refundKey, playerUuid, overflowCoins);
            journal.markOperationUnknown(chargeOpId, "JOURNAL_INCOMPLETE");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        try {
            if (paidUsageRecorderForTest != null) {
                paidUsageRecorderForTest.accept(playerUuid, dayKey);
            } else {
                database.recordPaidAiUsage(playerUuid, dayKey, clock.millis());
            }
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "b271-ai reason=USAGE_RECORD_FAILED ex="
                    + ex.getClass().getSimpleName() + "; generation continues");
        } catch (RuntimeException ex) {
            // B-271 P2-4: a runtime usage failure must not strand GENERATE/charge in
            // PROCESSING: retain the confirmed charge (pending row + UNKNOWN ops), then
            // fall back without attempting generation.
            LOGGER.log(Level.WARNING, "b271-ai reason=USAGE_RECORD_FAILED ex="
                    + ex.getClass().getSimpleName() + "; charge retained UNKNOWN; no generation attempted");
            return CompletableFuture.completedFuture(retainChargeUnknownAndFallback(
                    playerUuid, safePlayerName, request, chargeKey, refundKey,
                    generateOpId, chargeOpId, overflowCoins, "USAGE_FAILED"));
        }
        CompletableFuture<CookingAiClient.GenerationResult> generationFuture;
        try {
            generationFuture = paidGenerationForTest != null
                    ? paidGenerationForTest.apply(request)
                    : aiClient.generateRecipeTypedAsync(request);
            if (generationFuture == null) {
                throw new IllegalStateException("ai generation returned no future");
            }
        } catch (RuntimeException ex) {
            // B-271 P2-4: a synchronous throw (or a null future) from the AI call takes
            // the same retain-then-fallback path as an async failure: the pending charge
            // row is persisted and GENERATE/charge are recorded UNKNOWN, never left as
            // bare PROCESSING ops with no reconcilable record. A synchronous failure
            // cannot prove generation was absent, so it is never routed to a refund.
            LOGGER.log(Level.WARNING, "b271-ai reason=GENERATION_SYNC_FAILED ex="
                    + ex.getClass().getSimpleName() + "; charge retained UNKNOWN");
            return CompletableFuture.completedFuture(retainChargeUnknownAndFallback(
                    playerUuid, safePlayerName, request, chargeKey, refundKey,
                    generateOpId, chargeOpId, overflowCoins, "AI_PATH_FAILED"));
        }
        return generationFuture
                .handle((res, err) -> {
                    // 受付f9492460: future例外・キャンセル・null結果は生成有無不明として
                    // UNKNOWNへ寄せる。空結果に畳んでAI_FAILED→返金へ進めない。
                    if (err != null || res == null || res.outcome() == null) {
                        return CookingAiClient.GenerationResult.unknown("GENERATION_FUTURE_FAILED");
                    }
                    return res;
                })
                .thenCompose(res -> {
                    if (res.outcome() == CookingAiClient.GenerationOutcome.GENERATED) {
                        AiRecipeRecord paid = finalizePaidRecord(
                                request, res.draft().orElseThrow(() -> new IllegalStateException(
                                        "generated outcome without a draft")),
                                playerUuid, safePlayerName,
                                clock.millis(), overflowCoins);
                        // B-271 revised §8.3: GENERATE CONFIRMED (generation actually
                        // produced the record) and charge OP_CONFIRMED are fsynced before
                        // the paid record (the caller's success notification) is returned.
                        // If either cannot be persisted, retain the confirmed charge as
                        // pending/UNKNOWN for same-key reconciliation instead of success.
                        if (!journal.markOperationConfirmed(generateOpId)
                                || !journal.markOperationConfirmed(chargeOpId)) {
                            LOGGER.log(Level.SEVERE, "b271-ai reason=GENERATION_CONFIRM_PERSIST_FAILED "
                                    + "charge retained for same-key reconciliation; success not reported");
                            journal.markOperationUnknown(generateOpId, "CONFIRM_FAILED");
                            journal.markOperationUnknown(chargeOpId, "CONFIRM_FAILED");
                            persistPendingAiCharge(chargeKey, refundKey, playerUuid, overflowCoins);
                            return CompletableFuture.completedFuture(
                                    fallbackRecord(request, playerUuid, safePlayerName));
                        }
                        return CompletableFuture.completedFuture(paid);
                    }
                    if (res.outcome() == CookingAiClient.GenerationOutcome.NOT_GENERATED) {
                        // 未送信が証明できる送信前条件のみ（受付e1916442: 非2xx応答はUNKNOWNであり
                        // ここには来ない）: no delivery can have happened, so the GENERATE stage
                        // is DENIED and the charge becomes eligible for the separate REFUND
                        // compensation child (which re-verifies the DENIED/AI_FAILED proof).
                        journal.markOperationDenied(generateOpId, "AI_FAILED");
                        return refundAfterAiFailure(
                                playerUuid, safePlayerName, request, operationNonce, overflowCoins);
                    }
                    // UNKNOWN（非2xx中継応答を含む）: 生成したか確認できない。失敗理由を
                    // 自ら作ってAI_FAILEDにせず、pendingAiCharge＋GENERATE/charge UNKNOWN
                    // (GENERATION_UNKNOWN)を維持し、pendingRefundを書かず返金APIを呼ばず、
                    // フォールバックのみ返す。返金可否はNOT_GENERATEDの場合のみ別判定する。
                    LOGGER.log(Level.WARNING, "b271-ai reason=GENERATION_UNKNOWN "
                            + "generation outcome unknown; charge retained UNKNOWN; no refund attempted");
                    return CompletableFuture.completedFuture(retainChargeUnknownAndFallback(
                            playerUuid, safePlayerName, request, chargeKey, refundKey,
                            generateOpId, chargeOpId, overflowCoins, "GENERATION_UNKNOWN"));
                })
                .exceptionally(ex -> {
                    // B-271追加修正: この経路では返金しない。生成結果不明/チェーン例外時は
                    // 生成・提供が証明されていないため返金義務を永続化せず、確定済み課金を
                    // pendingAiChargeとして保持し、GENERATE/charge opを UNKNOWN
                    // (固定理由AI_PATH_FAILED)のまま残す。返金は GENERATE が権威的に
                    // DENIED/AI_FAILED と証明された場合のみ行う。
                    LOGGER.log(Level.WARNING, "b271-ai reason=AI_PATH_FAILED ex="
                            + ex.getClass().getSimpleName()
                            + "; charge retained UNKNOWN; no refund on this path");
                    return retainChargeUnknownAndFallback(playerUuid, safePlayerName, request,
                            chargeKey, refundKey, generateOpId, chargeOpId,
                            overflowCoins, "AI_PATH_FAILED");
                });
    }

    /**
     * B-271 revised §8.3 refund compensation sub-operation: eligible only when generation
     * is authoritatively DENIED (no record was produced, so no delivery can have happened;
     * a charge success or an unknown generation outcome alone never refunds). The REFUND
     * child (deterministic id, parent = charge op, fixed refund key) is fsynced PROCESSING
     * plus {@code REFUND_PENDING} before the single refund call. A ledger-confirmed refund
     * resolves {@code REFUND_RESOLVED} (legacy journal), confirms the child, then records
     * {@code COMPENSATED} on the parent; a definitive failure retains the pending refund as
     * retryable {@code UNKNOWN/REFUND_FAILED}; a commit-unknown retains it as
     * {@code UNKNOWN/REFUND_UNKNOWN} with no automatic second refund attempt.
     */
    private CompletableFuture<AiRecipeRecord> refundAfterAiFailure(
            UUID playerUuid, String safePlayerName, AiRecipeRequest request,
            UUID operationNonce, long overflowCoins) {
        String chargeOpId = operationNonce.toString();
        String chargeKey = "cook-sink-ai_overflow-" + operationNonce;
        String refundKey = "cook-refund-ai_overflow-" + operationNonce;
        String refundOpId = CookingOperationJournal.refundCompensationOpId(refundKey);
        CookingOperationJournal journal = database.operationJournal();
        String generateOpId = CookingOperationJournal.stageOpId(chargeOpId, "GENERATE");
        boolean generationDefinitivelyFailed = journal.readRecordedOperation(generateOpId)
                .map(op -> op.status() == CookingOperationJournal.OperationStatus.DENIED
                        && "AI_FAILED".equals(op.reasonCode()))
                .orElse(false);
        if (!generationDefinitivelyFailed) {
            // Delivery/generation outcome is not proven absent: never refund on speculation.
            LOGGER.log(Level.SEVERE, "b271-ai reason=REFUND_REFUSED_GENERATION_UNKNOWN "
                    + "charge retained for same-key reconciliation; no refund attempted");
            persistPendingAiCharge(chargeKey, refundKey, playerUuid, overflowCoins);
            journal.markOperationUnknown(chargeOpId, "GENERATION_UNKNOWN");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        boolean refundBegun = journal.beginOperation(refundOpId, chargeOpId, "REFUND", "REFUND",
                "-", refundKey, refundKey,
                playerUuid.toString(), CookingEconomy.AI_OVERFLOW_ITEM_KEY, overflowCoins, clock.millis());
        if (!refundBegun || database.isOperationLifecycleBlocked()
                || !journal.markOperationProcessing(refundOpId)
                || !journal.markRefundPending(refundOpId)) {
            LOGGER.log(Level.SEVERE, "b271-ai reason=REFUND_INTENT_PERSIST_FAILED "
                    + "refund obligation retained for retry; no refund attempted");
            if (refundBegun) {
                journal.markOperationUnknown(refundOpId, "REFUND_INTENT_FAILED");
            }
            persistPendingRefund(playerUuid, operationNonce, overflowCoins);
            journal.markOperationUnknown(chargeOpId, "REFUND_INTENT_FAILED");
            return CompletableFuture.completedFuture(
                    fallbackRecord(request, playerUuid, safePlayerName));
        }
        CompletableFuture<CookingEconomy.TxResult> refundFuture;
        try {
            refundFuture = economy.refundAiOverflowAsync(playerUuid, operationNonce);
        } catch (RuntimeException ex) {
            refundFuture = CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        }
        if (refundFuture == null) {
            refundFuture = CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        }
        return refundFuture.handle((refundRes, refundErr) -> {
            boolean refunded = refundErr == null && refundRes != null && refundRes.ok();
            if (refunded) {
                boolean refundResolved = database.durabilityJournal().markRefundResolved(refundKey);
                boolean refundOpConfirmed = journal.markOperationConfirmed(refundOpId);
                boolean compensated = refundOpConfirmed
                        && journal.markCompensated(chargeOpId, refundOpId);
                if (refundResolved && compensated) {
                    return fallbackRecord(request, playerUuid, safePlayerName);
                }
                // The ledger refund landed but its durable resolution did not: keep the
                // same-key pending obligation; the retry replays the same refund key
                // idempotently and confirms the operations then.
                LOGGER.log(Level.SEVERE, "b271-ai reason=REFUND_RESOLUTION_PERSIST_FAILED "
                        + "refund obligation retained for same-key reconciliation");
                persistPendingRefund(playerUuid, operationNonce, overflowCoins);
                journal.markOperationUnknown(refundOpId, "REFUND_RESOLUTION_FAILED");
                journal.markOperationUnknown(chargeOpId, "REFUND_RESOLUTION_FAILED");
                return fallbackRecord(request, playerUuid, safePlayerName);
            }
            boolean commitUnknown = refundErr != null || refundRes == null || refundRes.isCommitUnknown();
            String reason = commitUnknown ? "REFUND_UNKNOWN" : "REFUND_FAILED";
            if (!persistPendingRefund(playerUuid, operationNonce, overflowCoins)) {
                LOGGER.log(Level.SEVERE, "b271-ai reason=REFUND_UNPERSISTED "
                        + "the refund obligation is NOT durable");
            }
            journal.markOperationUnknown(refundOpId, reason);
            journal.markOperationUnknown(chargeOpId, reason);
            return fallbackRecord(request, playerUuid, safePlayerName);
        });
    }

    /** Fixed-format reason code for an operation DENIED/UNKNOWN line (never user input). */
    private static String reasonCodeOf(CookingEconomy.TxResult res, String fallback) {
        if (res != null && res.errorCode() != null) {
            String name = res.errorCode().name();
            if (name.matches("[A-Z][A-Z0-9_]*")) {
                return name;
            }
        }
        return fallback;
    }

    /**
     * B-271 (§7.2): refund counterpart of {@link #persistPendingAiCharge}; returns
     * {@code true} only when the refund obligation is durable in the DB or the journal.
     */
    boolean persistPendingRefund(UUID playerUuid, UUID operationNonce, long coins) {
        String idempotencyKey = "cook-refund-ai_overflow-" + operationNonce;
        CookingDatabase.PendingRefundRow row = new CookingDatabase.PendingRefundRow(
                idempotencyKey,
                playerUuid.toString(),
                coins,
                CookingEconomy.AI_OVERFLOW_REFUND_REASON,
                clock.millis());
        try {
            database.insertPendingRefund(row);
            return true;
        } catch (SQLException | RuntimeException ex) {
            // R2-P1-3: never lose the refund key silently. Retire the obligation to the
            // on-disk durability journal so the retry path can still find it after a restart.
            LOGGER.log(Level.SEVERE, "b271-ai reason=PENDING_REFUND_PERSIST_FAILED ex="
                    + ex.getClass().getSimpleName() + "; journal fallback attempted");
            boolean journaled = database.durabilityJournal().appendPendingRefund(row);
            if (!journaled) {
                LOGGER.log(Level.SEVERE, "b271-ai reason=PENDING_REFUND_UNPERSISTED "
                        + "the obligation is NOT durable");
            }
            return journaled;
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
