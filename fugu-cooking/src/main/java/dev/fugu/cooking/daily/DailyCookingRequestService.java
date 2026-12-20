package dev.fugu.cooking.daily;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DailyRequestClaimRow;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.items.CookingItems;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

/**
 * B-262 daily-request claim flow (main-thread validated), three-state row:
 * reserve a {@code PENDING} DB row, post the idempotent coin reward, re-validate and
 * consume exactly {@code requiredCount} PDC-matching ingredients, grant the random seed,
 * then mark the row {@code COMPLETED}. A non-deterministic coin failure
 * ({@code COMMIT_UNKNOWN} / maintenance) keeps the row {@code PENDING} so the next click
 * resumes it under the same reward seed and idempotency key; a definitive coin failure
 * deletes the reservation. A post-payment failure refunds (SINK clawback) and marks the
 * row {@code REFUNDED} (same-day re-claim is then rejected coin-side); an unknown-outcome
 * refund parks the row in {@code REFUND_PENDING} for re-query on the next claim. Completion
 * itself is one TX (COMPLETED mark + seed pending-delivery insert) after consumption, with
 * ingredient restore + clawback if that TX fails. No path double-credits or double-consumes.
 * B-271 (Dot監査 e0986325): while the operation lifecycle is blocked, this service is a
 * journal-dependent operation — claim entry, resumed-row re-query/reward posting and
 * immediate seed delivery all refuse with a fixed NOT_AVAILABLE and issue no ledger
 * posting, consumption, refund, DB row change or delivery (rows stay held untouched).
 * A post-payment refund that would be newly issued while blocked is likewise held:
 * no new clawback is posted and the row is parked in {@code REFUND_PENDING} so the
 * next claim re-queries the same fixed refund key after repair.
 */
public final class DailyCookingRequestService {
    private static final Logger LOGGER = Logger.getLogger(DailyCookingRequestService.class.getName());

    /** B-271/Dot監査 e0986325: fixed player-facing refusal while journal-dependent operations are held. */
    static final String LIFECYCLE_BLOCKED_MESSAGE =
            "料理の台帳が保護状態のため、デイリー依頼は現在停止しています";

    /** Fixed log line for every lifecycle-blocked refusal (no UUID / personal data / exception text). */
    static final String LIFECYCLE_BLOCKED_LOG = "b271-daily reason=DEPENDENT_OPERATION_BLOCKED "
            + "daily claim held; no ledger, consume, reward or delivery side effect";

    public enum ClaimStatus {
        SUCCESS,
        ALREADY_COMPLETED,
        INSUFFICIENT_ITEMS,
        COIN_FAILED,
        REFUNDED,
        REFUND_FAILED,
        BUSY,
        NOT_AVAILABLE,
        DB_FAILED
    }

    public record ClaimOutcome(
            ClaimStatus status, String message, DailyCookingRequest request, CropType rewardSeedCrop) {
        public ClaimOutcome {
            Objects.requireNonNull(status, "status");
            message = message == null ? "" : message;
        }

        public boolean success() {
            return status == ClaimStatus.SUCCESS;
        }
    }

    /** Inventory seam: production uses live player inventories; tests substitute a fake. */
    public interface InventoryPort {
        int countHeld(Player player, IngredientId ingredient);

        boolean consumeHeld(Player player, IngredientId ingredient, int amount);

        /** Returns previously consumed ingredients (direct grant, or durable pending queue when unavailable). */
        void restoreIngredient(Player player, IngredientId ingredient, int amount);

        /** Grants the reward seed directly, or queues it durably when the player cannot receive it now. */
        void deliverSeed(Player player, CropType crop);
    }

    /** Default Bukkit inventory port (PDC {@code ingredient_id} stacks in storage + offhand). */
    public static final class BukkitInventoryPort implements InventoryPort {
        private final CookingDatabase database;
        private final Logger logger;

        public BukkitInventoryPort(CookingDatabase database, Logger logger) {
            this.database = Objects.requireNonNull(database, "database");
            this.logger = logger == null ? LOGGER : logger;
        }

        @Override
        public int countHeld(Player player, IngredientId ingredient) {
            return DailyCookingRequestService.countHeld(player, ingredient);
        }

        @Override
        public boolean consumeHeld(Player player, IngredientId ingredient, int amount) {
            return DailyCookingRequestService.consumeHeld(player, ingredient, amount);
        }

        @Override
        public void restoreIngredient(Player player, IngredientId ingredient, int amount) {
            if (ingredient == null || amount <= 0) {
                return;
            }
            ItemStack stack = CookingItems.createIngredient(ingredient, amount);
            if (player != null && player.isOnline() && !player.isDead()) {
                try {
                    giveOrDrop(player, stack);
                    return;
                } catch (Throwable ex) {
                    logger.log(Level.WARNING,
                            "Direct restore of daily-request ingredients failed; queueing pending delivery", ex);
                }
            }
            queueItemB64(player, stack);
        }

        @Override
        public void deliverSeed(Player player, CropType crop) {
            if (crop == null) {
                return;
            }
            // B-271/Dot監査 e0986325: never hand seeds directly while dependent
            // operations are held; queue durably for the gated delivery engine.
            if (database.isOperationLifecycleBlocked()) {
                logger.log(Level.WARNING, LIFECYCLE_BLOCKED_LOG);
                queueItemB64(player, CookingItems.createSeed(crop, 1));
                return;
            }
            if (player != null && player.isOnline() && !player.isDead()) {
                giveOrDrop(player, CookingItems.createSeed(crop, 1));
                return;
            }
            queueItemB64(player, CookingItems.createSeed(crop, 1));
        }

        private void queueItemB64(Player player, ItemStack stack) {
            if (player == null || stack == null || database.isClosed()) {
                logger.warning("Skipping pending daily-request item delivery (player unavailable or db closed)");
                return;
            }
            try {
                database.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        UUID.randomUUID().toString(),
                        player.getUniqueId().toString(),
                        "item_b64",
                        "item_b64:" + Base64.getEncoder().encodeToString(stack.serializeAsBytes()),
                        Math.max(1, stack.getAmount()),
                        0L,
                        System.currentTimeMillis()));
            } catch (SQLException | RuntimeException ex) {
                logger.log(Level.WARNING, "Failed to queue pending daily-request item delivery", ex);
            }
        }
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingEconomy economy;
    private final Consumer<Runnable> mainThreadDispatcher;
    private final InventoryPort inventoryPort;
    private final Supplier<String> dayKeySupplier;
    private final Supplier<CropType> seedPicker;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private volatile Consumer<Player> afterChange = player -> {};
    private volatile Consumer<Player> immediateDeliverer;

    public DailyCookingRequestService(
            Plugin plugin, CookingConfig config, CookingDatabase database, CookingEconomy economy) {
        this(plugin, config, database, economy, null, null, null, null);
    }

    DailyCookingRequestService(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingEconomy economy,
            Consumer<Runnable> mainThreadDispatcher,
            InventoryPort inventoryPort,
            Supplier<String> dayKeySupplier,
            Supplier<CropType> seedPicker) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.mainThreadDispatcher = mainThreadDispatcher;
        this.inventoryPort = inventoryPort != null
                ? inventoryPort : new BukkitInventoryPort(database, plugin.getLogger());
        this.dayKeySupplier = dayKeySupplier != null ? dayKeySupplier : DailySpecial::currentDayKey;
        this.seedPicker = seedPicker != null
                ? seedPicker : () -> DailyCookingRequest.randomSeedCrop(ThreadLocalRandom.current());
    }

    /** GUI/Companion refresh hook invoked on the main thread after a claim finishes. */
    public void setAfterChange(Consumer<Player> afterChange) {
        this.afterChange = afterChange == null ? player -> {} : afterChange;
    }

    /**
     * Immediate pending-delivery hook (production: plugin {@code deliverPendingForPlayer}).
     * Invoked on the main thread after the completion TX commits; when absent/offline the
     * seed row simply stays queued for the existing join/respawn delivery.
     */
    public void setImmediateDeliverer(Consumer<Player> immediateDeliverer) {
        this.immediateDeliverer = immediateDeliverer;
    }

    public DailyCookingRequest todayRequest() {
        return DailyCookingRequest.forDayKey(dayKeySupplier.get(), config);
    }

    /** Whether {@code playerUuid} already completed the request for {@code dayKey} (fail-safe false). */
    public boolean isCompleted(UUID playerUuid, String dayKey) {
        if (playerUuid == null || dayKey == null) {
            return false;
        }
        try {
            return database.findDailyRequestClaim(dayKey, playerUuid)
                    .map(DailyRequestClaimRow::completed)
                    .orElse(false);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load daily-request claim state", ex);
            return false;
        }
    }

    /** Seed purchases are open only when the gate is off, or the (fail-closed) verdict is TRUE. */
    public static boolean canPurchaseSeed(CookingConfig config, Boolean foodUnlocked) {
        if (config == null) {
            return false;
        }
        if (!config.requireFoodTraderUnlock()) {
            return true;
        }
        return Boolean.TRUE.equals(foodUnlocked);
    }

    /** Snapshot status text: completed / ready to hand in / still N short. */
    public static String statusText(int heldCount, int requiredCount, boolean completed) {
        if (completed) {
            return "本日完了";
        }
        int required = Math.max(1, requiredCount);
        if (heldCount >= required) {
            return "納品できます";
        }
        return "あと" + (required - Math.max(0, heldCount)) + "個";
    }

    /** Counts PDC-matching ingredient stacks in storage slots (0..35) plus the offhand. */
    public static int countHeld(Player player, IngredientId ingredient) {
        if (player == null || ingredient == null) {
            return 0;
        }
        PlayerInventory inv = player.getInventory();
        int total = 0;
        for (int slot = 0; slot < 36; slot++) {
            total += matchingAmount(inv.getItem(slot), ingredient);
        }
        total += matchingAmount(inv.getItemInOffHand(), ingredient);
        return total;
    }

    /**
     * Pure consumption planner (unit-testable without Bukkit stacks): per-stack take counts
     * for {@code amount} units drawn left-to-right. When the total held is insufficient the
     * plan is all zeros (nothing is consumed); {@code amount <= 0} also yields all zeros.
     */
    public static int[] planTakes(int[] amounts, int amount) {
        if (amounts == null) {
            return new int[0];
        }
        int[] takes = new int[amounts.length];
        if (amount <= 0) {
            return takes;
        }
        long total = 0L;
        for (int available : amounts) {
            total += Math.max(0, available);
        }
        if (total < amount) {
            return takes;
        }
        int remaining = amount;
        for (int i = 0; i < amounts.length && remaining > 0; i++) {
            int take = Math.min(Math.max(0, amounts[i]), remaining);
            takes[i] = take;
            remaining -= take;
        }
        return takes;
    }

    /** Consumes exactly {@code amount} units of PDC-matching stacks; {@code false} (no mutation) if short. */
    public static boolean consumeHeld(Player player, IngredientId ingredient, int amount) {
        if (player == null || ingredient == null) {
            return false;
        }
        if (amount <= 0) {
            return true;
        }
        PlayerInventory inv = player.getInventory();
        int[] amounts = new int[37]; // slots 0..35 plus offhand at index 36
        for (int slot = 0; slot < 36; slot++) {
            amounts[slot] = matchingAmount(inv.getItem(slot), ingredient);
        }
        amounts[36] = matchingAmount(inv.getItemInOffHand(), ingredient);
        int[] takes = planTakes(amounts, amount);
        int planned = 0;
        for (int take : takes) {
            planned += take;
        }
        if (planned < amount) {
            return false;
        }
        for (int slot = 0; slot < 36; slot++) {
            if (takes[slot] <= 0) {
                continue;
            }
            ItemStack stack = inv.getItem(slot);
            int left = stack.getAmount() - takes[slot];
            if (left <= 0) {
                inv.setItem(slot, null);
            } else {
                stack.setAmount(left);
                inv.setItem(slot, stack);
            }
        }
        if (takes[36] > 0) {
            ItemStack offhand = inv.getItemInOffHand();
            int left = offhand.getAmount() - takes[36];
            if (left <= 0) {
                inv.setItemInOffHand(null);
            } else {
                offhand.setAmount(left);
                inv.setItemInOffHand(offhand);
            }
        }
        return true;
    }

    private static int matchingAmount(ItemStack stack, IngredientId ingredient) {
        return matches(stack, ingredient) ? Math.max(0, stack.getAmount()) : 0;
    }

    private static boolean matches(ItemStack stack, IngredientId ingredient) {
        return stack != null && !stack.getType().isAir()
                && CookingItems.readIngredientId(stack).filter(id -> id == ingredient).isPresent();
    }

    private static void giveOrDrop(Player player, ItemStack item) {
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
        for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
        }
    }

    /**
     * Starts a claim for {@code player}. Must be called on the main thread (GUI click /
     * Companion action); {@code callback} is always invoked on the main thread exactly once.
     */
    public void claim(Player player, Consumer<ClaimOutcome> callback) {
        Consumer<ClaimOutcome> safeCallback = callback == null ? outcome -> {} : callback;
        if (player == null) {
            safeCallback.accept(new ClaimOutcome(
                    ClaimStatus.NOT_AVAILABLE, "プレイヤーが利用できません", todayRequest(), null));
            return;
        }
        UUID uuid;
        try {
            uuid = player.getUniqueId();
        } catch (RuntimeException ex) {
            safeCallback.accept(new ClaimOutcome(
                    ClaimStatus.NOT_AVAILABLE, "プレイヤーが利用できません", todayRequest(), null));
            return;
        }
        if (uuid == null) {
            safeCallback.accept(new ClaimOutcome(
                    ClaimStatus.NOT_AVAILABLE, "プレイヤーが利用できません", todayRequest(), null));
            return;
        }
        DailyCookingRequest request = todayRequest();
        // B-271/Dot監査 e0986325 dependent-operation gate (claim entry): while the
        // lifecycle is blocked, refuse before the inFlight reservation and before any
        // DB read/write, ledger posting, consumption, refund, reward or delivery.
        // No in-flight residue: inFlight.add below is never reached.
        if (isLifecycleBlocked()) {
            logLifecycleBlockedHeld();
            safeCallback.accept(new ClaimOutcome(
                    ClaimStatus.NOT_AVAILABLE, LIFECYCLE_BLOCKED_MESSAGE, request, null));
            return;
        }
        if (!isAvailable(player)) {
            safeCallback.accept(new ClaimOutcome(
                    ClaimStatus.NOT_AVAILABLE, "現在は依頼を納品できません", request, null));
            return;
        }
        if (!inFlight.add(uuid)) {
            safeCallback.accept(new ClaimOutcome(
                    ClaimStatus.BUSY, "依頼の処理中です。完了までお待ちください。", request, null));
            return;
        }
        ClaimContext ctx = new ClaimContext(player, uuid, request, safeCallback);
        try {
            startClaim(ctx);
        } catch (Throwable ex) {
            emergency(ctx, ex);
        }
    }

    private void startClaim(ClaimContext ctx) {
        String dayKey = ctx.request.dayKey();
        DailyRequestClaimRow existing;
        try {
            existing = database.findDailyRequestClaim(dayKey, ctx.uuid).orElse(null);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load daily-request claim", ex);
            finish(ctx, outcome(ctx, ClaimStatus.DB_FAILED,
                    "依頼情報の確認に失敗しました。時間をおいて再度お試しください。", null));
            return;
        }
        if (existing != null && existing.completed()) {
            finish(ctx, outcome(ctx, ClaimStatus.ALREADY_COMPLETED,
                    "本日のマロン依頼はすでに完了しています", cropFromId(existing.rewardSeedId())));
            return;
        }
        if (existing != null && existing.refunded()) {
            // The reward key for today is burned (credited then clawed back): never re-post
            // or consume again today; the REFUNDED row stays as the durable record.
            finish(ctx, outcome(ctx, ClaimStatus.COIN_FAILED,
                    "本日の報酬は前回返金済みのため再実行できません。食材は消費されていません",
                    cropFromId(existing.rewardSeedId())));
            return;
        }
        if (existing != null) {
            // Resumed row is authoritative for ingredient/count/reward/seed (config changes
            // during the day must not move the in-flight claim).
            if (!applyRowState(ctx, existing)) {
                return;
            }
            // B-271/Dot監査 e0986325: a blocked generation must not re-query a refund
            // or re-post the reward for a resumed row; the row stays untouched.
            if (finishIfLifecycleBlocked(ctx)) {
                return;
            }
            if (existing.refundPending()) {
                requeryRefund(ctx);
            } else {
                postReward(ctx);
            }
            return;
        }
        {
            CropType rewardSeed;
            int held = inventoryPort.countHeld(ctx.player, ctx.request.ingredient());
            if (held < ctx.request.requiredCount()) {
                finish(ctx, outcome(ctx, ClaimStatus.INSUFFICIENT_ITEMS,
                        "「" + ctx.request.ingredientName() + "」が不足しています（現在 " + held
                                + " 個 / 必要 " + ctx.request.requiredCount() + " 個）。入手先はガイドで確認できます",
                        null));
                return;
            }
            rewardSeed = pickSeed();
            ctx.rewardSeed = rewardSeed;
            // B-271/Dot監査 e0986325: if the lifecycle turned blocked mid-claim, do
            // not create the reservation row (and never reach the reward posting).
            if (finishIfLifecycleBlocked(ctx)) {
                return;
            }
            DailyRequestClaimRow row = new DailyRequestClaimRow(
                    dayKey, ctx.uuid.toString(), ctx.request.ingredientId(),
                    ctx.request.requiredCount(), ctx.request.rewardCoins(), rewardSeed.id(),
                    DailyRequestClaimRow.STATUS_PENDING, System.currentTimeMillis(), 0L);
            boolean inserted;
            try {
                inserted = database.insertDailyRequestClaim(row);
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to reserve daily-request claim", ex);
                finish(ctx, outcome(ctx, ClaimStatus.DB_FAILED,
                        "依頼の予約に失敗しました。時間をおいて再度お試しください。", null));
                return;
            }
            if (!inserted) {
                DailyRequestClaimRow raced = findClaimQuietly(ctx);
                if (raced != null && raced.completed()) {
                    finish(ctx, outcome(ctx, ClaimStatus.ALREADY_COMPLETED,
                            "本日のマロン依頼はすでに完了しています", cropFromId(raced.rewardSeedId())));
                    return;
                }
                if (raced != null && raced.refunded()) {
                    finish(ctx, outcome(ctx, ClaimStatus.COIN_FAILED,
                            "本日の報酬は前回返金済みのため再実行できません。食材は消費されていません",
                            cropFromId(raced.rewardSeedId())));
                    return;
                }
                if (raced != null) {
                    if (!applyRowState(ctx, raced)) {
                        return;
                    }
                    // B-271/Dot監査 e0986325: same dependent-operation gate on the
                    // raced-row resume path; the raced row stays untouched.
                    if (finishIfLifecycleBlocked(ctx)) {
                        return;
                    }
                    if (raced.refundPending()) {
                        requeryRefund(ctx);
                        return;
                    }
                }
            }
        }
        postReward(ctx);
    }

    /**
     * Rebuilds the claim target from a persisted row (authoritative values). Invalid stored
     * ingredient/seed ids stop the claim safely as DB_FAILED (no charge, no consume).
     *
     * @return true when {@code ctx} now carries the row-derived request/seed
     */
    private boolean applyRowState(ClaimContext ctx, DailyRequestClaimRow row) {
        IngredientId ingredient = IngredientId.byId(row.ingredientId()).orElse(null);
        CropType seed = cropFromId(row.rewardSeedId());
        if (ingredient == null || seed == null) {
            plugin.getLogger().warning("Corrupt daily-request claim row for " + ctx.uuid
                    + " (ingredient=" + row.ingredientId() + ", seed=" + row.rewardSeedId() + ")");
            finish(ctx, outcome(ctx, ClaimStatus.DB_FAILED,
                    "依頼情報が不正です。時間をおいて再度お試しください", null));
            return false;
        }
        ctx.request = new DailyCookingRequest(
                row.dayKey(), ingredient, row.requiredCount(), row.rewardCoins());
        ctx.rewardSeed = seed;
        return true;
    }

    /**
     * REFUND_PENDING re-query: replays the deterministic refund key to learn whether the
     * clawback actually charged, then resolves to REFUNDED / stays REFUND_PENDING / reverts
     * to PENDING and resumes the normal completion flow.
     */
    private void requeryRefund(ClaimContext ctx) {
        // B-271/Dot監査 e0986325: never issue a new refund (re-query) while blocked;
        // the REFUND_PENDING row stays held exactly as-is for a repaired restart.
        if (finishIfLifecycleBlocked(ctx)) {
            return;
        }
        java.util.concurrent.CompletableFuture<CookingEconomy.TxResult> future;
        try {
            future = economy.refundDailyRequestAsync(
                    ctx.uuid, ctx.request.dayKey(), ctx.request.rewardCoins());
        } catch (RuntimeException | LinkageError ex) {
            future = java.util.concurrent.CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN));
        }
        if (future == null) {
            future = java.util.concurrent.CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN));
        }
        future.whenComplete((res, err) -> dispatchMain(ctx,
                () -> applyRefundRequery(ctx, res, err, false),
                () -> applyRefundRequery(ctx, res, err, true)));
    }

    private void applyRefundRequery(
            ClaimContext ctx, CookingEconomy.TxResult res, Throwable err, boolean quiet) {
        RefundVerdict verdict = classifyRefund(res, err);
        switch (verdict) {
            case OK -> {
                markClaimRefundedQuietly(ctx);
                ClaimOutcome refunded = outcome(ctx, ClaimStatus.REFUNDED,
                        "前回の報酬は返金済みです。食材は消費されていません", ctx.rewardSeed);
                if (quiet) {
                    finishQuietly(ctx, refunded);
                } else {
                    finish(ctx, refunded);
                }
            }
            case NON_DETERMINISTIC ->
                finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.REFUND_FAILED,
                        "返金状態の確認に失敗しました。時間をおいて再度お試しください。食材は消費されていません",
                        ctx.rewardSeed));
            case DEFINITIVE -> {
                // Clawback never charged: revert to PENDING and resume the normal flow.
                // B-271/Dot監査 e0986325: if the lifecycle turned blocked while the
                // already-sent re-query was in flight, neither revert the row nor
                // re-post the reward — the REFUND_PENDING row stays held untouched.
                // (Verdicts for already-sent operations above keep their existing
                // retained/non-deterministic handling.)
                if (finishIfLifecycleBlocked(ctx)) {
                    return;
                }
                markClaimPendingQuietly(ctx);
                postReward(ctx);
            }
        }
    }

    private void finishOutcome(ClaimContext ctx, boolean quiet, ClaimOutcome outcome) {
        if (quiet) {
            finishQuietly(ctx, outcome);
        } else {
            finish(ctx, outcome);
        }
    }

    private void postReward(ClaimContext ctx) {
        // B-271/Dot監査 e0986325: never issue a new reward posting while blocked,
        // including when the block turned during an async re-query boundary above.
        if (finishIfLifecycleBlocked(ctx)) {
            return;
        }
        java.util.concurrent.CompletableFuture<CookingEconomy.TxResult> future;
        try {
            future = economy.rewardDailyRequestAsync(
                    ctx.uuid, ctx.request.dayKey(), ctx.request.rewardCoins());
        } catch (RuntimeException | LinkageError ex) {
            future = java.util.concurrent.CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN));
        }
        if (future == null) {
            future = java.util.concurrent.CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN));
        }
        future.whenComplete((res, err) -> dispatchMain(ctx,
                () -> onRewardPosted(ctx, res, err),
                () -> onDisabledAfterRewardPosted(ctx, res, err)));
    }

    private void onRewardPosted(ClaimContext ctx, CookingEconomy.TxResult res, Throwable err) {
        boolean ok = err == null && res != null && res.ok();
        if (!ok) {
            String code = res != null ? res.errorCode().name() : "ERROR";
            boolean nonDeterministic = err != null || res == null
                    || res.isCommitUnknown()
                    || res.errorCode() == dev.fugu.contracts.error.FuguErrorCode.MAINTENANCE_REQUIRED;
            if (nonDeterministic) {
                // The posting may already have committed under today's idempotency key.
                // Keep the PENDING row: the next click resumes it, re-posts under the same
                // key (replay-safe, exactly one credit) and then consumes/grants normally.
                finish(ctx, outcome(ctx, ClaimStatus.COIN_FAILED,
                        "コイン報酬の受け取りに失敗しました (" + code
                                + ")。時間をおいて再度お試しください。食材は消費されていません",
                        ctx.rewardSeed));
            } else {
                // Definitively uncharged (e.g. validation failure): release the reservation
                // so the request can be retried cleanly; ingredients are never consumed.
                deleteClaimQuietly(ctx);
                finish(ctx, outcome(ctx, ClaimStatus.COIN_FAILED,
                        "コイン報酬の受け取りに失敗しました (" + code + ")。食材は消費されていません",
                        ctx.rewardSeed));
            }
            return;
        }
        ctx.rewardOk = true;
        if (!isAvailable(ctx.player)) {
            refundThenFinish(ctx, "プレイヤーがオフラインのため、コイン報酬を返金しました。食材は消費されていません");
            return;
        }
        int held = inventoryPort.countHeld(ctx.player, ctx.request.ingredient());
        if (held < ctx.request.requiredCount()) {
            refundThenFinish(ctx, "納品前に食材が不足したため、コイン報酬を返金しました。食材は消費されていません");
            return;
        }
        boolean consumed;
        try {
            consumed = inventoryPort.consumeHeld(
                    ctx.player, ctx.request.ingredient(), ctx.request.requiredCount());
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Daily-request ingredient consume failed for " + ctx.uuid + "; treating as refund path", ex);
            consumed = false;
        }
        if (!consumed) {
            refundThenFinish(ctx, "食材の納品に失敗したため、コイン報酬を返金しました");
            return;
        }
        ctx.consumed = true;
        // Atomic completion: COMPLETED mark + reward-seed pending delivery in one TX.
        boolean committed;
        try {
            committed = database.completeDailyRequestWithSeedDelivery(
                    ctx.request.dayKey(), ctx.uuid, System.currentTimeMillis(),
                    seedDeliveryId(ctx), ctx.rewardSeed.id());
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.SEVERE,
                    "Daily-request completion TX failed for " + ctx.uuid
                            + "; restoring ingredients and clawing back the reward", ex);
            committed = false;
        }
        if (!committed) {
            tryRestore(ctx);
            refundThenFinish(ctx, "依頼の確定に失敗したため食材を返却し、報酬を返金しました");
            return;
        }
        ctx.txCompleted = true;
        tryDeliverSeedNow(ctx);
        String seedName = ctx.rewardSeed == null ? "種" : ctx.rewardSeed.seedDisplayName();
        finish(ctx, outcome(ctx, ClaimStatus.SUCCESS,
                "マロン依頼完了！「" + ctx.request.ingredientName() + "」×" + ctx.request.requiredCount()
                        + " を納品し、" + ctx.request.rewardCoins() + "C と「" + seedName + "」×1 を受け取りました",
                ctx.rewardSeed));
    }

    private static String seedDeliveryId(ClaimContext ctx) {
        return "daily-request-" + ctx.request.dayKey() + "-" + ctx.uuid;
    }

    private void tryRestore(ClaimContext ctx) {
        try {
            inventoryPort.restoreIngredient(
                    ctx.player, ctx.request.ingredient(), ctx.request.requiredCount());
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.SEVERE,
                    "Failed to restore daily-request ingredients for " + ctx.uuid
                            + " (reward clawback still proceeds)", ex);
        }
    }

    private void tryDeliverSeedNow(ClaimContext ctx) {
        // B-271/Dot監査 e0986325: while dependent operations are held, never hand
        // the seed over through the immediate deliverer; the COMPLETED seed row
        // stays queued for the (also gated) pending-delivery engine.
        if (isLifecycleBlocked()) {
            logLifecycleBlockedHeld();
            return;
        }
        Consumer<Player> deliverer = immediateDeliverer;
        if (deliverer == null || !isAvailable(ctx.player)) {
            // Row stays queued; existing join/respawn delivery hands the seed over later.
            return;
        }
        try {
            deliverer.accept(ctx.player);
        } catch (Throwable ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Immediate seed delivery failed for " + ctx.uuid
                            + "; pending row remains for join-time delivery", ex);
        }
    }

    private void onDisabledAfterRewardPosted(
            ClaimContext ctx, CookingEconomy.TxResult res, Throwable err) {
        // Plugin is stopping: inventory must not be touched off the main thread. Only claw
        // back when the reward posting actually succeeded; for unknown outcomes keep the
        // PENDING row so the next claim reconciles under the same idempotency key.
        boolean rewardOk = err == null && res != null && res.ok();
        boolean nonDeterministic = err != null || res == null
                || (res != null && res.isCommitUnknown())
                || (res != null && res.errorCode()
                        == dev.fugu.contracts.error.FuguErrorCode.MAINTENANCE_REQUIRED);
        if (!rewardOk && !nonDeterministic) {
            // Definitively uncharged: release the reservation, nothing to claw back.
            deleteClaimQuietly(ctx);
            finishQuietly(ctx, outcome(ctx, ClaimStatus.COIN_FAILED,
                    "コイン報酬の受け取りに失敗しました。食材は消費されていません", ctx.rewardSeed));
            return;
        }
        if (!rewardOk) {
            finishQuietly(ctx, outcome(ctx, ClaimStatus.COIN_FAILED,
                    "コイン報酬の受け取りに失敗しました。時間をおいて再度お試しください。食材は消費されていません",
                    ctx.rewardSeed));
            return;
        }
        ctx.rewardOk = true;
        refundAfterDisable(ctx, "プラグイン停止中のためコイン報酬を返金しました。食材は消費されていません");
    }

    private enum RefundVerdict {
        OK,
        NON_DETERMINISTIC,
        DEFINITIVE
    }

    private static RefundVerdict classifyRefund(CookingEconomy.TxResult res, Throwable err) {
        if (err == null && res != null && res.ok()) {
            return RefundVerdict.OK;
        }
        if (err != null || res == null || res.isCommitUnknown()
                || res.errorCode() == dev.fugu.contracts.error.FuguErrorCode.MAINTENANCE_REQUIRED) {
            return RefundVerdict.NON_DETERMINISTIC;
        }
        return RefundVerdict.DEFINITIVE;
    }

    private void refundThenFinish(ClaimContext ctx, String refundedMessage) {
        // B-271/Dot監査 e0986325 P3: never issue a new clawback while blocked, even
        // after the reward already posted. Park the row in REFUND_PENDING (the fixed
        // refund key is re-queried on the next claim after repair) and finish with
        // the fixed lifecycle-blocked wording; doFinish keeps the callback once-only.
        if (isLifecycleBlocked()) {
            logLifecycleBlockedHeld();
            markClaimRefundPendingQuietly(ctx);
            finish(ctx, outcome(ctx, ClaimStatus.REFUND_FAILED, LIFECYCLE_BLOCKED_MESSAGE, ctx.rewardSeed));
            return;
        }
        java.util.concurrent.CompletableFuture<CookingEconomy.TxResult> future;
        try {
            future = economy.refundDailyRequestAsync(
                    ctx.uuid, ctx.request.dayKey(), ctx.request.rewardCoins());
        } catch (RuntimeException | LinkageError ex) {
            future = java.util.concurrent.CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN));
        }
        if (future == null) {
            future = java.util.concurrent.CompletableFuture.completedFuture(
                    CookingEconomy.TxResult.error(dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN));
        }
        future.whenComplete((res, err) -> dispatchMain(ctx,
                () -> applyRefundResult(ctx, res, err, refundedMessage, false),
                () -> refundAfterDisable(ctx, refundedMessage)));
    }

    private void applyRefundResult(
            ClaimContext ctx, CookingEconomy.TxResult res, Throwable err,
            String refundedMessage, boolean quiet) {
        switch (classifyRefund(res, err)) {
            case OK -> {
                markClaimRefundedQuietly(ctx);
                finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.REFUNDED, refundedMessage, ctx.rewardSeed));
            }
            case NON_DETERMINISTIC -> {
                markClaimRefundPendingQuietly(ctx);
                plugin.getLogger().warning("Daily-request refund outcome unknown for " + ctx.uuid
                        + "; row marked REFUND_PENDING for re-query on the next claim");
                finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.REFUND_FAILED,
                        "返金状態の確認に失敗しました。時間をおいて再度お試しください。食材は消費されていません",
                        ctx.rewardSeed));
            }
            case DEFINITIVE -> {
                plugin.getLogger().warning("Daily-request refund definitively uncharged for " + ctx.uuid
                        + "; row stays PENDING for retry");
                finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.REFUND_FAILED,
                        "返金処理に失敗しました。時間をおいて再度お試しください。食材は消費されていません",
                        ctx.rewardSeed));
            }
        }
    }

    private void refundAfterDisable(ClaimContext ctx, String refundedMessage) {
        // B-271/Dot監査 e0986325 P3: same new-clawback gate on the plugin-disabled
        // path. While blocked, post no refund, park the row in REFUND_PENDING for
        // re-query after repair, and finish quietly with fixed wording/log only.
        if (isLifecycleBlocked()) {
            logLifecycleBlockedHeld();
            markClaimRefundPendingQuietly(ctx);
            finishQuietly(ctx, outcome(ctx, ClaimStatus.REFUND_FAILED,
                    LIFECYCLE_BLOCKED_MESSAGE, ctx.rewardSeed));
            return;
        }
        try {
            economy.refundDailyRequestAsync(ctx.uuid, ctx.request.dayKey(), ctx.request.rewardCoins())
                    .whenComplete((res, err) -> {
                        try {
                            applyRefundResult(ctx, res, err, refundedMessage, true);
                        } catch (Throwable ex) {
                            finishQuietly(ctx, outcome(ctx, ClaimStatus.REFUND_FAILED,
                                    "返金処理に失敗しました。時間をおいて再度お試しください。", ctx.rewardSeed));
                        }
                    });
        } catch (RuntimeException | LinkageError ex) {
            finishQuietly(ctx, outcome(ctx, ClaimStatus.REFUND_FAILED,
                    "返金処理に失敗しました。時間をおいて再度お試しください。", ctx.rewardSeed));
        }
    }

    private void finish(ClaimContext ctx, ClaimOutcome outcome) {
        doFinish(ctx, outcome, false);
    }

    private void finishQuietly(ClaimContext ctx, ClaimOutcome outcome) {
        // Plugin-disabled path: drop the GUI/Companion refresh side effects of finish().
        doFinish(ctx, outcome, true);
    }

    private void doFinish(ClaimContext ctx, ClaimOutcome outcome, boolean quiet) {
        if (!ctx.finished.compareAndSet(false, true)) {
            return; // callback fires exactly once per claim
        }
        try {
            try {
                ctx.callback.accept(outcome);
            } catch (Throwable ex) {
                safeWarn("Daily-request claim callback failed", ex);
            }
            if (!quiet && (outcome.status() == ClaimStatus.SUCCESS
                    || outcome.status() == ClaimStatus.ALREADY_COMPLETED
                    || outcome.status() == ClaimStatus.REFUNDED)) {
                try {
                    afterChange.accept(ctx.player);
                } catch (Throwable ex) {
                    safeWarn("Daily-request afterChange hook failed", ex);
                }
            }
        } finally {
            inFlight.remove(ctx.uuid);
        }
    }

    /**
     * Last-resort recovery for any unexpected failure in the async claim pipeline: restore
     * consumed ingredients and/or claw back the reward as far as the observed state allows,
     * then finish exactly once. Never leaves the player permanently BUSY.
     */
    private void emergency(ClaimContext ctx, Throwable ex) {
        if (ctx.finished.get()) {
            return;
        }
        safeWarn("Daily-request claim failed unexpectedly for " + ctx.uuid, ex);
        boolean quiet = !isPluginEnabledSafe();
        int attempt = ctx.emergencyAttempts++;
        try {
            if (attempt > 0) {
                finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.REFUND_FAILED,
                        "依頼処理でエラーが発生しました。時間をおいて再度お試しください", ctx.rewardSeed));
                return;
            }
            if (ctx.txCompleted) {
                tryDeliverSeedNow(ctx);
                finishOutcome(ctx, quiet, successOutcome(ctx));
                return;
            }
            if (ctx.consumed) {
                tryRestore(ctx);
                refundThenFinish(ctx, "依頼処理でエラーが発生したため食材を返却し報酬を返金しました");
                return;
            }
            if (ctx.rewardOk) {
                refundThenFinish(ctx, "依頼処理でエラーが発生したため報酬を返金しました。食材は消費されていません");
                return;
            }
            finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.DB_FAILED,
                    "依頼の処理に失敗しました。時間をおいて再度お試しください。食材は消費されていません",
                    ctx.rewardSeed));
        } catch (Throwable ex2) {
            try {
                finishOutcome(ctx, quiet, outcome(ctx, ClaimStatus.REFUND_FAILED,
                        "依頼処理でエラーが発生しました。時間をおいて再度お試しください", ctx.rewardSeed));
            } catch (Throwable ignored) {
                inFlight.remove(ctx.uuid);
            }
        }
    }

    private ClaimOutcome successOutcome(ClaimContext ctx) {
        String seedName = ctx.rewardSeed == null ? "種" : ctx.rewardSeed.seedDisplayName();
        return outcome(ctx, ClaimStatus.SUCCESS,
                "マロン依頼完了！「" + ctx.request.ingredientName() + "」×" + ctx.request.requiredCount()
                        + " を納品し、" + ctx.request.rewardCoins() + "C と「" + seedName + "」×1 を受け取りました",
                ctx.rewardSeed);
    }

    private void dispatchMain(ClaimContext ctx, Runnable task, Runnable disabledFallback) {
        Runnable guarded = () -> runGuarded(ctx, task);
        if (mainThreadDispatcher != null) {
            try {
                mainThreadDispatcher.accept(guarded);
            } catch (Throwable ex) {
                emergency(ctx, ex);
            }
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            runGuarded(ctx, task);
            return;
        }
        if (isPluginEnabledSafe()) {
            try {
                plugin.getServer().getScheduler().runTask(plugin, guarded);
                return;
            } catch (Throwable ignored) {
                // fall through to the disabled fallback (shutdown race)
            }
        }
        try {
            disabledFallback.run();
        } catch (Throwable ex) {
            emergency(ctx, ex);
        }
    }

    private void runGuarded(ClaimContext ctx, Runnable task) {
        try {
            task.run();
        } catch (Throwable ex) {
            emergency(ctx, ex);
        }
    }

    private boolean isPluginEnabledSafe() {
        try {
            return plugin.isEnabled();
        } catch (Throwable ex) {
            return false;
        }
    }

    private void safeWarn(String message, Throwable ex) {
        try {
            plugin.getLogger().log(Level.WARNING, message, ex);
        } catch (Throwable ignored) {
        }
    }

    private DailyRequestClaimRow findClaimQuietly(ClaimContext ctx) {
        try {
            return database.findDailyRequestClaim(ctx.request.dayKey(), ctx.uuid).orElse(null);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to re-read daily-request claim", ex);
            return null;
        }
    }

    private void markClaimRefundedQuietly(ClaimContext ctx) {
        try {
            if (!database.isClosed()) {
                database.markDailyRequestRefunded(ctx.request.dayKey(), ctx.uuid);
            }
        } catch (SQLException | RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to mark daily-request claim REFUNDED "
                    + "(row stays PENDING and will resume on the next claim)", ex);
        }
    }

    private void markClaimRefundPendingQuietly(ClaimContext ctx) {
        try {
            if (!database.isClosed()) {
                database.markDailyRequestRefundPending(ctx.request.dayKey(), ctx.uuid);
            }
        } catch (Throwable ex) {
            safeWarn("Failed to mark daily-request claim REFUND_PENDING (row stays PENDING)", ex);
        }
    }

    private void markClaimPendingQuietly(ClaimContext ctx) {
        try {
            if (!database.isClosed()) {
                database.markDailyRequestPending(ctx.request.dayKey(), ctx.uuid);
            }
        } catch (Throwable ex) {
            safeWarn("Failed to revert daily-request claim REFUND_PENDING -> PENDING", ex);
        }
    }

    private void deleteClaimQuietly(ClaimContext ctx) {
        try {
            if (!database.isClosed()) {
                database.deleteDailyRequestClaim(ctx.request.dayKey(), ctx.uuid);
            }
        } catch (SQLException | RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to delete daily-request claim reservation", ex);
        }
    }

    private CropType pickSeed() {
        CropType picked = seedPicker.get();
        return picked == null ? CropType.RICE : picked;
    }

    private static CropType cropFromId(String cropId) {
        return cropId == null ? null : CropType.byId(cropId).orElse(null);
    }

    private static boolean isAvailable(Player player) {
        return player != null && player.isOnline() && !player.isDead();
    }

    /**
     * B-271/Dot監査 e0986325 dependent-operation gate: true while the operation
     * lifecycle is blocked (legacy load incomplete or operation journal degraded).
     * Fail-closed on any check failure so a blocked generation never issues a new
     * charge/refund/reward/delivery from this service.
     */
    private boolean isLifecycleBlocked() {
        try {
            return database == null || database.isOperationLifecycleBlocked();
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    private void logLifecycleBlockedHeld() {
        try {
            plugin.getLogger().log(Level.WARNING, LIFECYCLE_BLOCKED_LOG);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Finishes {@code ctx} as NOT_AVAILABLE without touching DB rows, the ledger,
     * inventory or delivery when the lifecycle is (or turns) blocked mid-claim.
     *
     * @return true when the claim was finished by this gate
     */
    private boolean finishIfLifecycleBlocked(ClaimContext ctx) {
        if (!isLifecycleBlocked()) {
            return false;
        }
        logLifecycleBlockedHeld();
        finish(ctx, outcome(ctx, ClaimStatus.NOT_AVAILABLE, LIFECYCLE_BLOCKED_MESSAGE, ctx.rewardSeed));
        return true;
    }

    private ClaimOutcome outcome(ClaimContext ctx, ClaimStatus status, String message, CropType rewardSeed) {
        return new ClaimOutcome(status, message, ctx.request, rewardSeed);
    }

    public boolean isClaimInFlight(UUID playerUuid) {
        return playerUuid != null && inFlight.contains(playerUuid);
    }

    /** Waits (bounded) for in-flight claims; called from {@code onDisable}. */
    public void awaitPendingClaims(long maxWaitMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, maxWaitMs);
        while (!inFlight.isEmpty() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private static final class ClaimContext {
        final Player player;
        final UUID uuid;
        DailyCookingRequest request; // replaced by the persisted row's values on resume (P2-4)
        final Consumer<ClaimOutcome> callback;
        CropType rewardSeed;
        boolean rewardOk;
        boolean consumed;
        boolean txCompleted;
        int emergencyAttempts;
        final AtomicBoolean finished = new AtomicBoolean(false);

        ClaimContext(Player player, UUID uuid, DailyCookingRequest request, Consumer<ClaimOutcome> callback) {
            this.player = player;
            this.uuid = uuid;
            this.request = request;
            this.callback = callback;
        }
    }

}
