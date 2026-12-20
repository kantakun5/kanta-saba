package dev.fugu.cooking.economy;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingOperationJournal;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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

    // B-271 revised §8.3 operation helpers (separate CookingOperationJournal file):
    // reconcile/retry confirm or retain the persisted op records from the same
    // authoritative same-key result that resolves the pending rows. A refund is a separate
    // compensation child op with its own fixed key and a durable REFUND_PENDING marker
    // before its single send; only a CONFIRMED compensation child records COMPENSATED on
    // the parent. Rows without any operation record (legacy pending rows) keep the
    // pre-§8.3 behavior. While the lifecycle is blocked (legacy load incomplete or ops
    // journal degraded), every helper refuses before any side effect.

    private static boolean confirmOpsByRefundKey(CookingDatabase database, String refundKey) {
        boolean ok = true;
        for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                .findOperationsByRefundKey(refundKey)) {
            if (op.status() == CookingOperationJournal.OperationStatus.CONFIRMED
                    || op.status() == CookingOperationJournal.OperationStatus.COMPENSATED) {
                continue;
            }
            if (op.status() == CookingOperationJournal.OperationStatus.DENIED
                    || !database.operationJournal().markOperationConfirmed(op.opId())) {
                ok = false;
            }
        }
        return ok;
    }

    private static boolean markUnknownOpsByChargeKey(
            CookingDatabase database, String chargeKey, String reasonCode) {
        boolean ok = true;
        for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                .findOperationsByChargeKey(chargeKey)) {
            if (op.status() == CookingOperationJournal.OperationStatus.CONFIRMED
                    || op.status() == CookingOperationJournal.OperationStatus.DENIED
                    || op.status() == CookingOperationJournal.OperationStatus.COMPENSATED) {
                continue;
            }
            if (!database.operationJournal().markOperationUnknown(op.opId(), reasonCode)) {
                ok = false;
            }
        }
        return ok;
    }

    private static boolean markUnknownOpsByRefundKey(
            CookingDatabase database, String refundKey, String reasonCode) {
        boolean ok = true;
        for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                .findOperationsByRefundKey(refundKey)) {
            if (op.status() == CookingOperationJournal.OperationStatus.CONFIRMED
                    || op.status() == CookingOperationJournal.OperationStatus.DENIED
                    || op.status() == CookingOperationJournal.OperationStatus.COMPENSATED) {
                continue;
            }
            if (!database.operationJournal().markOperationUnknown(op.opId(), reasonCode)) {
                ok = false;
            }
        }
        return ok;
    }

    private static boolean markDeniedOpsByChargeKey(
            CookingDatabase database, String chargeKey, String reasonCode) {
        boolean ok = true;
        for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                .findOperationsByChargeKey(chargeKey)) {
            if (op.status() == CookingOperationJournal.OperationStatus.DENIED) {
                continue;
            }
            if (op.status() == CookingOperationJournal.OperationStatus.CONFIRMED
                    || op.status() == CookingOperationJournal.OperationStatus.COMPENSATED
                    || !database.operationJournal().markOperationDenied(op.opId(), reasonCode)) {
                ok = false;
            }
        }
        return ok;
    }

    /**
     * Prepares the single durable refund compensation child for {@code refundKey} before its
     * one send: BEGIN (deterministic child id, parent link, fixed key) when no REFUND child
     * exists yet, PROCESSING (resuming only a definitive {@code REFUND_FAILED}), then the
     * {@code REFUND_PENDING} marker. Returns the prepared child opId (already CONFIRMED when
     * a previous pass landed the refund), or {@code null} when the intent cannot be made
     * durable / is held commit-unknown — the caller must then NOT send any refund.
     */
    private static String prepareRefundCompensation(
            CookingDatabase database, String refundKey, String parentOpId,
            String playerUuid, long coins, long nowMs) {
        CookingOperationJournal journal = database.operationJournal();
        if (journal == null || database.isOperationLifecycleBlocked()) {
            return null;
        }
        String deterministicId = CookingOperationJournal.refundCompensationOpId(refundKey);
        String childId = null;
        for (CookingOperationJournal.OperationRecord op : journal.findOperationsByRefundKey(refundKey)) {
            if ("REFUND".equals(op.kind())) {
                if (op.status() == CookingOperationJournal.OperationStatus.CONFIRMED
                        || op.status() == CookingOperationJournal.OperationStatus.COMPENSATED) {
                    return op.opId(); // already landed + confirmed: caller must not re-send
                }
                if (childId == null || deterministicId.equals(op.opId())) {
                    childId = op.opId();
                }
            }
        }
        if (childId == null) {
            childId = deterministicId;
            String parent = parentOpId == null || parentOpId.isBlank() ? "-" : parentOpId;
            if (!journal.beginOperation(childId, parent, "REFUND", "REFUND", "-", refundKey,
                    refundKey, playerUuid, AI_OVERFLOW_ITEM_KEY, Math.max(0L, coins), nowMs)) {
                return null;
            }
        }
        if (!journal.markOperationProcessing(childId)) {
            return null; // held (e.g. REFUND_UNKNOWN) or degraded: never send
        }
        if (!journal.markRefundPending(childId)) {
            return null;
        }
        return childId;
    }

    /**
     * After an authoritative refund success: confirms the prepared compensation child, then
     * records {@code COMPENSATED} on its parent (when the child names one) — only when every
     * related stage of the parent is resolved (§8.1 revised). When a related stage is still
     * unresolved the parent is retained {@code UNKNOWN} ({@code COMPENSATION_UNRESOLVED})
     * for a later retry once that stage is authoritatively resolved; a confirmed original
     * stage is never overwritten by that marking. Legacy rows without a prepared child fall
     * back to confirming ops by refund key.
     */
    private static boolean resolveRefundOperation(
            CookingDatabase database, String refundKey, String preparedChildOpId) {
        CookingOperationJournal journal = database.operationJournal();
        if (preparedChildOpId == null) {
            return confirmOpsByRefundKey(database, refundKey);
        }
        var child = journal.readRecordedOperation(preparedChildOpId);
        if (child.isEmpty()) {
            return false;
        }
        if (child.get().status() != CookingOperationJournal.OperationStatus.CONFIRMED
                && !journal.markOperationConfirmed(preparedChildOpId)) {
            return false;
        }
        String parentOpId = journal.readRecordedOperation(preparedChildOpId)
                .map(CookingOperationJournal.OperationRecord::parentOpId).orElse("-");
        if (!"-".equals(parentOpId)) {
            boolean compensated = journal.markCompensated(parentOpId, preparedChildOpId);
            if (!compensated) {
                // §8.1 revised: an unresolved related stage (or any other refusal) keeps
                // the parent UNKNOWN instead of COMPENSATED. markOperationUnknown itself
                // refuses CONFIRMED/DENIED/COMPENSATED parents, so a confirmed original
                // stage is never overwritten here; the caller keeps the row for retry.
                journal.markOperationUnknown(parentOpId, "COMPENSATION_UNRESOLVED");
            }
            return compensated;
        }
        return true;
    }

    /** True when the prepared refund child already landed confirmed (do not send again). */
    private static boolean refundChildAlreadyConfirmed(
            CookingDatabase database, String childOpId) {
        if (childOpId == null) {
            return false;
        }
        return database.operationJournal().readRecordedOperation(childOpId)
                .map(op -> op.status() == CookingOperationJournal.OperationStatus.CONFIRMED
                        || op.status() == CookingOperationJournal.OperationStatus.COMPENSATED)
                .orElse(false);
    }

    /** Parent op id for a charge key (first op carrying it), or {@code "-"} when none exists. */
    private static String parentOpIdByChargeKey(CookingDatabase database, String chargeKey) {
        for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                .findOperationsByChargeKey(chargeKey)) {
            return op.opId();
        }
        return "-";
    }

    // B-271追加修正: 課金確定だけでは返金しない。同一課金操作ファミリに GENERATE ステージが
    // DENIED かつ固定理由 AI_FAILED の権威記録がある場合（生成が失敗し提供なしが証明済み）
    // だけ返金へ進む。CONFIRM_FAILED / GENERATION_UNKNOWN / AI_PATH_FAILED / 未確定・欠落は
    // 課金確認のみ保持し、自動返金しない。
    private static final Set<String> GENERATION_UNKNOWN_REASONS =
            Set.of("GENERATION_UNKNOWN", "CONFIRM_FAILED", "AI_PATH_FAILED");

    private static boolean isAiFailedGenerationRecord(
            CookingOperationJournal.OperationRecord op) {
        return op != null
                && op.status() == CookingOperationJournal.OperationStatus.DENIED
                && "AI_FAILED".equals(op.reasonCode());
    }

    /** True when {@code parentOpId}'s GENERATE stage is recorded DENIED/{@code AI_FAILED}. */
    private static boolean hasAiFailedGenerationProofForParent(
            CookingDatabase database, String parentOpId) {
        if (parentOpId == null || parentOpId.isBlank() || "-".equals(parentOpId)) {
            return false;
        }
        CookingOperationJournal journal = database.operationJournal();
        if (journal == null) {
            return false;
        }
        String generateOpId = CookingOperationJournal.stageOpId(parentOpId, "GENERATE");
        if (journal.readRecordedOperation(generateOpId)
                .filter(CookingEconomy::isAiFailedGenerationRecord).isPresent()) {
            return true;
        }
        for (CookingOperationJournal.OperationRecord child : journal.findChildren(parentOpId)) {
            if ("GENERATE".equals(child.stage()) || "GENERATE".equals(child.kind())) {
                if (journal.readRecordedOperation(child.opId())
                        .filter(CookingEconomy::isAiFailedGenerationRecord).isPresent()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True when any operation carrying {@code chargeKey} proves authoritative AI failure. */
    private static boolean hasAiFailedGenerationProof(
            CookingDatabase database, String chargeKey) {
        CookingOperationJournal journal = database.operationJournal();
        if (journal == null) {
            return false;
        }
        for (CookingOperationJournal.OperationRecord op
                : journal.findOperationsByChargeKey(chargeKey)) {
            if (("GENERATE".equals(op.stage()) || "GENERATE".equals(op.kind()))
                    && journal.readRecordedOperation(op.opId())
                            .filter(CookingEconomy::isAiFailedGenerationRecord).isPresent()) {
                return true;
            }
            if (hasAiFailedGenerationProofForParent(database, op.opId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isGenerationUnknownRecord(
            CookingOperationJournal.OperationRecord op) {
        return op != null
                && op.status() == CookingOperationJournal.OperationStatus.UNKNOWN
                && GENERATION_UNKNOWN_REASONS.contains(op.reasonCode());
    }

    /**
     * Retains the charge/generation family as UNKNOWN ({@code GENERATION_UNKNOWN}) without
     * touching terminal records; ops already UNKNOWN keep their recorded reason
     * ({@code CONFIRM_FAILED}/{@code AI_PATH_FAILED} 等) unchanged.
     */
    private static void markGenerationUnknownOpsByChargeKey(
            CookingDatabase database, String chargeKey) {
        markUnknownOpsByChargeKey(database, chargeKey, "GENERATION_UNKNOWN");
        CookingOperationJournal journal = database.operationJournal();
        if (journal == null) {
            return;
        }
        for (CookingOperationJournal.OperationRecord op
                : journal.findOperationsByChargeKey(chargeKey)) {
            String generateOpId = CookingOperationJournal.stageOpId(op.opId(), "GENERATE");
            journal.readRecordedOperation(generateOpId).ifPresent(gen -> {
                if (gen.status() == CookingOperationJournal.OperationStatus.ACCEPTED
                        || gen.status() == CookingOperationJournal.OperationStatus.PROCESSING) {
                    journal.markOperationUnknown(generateOpId, "GENERATION_UNKNOWN");
                }
            });
        }
    }

    /**
     * B-271追加修正（リトライ防御）: {@code refundKey} に関連する課金操作/GENERATE が
     * 生成不明・確認失敗系の UNKNOWN のままで、権威的な {@code AI_FAILED} 証明もない
     * pending refund は自動再送しない。正当な {@code REFUND_FAILED} リトライ
     * （証明済み DENIED/{@code AI_FAILED}）は保持しない。
     */
    private static boolean hasGenerationUnknownRelatedOp(
            CookingDatabase database, String refundKey) {
        CookingOperationJournal journal = database.operationJournal();
        if (journal == null) {
            return false;
        }
        List<CookingOperationJournal.OperationRecord> byRefund =
                journal.findOperationsByRefundKey(refundKey);
        Set<String> parentIds = new LinkedHashSet<>();
        for (CookingOperationJournal.OperationRecord op : byRefund) {
            if (!"-".equals(op.parentOpId())) {
                parentIds.add(op.parentOpId());
            }
            if (op.chargeKey() != null && !op.chargeKey().isBlank()
                    && !"-".equals(op.chargeKey())) {
                parentIds.add(op.opId());
            }
        }
        for (String parentId : parentIds) {
            if (hasAiFailedGenerationProofForParent(database, parentId)) {
                return false; // 生成なしが権威的に証明済み: 正当なリトライを妨げない
            }
        }
        for (CookingOperationJournal.OperationRecord op : byRefund) {
            if (isGenerationUnknownRecord(op)) {
                return true;
            }
        }
        for (String parentId : parentIds) {
            if (journal.readOperation(parentId).filter(CookingEconomy::isGenerationUnknownRecord)
                    .isPresent()) {
                return true;
            }
            String generateOpId = CookingOperationJournal.stageOpId(parentId, "GENERATE");
            if (journal.readOperation(generateOpId)
                    .filter(CookingEconomy::isGenerationUnknownRecord).isPresent()) {
                return true;
            }
            for (CookingOperationJournal.OperationRecord child : journal.findChildren(parentId)) {
                if (("GENERATE".equals(child.stage()) || "GENERATE".equals(child.kind()))
                        && isGenerationUnknownRecord(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String reasonCodeOf(TxResult res, String fallback) {
        if (res != null && res.errorCode() != null) {
            String name = res.errorCode().name();
            if (name.matches("[A-Z][A-Z0-9_]*")) {
                return name;
            }
        }
        return fallback;
    }

    /**
     * P1-6: reconciles every persisted unresolved AI charge (or only
     * {@code optionalPlayerUuid}'s) by re-querying the ledger under the <b>same charge key</b>.
     * <ul>
     *   <li>Definitively uncharged (e.g. NSF): delete the row, never refund (no coin minting).</li>
     *   <li>Charged: refund only when the same charge operation family proves generation
     *       authoritatively failed ({@code GENERATE} DENIED/{@code AI_FAILED}); on refund
     *       success delete the charge row, on refund failure migrate the obligation to
     *       {@code pending_refunds} and only then delete the charge row. Without that proof
     *       ({@code CONFIRM_FAILED}/{@code GENERATION_UNKNOWN}/{@code AI_PATH_FAILED}/missing)
     *       the charge confirmation is kept and the row retained UNKNOWN — never auto-refund.</li>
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
        // B-271 revised §8.3: while the operation lifecycle is blocked (legacy load
        // incomplete or ops journal degraded), journal-only obligations may be hidden, so
        // no ledger replay/refund, DB delete, or resolution marker may happen. Refuse
        // before the first side effect and resolve 0. Safe reads remain allowed.
        if (database.isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-economy reason=RECONCILE_BLOCKED "
                    + "lifecycle blocked; no charge replay, refund, delete, or resolution attempted");
            return CompletableFuture.completedFuture(new ReconcileOutcome(0, 0));
        }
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
            LOGGER.log(Level.SEVERE, "b271-economy reason=LIST_CHARGES_FAILED ex="
                    + ex.getClass().getSimpleName() + "; journal rows only");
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
                // B-271 revised: re-check per row (same op + generation) so a lifecycle that
                // became blocked mid-run stops before this row's replay/refund side effects.
                if (database.isOperationLifecycleBlocked()) {
                    LOGGER.log(Level.SEVERE, "b271-economy reason=RECONCILE_BLOCKED "
                            + "lifecycle blocked; row kept for retry");
                    return CompletableFuture.completedFuture(outcome);
                }
                UUID player;
                try {
                    player = UUID.fromString(row.playerUuid());
                } catch (RuntimeException ex) {
                    return CompletableFuture.completedFuture(outcome);
                }
                // B-271 §8.3: a charge operation retained as UNKNOWN because its refund
                // outcome is commit-unknown is held as-is (pending rows kept); neither a
                // charge replay nor a refund re-issue fires for it here.
                for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                        .findOperationsByChargeKey(row.chargeKey())) {
                    if (op.status() == CookingOperationJournal.OperationStatus.UNKNOWN
                            && "REFUND_UNKNOWN".equals(op.reasonCode())) {
                        LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_UNKNOWN_HELD "
                                + "pending rows kept for same-key reconciliation");
                        return CompletableFuture.completedFuture(outcome);
                    }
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
                                // B-271: persist the journal resolution first; only a durable
                                // marker deletes/counts the row, otherwise it stays retryable.
                                if (!database.durabilityJournal().markAiChargeResolved(row.chargeKey())) {
                                    LOGGER.log(Level.SEVERE, "b271-economy reason=CHARGE_RESOLUTION_PERSIST_FAILED "
                                            + "row kept for retry");
                                    return CompletableFuture.completedFuture(outcome);
                                }
                                if (!markDeniedOpsByChargeKey(database, row.chargeKey(), "UNCHARGED")) {
                                    LOGGER.log(Level.SEVERE, "b271-economy reason=OPERATION_DENIAL_PERSIST_FAILED "
                                            + "row kept for retry");
                                    return CompletableFuture.completedFuture(outcome);
                                }
                                deletePendingAiChargeQuietly(database, row.chargeKey());
                                return CompletableFuture.completedFuture(
                                        new ReconcileOutcome(outcome.resolved() + 1, outcome.directRefunds()));
                            }
                            if (!res.ok()) {
                                // COMMIT_UNKNOWN / MAINTENANCE_REQUIRED: still unresolved, keep
                                // the row and retain the operation as UNKNOWN (B-271 §8.3);
                                // only a later same-key authoritative result confirms it.
                                markUnknownOpsByChargeKey(database, row.chargeKey(),
                                        reasonCodeOf(res, "CHARGE_UNKNOWN"));
                                return CompletableFuture.completedFuture(outcome);
                            }
                            // B-271追加修正: 課金リプレイOKだけでは返金しない。同一chargeKeyの
                            // 操作ファミリに GENERATE DENIED/AI_FAILED（生成権威失敗＝提供なしが
                            // 証明済み）がある場合だけ返金へ進む。CONFIRM_FAILED /
                            // GENERATION_UNKNOWN / AI_PATH_FAILED / 未確定・欠落は課金確認のみ
                            // 保持し、charge rowとUNKNOWN操作を残して自動返金しない。
                            if (!hasAiFailedGenerationProof(database, row.chargeKey())) {
                                LOGGER.log(Level.SEVERE, "b271-economy reason=GENERATION_UNKNOWN_HELD "
                                        + "charge confirmed but generation not proven absent; "
                                        + "row kept UNKNOWN; no refund sent");
                                markGenerationUnknownOpsByChargeKey(database, row.chargeKey());
                                return CompletableFuture.completedFuture(outcome);
                            }
                            // The charge is confirmed committed and generation/delivery
                            // definitively never happened (AI_FAILED proof above): refund it
                            // once under the fixed refund key, but only after the separate
                            // compensation child is durable PROCESSING + REFUND_PENDING
                            // (§8.1/§8.3 revised). A charge success alone never jumps to a
                            // re-generation or an unjournaled refund; an unknown refund
                            // outcome is retained as pending/UNKNOWN, never re-issued here.
                            String refundChildId = prepareRefundCompensation(database,
                                    row.refundKey(), parentOpIdByChargeKey(database, row.chargeKey()),
                                    row.playerUuid(), row.coins(), System.currentTimeMillis());
                            if (refundChildId == null) {
                                LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_INTENT_FAILED "
                                        + "charge row kept; no refund sent");
                                markUnknownOpsByChargeKey(database, row.chargeKey(),
                                        "REFUND_INTENT_FAILED");
                                return CompletableFuture.completedFuture(outcome);
                            }
                            boolean refundAlreadyConfirmed =
                                    refundChildAlreadyConfirmed(database, refundChildId);
                            return (refundAlreadyConfirmed
                                    ? CompletableFuture.completedFuture(TxResult.ok(""))
                                    : refundWithKeyAsync(player, row.coins(), row.refundKey(), row.reason()))
                                    .handle((refundRes, refundErr) -> refundErr != null || refundRes == null
                                            ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : refundRes)
                                    .thenApply(resolvedRefund -> {
                                        boolean refunded = resolvedRefund.ok();
                                        String refundReason = refunded ? ""
                                                : resolvedRefund.isCommitUnknown()
                                                        ? "REFUND_UNKNOWN" : "REFUND_FAILED";
                                        if (refunded) {
                                            // B-271: both resolution markers must be durable
                                            // before the DB row is deleted or the outcome is
                                            // counted; on failure the row stays for an
                                            // idempotent same-key replay on the next pass.
                                            boolean chargeResolved = database.durabilityJournal()
                                                    .markAiChargeResolved(row.chargeKey());
                                            boolean refundResolved = database.durabilityJournal()
                                                    .markRefundResolved(row.refundKey());
                                            if (!chargeResolved || !refundResolved) {
                                                LOGGER.log(Level.SEVERE, "b271-economy reason=RESOLUTION_PERSIST_FAILED "
                                                        + "row kept for retry");
                                                return outcome;
                                            }
                                            // §8.1 revised: the CONFIRMED compensation child
                                            // records COMPENSATED on the parent charge op;
                                            // the original charge effect is not erased.
                                            if (!resolveRefundOperation(database, row.refundKey(), refundChildId)) {
                                                LOGGER.log(Level.SEVERE, "b271-economy reason=OPERATION_CONFIRM_PERSIST_FAILED "
                                                        + "row kept for retry");
                                                return outcome;
                                            }
                                            deletePendingAiChargeQuietly(database, row.chargeKey());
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
                                        boolean refundPersisted;
                                        try {
                                            database.insertPendingRefund(refundRow);
                                            refundPersisted = true;
                                        } catch (SQLException | RuntimeException ex) {
                                            LOGGER.log(Level.SEVERE, "b271-economy reason=MIGRATE_REFUND_FAILED ex="
                                                    + ex.getClass().getSimpleName() + "; journal fallback attempted");
                                            refundPersisted = database.durabilityJournal()
                                                    .appendPendingRefund(refundRow);
                                        }
                                        if (!refundPersisted) {
                                            // B-271: the migrated obligation is durable nowhere;
                                            // keep the charge row and do not resolve/count it.
                                            LOGGER.log(Level.SEVERE, "b271-economy reason=MIGRATED_REFUND_PERSIST_FAILED "
                                                    + "charge row kept for retry");
                                            return outcome;
                                        }
                                        if (!database.durabilityJournal()
                                                .markAiChargeResolved(row.chargeKey())) {
                                            LOGGER.log(Level.SEVERE, "b271-economy reason=CHARGE_RESOLUTION_PERSIST_FAILED "
                                                    + "row kept for retry");
                                            return outcome;
                                        }
                                        // B-271 §8.3: the migrated pending refund keeps the
                                        // operations retained as UNKNOWN (REFUND_FAILED is the
                                        // retryable definitive failure; REFUND_UNKNOWN is held).
                                        if (!markUnknownOpsByChargeKey(database, row.chargeKey(), refundReason)
                                                || !markUnknownOpsByRefundKey(database, row.refundKey(), refundReason)) {
                                            LOGGER.log(Level.SEVERE, "b271-economy reason=OPERATION_RETENTION_PERSIST_FAILED "
                                                    + "pending refund remains authoritative");
                                        }
                                        deletePendingAiChargeQuietly(database, row.chargeKey());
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
            LOGGER.log(Level.WARNING, "b271-economy reason=DELETE_CHARGE_ROW_FAILED ex="
                    + ex.getClass().getSimpleName() + "; journal resolution remains authoritative");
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
        // B-271 revised §8.3: refuse before any refund posting while the operation
        // lifecycle is blocked (journal-only refunds could be hidden among rejected lines).
        if (database.isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_RETRY_BLOCKED "
                    + "lifecycle blocked; no refund attempted");
            return CompletableFuture.completedFuture(0);
        }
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
            LOGGER.log(Level.SEVERE, "b271-economy reason=LIST_REFUNDS_FAILED ex="
                    + ex.getClass().getSimpleName() + "; journal rows only");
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
                // B-271 revised: per-row re-check before this row's refund posting.
                if (database.isOperationLifecycleBlocked()) {
                    LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_RETRY_BLOCKED "
                            + "lifecycle blocked; row kept for retry");
                    return CompletableFuture.completedFuture(done);
                }
                UUID player;
                try {
                    player = UUID.fromString(row.playerUuid());
                } catch (RuntimeException ex) {
                    return CompletableFuture.completedFuture(done);
                }
                // B-271 §8.3: only a definitive (explicit) refund failure is a same-key
                // retry target here. An operation retained as UNKNOWN/REFUND_UNKNOWN
                // (commit-unknown refund) is held with its pending row until an
                // authoritative same-key result exists; it is never blindly re-issued.
                // Legacy rows without an operation record keep the previous retry behavior.
                for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                        .findOperationsByRefundKey(row.idempotencyKey())) {
                    if (op.status() == CookingOperationJournal.OperationStatus.UNKNOWN
                            && "REFUND_UNKNOWN".equals(op.reasonCode())) {
                        LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_UNKNOWN_HELD "
                                + "row kept for same-key reconciliation");
                        return CompletableFuture.completedFuture(done);
                    }
                }
                // B-271追加修正: REFUND_UNKNOWNに加え、関連するcharge操作/GENERATEが
                // 生成不明・確認失敗系（AI_PATH_FAILED/GENERATION_UNKNOWN/CONFIRM_FAILED）の
                // UNKNOWNのままのpending_refundsも自動再送しない。既存の正当なREFUND_FAILED
                // リトライ（GENERATE DENIED/AI_FAILED証明済み、または関連操作なしのレガシー行）は維持。
                if (hasGenerationUnknownRelatedOp(database, row.idempotencyKey())) {
                    LOGGER.log(Level.SEVERE, "b271-economy reason=GENERATION_UNKNOWN_HELD "
                            + "related charge/generation UNKNOWN; row kept; no refund re-issued");
                    return CompletableFuture.completedFuture(done);
                }
                // B-271 revised §8.3: re-issue only after the compensation child's durable
                // PROCESSING + REFUND_PENDING (resuming the existing child when present;
                // creating the deterministic child for legacy rows). DEFINITIVE failure
                // (REFUND_FAILED) is the only UNKNOWN allowed to resume; REFUND_PENDING
                // (not-yet-sent) and REFUND_UNKNOWN (sent-unknown) stay distinct above.
                String retryParentOpId = "-";
                for (CookingOperationJournal.OperationRecord op : database.operationJournal()
                        .findOperationsByRefundKey(row.idempotencyKey())) {
                    if ("REFUND".equals(op.kind())) {
                        if (!"-".equals(op.parentOpId())) {
                            retryParentOpId = op.parentOpId();
                        }
                    } else if ("-".equals(retryParentOpId)) {
                        retryParentOpId = op.opId();
                    }
                }
                String retryChildId = prepareRefundCompensation(database, row.idempotencyKey(),
                        retryParentOpId, row.playerUuid(), row.coins(), System.currentTimeMillis());
                if (retryChildId == null) {
                    LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_INTENT_FAILED "
                            + "no refund sent; row kept for retry");
                    return CompletableFuture.completedFuture(done);
                }
                boolean retryAlreadyConfirmed = refundChildAlreadyConfirmed(database, retryChildId);
                return (retryAlreadyConfirmed
                        ? CompletableFuture.completedFuture(TxResult.ok(""))
                        : refundWithKeyAsync(player, row.coins(), row.idempotencyKey(), row.reason()))
                        .handle((res, err) -> err != null || res == null
                                ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : res)
                        .thenApply(resolvedRefund -> {
                            boolean ok = resolvedRefund.ok();
                            if (ok) {
                                // B-271 revised: the journal resolution must be durable before the
                                // DB row is deleted or the retry is counted; on failure the
                                // row stays and the next pass replays the same refund key.
                                if (!database.durabilityJournal()
                                        .markRefundResolved(row.idempotencyKey())) {
                                    LOGGER.log(Level.SEVERE, "b271-economy reason=REFUND_RESOLUTION_PERSIST_FAILED "
                                            + "row kept for retry");
                                    return done;
                                }
                                if (!resolveRefundOperation(database, row.idempotencyKey(), retryChildId)) {
                                    LOGGER.log(Level.SEVERE, "b271-economy reason=OPERATION_CONFIRM_PERSIST_FAILED "
                                            + "row kept for retry");
                                    return done;
                                }
                                try {
                                    database.deletePendingRefund(row.idempotencyKey());
                                } catch (SQLException | RuntimeException ex) {
                                    LOGGER.log(Level.WARNING, "b271-economy reason=DELETE_REFUND_ROW_FAILED ex="
                                            + ex.getClass().getSimpleName() + "; journal resolution remains authoritative");
                                }
                                return done + 1;
                            }
                            // Definitive failure stays retryable (REFUND_FAILED); a
                            // commit-unknown outcome is retained as REFUND_UNKNOWN and
                            // held by the guard above on later passes. No count either way.
                            markUnknownOpsByRefundKey(database, row.idempotencyKey(),
                                    resolvedRefund.isCommitUnknown()
                                            ? "REFUND_UNKNOWN" : "REFUND_FAILED");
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
