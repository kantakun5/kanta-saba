package dev.fugu.cooking.economy;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Core ledger bridge for FuguCooking:
 * <ul>
 *   <li>SINK charges ({@code postSinkChargeAsync}) for seasonings and iron skillet purchases</li>
 *   <li>SOURCE rewards ({@code postSourceRewardAsync}) with one-time idempotency keys for Dex milestones</li>
 * </ul>
 */
public final class CookingEconomy {
    private static final Logger LOGGER = Logger.getLogger(CookingEconomy.class.getName());

    public static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    public static final String SINK_REASON = "cooking_shop";
    public static final String REWARD_REASON = "cooking_dex_milestone";
    public static final String AI_OVERFLOW_ITEM_KEY = "ai_overflow";
    public static final String AI_OVERFLOW_REFUND_REASON = "cooking_ai_overflow_refund";
    public static final String DAILY_REQUEST_REWARD_REASON = "cooking_daily_request";
    public static final String DAILY_REQUEST_REFUND_REASON = "cooking_daily_request_refund";

    public enum MilestoneTier {
        DEX_10("dex_10", 10, false),
        DEX_20("dex_20", 20, false),
        DEX_30("dex_30", 30, false),
        DEX_ALL_3STAR("dex_all_3star", 30, true);

        private final String id;
        private final int requiredDishes;
        private final boolean requiresAllThreeStar;

        MilestoneTier(String id, int requiredDishes, boolean requiresAllThreeStar) {
            this.id = id;
            this.requiredDishes = requiredDishes;
            this.requiresAllThreeStar = requiresAllThreeStar;
        }

        public String id() {
            return id;
        }

        public int requiredDishes() {
            return requiredDishes;
        }

        public boolean requiresAllThreeStar() {
            return requiresAllThreeStar;
        }

        public long rewardCoins(CookingConfig config) {
            return switch (this) {
                case DEX_10 -> config.milestone10Coins();
                case DEX_20 -> config.milestone20Coins();
                case DEX_30 -> config.milestone30Coins();
                case DEX_ALL_3STAR -> config.milestoneAll3StarCoins();
            };
        }
    }

    public record TxResult(
            boolean ok, boolean nsf, FuguErrorCode errorCode, String operationId, boolean replay) {
        public TxResult(boolean ok, boolean nsf, FuguErrorCode errorCode, String operationId) {
            this(ok, nsf, errorCode, operationId, false);
        }

        public static TxResult ok(String operationId) {
            return new TxResult(true, false, FuguErrorCode.OK, operationId == null ? "" : operationId, false);
        }

        public static TxResult ok(String operationId, boolean replay) {
            return new TxResult(true, false, FuguErrorCode.OK, operationId == null ? "" : operationId, replay);
        }

        public static TxResult error(FuguErrorCode code) {
            FuguErrorCode c = code == null ? FuguErrorCode.INTERNAL : code;
            return new TxResult(false, c == FuguErrorCode.VALIDATION_FAILED, c, "", false);
        }

        /** The ledger result is unknown: the posting may already have committed (P1-6). */
        public boolean isCommitUnknown() {
            return !ok && errorCode == FuguErrorCode.COMMIT_UNKNOWN;
        }

        /**
         * The charge definitively did not happen (e.g. NSF {@code VALIDATION_FAILED}):
         * neither unknown nor a maintenance/transient outage. Refunding in this state
         * would mint coins, so callers must not refund.
         */
        public boolean isDefinitiveUncharged() {
            return !ok && !isCommitUnknown() && errorCode != FuguErrorCode.MAINTENANCE_REQUIRED;
        }
    }

    public interface LedgerGateway {
        Optional<CurrencyService> currencyService();

        Optional<ControlContext> activeControlContext();
    }

    public static final class BukkitLedgerGateway implements LedgerGateway {
        @Override
        public Optional<CurrencyService> currencyService() {
            RegisteredServiceProvider<CurrencyService> rsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
        }

        @Override
        public Optional<ControlContext> activeControlContext() {
            RegisteredServiceProvider<ControlPlaneService> rsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (rsp == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = rsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        }
    }

    private final CookingConfig config;
    private final CurrencyId currencyId;
    private final LedgerGateway gateway;

    public CookingEconomy(CookingConfig config) {
        this(config, new BukkitLedgerGateway());
    }

    public CookingEconomy(CookingConfig config, LedgerGateway gateway) {
        this.config = config == null ? CookingConfig.defaults() : config;
        this.currencyId = new CurrencyId(this.config.currencyId());
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    /** Current ledger balance in minor units, or {@code 0L} when unavailable (same safe pattern as FishingEconomy). */
    public long balanceMinor(UUID playerUuid) {
        if (playerUuid == null) {
            return 0L;
        }
        Optional<CurrencyService> currency = gateway.currencyService();
        Optional<ControlContext> ctx = gateway.activeControlContext();
        if (currency.isEmpty() || ctx.isEmpty()) {
            return 0L;
        }
        try {
            CurrencyService.BalanceResult res = currency.get().getBalance(
                    new CurrencyService.BalanceRequest(
                            new PlayerId(playerUuid.toString()), currencyId, ctx.get()));
            if (res != null && res.errorCode() == FuguErrorCode.OK && res.balance().isPresent()) {
                return res.balance().get().amountMinor();
            }
        } catch (RuntimeException ignored) {
        }
        return 0L;
    }

    public CompletableFuture<TxResult> chargeSeasoningAsync(
            UUID playerUuid, SeasoningType seasoning, UUID operationNonce) {
        Objects.requireNonNull(seasoning, "seasoning");
        long coins = switch (seasoning) {
            case SECRET_DASHI -> config.secretDashiCoins();
            case SPECIAL_SPICE -> config.specialSpiceCoins();
            case GOLD_LEAF -> config.goldLeafCoins();
        };
        return chargeSinkAsync(playerUuid, "seasoning_" + seasoning.id(), coins, operationNonce);
    }

    /** B-262: SINK charge for one crop seed ({@code cook-sink-seed_<cropId>-<nonce>}, {@code config.seedCoins()}). */
    public CompletableFuture<TxResult> chargeSeedAsync(
            UUID playerUuid, CropType crop, UUID operationNonce) {
        Objects.requireNonNull(crop, "crop");
        return chargeSinkAsync(playerUuid, "seed_" + crop.id(), config.seedCoins(), operationNonce);
    }

    /**
     * B-262: SOURCE reward for today's daily request under the per-day idempotency key
     * {@code cook-daily-request-<dayKey>-<uuid>} (replays never double-credit).
     */
    public CompletableFuture<TxResult> rewardDailyRequestAsync(
            UUID playerUuid, String dayKey, long coins) {
        if (dayKey == null || dayKey.isBlank() || playerUuid == null) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        return refundWithKeyAsync(
                playerUuid, coins,
                "cook-daily-request-" + dayKey.strip() + "-" + playerUuid,
                DAILY_REQUEST_REWARD_REASON);
    }

    /**
     * B-262: idempotent clawback of a daily-request reward that could not be completed.
     * The reward was a SOURCE credit, so the refund is a SINK charge under
     * {@code cook-daily-request-refund-<dayKey>-<uuid>} (never a second SOURCE credit).
     */
    public CompletableFuture<TxResult> refundDailyRequestAsync(
            UUID playerUuid, String dayKey, long coins) {
        if (dayKey == null || dayKey.isBlank() || playerUuid == null) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        return chargeSinkWithKeyAsync(
                playerUuid, coins,
                "cook-daily-request-refund-" + dayKey.strip() + "-" + playerUuid,
                DAILY_REQUEST_REFUND_REASON);
    }

    public CompletableFuture<TxResult> chargeSkilletAsync(UUID playerUuid, UUID operationNonce) {
        return chargeUtensilAsync(playerUuid, UtensilType.IRON_SKILLET, operationNonce);
    }

    /** SINK charge for any placeable utensil ({@code cook-sink-<utensilId>-<nonce>}). */
    public CompletableFuture<TxResult> chargeUtensilAsync(
            UUID playerUuid, UtensilType utensil, UUID operationNonce) {
        Objects.requireNonNull(utensil, "utensil");
        return chargeSinkAsync(
                playerUuid, utensil.id(), config.utensilPriceCoins(utensil), operationNonce);
    }

    /**
     * SINK charge for one paid AI overflow generation
     * ({@code cook-sink-ai_overflow-<nonce>}, {@code config.aiOverflowCostCoins()}).
     */
    public CompletableFuture<TxResult> chargeAiOverflowAsync(UUID playerUuid, UUID operationNonce) {
        return chargeSinkAsync(playerUuid, AI_OVERFLOW_ITEM_KEY, config.aiOverflowCostCoins(), operationNonce);
    }

    /**
     * Refund of a paid AI overflow charge ({@code cook-refund-ai_overflow-<nonce>})
     * via {@code postSourceRewardAsync}; callers persist a pending refund if this fails.
     */
    public CompletableFuture<TxResult> refundAiOverflowAsync(UUID playerUuid, UUID operationNonce) {
        long coins = config.aiOverflowCostCoins();
        if (operationNonce == null) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        return refundWithKeyAsync(
                playerUuid, coins, "cook-refund-ai_overflow-" + operationNonce, AI_OVERFLOW_REFUND_REASON);
    }

    /** Source-reward refund under an explicit (previously persisted) idempotency key. */
    public CompletableFuture<TxResult> refundWithKeyAsync(
            UUID playerUuid, long coins, String idempotencyKey, String reason) {
        if (coins <= 0L) {
            return CompletableFuture.completedFuture(TxResult.ok(""));
        }
        Optional<CurrencyService> currency = gateway.currencyService();
        Optional<ControlContext> ctx = gateway.activeControlContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerUuid == null
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        long minor = config.toMinor(coins);
        CurrencyService.PostingRequest req = new CurrencyService.PostingRequest(
                new IdempotencyKey(idempotencyKey.strip()),
                new PlayerId(playerUuid.toString()),
                UNUSED_SINK,
                Money.ofMinor(currencyId, minor),
                ctx.get(),
                reason == null || reason.isBlank() ? AI_OVERFLOW_REFUND_REASON : reason.strip());
        try {
            return currency.get()
                    .postSourceRewardAsync(req)
                    .handle((res, err) -> err != null ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : mapPosting(res));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        }
    }

    private record ReconcileOutcome(int resolved, int directRefunds) {}

    /**
     * P1-6: reconciles every persisted unresolved AI charge (or only
     * {@code optionalPlayerUuid}'s) by re-querying the ledger under the <b>same charge key</b>.
     * <ul>
     *   <li>Definitively uncharged (e.g. NSF): delete the row, never refund (no coin minting).</li>
     *   <li>Charged: refund immediately under the persisted refund key; on refund success delete
     *       the charge row, on refund failure migrate the obligation to {@code pending_refunds}
     *       and only then delete the charge row.</li>
     *   <li>Still unknown / maintenance: keep the row for the next retry.</li>
     * </ul>
     *
     * @return number of {@code pending_ai_charges} rows resolved (deleted or migrated)
     */
    public CompletableFuture<Integer> reconcilePendingChargesAsync(
            CookingDatabase database, UUID optionalPlayerUuid) {
        return reconcilePendingChargesInternal(database, optionalPlayerUuid)
                .thenApply(outcome -> outcome.resolved());
    }

    private CompletableFuture<ReconcileOutcome> reconcilePendingChargesInternal(
            CookingDatabase database, UUID optionalPlayerUuid) {
        Objects.requireNonNull(database, "database");
        // R2-P1-3: merge DB rows with journal-only rows (written when the DB INSERT itself
        // failed), deduplicated by chargeKey, so no obligation can disappear between stores.
        Map<String, CookingDatabase.PendingAiChargeRow> byChargeKey = new LinkedHashMap<>();
        try {
            List<CookingDatabase.PendingAiChargeRow> dbRows = optionalPlayerUuid == null
                    ? database.listAllPendingAiCharges()
                    : database.listPendingAiChargesForPlayer(optionalPlayerUuid);
            for (CookingDatabase.PendingAiChargeRow row : dbRows) {
                byChargeKey.putIfAbsent(row.chargeKey(), row);
            }
        } catch (SQLException ex) {
            LOGGER.log(Level.SEVERE, "Failed to list pending AI charges from DB; "
                    + "falling back to durability journal rows only", ex);
        }
        for (CookingDatabase.PendingAiChargeRow row :
                database.durabilityJournal().readUnresolvedAiCharges()) {
            if (optionalPlayerUuid == null
                    || optionalPlayerUuid.toString().equals(row.playerUuid())) {
                byChargeKey.putIfAbsent(row.chargeKey(), row);
            }
        }
        List<CookingDatabase.PendingAiChargeRow> rows = new ArrayList<>(byChargeKey.values());
        CompletableFuture<ReconcileOutcome> chain =
                CompletableFuture.completedFuture(new ReconcileOutcome(0, 0));
        for (CookingDatabase.PendingAiChargeRow row : rows) {
            chain = chain.thenCompose(outcome -> {
                UUID player;
                try {
                    player = UUID.fromString(row.playerUuid());
                } catch (RuntimeException ex) {
                    return CompletableFuture.completedFuture(outcome);
                }
                CompletableFuture<TxResult> requery;
                try {
                    requery = chargeSinkWithKeyAsync(player, row.coins(), row.chargeKey(), SINK_REASON);
                } catch (RuntimeException ex) {
                    requery = CompletableFuture.completedFuture(
                            TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
                }
                return requery
                        .handle((res, err) -> err != null || res == null
                                ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : res)
                        .thenCompose(res -> {
                            if (res.isDefinitiveUncharged()) {
                                // Same-key replay definitively did not charge: no refund, no minting.
                                deletePendingAiChargeQuietly(database, row.chargeKey());
                                database.durabilityJournal().markAiChargeResolved(row.chargeKey());
                                return CompletableFuture.completedFuture(
                                        new ReconcileOutcome(outcome.resolved() + 1, outcome.directRefunds()));
                            }
                            if (!res.ok()) {
                                // COMMIT_UNKNOWN / MAINTENANCE_REQUIRED: still unresolved, keep the row.
                                return CompletableFuture.completedFuture(outcome);
                            }
                            // The charge is confirmed committed: refund it right away.
                            return refundWithKeyAsync(player, row.coins(), row.refundKey(), row.reason())
                                    .handle((refundRes, refundErr) -> refundErr == null
                                            && refundRes != null && refundRes.ok())
                                    .thenApply(refunded -> {
                                        if (refunded) {
                                            deletePendingAiChargeQuietly(database, row.chargeKey());
                                            database.durabilityJournal().markAiChargeResolved(row.chargeKey());
                                            database.durabilityJournal().markRefundResolved(row.refundKey());
                                            return new ReconcileOutcome(
                                                    outcome.resolved() + 1, outcome.directRefunds() + 1);
                                        }
                                        // Refund failed: migrate the obligation to pending_refunds
                                        // (or, if even that INSERT fails, to the durability journal),
                                        // and only then delete + resolve the charge row.
                                        CookingDatabase.PendingRefundRow refundRow =
                                                new CookingDatabase.PendingRefundRow(
                                                        row.refundKey(),
                                                        row.playerUuid(),
                                                        row.coins(),
                                                        row.reason() == null || row.reason().isBlank()
                                                                ? AI_OVERFLOW_REFUND_REASON : row.reason(),
                                                        row.createdAtMs() > 0L
                                                                ? row.createdAtMs()
                                                                : System.currentTimeMillis());
                                        try {
                                            database.insertPendingRefund(refundRow);
                                        } catch (SQLException | RuntimeException ex) {
                                            LOGGER.log(Level.SEVERE, "Failed to migrate pending AI "
                                                    + "charge to pending_refunds; falling back to "
                                                    + "durability journal idempotencyKey="
                                                    + refundRow.idempotencyKey() + " playerUuid="
                                                    + refundRow.playerUuid() + " coins="
                                                    + refundRow.coins(), ex);
                                            database.durabilityJournal().appendPendingRefund(refundRow);
                                        }
                                        deletePendingAiChargeQuietly(database, row.chargeKey());
                                        database.durabilityJournal().markAiChargeResolved(row.chargeKey());
                                        return new ReconcileOutcome(outcome.resolved() + 1, outcome.directRefunds());
                                    });
                        });
            });
        }
        return chain;
    }

    private static void deletePendingAiChargeQuietly(CookingDatabase database, String chargeKey) {
        try {
            database.deletePendingAiCharge(chargeKey);
        } catch (SQLException | RuntimeException ex) {
            // The journal resolved-marker (written by the caller) stays authoritative; the
            // DB row, if it survives, is re-reconciled idempotently on the next pass.
            LOGGER.log(Level.WARNING, "Failed to delete pending AI charge row chargeKey="
                    + chargeKey + "; journal resolution remains authoritative", ex);
        }
    }

    /**
     * Retries every persisted pending refund (or only {@code optionalPlayerUuid}'s) under its
     * original idempotency key, deleting the row only on {@code OK}. B-222 durability.
     * P1-6: unresolved AI charges are reconciled first (same entry point used at startup/login).
     *
     * @return number of refunds successfully re-issued (and rows deleted)
     */
    public CompletableFuture<Integer> retryPendingRefundsAsync(
            CookingDatabase database, UUID optionalPlayerUuid) {
        Objects.requireNonNull(database, "database");
        return reconcilePendingChargesInternal(database, optionalPlayerUuid)
                .thenCompose(outcome -> retryPendingRefundsOnlyAsync(database, optionalPlayerUuid)
                        .thenApply(retried -> outcome.directRefunds() + retried));
    }

    private CompletableFuture<Integer> retryPendingRefundsOnlyAsync(
            CookingDatabase database, UUID optionalPlayerUuid) {
        // R2-P1-3: merge DB rows with journal-only rows (written when the DB INSERT itself
        // failed), deduplicated by idempotencyKey.
        Map<String, CookingDatabase.PendingRefundRow> byKey = new LinkedHashMap<>();
        try {
            List<CookingDatabase.PendingRefundRow> dbRows = optionalPlayerUuid == null
                    ? database.listAllPendingRefunds()
                    : database.listPendingRefundsForPlayer(optionalPlayerUuid);
            for (CookingDatabase.PendingRefundRow row : dbRows) {
                byKey.putIfAbsent(row.idempotencyKey(), row);
            }
        } catch (SQLException ex) {
            LOGGER.log(Level.SEVERE, "Failed to list pending refunds from DB; "
                    + "falling back to durability journal rows only", ex);
        }
        for (CookingDatabase.PendingRefundRow row :
                database.durabilityJournal().readUnresolvedRefunds()) {
            if (optionalPlayerUuid == null
                    || optionalPlayerUuid.toString().equals(row.playerUuid())) {
                byKey.putIfAbsent(row.idempotencyKey(), row);
            }
        }
        List<CookingDatabase.PendingRefundRow> rows = new ArrayList<>(byKey.values());
        CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
        for (CookingDatabase.PendingRefundRow row : rows) {
            chain = chain.thenCompose(done -> {
                UUID player;
                try {
                    player = UUID.fromString(row.playerUuid());
                } catch (RuntimeException ex) {
                    return CompletableFuture.completedFuture(done);
                }
                return refundWithKeyAsync(player, row.coins(), row.idempotencyKey(), row.reason())
                        .handle((res, err) -> err == null && res != null && res.ok())
                        .thenApply(ok -> {
                            if (ok) {
                                try {
                                    database.deletePendingRefund(row.idempotencyKey());
                                } catch (SQLException | RuntimeException ex) {
                                    LOGGER.log(Level.WARNING, "Failed to delete pending refund "
                                            + "row idempotencyKey=" + row.idempotencyKey()
                                            + "; journal resolution remains authoritative", ex);
                                }
                                database.durabilityJournal().markRefundResolved(row.idempotencyKey());
                                return done + 1;
                            }
                            return done;
                        });
            });
        }
        return chain;
    }

    /** Convenience overload retrying all players' pending refunds. */
    public CompletableFuture<Integer> retryPendingRefundsAsync(CookingDatabase database) {
        return retryPendingRefundsAsync(database, null);
    }

    public CompletableFuture<TxResult> chargeSinkAsync(
            UUID playerUuid, String itemKey, long coins, UUID operationNonce) {
        if (coins <= 0L) {
            return CompletableFuture.completedFuture(TxResult.ok(""));
        }
        if (operationNonce == null) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        return chargeSinkWithKeyAsync(
                playerUuid, coins, "cook-sink-" + sanitizeKeyPart(itemKey) + "-" + operationNonce, SINK_REASON);
    }

    /**
     * SINK charge under an explicit (previously persisted) idempotency key. Replaying the same
     * key is the P1-6 reconciliation primitive: a committed charge replays {@code OK} exactly
     * once, a definitively rejected charge stays definitively uncharged.
     */
    public CompletableFuture<TxResult> chargeSinkWithKeyAsync(
            UUID playerUuid, long coins, String idempotencyKey, String reason) {
        if (coins <= 0L) {
            return CompletableFuture.completedFuture(TxResult.ok(""));
        }
        Optional<CurrencyService> currency = gateway.currencyService();
        Optional<ControlContext> ctx = gateway.activeControlContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerUuid == null
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        long minor = config.toMinor(coins);
        IdempotencyKey idem = new IdempotencyKey(idempotencyKey.strip());
        CurrencyService.PostingRequest req = new CurrencyService.PostingRequest(
                idem,
                new PlayerId(playerUuid.toString()),
                UNUSED_SINK,
                Money.ofMinor(currencyId, minor),
                ctx.get(),
                reason == null || reason.isBlank() ? SINK_REASON : reason.strip());
        try {
            return currency.get()
                    .postSinkChargeAsync(req)
                    .handle((res, err) -> err != null ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : mapPosting(res));
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        }
    }

    /**
     * @deprecated B-185 v2 案B: Dex coin rewards are abolished (Chef's Journal grants
     * seasonings/titles instead). Kept as a no-op stub so Wave 2B GUI code still compiles;
     * emits exactly zero coins.
     */
    @Deprecated(forRemoval = false)
    public CompletableFuture<TxResult> rewardMilestoneAsync(UUID playerUuid, MilestoneTier tier) {
        Objects.requireNonNull(tier, "tier");
        return CompletableFuture.completedFuture(TxResult.ok(""));
    }

    /**
     * @deprecated B-185 v2 案B: no Dex evaluation, no DB marking, no coins — always empty.
     * Kept as a no-op stub so existing GUI code compiles until the Wave 2B journal UI lands.
     */
    @Deprecated(forRemoval = false)
    public CompletableFuture<List<MilestoneTier>> checkAndClaimMilestonesAsync(
            UUID playerUuid, CookingDatabase db, long nowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(db, "db");
        return CompletableFuture.completedFuture(List.of());
    }

    private static TxResult mapPosting(CurrencyService.PostingResult res) {
        if (res == null) {
            return TxResult.error(FuguErrorCode.COMMIT_UNKNOWN);
        }
        if (res.errorCode() == FuguErrorCode.OK) {
            return TxResult.ok(res.operationId().map(id -> id.value()).orElse(""), res.replay());
        }
        return TxResult.error(res.errorCode());
    }

    private static String sanitizeKeyPart(String raw) {
        if (raw == null || raw.isBlank()) {
            return "item";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && sb.length() < 32; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "item" : sb.toString();
    }
}
