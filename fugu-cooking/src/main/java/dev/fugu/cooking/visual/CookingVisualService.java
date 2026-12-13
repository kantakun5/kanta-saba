package dev.fugu.cooking.visual;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DishVisualRow;
import dev.fugu.cooking.items.CookingItems;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * B-240 visual orchestration: shared AI visuals ({@code ai:<hash>}, creator/OP edit,
 * one free reroll), per-user custom PNG arts ({@code u_<16hex>}, 30 per owner), daily
 * quota (10, JST 02:00) + 30s cooldown consumed only on validated success, and tombstone
 * deletion with listener notification.
 */
public final class CookingVisualService implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(CookingVisualService.class.getName());

    public static final int MAX_CUSTOM_ARTS = 30;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record VisualResult(boolean ok, String message, DishVisualRow visual, boolean consumedQuota, boolean rerollUsed) {
        public static VisualResult ok(String message, DishVisualRow visual, boolean consumedQuota, boolean rerollUsed) {
            return new VisualResult(true, message, visual, consumedQuota, rerollUsed);
        }

        public static VisualResult fail(String message) {
            return new VisualResult(false, message, null, false, false);
        }
    }

    public record DeletedVisual(String visualKey, int revision) {}

    private interface AsyncCall {
        VisualResult run() throws Exception;
    }

    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingVisualAiClient aiClient;
    private final Clock clock;
    private final ExecutorService executor;
    private final Semaphore semaphore;
    private final Set<UUID> inFlightPlayers = ConcurrentHashMap.newKeySet();
    private final Set<String> inFlightKeys = ConcurrentHashMap.newKeySet();
    private volatile Consumer<DishVisualRow> visualUpdatedListener = row -> {};
    private volatile Consumer<DeletedVisual> visualDeletedListener = deleted -> {};
    private volatile BiConsumer<String, String> visualKeyClearedListener = (key, reason) -> {};

    public CookingVisualService(CookingConfig config, CookingDatabase database, CookingVisualAiClient aiClient) {
        this(config, database, aiClient, Clock.system(DailySpecial.JST));
    }

    public CookingVisualService(
            CookingConfig config, CookingDatabase database, CookingVisualAiClient aiClient, Clock clock) {
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = java.util.Objects.requireNonNull(database, "database");
        this.aiClient = java.util.Objects.requireNonNull(aiClient, "aiClient");
        this.clock = clock == null ? Clock.system(DailySpecial.JST) : clock;
        this.semaphore = new Semaphore(Math.max(1, this.config.visualMaxConcurrent()), true);
        // Dedicated bounded daemon pool: blocking AI HTTP must never occupy ForkJoinPool.commonPool.
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "fugu-cooking-visual");
            t.setDaemon(true);
            return t;
        };
        this.executor = Executors.newFixedThreadPool(4, factory);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    public void setVisualUpdatedListener(Consumer<DishVisualRow> listener) {
        this.visualUpdatedListener = listener == null ? row -> {} : listener;
    }

    public void setVisualDeletedListener(Consumer<DeletedVisual> listener) {
        this.visualDeletedListener = listener == null ? deleted -> {} : listener;
    }

    public void setVisualKeyClearedListener(BiConsumer<String, String> listener) {
        this.visualKeyClearedListener = listener == null ? (k, r) -> {} : listener;
    }

    public String dayKey() {
        return DailySpecial.dayKey(clock);
    }

    public int visualRemainingToday(UUID playerUuid) {
        try {
            Optional<CookingDatabase.VisualDailyUsageRow> usage =
                    database.getVisualDailyUsage(playerUuid, dayKey());
            int count = usage.map(CookingDatabase.VisualDailyUsageRow::count).orElse(0);
            return Math.max(0, config.visualDailyLimit() - count);
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "visual usage lookup failed", ex);
            return 0;
        }
    }

    public long visualCooldownRemainingMs(UUID playerUuid) {
        if (playerUuid == null) {
            return 0L;
        }
        try {
            long lastUsedMs = database.getLatestVisualLastUsedMs(playerUuid);
            if (lastUsedMs <= 0L) {
                return 0L;
            }
            long elapsed = clock.millis() - lastUsedMs;
            return elapsed >= config.visualCooldownMs() ? 0L : config.visualCooldownMs() - elapsed;
        } catch (SQLException ex) {
            return 0L;
        }
    }

    public boolean canEditVisual(UUID playerUuid, boolean isOp, DishVisualRow row) {
        if (row == null || row.deleted() || playerUuid == null) {
            return false;
        }
        if (isOp) {
            return true;
        }
        return playerUuid.toString().equalsIgnoreCase(row.ownerUuid() == null ? "" : row.ownerUuid());
    }

    /** Whether the one-free-reroll for this AI visual is still available to this player. */
    public boolean canFreeReroll(UUID playerUuid, boolean isOp, String comboHash) {
        String key = CookingItems.normalizeAiVisualKey(comboHash);
        try {
            Optional<DishVisualRow> existing = database.findDishVisualIncludingDeleted(key);
            if (existing.isEmpty()) {
                // No visual yet: the first generation is not a reroll.
                return false;
            }
            DishVisualRow row = existing.get();
            if (row.deleted() || row.rerollCount() >= 1) {
                return false;
            }
            // Only the creator's own free slot counts; an OP rerolling another player's
            // recipe must not consume (or be reported as consuming) the creator's free reroll.
            return playerUuid != null && playerUuid.toString()
                    .equalsIgnoreCase(row.ownerUuid() == null ? "" : row.ownerUuid());
        } catch (SQLException ex) {
            return false;
        }
    }

    public CompletableFuture<VisualResult> generateAiVisualAsync(
            UUID playerUuid, String playerName, boolean isOp, String comboHash, String dishName, String vesselHint, boolean reroll) {
        java.util.Objects.requireNonNull(playerUuid, "playerUuid");
        String visualKey = CookingItems.normalizeAiVisualKey(comboHash);
        if (visualKey.isEmpty() || visualKey.equals("ai:")) {
            return CompletableFuture.completedFuture(VisualResult.fail("comboHash が不正です"));
        }
        return runGuarded(playerUuid, visualKey, () -> doGenerateAi(
                playerUuid, playerName, isOp, visualKey, dishName, vesselHint, reroll));
    }

    private VisualResult doGenerateAi(
            UUID playerUuid, String playerName, boolean isOp, String visualKey,
            String dishName, String vesselHint, boolean reroll) throws Exception {
        if (!config.visualEnabled()) {
            return VisualResult.fail("AI見た目生成は現在無効です");
        }
        Optional<DishVisualRow> existingOpt = database.findDishVisualIncludingDeleted(visualKey);
        DishVisualRow existing = existingOpt.orElse(null);
        if (existing != null && existing.deleted()) {
            return VisualResult.fail("この見た目は削除済みのため再生成できません");
        }
        Optional<AiRecipeRecord> recipeOpt = database.findAiRecipe(visualKey);
        String ownerUuid = resolveAiOwner(existing, visualKey);
        boolean isOwner = ownerUuid != null && ownerUuid.equalsIgnoreCase(playerUuid.toString());
        // Undiscovered combos (ownerUuid == null) are OP-only: a non-OP must never pre-claim
        // the owner of a recipe another player will discover later.
        boolean mayEdit = isOp || isOwner;
        String safeDishName = dishName == null || dishName.isBlank()
                ? resolveDishName(visualKey) : dishName.strip();
        if (existing != null && !reroll) {
            // Cache hit: zero quota consumption for everyone.
            return VisualResult.ok("既存の見た目を表示します", existing, false, false);
        }
        if (!mayEdit) {
            return VisualResult.fail("この料理の見た目は考案者（またはOP）のみ生成・リロールできます");
        }
        // The one free reroll belongs to the creator only; an OP rerolling another player's
        // recipe does not consume it. With the free slot used up, a reroll falls through to
        // the normal daily quota + 30s cooldown (see quotaProblem below).
        boolean freeReroll = existing != null && reroll && existing.rerollCount() < 1 && isOwner;
        if (freeReroll) {
            long remainMs = visualCooldownRemainingMs(playerUuid);
            if (remainMs > 0L) {
                long remainSec = Math.max(1L, (remainMs + 999L) / 1000L);
                return VisualResult.fail("AI見た目生成のクールダウン中です（あと " + remainSec + " 秒）");
            }
        } else {
            VisualResult quotaProblem = quotaProblem(playerUuid);
            if (quotaProblem != null) {
                return quotaProblem;
            }
        }
        Optional<CookingVisualAiClient.GeneratedVisual> generated = aiClient
                .generateAiVisualSync(safeDishName, visualKey, vesselHint);
        if (generated.isEmpty()) {
            return VisualResult.fail("AI見た目の生成に失敗しました（枠は消費されません）");
        }
        // Timestamp/day-key are sampled only after the (slow) AI call succeeds, so the
        // committed last_used_ms never predates the response by the HTTP duration.
        // A single Instant sample keeps nowMs and the JST 02:00 day-key in agreement.
        Instant now = clock.instant();
        long nowMs = now.toEpochMilli();
        String commitDayKey = DailySpecial.dayKey(Clock.fixed(now, DailySpecial.JST));
        CookingVisualAiClient.GeneratedVisual gen = generated.get();
        byte[] png = CustomPngProcessor.renderIcon24ToPng(gen.icon24(), gen.palette());
        String effectiveOwner = ownerUuid == null ? playerUuid.toString() : ownerUuid;
        String effectiveOwnerName;
        if (existing != null && !existing.ownerName().isBlank()) {
            effectiveOwnerName = existing.ownerName();
        } else if (recipeOpt.isPresent() && !recipeOpt.get().discovererName().isBlank()) {
            effectiveOwnerName = recipeOpt.get().discovererName();
        } else {
            effectiveOwnerName = safeName(playerName);
        }
        DishVisualRow row = new DishVisualRow(
                visualKey, "ai", effectiveOwner, effectiveOwnerName, safeDishName, visualKey,
                png, 24, 24, gen.vessel().id(), gen.vesselColor(), gen.vesselRimColor(),
                gen.fillColor(), gen.voxelJson(),
                existing == null ? 1 : existing.revision() + 1,
                existing == null ? 0 : existing.rerollCount(),
                false, existing == null ? nowMs : existing.createdAtMs(), nowMs);
        boolean consumed = !freeReroll;
        boolean committed = database.commitAiVisualWithQuota(
                row, playerUuid, commitDayKey, consumed, freeReroll, nowMs);
        if (!committed) {
            return VisualResult.fail("見た目の保存に失敗しました（削除済み競合の可能性があります）");
        }
        DishVisualRow saved = database.findDishVisual(visualKey).orElse(row);
        notifyUpdated(saved);
        return VisualResult.ok(freeReroll ? "無料リロールで見た目を更新しました" : "AI見た目を生成しました",
                saved, consumed, freeReroll);
    }

    public CompletableFuture<VisualResult> voxelizeCustomAsync(
            UUID playerUuid, String playerName, boolean isOp, String visualKey, String vesselHint) {
        java.util.Objects.requireNonNull(playerUuid, "playerUuid");
        String key = visualKey == null ? "" : visualKey.strip();
        if (key.isEmpty()) {
            return CompletableFuture.completedFuture(VisualResult.fail("visualKey が不正です"));
        }
        return runGuarded(playerUuid, key, () -> doVoxelize(playerUuid, playerName, isOp, key, vesselHint));
    }

    private VisualResult doVoxelize(UUID playerUuid, String playerName, boolean isOp, String visualKey, String vesselHint)
            throws Exception {
        if (!config.visualEnabled()) {
            return VisualResult.fail("AI見た目生成は現在無効です");
        }
        if (!config.visualAllowExternalUserImageGrid()
                && !CookingVisualAiClient.isLoopbackUrl(config.visualBaseUrl())) {
            // Primary endpoint itself is external: refuse user-image grids outright.
            // (Local primary + external fallback is refused per-endpoint inside the client.)
            return VisualResult.fail("自作PNG由来のグリッドは外部APIへ送信できません");
        }
        DishVisualRow row = database.findDishVisual(visualKey).orElse(null);
        if (row == null) {
            return VisualResult.fail("対象の見た目が見つかりません");
        }
        if (!canEditVisual(playerUuid, isOp, row)) {
            return VisualResult.fail("この見た目の3D化は所有者（またはOP）のみ実行できます");
        }
        VisualResult quotaProblem = quotaProblem(playerUuid);
        if (quotaProblem != null) {
            return quotaProblem;
        }
        CustomPngProcessor.PaletteCharGrid grid;
        try {
            grid = CustomPngProcessor.toPaletteAndCharGrid(row.pngBytes());
        } catch (RuntimeException ex) {
            return VisualResult.fail("PNGをAI3D化用グリッドへ変換できませんでした");
        }
        String dishName = row.dishName() == null || row.dishName().isBlank() ? row.visualKey() : row.dishName();
        Optional<CookingVisualAiClient.GeneratedVisual> generated = aiClient
                .voxelizeGridSync(grid, dishName, vesselHint);
        if (generated.isEmpty()) {
            return VisualResult.fail("AI3D化に失敗しました（枠は消費されません）");
        }
        CookingVisualAiClient.GeneratedVisual gen = generated.get();
        Instant now = clock.instant();
        long nowMs = now.toEpochMilli();
        String commitDayKey = DailySpecial.dayKey(Clock.fixed(now, DailySpecial.JST));
        boolean committed = database.updateDishVisualVoxelWithQuota(
                visualKey, gen.vessel().id(), gen.vesselColor(), gen.vesselRimColor(),
                gen.fillColor(), gen.voxelJson(), playerUuid, commitDayKey, true, nowMs);
        if (!committed) {
            return VisualResult.fail("3D化結果の保存に失敗しました");
        }
        DishVisualRow saved = database.findDishVisual(visualKey).orElse(row);
        notifyUpdated(saved);
        return VisualResult.ok("自作PNGを3D化しました", saved, true, false);
    }

    /** Registers an already-normalized custom PNG (bridge path). */
    public VisualResult registerCustomVisual(
            UUID ownerUuid, String ownerName, String dishName, byte[] normalizedPng,
            int width, int height, String vesselHint) {
        java.util.Objects.requireNonNull(ownerUuid, "ownerUuid");
        try {
            long nowMs = clock.millis();
            String key = "u_" + randomHex16();
            VesselPreset vessel = VesselPreset.normalize(vesselHint);
            DishVisualRow row = new DishVisualRow(
                    key, "custom", ownerUuid.toString(), safeName(ownerName),
                    sanitizeDishName(dishName), "",
                    normalizedPng, width, height, vessel.id(),
                    vessel.defaultVesselColor(), vessel.defaultRimColor(), vessel.defaultFillColor(),
                    "", 1, 0, false, nowMs, nowMs);
            // Limit check + insert are one DB transaction (no TOCTOU window).
            if (!database.saveCustomVisualWithLimit(row, MAX_CUSTOM_ARTS)) {
                return VisualResult.fail("マイ登録アートの上限（" + MAX_CUSTOM_ARTS + "件）に達しています");
            }
            DishVisualRow saved = database.findDishVisual(key).orElse(row);
            notifyUpdated(saved);
            return VisualResult.ok("アートを登録しました", saved, false, false);
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "custom visual register failed", ex);
            return VisualResult.fail("アートの登録に失敗しました");
        }
    }

    /** Registers a raw user PNG (normalizes first; used by commands/tests). */
    public VisualResult registerCustomVisualFromRaw(
            UUID ownerUuid, String ownerName, String dishName, byte[] rawPng, String vesselHint) {
        CustomPngProcessor.NormalizedPng normalized;
        try {
            normalized = CustomPngProcessor.normalize(rawPng);
        } catch (RuntimeException ex) {
            return VisualResult.fail("PNGが不正です: " + ex.getMessage());
        }
        return registerCustomVisual(ownerUuid, ownerName, dishName, normalized.pngBytes(),
                normalized.width(), normalized.height(), vesselHint);
    }

    public VisualResult setVessel(
            UUID playerUuid, boolean isOp, String visualKey, String vessel,
            String vesselColor, String vesselRimColor, String fillColor) {
        String key = visualKey == null ? "" : visualKey.strip();
        if (key.isEmpty()) {
            return VisualResult.fail("visualKey が不正です");
        }
        if (inFlightKeys.contains(key)) {
            return VisualResult.fail("この見た目は生成中です。完了後に器を変更してください");
        }
        try {
            DishVisualRow row = database.findDishVisual(key).orElse(null);
            if (row == null) {
                return VisualResult.fail("対象の見た目が見つかりません");
            }
            if (!canEditVisual(playerUuid, isOp, row)) {
                return VisualResult.fail("器の変更は所有者（またはOP）のみ実行できます");
            }
            VesselPreset preset = VesselPreset.normalize(vessel);
            String vc = validColorOrDefault(vesselColor, preset.defaultVesselColor());
            String rim = validColorOrDefault(vesselRimColor, preset.defaultRimColor());
            String fill = validColorOrDefault(fillColor, preset.defaultFillColor());
            String regroundedVoxel = null;
            if (row.voxelJson() != null && !row.voxelJson().isBlank()) {
                regroundedVoxel = CookingVisualAiClient.regroundVoxelJson(preset, row.voxelJson()).orElse(null);
            }
            long nowMs = clock.millis();
            boolean updated = regroundedVoxel != null
                    ? database.updateDishVisualVessel(key, preset.id(), vc, rim, fill, regroundedVoxel, nowMs)
                    : database.updateDishVisualVessel(key, preset.id(), vc, rim, fill, nowMs);
            if (!updated) {
                return VisualResult.fail("器の更新に失敗しました");
            }
            DishVisualRow saved = database.findDishVisual(key).orElse(row);
            notifyUpdated(saved);
            return VisualResult.ok("器を「" + preset.displayName() + "」へ変更しました", saved, false, false);
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "visual vessel update failed", ex);
            return VisualResult.fail("器の更新に失敗しました");
        }
    }

    public VisualResult deleteVisual(UUID playerUuid, boolean isOp, String visualKey) {
        String key = visualKey == null ? "" : visualKey.strip();
        if (key.isEmpty()) {
            return VisualResult.fail("visualKey が不正です");
        }
        try {
            DishVisualRow row = database.findDishVisualIncludingDeleted(key).orElse(null);
            if (row != null && row.deleted()) {
                return VisualResult.fail("この見た目は既に削除されています");
            }
            if (row == null) {
                // No row: a non-OP must never mint a tombstone for an arbitrary key.
                // An OP may pre-create a moderation tombstone only for a strict-format key.
                if (!isOp || !isStrictVisualKey(key)) {
                    return VisualResult.fail("対象の見た目が見つかりません");
                }
            } else if (!canEditVisual(playerUuid, isOp, row)) {
                return VisualResult.fail("この見た目の削除は所有者（またはOP）のみ実行できます");
            }
            long nowMs = clock.millis();
            if (!database.markDishVisualDeleted(key, nowMs)) {
                return VisualResult.fail("見た目の削除に失敗しました");
            }
            DishVisualRow tombstone = database.findDishVisualIncludingDeleted(key).orElse(null);
            int revision = tombstone == null ? (row == null ? 1 : row.revision() + 1) : tombstone.revision();
            try {
                visualKeyClearedListener.accept(key, "deleted");
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "visual clear listener failed", ex);
            }
            try {
                visualDeletedListener.accept(new DeletedVisual(key, revision));
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "visual delete listener failed", ex);
            }
            return VisualResult.ok("見た目を削除しました", tombstone, false, false);
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "visual delete failed", ex);
            return VisualResult.fail("見た目の削除に失敗しました");
        }
    }

    public List<DishVisualRow> listCustomVisuals(UUID ownerUuid) {
        try {
            return database.listCustomVisualsByOwner(ownerUuid);
        } catch (SQLException ex) {
            LOGGER.log(Level.WARNING, "list custom visuals failed", ex);
            return List.of();
        }
    }

    public Optional<DishVisualRow> findVisual(String visualKey) {
        try {
            return database.findDishVisual(visualKey);
        } catch (SQLException ex) {
            return Optional.empty();
        }
    }

    private VisualResult quotaProblem(UUID playerUuid) throws SQLException {
        String dayKey = dayKey();
        Optional<CookingDatabase.VisualDailyUsageRow> usage = database.getVisualDailyUsage(playerUuid, dayKey);
        int count = usage.map(CookingDatabase.VisualDailyUsageRow::count).orElse(0);
        if (count >= config.visualDailyLimit()) {
            return VisualResult.fail("本日のAI見た目生成枠（" + config.visualDailyLimit() + "回）を使い切りました");
        }
        // Cooldown reads MAX(last_used_ms) across day keys so the JST 02:00 rollover
        // cannot reset an active 30s cooldown (the daily count above stays day-scoped).
        long lastUsed = database.getLatestVisualLastUsedMs(playerUuid);
        long nowMs = clock.millis();
        if (lastUsed > 0L && nowMs - lastUsed < config.visualCooldownMs()) {
            long remainSec = Math.max(1L, (config.visualCooldownMs() - (nowMs - lastUsed) + 999L) / 1000L);
            return VisualResult.fail("AI見た目生成のクールダウン中です（あと " + remainSec + " 秒）");
        }
        return null;
    }

    private String resolveAiOwner(DishVisualRow existing, String visualKey) throws SQLException {
        if (existing != null && existing.ownerUuid() != null && !existing.ownerUuid().isBlank()) {
            return existing.ownerUuid();
        }
        Optional<AiRecipeRecord> recipe = database.findAiRecipe(visualKey);
        if (recipe.isPresent() && recipe.get().discovererUuid() != null
                && !recipe.get().discovererUuid().isBlank()) {
            return recipe.get().discovererUuid();
        }
        return null;
    }

    private String resolveDishName(String visualKey) {
        try {
            Optional<AiRecipeRecord> recipe = database.findAiRecipe(visualKey);
            if (recipe.isPresent()) {
                return recipe.get().displayName();
            }
        } catch (SQLException ignored) {
        }
        return "AI創作";
    }

    private CompletableFuture<VisualResult> runGuarded(UUID playerUuid, String visualKey, AsyncCall call) {
        if (!inFlightPlayers.add(playerUuid)) {
            return CompletableFuture.completedFuture(VisualResult.fail("別の見た目生成が実行中です"));
        }
        if (!inFlightKeys.add(visualKey)) {
            inFlightPlayers.remove(playerUuid);
            return CompletableFuture.completedFuture(VisualResult.fail("この見た目は生成中です"));
        }
        if (!semaphore.tryAcquire()) {
            inFlightPlayers.remove(playerUuid);
            inFlightKeys.remove(visualKey);
            return CompletableFuture.completedFuture(VisualResult.fail("AI見た目の同時生成数上限に達しています"));
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return call.run();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return VisualResult.fail("AI見た目の生成が中断されました（枠は消費されません）");
                } catch (Exception ex) {
                    LOGGER.log(Level.WARNING, "visual generation failed", ex);
                    return VisualResult.fail("AI見た目の生成に失敗しました（枠は消費されません）");
                } finally {
                    semaphore.release();
                    inFlightKeys.remove(visualKey);
                    inFlightPlayers.remove(playerUuid);
                }
            }, executor);
        } catch (RejectedExecutionException ex) {
            semaphore.release();
            inFlightKeys.remove(visualKey);
            inFlightPlayers.remove(playerUuid);
            return CompletableFuture.completedFuture(
                    VisualResult.fail("AI見た目の生成が中断されました（枠は消費されません）"));
        }
    }

    private void notifyUpdated(DishVisualRow row) {
        try {
            visualUpdatedListener.accept(row);
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "visual update listener failed", ex);
        }
    }

    private static String validColorOrDefault(String raw, String fallback) {
        if (raw != null && CustomPngProcessor.parseHexColor(raw) != null) {
            return raw.strip();
        }
        return fallback == null ? "" : fallback;
    }

    /** Strips control chars and {@code §} decoration codes, clamps to 32 chars; empty becomes {@code マイアート}. */
    static String sanitizeDishName(String raw) {
        if (raw == null) {
            return "マイアート";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '§') {
                // Skip the decoration code char that follows § when present.
                if (i + 1 < raw.length()) {
                    char code = raw.charAt(i + 1);
                    boolean decoration = (code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')
                            || (code >= 'A' && code <= 'F') || (code >= 'k' && code <= 'o')
                            || (code >= 'K' && code <= 'O') || code == 'r' || code == 'R';
                    if (decoration) {
                        i++;
                    }
                }
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        String cleaned = sb.toString().strip();
        if (cleaned.isEmpty()) {
            return "マイアート";
        }
        return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
    }

    private static String safeName(String raw) {
        return raw == null || raw.isBlank() ? "名もなき料理人" : raw.strip();
    }

    /** Strict key formats accepted for OP pre-emptive tombstones: {@code ai:[0-9a-f]{12}} / {@code u_[0-9a-f]{16}}. */
    static boolean isStrictVisualKey(String key) {
        if (key == null) {
            return false;
        }
        if (key.startsWith("ai:")) {
            return key.length() == 15 && allLowerHex(key, 3, 15);
        }
        if (key.startsWith("u_")) {
            return key.length() == 18 && allLowerHex(key, 2, 18);
        }
        return false;
    }

    private static boolean allLowerHex(String key, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = key.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String randomHex16() {
        byte[] bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(16);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}
