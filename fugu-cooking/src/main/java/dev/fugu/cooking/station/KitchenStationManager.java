package dev.fugu.cooking.station;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.catalog.BossResidueTokens;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedStationRow;
import dev.fugu.cooking.db.CookingDatabase.SmokerJobRow;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * B-185 v2 §1/§3: unified manager for the 4 new placeable stations
 * (CUTTING_BOARD / STONE_OVEN / CAFE_COUNTER / SMOKER_HEARTH) backed by
 * SQLite {@code placed_stations} (+ {@code smoker_jobs} for wall-clock aging).
 * Visuals are non-persistent {@link ItemDisplay}/{@link Interaction} (+ smoker {@link TextDisplay});
 * orphans are swept on start/stop/chunk load, mirroring {@link SkilletCookingManager}.
 */
public final class KitchenStationManager {
    public static final String ENTITY_KIND_STATION = "kitchen_station";
    public static final String ENTITY_KIND_STATION_ITEM = "kitchen_station_item";
    public static final String ENTITY_KIND_STATION_TEXT = "kitchen_station_text";

    /** Spec caps for the new stations: at most 4 main ingredients + 1 seasoning. */
    public static final int MAX_MAIN_INGREDIENTS = 4;
    public static final int MAX_SEASONINGS = 1;
    public static final long INSTANT_MODE_MS = 1_500L;

    /**
     * B-304: 燻製ジョブ永続化用の trial フラグセンチネル。B64 スナップショット自体にも
     * PDC が残るが、念のため {@code ingredients_json} へ独立マーカーを併記し、再起動後の
     * 回収でも剥がれないようにする（旧コードは Base64 として読み飛ばすため後方互換）。
     */
    public static final String SMOKER_TRIAL_TOKEN = "__fugu_trial_kit_item__";

    /** B-304: リスト中のいずれかのスタックが練習キットタグを持つか。 */
    public static boolean anyTrialIngredient(List<ItemStack> stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (CookingItems.hasTrialKitTag(stack)) {
                return true;
            }
        }
        return false;
    }

    /** B-304: trial 使用時にセンチネルを1回だけ末尾へ追加したコピーを返す（純関数）。 */
    public static List<String> appendSmokerTrialTokenIfNeeded(List<String> b64List, boolean trialIngredientUsed) {
        List<String> out = b64List == null ? new ArrayList<>() : new ArrayList<>(b64List);
        if (trialIngredientUsed && !out.contains(SMOKER_TRIAL_TOKEN)) {
            out.add(SMOKER_TRIAL_TOKEN);
        }
        return out;
    }

    /**
     * B-304: 永続化済み燻製ジョブが練習キット素材由来か（センチネル＋復元スナップショット走査）。
     * センチネルは {@link #decodeB64List} ではアイテムとして読み飛ばされるため復元・返却に影響しない。
     */
    public static boolean smokerJobTrialUsed(CookingDatabase.SmokerJobRow job) {
        if (job == null) {
            return false;
        }
        if (decodeStringList(job.ingredientsJson()).contains(SMOKER_TRIAL_TOKEN)
                || decodeStringList(job.seasoningsJson()).contains(SMOKER_TRIAL_TOKEN)) {
            return true;
        }
        List<ItemStack> restored = new ArrayList<>();
        restored.addAll(decodeB64List(job.ingredientsJson()));
        restored.addAll(decodeB64List(job.seasoningsJson()));
        return anyTrialIngredient(restored);
    }

    /** B-304: 広場公共設備（システム所有者）の器具か。 */
    public static boolean isPlazaOwnedStation(PlacedStationRow row) {
        return row != null && AdventurePlazaConstants.PLAZA_SYSTEM_OWNER.toString().equals(row.ownerUuid());
    }

    /** DB action that may fail with {@link SQLException}; used for delete-first transitions. */
    @FunctionalInterface
    public interface SqlAction {
        void run() throws SQLException;
    }

    /**
     * Delete-first state transition (P1-3): {@code applyAfterDelete} (memory clear,
     * refunds, finished-dish delivery, pending writes) runs only after the DB delete
     * succeeded. On {@link SQLException} nothing is applied and {@code false} is
     * returned, so the caller keeps runtime/job state intact for a retry.
     */
    public static boolean executeDeleteFirstTransition(SqlAction dbDelete, Runnable applyAfterDelete) {
        try {
            dbDelete.run();
        } catch (SQLException ex) {
            return false;
        }
        if (applyAfterDelete != null) {
            applyAfterDelete.run();
        }
        return true;
    }

    /** Smoker cancel route: DB job delete must succeed before any material refund. */
    public static boolean executeSmokerCancel(SqlAction dbDelete, Runnable applyAfterDelete) {
        return executeDeleteFirstTransition(dbDelete, applyAfterDelete);
    }

    /** Smoker claim route: DB job delete must succeed before the finished dish is delivered. */
    public static boolean executeSmokerClaim(SqlAction dbDelete, Runnable applyAfterDelete) {
        return executeDeleteFirstTransition(dbDelete, applyAfterDelete);
    }

    /** Station removal route: the station+smoker DB transaction must succeed before refunds/removal. */
    public static boolean executeStationRemoval(SqlAction dbDelete, Runnable applyAfterDelete) {
        return executeDeleteFirstTransition(dbDelete, applyAfterDelete);
    }

    /**
     * Ingredient refund owner (P1-2): materials belong to whoever put them in
     * ({@code stateOwnerUuid}), never to the station placer. The station owner is
     * only a fallback when no ingredient owner is known.
     */
    public static UUID resolveIngredientRefundOwner(UUID stateOwnerUuid, UUID stationOwnerUuid) {
        return stateOwnerUuid != null ? stateOwnerUuid : stationOwnerUuid;
    }

    /**
     * Preferred-recipient guard (P1-2): the preferred player may receive a stack
     * only when they are exactly the resolved recipient; otherwise {@code null}.
     */
    public static Player resolveDeliverTarget(UUID recipientUuid, Player preferredRecipient) {
        return preferredRecipient != null && recipientUuid != null
                && recipientUuid.equals(preferredRecipient.getUniqueId())
                ? preferredRecipient
                : null;
    }

    /**
     * Outbox row ids whose chat notification must be suppressed (R7-P2-1):
     * only rows committed by this very action when the actor is exactly the
     * recipient. Proxy/OP collection, other-player refunds, and actor-less
     * removals (support break / explosion / tick) always notify, as do older
     * leftover rows from previous sessions.
     */
    public static Set<String> suppressedOutboxRowIdsFor(UUID recipientUuid, UUID actorUuid, List<Long> committedIds) {
        if (recipientUuid == null || actorUuid == null || !recipientUuid.equals(actorUuid)
                || committedIds == null || committedIds.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new HashSet<>();
        for (Long committedId : committedIds) {
            if (committedId != null) {
                out.add(String.valueOf(committedId));
            }
        }
        return Set.copyOf(out);
    }

    /**
     * Smoker completion rank (P2-4): always the rank persisted on the job at start
     * time. The collector's current rank (e.g. an OP proxy-collecting another
     * player's smoker job) never changes quality/servings; the starter recorded on
     * the job ({@code ownerUuid()}/{@code ownerName()}) remains the chef attribution.
     */
    public static int resolveSmokerCompletionRank(CookingDatabase.SmokerJobRow job, int currentPlayerRank) {
        return job != null && job.rankLevel() >= 1 ? job.rankLevel() : currentPlayerRank;
    }

    /**
     * Smoker chef/collector separation (R2-P2-1): quality rank, finished-dish
     * chef metadata, AI discovery (daily quota / overflow charge) and all
     * progression/XP/journal attribution belong to the job starter
     * ({@code chefUuid}/{@code chefName}); {@code collectorUuid} is only the
     * physical recipient (e.g. an OP proxy-collecting, or the chef on tick
     * auto-delivery).
     */
    public record SmokerAttribution(UUID chefUuid, String chefName, int rankLevel, UUID collectorUuid) {}

    /** Resolves smoker attribution from the persisted job; falls back to the collector only when the job names no chef. */
    public static SmokerAttribution resolveSmokerAttribution(
            CookingDatabase.SmokerJobRow job, UUID collectorUuid, String collectorName, int fallbackRank) {
        UUID jobChefUuid = job != null ? parseUuid(job.ownerUuid()) : null;
        UUID chefUuid = jobChefUuid != null ? jobChefUuid : collectorUuid;
        String chefName = job != null && job.ownerName() != null && !job.ownerName().isBlank()
                ? job.ownerName()
                : (collectorName != null ? collectorName : "");
        int rankLevel = resolveSmokerCompletionRank(job, fallbackRank);
        return new SmokerAttribution(chefUuid, chefName, rankLevel, collectorUuid);
    }

    /** Single outbox entry for one item stack addressed to {@code ownerUuid} (null when not addressable). */
    public static CookingDatabase.OutboxEntry toItemOutboxEntry(UUID ownerUuid, ItemStack item) {
        if (ownerUuid == null || item == null || item.getType().isAir()) {
            return null;
        }
        return new CookingDatabase.OutboxEntry(ownerUuid, "item_b64", "item_b64:" + encodeItem(item), 1);
    }

    /** Outbox entries for every addressable stack (empty when the owner or stacks are unknown). */
    public static List<CookingDatabase.OutboxEntry> toItemOutboxEntries(UUID ownerUuid, List<ItemStack> items) {
        if (ownerUuid == null || items == null || items.isEmpty()) {
            return List.of();
        }
        List<CookingDatabase.OutboxEntry> out = new ArrayList<>();
        for (ItemStack item : items) {
            CookingDatabase.OutboxEntry entry = toItemOutboxEntry(ownerUuid, item);
            if (entry != null) {
                out.add(entry);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Outbox entry for a utensil body addressed to the station placer (null when not addressable).
     * Uses kind {@code station_utensil} (not the shop-purchase kind {@code utensil}) so recovered
     * station utensils are never misreported as offline shop purchases.
     */
    public static CookingDatabase.OutboxEntry toUtensilOutboxEntry(UUID ownerUuid, UtensilType utensil) {
        if (ownerUuid == null || utensil == null) {
            return null;
        }
        return new CookingDatabase.OutboxEntry(ownerUuid, "station_utensil", utensil.id(), 1);
    }

    /**
     * Persists one offline-refund batch atomically under a stable {@code batchKey}
     * (R3-P1-2): all entries commit in a single transaction, so a failure midway
     * rolls back the whole prefix instead of leaving durable rows that a retry
     * would re-insert under fresh ids. Retrying with the same {@code batchKey} is
     * idempotent at the database — no row is ever duplicated or multiplied.
     * Empty entry lists trivially succeed.
     */
    public static boolean persistPendingRefundBatchAtomic(
            CookingDatabase database,
            String batchKey,
            List<CookingDatabase.OutboxEntry> entries,
            long nowMs,
            Consumer<String> warnLogger) {
        Consumer<String> warn = warnLogger == null ? message -> {} : warnLogger;
        if (entries == null || entries.isEmpty()) {
            return true;
        }
        if (database == null || batchKey == null || batchKey.isBlank()) {
            warn.accept("Cannot persist pending refund batch: missing database or batch key");
            return false;
        }
        try {
            CookingDatabase.AtomicPendingBatchResult result =
                    database.insertPendingDeliveriesAtomic(batchKey, entries, nowMs);
            if (result == null) {
                warn.accept("Pending refund batch " + batchKey + " returned no result (kept for retry)");
                return false;
            }
            if (result.committed()) {
                return true;
            }
            // Idempotent replay of an already-durable batch may report
            // committed=false together with the existing delivery ids; the
            // entries are durable either way, so that counts as success.
            if (result.deliveryIds() != null && result.deliveryIds().size() >= entries.size()) {
                return true;
            }
            warn.accept("Pending refund batch " + batchKey + " was not committed (kept for retry)");
            return false;
        } catch (SQLException | RuntimeException ex) {
            warn.accept("Failed to persist pending refund batch " + batchKey
                    + " (kept for retry with the same batch key): " + ex.getMessage());
            return false;
        }
    }

    /**
     * R4-P1-3: refund-batch persist with a shutdown journal fallback. Off
     * shutdown this is exactly {@link #persistPendingRefundBatchAtomic}
     * (single SQLite TX; a failure keeps pot state in memory for a later
     * retry). On shutdown there IS no later retry — {@code stop()} discards
     * the in-memory runtime and the plugin closes the database right after —
     * so the batch goes through
     * {@link CookingDatabase#persistPendingDeliveriesAtomicWithJournalFallback}:
     * the single SQLite TX is attempted first, and when it rolls back (e.g.
     * the second INSERT of the batch fails) every entry is fsynced to the
     * {@code DurabilityJournal} under the same stable {@code batchKey:idx} ids
     * before any in-memory state is cleared, so a restart redelivers each
     * material exactly once.
     */
    public static boolean persistPendingRefundBatchWithShutdownFallback(
            CookingDatabase database,
            String batchKey,
            List<CookingDatabase.OutboxEntry> entries,
            long nowMs,
            boolean onShutdown,
            Consumer<String> warnLogger) {
        Consumer<String> warn = warnLogger == null ? message -> {} : warnLogger;
        if (entries == null || entries.isEmpty()) {
            return true;
        }
        if (!onShutdown) {
            return persistPendingRefundBatchAtomic(database, batchKey, entries, nowMs, warnLogger);
        }
        if (database == null || batchKey == null || batchKey.isBlank()) {
            warn.accept("Cannot persist shutdown pending refund batch: missing database or batch key");
            return false;
        }
        try {
            return database.persistPendingDeliveriesAtomicWithJournalFallback(
                    batchKey, entries, nowMs, warn);
        } catch (RuntimeException ex) {
            warn.accept("Failed to persist shutdown pending refund batch " + batchKey
                    + " (journal fallback failed): " + ex.getMessage());
            return false;
        }
    }

    private record BlockPosKey(String world, int x, int y, int z) {}

    private static final class StationRuntime {
        final PlacedStationRow row;
        final UtensilType utensil;
        final CookingPotState state = new CookingPotState();
        UUID displayUuid;
        UUID interactionUuid;
        UUID textUuid;
        CookingMinigameEngine.CuttingBoardSession cuttingSession;
        CookingMinigameEngine.StoneOvenSession stoneSession;
        CookingMinigameEngine.CafeCounterSession cafeSession;
        boolean instantMode;
        int rankLevel = 1;
        long tickCounter;
        SmokerJobRow smokerJob;
        // R3-P1-2: stable batch key for the offline-refund atomic insert. Generated
        // once per refund generation and reused across every retry (tick/quit/stop)
        // until clearPotStateAfterOutbox clears it after a successful persist.
        String pendingRefundBatchKey = null;
        // Pending smoker delivery while an AI future resolves after the collect click.
        CompletableFuture<AiRecipeRecord> pendingSmokerAiFuture;
        RecipeMatcher.MatchResult pendingSmokerMatch;
        FishBonusLogic.FishEvaluation pendingSmokerFish = FishBonusLogic.FishEvaluation.NONE;
        int pendingSmokerRank = 1;

        StationRuntime(PlacedStationRow row, UtensilType utensil) {
            this.row = row;
            this.utensil = utensil;
        }

        DishStation station() {
            return utensil != null ? utensil.station() : DishStation.CAULDRON;
        }

        boolean isCookingMinigame() {
            return state.isCooking() && smokerJob == null;
        }
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final AiRecipeService aiRecipeService;
    private final CookCompletionCallback callback;
    /**
     * Optional immediate handover for freshly committed outbox rows (online
     * recipients only; null = login delivery). The second argument is the set
     * of just-committed row ids whose notification must be suppressed
     * ({@link #suppressedOutboxRowIdsFor}); empty for non-actor recipients.
     */
    private final BiConsumer<Player, Set<String>> immediateOutboxDeliverer;
    private final Map<String, StationRuntime> runtimesById = new HashMap<>();
    private final Map<BlockPosKey, String> idByPos = new HashMap<>();
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;
    private BukkitTask tickTask;

    public KitchenStationManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            AiRecipeService aiRecipeService,
            CookCompletionCallback callback) {
        this(plugin, config, database, aiRecipeService, callback,
                (BiConsumer<Player, Set<String>>) null);
    }

    /** Legacy single-argument deliverer kept for caller/test compatibility (never suppresses). */
    public KitchenStationManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            AiRecipeService aiRecipeService,
            CookCompletionCallback callback,
            Consumer<Player> immediateOutboxDeliverer) {
        this(plugin, config, database, aiRecipeService, callback,
                (BiConsumer<Player, Set<String>>) (immediateOutboxDeliverer == null
                        ? null
                        : (BiConsumer<Player, Set<String>>) (player, suppressedIds) -> immediateOutboxDeliverer.accept(player)));
    }

    public KitchenStationManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            AiRecipeService aiRecipeService,
            CookCompletionCallback callback,
            BiConsumer<Player, Set<String>> immediateOutboxDeliverer) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.aiRecipeService = Objects.requireNonNull(aiRecipeService, "aiRecipeService");
        this.callback = Objects.requireNonNull(callback, "callback");
        this.immediateOutboxDeliverer = immediateOutboxDeliverer;
    }

    public void start() {
        cleanupOrphanEntitiesInLoadedWorlds();
        runtimesById.clear();
        idByPos.clear();
        try {
            for (PlacedStationRow row : database.listAllPlacedStations()) {
                UtensilType utensil = row.station()
                        .flatMap(UtensilType::byStation)
                        .orElse(null);
                if (utensil == null || utensil == UtensilType.IRON_SKILLET) {
                    continue;
                }
                StationRuntime runtime = new StationRuntime(row, utensil);
                runtimesById.put(row.id(), runtime);
                idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
            }
            // Smoker jobs never die on restart/unload: reattach + restore snapshots losslessly.
            for (SmokerJobRow job : database.listAllSmokerJobs()) {
                StationRuntime runtime = runtimesById.get(job.stationId());
                if (runtime != null && runtime.utensil == UtensilType.SMOKER_HEARTH) {
                    runtime.smokerJob = job;
                    restoreSmokerState(runtime, job);
                }
            }
            loadedSuccessfully = true;
            loadGeneration++;
        } catch (SQLException ex) {
            loadedSuccessfully = false;
            plugin.getLogger().log(Level.WARNING, "Failed to load placed_stations from database", ex);
        }
        for (StationRuntime runtime : new ArrayList<>(runtimesById.values())) {
            World world = plugin.getServer().getWorld(runtime.row.world());
            if (world != null && world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                syncLoadedStation(world, runtime);
            }
        }
        if (tickTask == null) {
            tickTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (StationRuntime runtime : new ArrayList<>(runtimesById.values())) {
            if (runtime.smokerJob != null) {
                // Aging continues across restarts: keep the DB job, drop visuals only.
                removeVisualsOnly(runtime);
            } else {
                // R4-P1-3: onShutdown=true — runtimes are cleared and the DB is
                // closed right after stop(), so a failed SQLite batch must be
                // rescued to the fsync DurabilityJournal (same stable ids)
                // BEFORE any in-memory state is discarded.
                refundUnfinishedIngredients(runtime, null, true);
                removeVisualsOnly(runtime);
            }
        }
        cleanupOrphanEntitiesInLoadedWorlds();
        runtimesById.clear();
        idByPos.clear();
    }

    public int countLoadedVisualEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, Interaction.class, TextDisplay.class)) {
                if (isStationRelatedEntity(entity)) {
                    count++;
                }
            }
        }
        return count;
    }

    public int clearAllStations() {
        List<StationRuntime> snapshot = new ArrayList<>(runtimesById.values());
        int removed = 0;
        for (StationRuntime runtime : snapshot) {
            if (removeStationRuntime(runtime, null, false, true, true)) {
                removed++;
            }
        }
        cleanupOrphanEntitiesInLoadedWorlds();
        return removed;
    }

    public int activeStationCount() {
        return runtimesById.size();
    }

    public int activeSmokerJobCount() {
        int count = 0;
        for (StationRuntime runtime : runtimesById.values()) {
            if (runtime.smokerJob != null) {
                count++;
            }
        }
        return count;
    }

    /** Admin fast-forward: DB {@code started_at_ms -= seconds*1000} + in-memory runtime sync. */
    public int fastForwardAllSmokers(long seconds) {
        long deltaMs = Math.max(0L, seconds) * 1000L;
        int updated = 0;
        try {
            updated = database.fastForwardAll(deltaMs);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to fast-forward smoker jobs", ex);
        }
        if (deltaMs > 0L) {
            for (StationRuntime runtime : runtimesById.values()) {
                if (runtime.smokerJob != null) {
                    SmokerJobRow job = runtime.smokerJob;
                    runtime.smokerJob = new SmokerJobRow(
                            job.stationId(), job.ownerUuid(), job.ownerName(), job.ingredientsJson(),
                            job.seasoningsJson(), job.fishJson(), job.rankLevel(),
                            job.startedAtMs() - deltaMs);
                }
            }
        }
        return updated;
    }

    public Optional<String> resolveStationId(Entity entity) {
        if (!isStationRelatedEntity(entity)) {
            return Optional.empty();
        }
        String id = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? Optional.empty() : Optional.of(id);
    }

    /** Finds a station by its support-block coordinates. */
    public Optional<PlacedStationRow> findStationAt(World world, int x, int y, int z) {
        if (world == null) {
            return Optional.empty();
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        if (id == null) {
            return Optional.empty();
        }
        StationRuntime runtime = runtimesById.get(id);
        return runtime == null ? Optional.empty() : Optional.of(runtime.row);
    }

    /**
     * B-304: 広場公共設備シード用の冪等登録。既存ランタイムがあればビジュアルのみ同期し、
     * 無ければ DB 行（呼び出し側で保存確定済み）からランタイム＋3Dビジュアルを生成する。
     * 同一座標に別 ID のランタイムがある場合は上書きせず {@code false}。
     */
    public boolean registerPublicStation(PlacedStationRow row, World world) {
        if (row == null || world == null) {
            return false;
        }
        BlockPosKey posKey = new BlockPosKey(row.world(), row.x(), row.y(), row.z());
        String existingId = idByPos.get(posKey);
        if (existingId != null && !existingId.equals(row.id())) {
            return false;
        }
        StationRuntime runtime = runtimesById.get(row.id());
        if (runtime == null) {
            UtensilType utensil = row.station()
                    .flatMap(UtensilType::byStation)
                    .orElse(null);
            if (utensil == null || utensil == UtensilType.IRON_SKILLET) {
                return false;
            }
            runtime = new StationRuntime(row, utensil);
            runtimesById.put(row.id(), runtime);
            idByPos.put(posKey, row.id());
        }
        ensureVisuals(world, runtime);
        return true;
    }

    /** B-243a QoL bridge pure reads. */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public long loadGeneration() {
        return loadGeneration;
    }

    /** Pure read: the player owns a station runtime that is in a minigame/cooking session. */
    public boolean isPlayerMinigaming(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (StationRuntime runtime : runtimesById.values()) {
            if (playerId.equals(runtime.state.ownerUuid())
                    && (runtime.isCookingMinigame()
                            || runtime.cuttingSession != null
                            || runtime.stoneSession != null
                            || runtime.cafeSession != null)) {
                return true;
            }
        }
        return false;
    }

    public boolean isMinigameCooking(String stationId) {
        StationRuntime runtime = runtimesById.get(stationId);
        return runtime != null && runtime.isCookingMinigame();
    }

    public boolean hasSmokerJob(String stationId) {
        StationRuntime runtime = runtimesById.get(stationId);
        return runtime != null && runtime.smokerJob != null;
    }

    public boolean canPlayerBreak(Player player, Block supportBlock) {
        if (player == null || supportBlock == null) {
            return true;
        }
        Optional<PlacedStationRow> rowOpt = findStationAt(
                supportBlock.getWorld(), supportBlock.getX(), supportBlock.getY(), supportBlock.getZ());
        if (rowOpt.isEmpty()) {
            return true;
        }
        // B-304: 広場公共設備は一般プレイヤー（OP含む）の破壊・回収対象外。
        if (isPlazaOwnedStation(rowOpt.get())) {
            return false;
        }
        if (player.isOp() || player.hasPermission("fugu.cooking.admin")) {
            return true;
        }
        if (!player.getUniqueId().toString().equals(rowOpt.get().ownerUuid())) {
            return false;
        }
        StationRuntime runtime = runtimesById.get(rowOpt.get().id());
        if (runtime != null && !runtime.state.isEmpty() && runtime.state.ownerUuid() != null
                && !player.getUniqueId().equals(runtime.state.ownerUuid())) {
            return false;
        }
        return true;
    }

    /**
     * Places a new utensil station on top of {@code supportBlock} (solid, air above,
     * never cauldron/campfire), enforcing region protection and the per-type cap.
     */
    public boolean placeStation(Player player, Block supportBlock, UtensilType utensil, EquipmentSlot hand) {
        if (player == null || supportBlock == null || utensil == null
                || utensil == UtensilType.IRON_SKILLET) {
            return false;
        }
        World world = supportBlock.getWorld();
        Block above = supportBlock.getRelative(BlockFace.UP);
        ItemStack held = hand == null ? null : player.getInventory().getItem(hand);
        if (!CookingRegionGuard.canPlace(player, above, supportBlock, held, hand)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("保護領域のため、ここには設置できません", NamedTextColor.RED));
            return false;
        }
        Material supportType = supportBlock.getType();
        if (supportType == Material.WATER_CAULDRON || supportType == Material.CAULDRON
                || supportType == Material.CAMPFIRE || supportType == Material.SOUL_CAMPFIRE) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("大釜や焚き火の上には設置できません", NamedTextColor.RED));
            return false;
        }
        if (!supportType.isSolid()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("固体ブロックの上面にのみ設置できます", NamedTextColor.RED));
            return false;
        }
        if (!above.getType().isAir()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("設置する場所の上が空いていません", NamedTextColor.RED));
            return false;
        }
        BlockPosKey posKey = keyOf(supportBlock);
        if (idByPos.containsKey(posKey) || overlapsExisting(world, supportBlock, above)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("その場所にはすでに器具・大皿・作物があります", NamedTextColor.RED));
            return false;
        }
        int owned;
        try {
            owned = database.countOwnedByType(player.getUniqueId(), utensil.station());
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to count owned stations", ex);
            owned = countOwnedInMemory(player.getUniqueId(), utensil);
        }
        if (owned >= config.maxStationsPerTypePerPlayer()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    utensil.displayName() + " の設置上限（" + config.maxStationsPerTypePerPlayer()
                            + " 台）に達しています",
                    NamedTextColor.RED));
            return false;
        }

        long nowMs = System.currentTimeMillis();
        float snappedYaw = Math.round(player.getLocation().getYaw() / 90.0f) * 90.0f;
        String id = UUID.randomUUID().toString();
        PlacedStationRow row = new PlacedStationRow(
                id,
                utensil.station(),
                world.getName(),
                supportBlock.getX(),
                supportBlock.getY(),
                supportBlock.getZ(),
                snappedYaw,
                player.getUniqueId().toString(),
                nowMs);
        try {
            database.insertPlacedStation(row);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to insert placed station", ex);
            return false;
        }
        StationRuntime runtime = new StationRuntime(row, utensil);
        runtimesById.put(id, runtime);
        idByPos.put(posKey, id);
        ensureVisuals(world, runtime);

        if (player.getGameMode() != GameMode.CREATIVE && hand != null) {
            StationListener.consumeOneFromHand(player, hand);
        }
        Location fxLoc = new Location(world, row.x() + 0.5, row.y() + 1.1, row.z() + 0.5);
        world.playSound(fxLoc, Sound.BLOCK_WOOD_PLACE, 0.6f, 1.2f);
        world.spawnParticle(Particle.SMOKE, fxLoc, 6, 0.18, 0.08, 0.18, 0.01);
        ActionBarOutbox.show("FuguCooking", player, Component.text(utensil.displayName() + " を設置しました！食材を右クリックで投入しよう", NamedTextColor.GOLD));
        return true;
    }

    public boolean handleInteract(Player player, String stationId, ItemStack held, EquipmentSlot hand) {
        if (player == null || stationId == null) {
            return false;
        }
        StationRuntime runtime = runtimesById.get(stationId);
        if (runtime == null) {
            return false;
        }
        World world = plugin.getServer().getWorld(runtime.row.world());
        if (world == null) {
            return false;
        }
        long nowMs = System.currentTimeMillis();

        if (runtime.smokerJob != null) {
            return handleSmokerInteract(player, runtime, world, nowMs);
        }

        if (runtime.isCookingMinigame()) {
            if (!player.getUniqueId().equals(runtime.state.ownerUuid())) {
                ActionBarOutbox.show("FuguCooking", player, Component.text("現在この器具で調理中です…", NamedTextColor.YELLOW));
                return true;
            }
            dispatchMinigameClick(player, world, runtime, nowMs);
            return true;
        }

        if (!runtime.state.isEmpty()
                && runtime.state.ownerUuid() != null
                && !player.getUniqueId().equals(runtime.state.ownerUuid())) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("他のプレイヤーがこの器具を使用中です", NamedTextColor.RED));
            return true;
        }

        Optional<ItemTokenResolver.ResolvedItem> resolvedOpt = ItemTokenResolver.resolve(held);
        if (resolvedOpt.isPresent()) {
            ItemTokenResolver.ResolvedItem resolved = resolvedOpt.get();
            // B-251: ゲートOFF時は精錬残滓を投入・消費しない（AI創作への横滑りを防ぐ）。
            if (BossResidueTokens.isBlockedWhenBossDishesDisabled(resolved.token(), config.bossDishesEnabled())) {
                StationListener.sendBossDishGateOffWarning(player, resolved.token().japaneseName());
                return true;
            }
            // B-268: ゲートONでもレベル不足の精錬残滓は投入・消費しない。
            int harvesterLevel = BossDishLevels.harvesterChefLevel(player);
            if (BossResidueTokens.isBlockedForLevel(resolved.token(), config.bossDishesEnabled(), harvesterLevel)) {
                StationListener.sendBossDishLockedWarning(player, resolved.token(), harvesterLevel);
                return true;
            }
            if (CookingPotState.requiresFishGuard(resolved)) {
                if (!runtime.state.consumeValidPendingFishConfirm(player.getUniqueId(), resolved.token(), nowMs)) {
                    ItemStack snap = held == null ? null : held.clone();
                    if (snap != null) {
                        snap.setAmount(1);
                    }
                    runtime.state.setPendingFishConfirm(
                            player.getUniqueId(), resolved.token(), resolved.token().japaneseName(), snap, false, nowMs);
                    StationListener.sendFishConfirmWarning(player, resolved.token().japaneseName());
                    return true;
                }
            }
            if (!canAddToStation(runtime, resolved)) {
                ActionBarOutbox.show("FuguCooking", player, Component.text(
                        "器具がいっぱいです（食材最大" + MAX_MAIN_INGREDIENTS + "個・調味料最大" + MAX_SEASONINGS + "個）",
                        NamedTextColor.RED));
                return true;
            }
            boolean refundable = player.getGameMode() != GameMode.CREATIVE;
            ItemStack snapshot = held.clone();
            snapshot.setAmount(1);
            if (refundable) {
                StationListener.consumeOneFromHand(player, hand);
            }
            addIngredientToStation(runtime, world, player.getUniqueId(), resolved, snapshot, refundable);
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "投入: " + resolved.token().japaneseName()
                            + " (食材 " + runtime.state.mainIngredientCount() + "/" + MAX_MAIN_INGREDIENTS
                            + ", 調味料 " + countSeasonings(runtime) + "/" + MAX_SEASONINGS
                            + ") — 素手右クリックで調理開始",
                    NamedTextColor.AQUA));
            return true;
        }

        // Empty hand / non-ingredient: start cooking (non-sneak), or open the recipe book when empty.
        if (runtime.state.isEmpty()) {
            boolean opened = callback.onOpenRecipeBook(player, runtime.station());
            if (!opened) {
                ActionBarOutbox.show("FuguCooking", player, Component.text(
                        runtime.utensil.displayName() + " へ食材を投入してから素手右クリックで調理！", NamedTextColor.GOLD));
            }
            return true;
        }
        if (runtime.state.mainIngredientCount() == 0) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("メインの食材を1つ以上入れてください", NamedTextColor.RED));
            return true;
        }
        if (player.isSneaking()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("スニーク外右クリックで調理開始です", NamedTextColor.YELLOW));
            return true;
        }
        startCooking(player, world, runtime, nowMs);
        return true;
    }

    /** Right-click-air minigame dispatch (cutting chop / cafe step / oven pull-out). */
    public boolean handleMinigameAirClick(Player player) {
        return dispatchCookingClickForPlayer(player, false);
    }

    /** Left-click-air: only the cutting board reacts (empty swing chopping). */
    public boolean handleMinigameAirClickLeft(Player player) {
        if (player == null) {
            return false;
        }
        StationRuntime runtime = findCookingRuntimeForPlayer(player.getUniqueId());
        if (runtime == null || runtime.utensil != UtensilType.CUTTING_BOARD) {
            return false;
        }
        World world = plugin.getServer().getWorld(runtime.row.world());
        if (world == null) {
            return false;
        }
        dispatchMinigameClick(player, world, runtime, System.currentTimeMillis());
        return true;
    }

    private boolean dispatchCookingClickForPlayer(Player player, boolean leftOnly) {
        if (player == null) {
            return false;
        }
        StationRuntime runtime = findCookingRuntimeForPlayer(player.getUniqueId());
        if (runtime == null) {
            return false;
        }
        World world = plugin.getServer().getWorld(runtime.row.world());
        if (world != null) {
            dispatchMinigameClick(player, world, runtime, System.currentTimeMillis());
        }
        return true;
    }

    public void onPlayerMove(Player player, float prevPitch, float currPitch) {
        if (player == null
                || !CookingMinigameEngine.isUpwardPitchFlick(prevPitch, currPitch)) {
            return;
        }
        StationRuntime runtime = findCookingRuntimeForPlayer(player.getUniqueId());
        if (runtime == null || runtime.utensil != UtensilType.CAFE_COUNTER || runtime.cafeSession == null) {
            return;
        }
        World world = plugin.getServer().getWorld(runtime.row.world());
        if (world != null) {
            // Pitch flicks count only for cafe step 1; steps 2/3 require a right click.
            dispatchMinigameClick(player, world, runtime, System.currentTimeMillis(), true);
        }
    }

    public boolean handleShiftLeftClick(Player player, String stationId) {
        if (player == null || stationId == null || !player.isSneaking()) {
            return false;
        }
        StationRuntime runtime = runtimesById.get(stationId);
        if (runtime == null) {
            return false;
        }
        if (runtime.isCookingMinigame()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("調理中は器具を回収できません", NamedTextColor.RED));
            return true;
        }
        // B-304: 広場公共設備は回収できない（内部の支持ブロック破損処理とは別経路）。
        if (isPlazaOwnedStation(runtime.row)) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("冒険者広場の公共設備は回収できません", NamedTextColor.RED));
            return true;
        }
        boolean isOwner = player.getUniqueId().toString().equals(runtime.row.ownerUuid());
        if (!isOwner && !player.isOp() && !player.hasPermission("fugu.cooking.admin")) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("この器具は設置者本人のみ回収できます", NamedTextColor.RED));
            return true;
        }
        boolean removed = removeStationRuntime(runtime, player, true, true, true);
        if (!removed) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "保存処理に失敗しました。器具と素材は保持されています（もう一度お試しください）", NamedTextColor.RED));
            return true;
        }
        ActionBarOutbox.show("FuguCooking", player, Component.text(runtime.utensil.displayName() + " と未使用素材を回収しました", NamedTextColor.YELLOW));
        return true;
    }

    /**
     * Removes the station whose support is at (x,y,z), or whose occupied space above
     * the support is at (x,y,z) (piston/explosion into the station space).
     */
    public boolean removeStationAt(World world, int x, int y, int z, boolean dropStation) {
        if (world == null) {
            return false;
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        if (id == null) {
            id = idByPos.get(new BlockPosKey(world.getName(), x, y - 1, z));
        }
        if (id == null) {
            return false;
        }
        StationRuntime runtime = runtimesById.get(id);
        return runtime != null && removeStationRuntime(runtime, null, dropStation, true, true);
    }

    public void refundPlayerStations(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        for (StationRuntime runtime : new ArrayList<>(runtimesById.values())) {
            runtime.state.clearPendingFishConfirmFor(uuid);
            if (runtime.smokerJob != null) {
                continue; // aging job + materials persist untouched across logout
            }
            if (uuid.equals(runtime.state.ownerUuid()) && !runtime.state.isEmpty()) {
                refundUnfinishedIngredients(runtime, player);
            }
        }
    }

    public boolean clearPendingFishGuard(Player player) {
        if (player == null) {
            return false;
        }
        boolean cleared = false;
        for (StationRuntime runtime : runtimesById.values()) {
            if (runtime.state.clearPendingFishConfirmFor(player.getUniqueId())) {
                cleared = true;
            }
        }
        return cleared;
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();

        for (Entity entity : event.getEntities()) {
            if (!isStationRelatedEntity(entity)) {
                continue;
            }
            Optional<String> optId = resolveStationId(entity);
            if (optId.isEmpty() || !runtimesById.containsKey(optId.get())) {
                entity.remove();
                continue;
            }
            StationRuntime runtime = runtimesById.get(optId.get());
            UUID uuid = entity.getUniqueId();
            boolean matchesMain = uuid.equals(runtime.displayUuid)
                    || uuid.equals(runtime.interactionUuid)
                    || uuid.equals(runtime.textUuid);
            boolean matchesItem = runtime.state.displayEntityUuids().contains(uuid);
            if (!matchesMain && !matchesItem) {
                entity.remove();
            }
        }
        for (StationRuntime runtime : new ArrayList<>(runtimesById.values())) {
            if (worldName.equals(runtime.row.world())
                    && (runtime.row.x() >> 4) == cx
                    && (runtime.row.z() >> 4) == cz) {
                syncLoadedStation(world, runtime);
            }
        }
    }

    // ---- smoker ----

    private boolean handleSmokerInteract(Player player, StationRuntime runtime, World world, long nowMs) {
        SmokerJobRow job = runtime.smokerJob;
        long elapsedSec = Math.max(0L, (nowMs - job.startedAtMs()) / 1000L);
        CookingMinigameEngine.SmokerAgingLogic.SmokerStage stage = CookingMinigameEngine.SmokerAgingLogic.evaluate(
                elapsedSec, config.smokerStage1Seconds(), config.smokerStage2Seconds(), config.smokerStage3Seconds());
        boolean isOwner = player.getUniqueId().toString().equals(runtime.row.ownerUuid())
                || player.getUniqueId().toString().equals(job.ownerUuid());
        boolean canOperate = isOwner || player.isOp() || player.hasPermission("fugu.cooking.admin");

        if (player.isSneaking()) {
            if (stage == CookingMinigameEngine.SmokerAgingLogic.SmokerStage.STAGE_0_AGING) {
                if (!canOperate) {
                    ActionBarOutbox.show("FuguCooking", player, Component.text("この燻製は設置者本人のみキャンセルできます", NamedTextColor.RED));
                    return true;
                }
                boolean cancelled = cancelSmokerJob(runtime, world, player);
                if (cancelled) {
                    ActionBarOutbox.show("FuguCooking", player, Component.text("燻製を中止し、素材を全額返却しました", NamedTextColor.YELLOW));
                } else {
                    ActionBarOutbox.show("FuguCooking", player, Component.text(
                            "燻製の中止保存に失敗しました。素材は保持されています（もう一度お試しください）", NamedTextColor.RED));
                }
                return true;
            }
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    CookingMinigameEngine.SmokerAgingLogic.formatStatusLabel(stage, elapsedSec,
                            config.smokerStage1Seconds(), config.smokerStage2Seconds(), config.smokerStage3Seconds()),
                    NamedTextColor.GOLD));
            return true;
        }
        if (stage == CookingMinigameEngine.SmokerAgingLogic.SmokerStage.STAGE_0_AGING) {
            long remaining = CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(
                    elapsedSec, config.smokerStage1Seconds(), config.smokerStage2Seconds(), config.smokerStage3Seconds());
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "燻製中… あと " + remaining + " 秒（スニーク+右クリックでキャンセル＆素材返却）", NamedTextColor.YELLOW));
            return true;
        }
        if (!canOperate) {
            ActionBarOutbox.show("FuguCooking", player, Component.text("仕上がり！回収できるのは設置者本人のみです", NamedTextColor.RED));
            return true;
        }
        tryDeliverSmoker(player, runtime, world, stage, nowMs);
        return true;
    }

    private void startSmokerJob(Player player, StationRuntime runtime, World world, long nowMs) {
        int rankLevel = loadRankLevel(player.getUniqueId(), nowMs);
        runtime.rankLevel = rankLevel;
        List<String> mainB64 = new ArrayList<>();
        List<String> seasoningB64 = new ArrayList<>();
        List<String> fishIds = new ArrayList<>();
        for (CookingPotState.AddedIngredient ingredient : runtime.state.ingredients()) {
            ItemStack snapshot = ingredient.returnSnapshot();
            if (snapshot == null) {
                continue;
            }
            String b64 = encodeItem(snapshot);
            if (ingredient.isSeasoning()) {
                seasoningB64.add(b64);
            } else {
                mainB64.add(b64);
            }
        }
        for (FishBonusLogic.FishInput fish : runtime.state.fishInputs()) {
            fishIds.add(fish.fishId());
        }
        // B-304: 練習キット素材由来なら永続化ジョブへセンチネルを併記（再起動後も伝播）。
        mainB64 = appendSmokerTrialTokenIfNeeded(mainB64, runtime.state.hasTrialIngredient());
        // Chef attribution (P2-4): the job owner is the ingredient owner who started
        // this smoker job (state owner), falling back to the starting player — never
        // silently the station placer when someone else loaded the ingredients.
        UUID smokerOwnerUuid = resolveIngredientRefundOwner(
                runtime.state.ownerUuid(), player.getUniqueId());
        SmokerJobRow job = new SmokerJobRow(
                runtime.row.id(),
                smokerOwnerUuid.toString(),
                player.getName(),
                encodeB64List(mainB64),
                encodeB64List(seasoningB64),
                encodeB64List(fishIds),
                rankLevel,
                nowMs);
        try {
            database.upsertSmokerJob(job);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to persist smoker job station=" + runtime.row.id(), ex);
            ActionBarOutbox.show("FuguCooking", player, Component.text("燻製の開始保存に失敗しました", NamedTextColor.RED));
            return;
        }
        runtime.smokerJob = job;
        runtime.pendingSmokerAiFuture = null;
        runtime.pendingSmokerMatch = null;
        setDisplayModel(runtime, true);
        ensureTextDisplay(world, runtime);
        updateSmokerText(runtime, nowMs);
        Location fxLoc = stationTopLocation(world, runtime.row);
        world.playSound(fxLoc, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.8f, 0.9f);
        world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fxLoc, 8, 0.2, 0.15, 0.2, 0.02);
        ActionBarOutbox.show("FuguCooking", player, Component.text(
                "燻製開始！経過時間で段階が進みます（120秒から回収可・360秒で★3確定）", NamedTextColor.AQUA));
    }

    private boolean cancelSmokerJob(StationRuntime runtime, World world, Player actor) {
        // R2-P1-2 transactional outbox: job delete + material refund rows commit
        // in ONE transaction. Memory is cleared only after the commit succeeds;
        // on failure/0-row the runtime, smoker job and pot state stay intact for
        // a retry, and a crash after commit still leaves the refund durable in
        // pending_deliveries for the next login.
        UUID ingredientOwnerUuid = resolveIngredientOwnerUuid(runtime);
        List<ItemStack> snapshots = collectRefundSnapshots(runtime);
        if (ingredientOwnerUuid == null && !snapshots.isEmpty()) {
            plugin.getLogger().log(Level.WARNING,
                    "Cannot cancel smoker job: no ingredient owner known; keeping job station="
                            + runtime.row.id());
            return false;
        }
        List<CookingDatabase.OutboxEntry> refundEntries = toItemOutboxEntries(ingredientOwnerUuid, snapshots);
        CookingDatabase.OutboxCommitResult result;
        try {
            result = database.cancelSmokerJobToOutbox(
                    runtime.row.id(), refundEntries, System.currentTimeMillis());
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Failed to cancel smoker job to outbox; keeping job for retry station="
                            + runtime.row.id(), ex);
            return false;
        }
        if (result == null || !result.committed()) {
            plugin.getLogger().log(Level.WARNING,
                    "Smoker cancel outbox transaction committed 0 rows; keeping job for retry station="
                            + runtime.row.id());
            return false;
        }
        clearPotStateAfterOutbox(runtime);
        runtime.smokerJob = null;
        removeEntityByUuid(runtime.textUuid);
        runtime.textUuid = null;
        setDisplayModel(runtime, false);
        if (world != null) {
            Location fxLoc = stationTopLocation(world, runtime.row);
            world.playSound(fxLoc, Sound.BLOCK_FIRE_EXTINGUISH, 0.6f, 1.1f);
        }
        deliverOutboxNow(ingredientOwnerUuid, actor, result.deliveryIds());
        return true;
    }

    private void tryDeliverSmoker(
            Player player,
            StationRuntime runtime,
            World world,
            CookingMinigameEngine.SmokerAgingLogic.SmokerStage stage,
            long nowMs) {
        // B-251: ゲートOFF時は精錬残滓を含む燻製ジョブを回収・消費しない（ジョブは保持する）。
        if (BossResidueTokens.containsBlockedWhenBossDishesDisabled(runtime.state.tokens(), config.bossDishesEnabled())) {
            StationListener.sendBossDishGateOffWarning(player,
                    BossResidueTokens.firstRefinedResidueToken(runtime.state.tokens())
                            .map(t -> t.japaneseName()).orElse(""));
            return;
        }
        if (runtime.pendingSmokerAiFuture != null) {
            if (!runtime.pendingSmokerAiFuture.isDone()) {
                ActionBarOutbox.show("FuguCooking", player, Component.text("仕上げ中… AIが料理名と風味を考案中！", NamedTextColor.AQUA));
                return;
            }
            deliverSmokerResult(player, runtime, world, runtime.pendingSmokerMatch,
                    runtime.pendingSmokerFish, runtime.pendingSmokerAiFuture, runtime.pendingSmokerRank, nowMs);
            return;
        }
        // P2-4 + R2-P2-1: completion rank and AI generation/discovery/quota
        // always belong to the job starter (persisted job owner/rank), never to
        // a proxy collector (e.g. an OP). The collector only receives the dish.
        SmokerAttribution attribution = resolveSmokerAttribution(
                runtime.smokerJob, player.getUniqueId(), player.getName(), runtime.rankLevel);
        int rankLevel = attribution.rankLevel();
        // B-268: 精錬残滓を含む燻製は、料理人（ジョブ開始者）のレベルで解禁済み
        // ボス料理へ一致するときのみ回収する（AI生成で消費させない。ジョブは保持）。
        int chefLevel = BossDishLevels.harvesterChefLevel(attribution.chefUuid());
        RecipeMatcher.MatchResult match = RecipeMatcher.match(
                runtime.station(), runtime.state.tokens(), config.bossDishesEnabled(), chefLevel);
        if (BossResidueTokens.isRefinedStartBlocked(
                runtime.state.tokens(), config.bossDishesEnabled(), chefLevel, match)) {
            StationListener.sendRefinedResidueStartBlockedWarning(
                    player, runtime.state.tokens(), config.bossDishesEnabled(), chefLevel);
            return;
        }
        FishBonusLogic.FishEvaluation fishEval = FishBonusLogic.evaluate(
                runtime.state.fishInputs(), match.dish().orElse(null));
        if (match.isAiCustom()) {
            AiRecipeRequest req = AiRecipeRequest.from(runtime.station(), runtime.state.tokens(), fishEval);
            runtime.pendingSmokerAiFuture = aiRecipeService.getOrGenerateAsync(
                    attribution.chefUuid(), attribution.chefName(), req);
            runtime.pendingSmokerMatch = match;
            runtime.pendingSmokerFish = fishEval;
            runtime.pendingSmokerRank = rankLevel;
            ActionBarOutbox.show("FuguCooking", player, Component.text("仕上げ中… AIが料理名と風味を考案中！", NamedTextColor.AQUA));
            return;
        }
        deliverSmokerResult(player, runtime, world, match, fishEval, null, rankLevel, nowMs);
    }

    private void deliverSmokerResult(
            Player player,
            StationRuntime runtime,
            World world,
            RecipeMatcher.MatchResult match,
            FishBonusLogic.FishEvaluation fishEval,
            CompletableFuture<AiRecipeRecord> aiFuture,
            int rankLevel,
            long nowMs) {
        // B-251: ゲートOFF時は精錬残滓を含む燻製の完成品を作らない（ジョブは保持し、再試行表示を止める）。
        if (match != null
                && BossResidueTokens.containsBlockedWhenBossDishesDisabled(match.mainIngredients(), config.bossDishesEnabled())) {
            StationListener.sendBossDishGateOffWarning(player,
                    BossResidueTokens.firstRefinedResidueToken(match.mainIngredients())
                            .map(t -> t.japaneseName()).orElse(""));
            runtime.pendingSmokerAiFuture = null;
            runtime.pendingSmokerMatch = null;
            return;
        }
        SmokerJobRow job = runtime.smokerJob;
        long elapsedSec = job == null ? 0L : Math.max(0L, (nowMs - job.startedAtMs()) / 1000L);
        CookingMinigameEngine.SmokerAgingLogic.SmokerStage stage = CookingMinigameEngine.SmokerAgingLogic.evaluate(
                elapsedSec, config.smokerStage1Seconds(), config.smokerStage2Seconds(), config.smokerStage3Seconds());
        int successes = CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage);
        boolean forceThree = CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage);
        // P2-4 + R2-P2-1 chef attribution: quality rank is always job.rankLevel()
        // (persisted at start); even when an OP proxy-collects, the starter on
        // the job (job.ownerUuid()/job.ownerName()) stays the recorded chef for
        // dish metadata, AI discovery and XP/journal, and the collector only
        // receives the finished dish (outbox recipient).
        UUID collectorUuid = player != null ? player.getUniqueId() : null;
        String collectorName = player != null ? player.getName() : "";
        SmokerAttribution attribution = resolveSmokerAttribution(job, collectorUuid, collectorName, rankLevel);

        // B-268: 精錬残滓を含む燻製の完成品は、料理人（ジョブ開始者）のレベルで
        // 解禁済みボス料理へ一致するときのみ作る（ジョブは保持し再試行表示を止める）。
        if (match != null && BossResidueTokens.containsRefinedResidue(match.mainIngredients())) {
            int chefLevel = BossDishLevels.harvesterChefLevel(attribution.chefUuid());
            if (BossResidueTokens.isRefinedStartBlocked(
                    match.mainIngredients(), config.bossDishesEnabled(), chefLevel, match)) {
                StationListener.sendRefinedResidueStartBlockedWarning(
                        player, match.mainIngredients(), config.bossDishesEnabled(), chefLevel);
                runtime.pendingSmokerAiFuture = null;
                runtime.pendingSmokerMatch = null;
                return;
            }
        }

        // R2-P1-2 transactional outbox: the finished dish is committed to
        // pending_deliveries in the SAME transaction that deletes the job,
        // BEFORE any memory clear/feedback/callback. A crash between commit
        // and handover therefore cannot lose the dish; on failure/0-row the
        // job and memory stay intact for a retry (no duplicate after restart).
        // B-304: 燻製回収（永続化ジョブ経由含む）でも練習タグを完成品へ伝播する。
        boolean trialIngredientUsed = runtime.state.hasTrialIngredient() || smokerJobTrialUsed(job);
        StationListener.CookedDish dish = StationListener.buildCookedResult(
                config, attribution.chefUuid(), attribution.chefName(), DishStation.SMOKER_HEARTH,
                match, fishEval == null ? FishBonusLogic.FishEvaluation.NONE : fishEval, aiFuture,
                successes, false, attribution.rankLevel(), forceThree, trialIngredientUsed, player);
        Location fxLoc = stationTopLocation(world, runtime.row);
        AtomicReference<List<Long>> committedIds = new AtomicReference<>(List.of());
        boolean delivered = StationListener.deliverCookedResultWithOutbox(
                plugin, config,
                dish, callback, attribution.chefUuid(), attribution.chefName(), player, fxLoc,
                cooked -> {
                    CookingDatabase.OutboxEntry resultEntry =
                            toItemOutboxEntry(attribution.collectorUuid(), cooked.resultItem());
                    if (resultEntry == null) {
                        return false;
                    }
                    try {
                        CookingDatabase.OutboxCommitResult result = database.claimSmokerJobToOutbox(
                                runtime.row.id(), resultEntry, System.currentTimeMillis());
                        boolean committed = result != null && result.committed();
                        if (committed) {
                            committedIds.set(result.deliveryIds() == null ? List.of() : result.deliveryIds());
                        }
                        return committed;
                    } catch (SQLException ex) {
                        plugin.getLogger().log(Level.WARNING,
                                "Failed to claim smoker job to outbox; keeping job for retry station="
                                        + runtime.row.id(), ex);
                        return false;
                    }
                },
                () -> {
                    clearPotStateAfterOutbox(runtime);
                    runtime.pendingSmokerAiFuture = null;
                    runtime.pendingSmokerMatch = null;
                    runtime.smokerJob = null;
                    removeEntityByUuid(runtime.textUuid);
                    runtime.textUuid = null;
                    setDisplayModel(runtime, false);
                });
        if (!delivered) {
            plugin.getLogger().log(Level.WARNING,
                    "Smoker claim outbox transaction not committed; keeping job for retry station="
                            + runtime.row.id());
            return;
        }
        deliverOutboxNow(attribution.collectorUuid(), player, committedIds.get());
    }

    private void restoreSmokerState(StationRuntime runtime, SmokerJobRow job) {
        if (!runtime.state.isEmpty()) {
            return;
        }
        // Restored materials belong to the job starter (job.ownerUuid()), with the
        // station placer only as a fallback for legacy jobs.
        UUID ownerUuid = resolveIngredientRefundOwner(
                parseUuid(job.ownerUuid()), parseUuid(runtime.row.ownerUuid()));
        if (ownerUuid != null) {
            runtime.state.setOwnerUuid(ownerUuid);
        }
        runtime.rankLevel = job.rankLevel();
        List<ItemStack> restored = new ArrayList<>();
        restored.addAll(decodeB64List(job.ingredientsJson()));
        restored.addAll(decodeB64List(job.seasoningsJson()));
        for (ItemStack stack : restored) {
            ItemTokenResolver.resolve(stack).ifPresent(resolved ->
                    runtime.state.addIngredient(resolved, stack, true, null));
        }
        // B-304: センチネル／スナップショット PDC のどちら由来でも復元する。
        runtime.state.restoreTrialIngredientUsed(smokerJobTrialUsed(job));
    }

    private void updateSmokerText(StationRuntime runtime, long nowMs) {
        if (runtime.smokerJob == null) {
            return;
        }
        TextDisplay text = findEntity(runtime.textUuid, TextDisplay.class);
        if (text == null || !text.isValid()) {
            return;
        }
        long elapsedSec = Math.max(0L, (nowMs - runtime.smokerJob.startedAtMs()) / 1000L);
        String label = CookingMinigameEngine.SmokerAgingLogic.formatStatusLabel(
                elapsedSec, config.smokerStage1Seconds(), config.smokerStage2Seconds(), config.smokerStage3Seconds());
        text.text(Component.text(label, NamedTextColor.GOLD));
    }

    // ---- ordinary cooking ----

    private void startCooking(Player player, World world, StationRuntime runtime, long nowMs) {
        // B-251: ゲートOFF時は精錬残滓を含む状態で調理・燻製を開始しない（食材は器具に残す）。
        if (BossResidueTokens.containsBlockedWhenBossDishesDisabled(runtime.state.tokens(), config.bossDishesEnabled())) {
            StationListener.sendBossDishGateOffWarning(player,
                    BossResidueTokens.firstRefinedResidueToken(runtime.state.tokens())
                            .map(t -> t.japaneseName()).orElse(""));
            return;
        }
        // B-268: 精錬残滓を含む場合は解禁済みボス料理への一致が必須（AI創作で消費させない）。
        // 判定プレイヤーは食材の投入者（state.ownerUuid）、無ければ開始プレイヤー。
        UUID chefUuidForLevel = resolveIngredientRefundOwner(runtime.state.ownerUuid(), player.getUniqueId());
        int harvesterLevel = BossDishLevels.harvesterChefLevel(chefUuidForLevel);
        DishStation station = runtime.station();
        RecipeMatcher.MatchResult match = RecipeMatcher.match(
                station, runtime.state.tokens(), config.bossDishesEnabled(), harvesterLevel);
        if (BossResidueTokens.isRefinedStartBlocked(
                runtime.state.tokens(), config.bossDishesEnabled(), harvesterLevel, match)) {
            StationListener.sendRefinedResidueStartBlockedWarning(
                    player, runtime.state.tokens(), config.bossDishesEnabled(), harvesterLevel);
            return;
        }
        if (runtime.utensil == UtensilType.SMOKER_HEARTH) {
            startSmokerJob(player, runtime, world, nowMs);
            return;
        }
        FishBonusLogic.FishEvaluation fishEval = FishBonusLogic.evaluate(
                runtime.state.fishInputs(), match.dish().orElse(null));
        CompletableFuture<AiRecipeRecord> aiFuture = null;
        if (match.isAiCustom()) {
            AiRecipeRequest req = AiRecipeRequest.from(station, runtime.state.tokens(), fishEval);
            aiFuture = aiRecipeService.getOrGenerateAsync(player.getUniqueId(), player.getName(), req);
        }
        int rankLevel = 1;
        boolean minigameEnabled = true;
        try {
            CookingDatabase.ProfileRow profile = database.getOrCreateProfile(player.getUniqueId(), nowMs);
            rankLevel = profile.rankLevel();
            minigameEnabled = profile.minigameEnabled();
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load profile for station cook", ex);
        }
        runtime.state.beginCooking(
                player.getUniqueId(), player.getName(), nowMs, false, match, fishEval, aiFuture);
        runtime.rankLevel = rankLevel;
        runtime.instantMode = !minigameEnabled;
        runtime.tickCounter = 0L;
        runtime.cuttingSession = null;
        runtime.stoneSession = null;
        runtime.cafeSession = null;
        if (!runtime.instantMode) {
            switch (station) {
                case CUTTING_BOARD -> runtime.cuttingSession = new CookingMinigameEngine.CuttingBoardSession();
                case STONE_OVEN -> runtime.stoneSession = new CookingMinigameEngine.StoneOvenSession();
                case CAFE_COUNTER -> runtime.cafeSession = new CookingMinigameEngine.CafeCounterSession();
                default -> {
                }
            }
        }
        setDisplayModel(runtime, true);
        Location fxLoc = stationTopLocation(world, runtime.row);
        switch (station) {
            case CUTTING_BOARD -> {
                world.playSound(fxLoc, Sound.BLOCK_WOOD_HIT, 0.7f, 1.2f);
                ActionBarOutbox.show("FuguCooking", player, Component.text("リズム切りの合図に合わせて右クリック（または左クリック空振り）！", NamedTextColor.GOLD));
            }
            case STONE_OVEN -> {
                world.playSound(fxLoc, Sound.BLOCK_FIRE_EXTINGUISH, 0.5f, 1.4f);
                ActionBarOutbox.show("FuguCooking", player, Component.text("焼き色が黄金帯に入ったら右クリックで取り出そう！", NamedTextColor.GOLD));
            }
            case CAFE_COUNTER -> {
                world.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, 1.3f);
                ActionBarOutbox.show("FuguCooking", player, Component.text("シェイク→クリーム→仕上げの合図で右クリック！", NamedTextColor.GOLD));
            }
            default -> {
            }
        }
    }

    private void dispatchMinigameClick(Player player, World world, StationRuntime runtime, long nowMs) {
        dispatchMinigameClick(player, world, runtime, nowMs, false);
    }

    private void dispatchMinigameClick(
            Player player, World world, StationRuntime runtime, long nowMs, boolean fromPitchFlick) {
        if (!runtime.state.isCooking()) {
            return;
        }
        long elapsed = Math.max(0L, nowMs - runtime.state.startedAtMs());
        Location fxLoc = stationTopLocation(world, runtime.row);
        switch (runtime.station()) {
            case CUTTING_BOARD -> {
                if (runtime.cuttingSession != null && runtime.cuttingSession.registerChop(elapsed)) {
                    world.playSound(fxLoc, Sound.BLOCK_WOOD_HIT, 0.85f, 1.1f);
                    world.playSound(fxLoc, Sound.ENTITY_SHEEP_SHEAR, 0.6f, 1.3f);
                    world.spawnParticle(Particle.CRIT, fxLoc, 4, 0.15, 0.08, 0.15, 0.02);
                }
            }
            case STONE_OVEN -> {
                if (runtime.stoneSession != null) {
                    runtime.stoneSession.pullOut(elapsed);
                    completeStationCooking(player, world, runtime);
                }
            }
            case CAFE_COUNTER -> {
                if (runtime.cafeSession != null
                        && runtime.cafeSession.registerStep(elapsed, fromPitchFlick)) {
                    world.playSound(fxLoc, Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.25f);
                    world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 4, 0.15, 0.08, 0.15, 0.01);
                }
            }
            default -> {
            }
        }
    }

    private boolean awaitingAi(Player owner, StationRuntime runtime) {
        CompletableFuture<AiRecipeRecord> future = runtime.state.aiFuture();
        if (future != null && !future.isDone()) {
            ActionBarOutbox.show("FuguCooking", owner, Component.text("仕上げ中… AIが料理名と風味を考案中！", NamedTextColor.AQUA));
            return true;
        }
        return false;
    }

    private void completeStationCooking(Player player, World world, StationRuntime runtime) {
        // B-304: クリア前に練習素材使用を捕捉する（フラグ自体は reset まで保持される）。
        boolean trialIngredientUsed = runtime.state.hasTrialIngredient();
        removeIngredientDisplays(runtime.state);
        runtime.state.clearIngredients();
        RecipeMatcher.MatchResult match = runtime.state.matchResult();
        FishBonusLogic.FishEvaluation fishEval = runtime.state.fishEvaluation();
        CompletableFuture<AiRecipeRecord> aiFuture = runtime.state.aiFuture();
        int successes;
        if (runtime.instantMode) {
            successes = 1;
        } else {
            successes = switch (runtime.station()) {
                case CUTTING_BOARD -> runtime.cuttingSession == null ? 0 : runtime.cuttingSession.successes();
                case STONE_OVEN -> runtime.stoneSession == null ? 0 : runtime.stoneSession.successes();
                case CAFE_COUNTER -> runtime.cafeSession == null ? 0 : runtime.cafeSession.successes();
                default -> 0;
            };
        }
        int rankLevel = runtime.rankLevel;
        runtime.state.resetCookingState();
        runtime.cuttingSession = null;
        runtime.stoneSession = null;
        runtime.cafeSession = null;
        runtime.instantMode = false;
        setDisplayModel(runtime, false);

        Location fxLoc = stationTopLocation(world, runtime.row);
        StationListener.deliverCookedResult(
                plugin,
                config, callback, player, runtime.station(), fxLoc,
                match, fishEval, aiFuture, successes, false, rankLevel, false, trialIngredientUsed);
    }

    // ---- tick ----

    private void tick() {
        long nowMs = System.currentTimeMillis();
        for (StationRuntime runtime : new ArrayList<>(runtimesById.values())) {
            World world = plugin.getServer().getWorld(runtime.row.world());
            if (world == null || !world.isChunkLoaded(runtime.row.x() >> 4, runtime.row.z() >> 4)) {
                continue;
            }
            Block support = world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z());
            if (!isValidSupport(support)) {
                removeStationRuntime(runtime, null, true, true, true);
                continue;
            }
            runtime.tickCounter++;

            if (runtime.smokerJob != null) {
                if (runtime.tickCounter % 20L == 0L) {
                    ensureTextDisplay(world, runtime);
                    updateSmokerText(runtime, nowMs);
                }
                if (runtime.pendingSmokerAiFuture != null && runtime.pendingSmokerAiFuture.isDone()) {
                    // Auto-delivery: collector and chef are both the job starter
                    // (job.ownerUuid()), and the rank stays job.rankLevel().
                    SmokerAttribution attribution = resolveSmokerAttribution(
                            runtime.smokerJob, null, null, runtime.pendingSmokerRank);
                    UUID jobOwnerUuid = attribution.chefUuid();
                    Player owner = jobOwnerUuid == null ? null : plugin.getServer().getPlayer(jobOwnerUuid);
                    if (owner != null && owner.isOnline()) {
                        runtime.pendingSmokerRank = attribution.rankLevel();
                        deliverSmokerResult(owner, runtime, world, runtime.pendingSmokerMatch,
                                runtime.pendingSmokerFish, runtime.pendingSmokerAiFuture,
                                attribution.rankLevel(), nowMs);
                    }
                }
                continue;
            }
            if (!runtime.isCookingMinigame()) {
                continue;
            }
            Player owner = plugin.getServer().getPlayer(runtime.state.ownerUuid());
            if (owner == null || !owner.isOnline()) {
                refundUnfinishedIngredients(runtime, null);
                continue;
            }
            long elapsed = Math.max(0L, nowMs - runtime.state.startedAtMs());
            if (runtime.instantMode) {
                if (elapsed < INSTANT_MODE_MS) {
                    ActionBarOutbox.show("FuguCooking", owner, Component.text("仕上げ中…（簡略化モード）", NamedTextColor.GOLD));
                    continue;
                }
                if (awaitingAi(owner, runtime)) {
                    continue;
                }
                completeStationCooking(owner, world, runtime);
                continue;
            }
            boolean done = switch (runtime.station()) {
                case CUTTING_BOARD -> runtime.cuttingSession != null && runtime.cuttingSession.tick(elapsed);
                case STONE_OVEN -> runtime.stoneSession != null && runtime.stoneSession.tick(elapsed);
                case CAFE_COUNTER -> runtime.cafeSession != null && runtime.cafeSession.tick(elapsed);
                default -> false;
            };
            if (!done) {
                String bar = switch (runtime.station()) {
                    case CUTTING_BOARD -> runtime.cuttingSession == null ? "" : runtime.cuttingSession.renderActionBar(elapsed);
                    case STONE_OVEN -> runtime.stoneSession == null ? "" : runtime.stoneSession.renderActionBar(elapsed);
                    case CAFE_COUNTER -> runtime.cafeSession == null ? "" : runtime.cafeSession.renderActionBar(elapsed);
                    default -> "";
                };
                if (!bar.isEmpty()) {
                    ActionBarOutbox.show("FuguCooking", owner, Component.text(bar, NamedTextColor.GOLD));
                }
                if (runtime.tickCounter % 12L == 0L) {
                    Location fxLoc = stationTopLocation(world, runtime.row);
                    if (runtime.station() == DishStation.STONE_OVEN) {
                        world.spawnParticle(Particle.FLAME, fxLoc, 2, 0.15, 0.05, 0.15, 0.01);
                    }
                }
                continue;
            }
            if (awaitingAi(owner, runtime)) {
                continue;
            }
            completeStationCooking(owner, world, runtime);
        }
    }

    // ---- removal / refunds ----

    private boolean removeStationRuntime(
            StationRuntime runtime, Player actor, boolean dropStation, boolean deleteFromDb, boolean refundMaterials) {
        if (!deleteFromDb) {
            // Legacy in-memory removal only (no DB row exists to transact against).
            runtimesById.remove(runtime.row.id());
            idByPos.remove(new BlockPosKey(runtime.row.world(), runtime.row.x(), runtime.row.y(), runtime.row.z()));
            if (refundMaterials) {
                refundUnfinishedIngredients(runtime, actor);
            } else {
                clearPotStateAfterOutbox(runtime);
            }
            runtime.smokerJob = null;
            removeVisualsOnly(runtime);
            if (dropStation && runtime.utensil != null) {
                handUtensilAfterLegacyRemoval(runtime, actor);
            }
            return true;
        }

        // R2-P1-2 transactional outbox: station+job delete and ALL returns
        // (loaded materials to the ingredient owner, utensil body to the
        // station placer) commit in ONE transaction. On failure/0-row the
        // station, visuals, job and maps stay fully intact for a retry — there
        // is deliberately NO natural-drop fallback (unloaded stations included).
        UUID ingredientOwnerUuid = resolveIngredientOwnerUuid(runtime);
        UUID stationOwnerUuid = parseUuid(runtime.row.ownerUuid());
        List<ItemStack> snapshots = refundMaterials ? collectRefundSnapshots(runtime) : List.of();
        if (refundMaterials && ingredientOwnerUuid == null && !snapshots.isEmpty()) {
            plugin.getLogger().log(Level.WARNING,
                    "Cannot remove station: no ingredient owner known; keeping station intact station="
                            + runtime.row.id());
            notifyRemovalFailed(actor);
            return false;
        }
        List<CookingDatabase.OutboxEntry> outboxEntries = new ArrayList<>();
        outboxEntries.addAll(toItemOutboxEntries(ingredientOwnerUuid, snapshots));
        if (dropStation && runtime.utensil != null) {
            CookingDatabase.OutboxEntry utensilEntry = toUtensilOutboxEntry(stationOwnerUuid, runtime.utensil);
            if (utensilEntry != null) {
                outboxEntries.add(utensilEntry);
            }
        }
        CookingDatabase.OutboxCommitResult result;
        try {
            result = database.removeStationAndJobToOutbox(
                    runtime.row.id(), List.copyOf(outboxEntries), System.currentTimeMillis());
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Failed to remove station to outbox; keeping runtime intact station="
                            + runtime.row.id(), ex);
            notifyRemovalFailed(actor);
            return false;
        }
        if (result == null || !result.committed()) {
            plugin.getLogger().log(Level.WARNING,
                    "Station removal outbox transaction committed 0 rows; keeping runtime intact station="
                            + runtime.row.id());
            notifyRemovalFailed(actor);
            return false;
        }
        runtimesById.remove(runtime.row.id());
        idByPos.remove(new BlockPosKey(runtime.row.world(), runtime.row.x(), runtime.row.y(), runtime.row.z()));
        clearPotStateAfterOutbox(runtime); // items are durable in the outbox now; never re-deliver here
        runtime.smokerJob = null;
        removeVisualsOnly(runtime);
        if (refundMaterials) {
            deliverOutboxNow(ingredientOwnerUuid, actor, result.deliveryIds());
        }
        if (dropStation && !Objects.equals(stationOwnerUuid, ingredientOwnerUuid)) {
            deliverOutboxNow(stationOwnerUuid, actor, result.deliveryIds());
        }
        return true;
    }

    private void notifyRemovalFailed(Player actor) {
        if (actor != null) {
            ActionBarOutbox.show("FuguCooking", actor, Component.text(
                    "器具回収の保存処理に失敗しました。器具と素材は保持されています（もう一度お試しください）",
                    NamedTextColor.RED));
        }
    }

    /** Online station owner gets the utensil directly; offline owners get a durable pending row (never a drop). */
    private void handUtensilAfterLegacyRemoval(StationRuntime runtime, Player actor) {
        ItemStack utensilItem = CookingItems.createUtensil(runtime.utensil, 1);
        UUID stationOwnerUuid = parseUuid(runtime.row.ownerUuid());
        if (stationOwnerUuid != null) {
            Player target = resolveDeliverTarget(stationOwnerUuid, actor);
            if (target == null) {
                Player online = plugin.getServer().getPlayer(stationOwnerUuid);
                if (online != null && stationOwnerUuid.equals(online.getUniqueId())) {
                    target = online;
                }
            }
            if (target != null && target.isOnline()) {
                StationListener.giveOrDrop(target, utensilItem);
                return;
            }
            persistPendingStacks(runtime, stationOwnerUuid, List.of(utensilItem), false);
            return;
        }
        if (actor != null && actor.isOnline()) {
            StationListener.giveOrDrop(actor, utensilItem);
        }
    }

    private void deliverOutboxNow(UUID recipientUuid, Player actor, List<Long> committedIds) {
        if (immediateOutboxDeliverer == null || recipientUuid == null) {
            return;
        }
        Player online;
        try {
            online = plugin.getServer().getPlayer(recipientUuid);
        } catch (RuntimeException ex) {
            return;
        }
        if (online == null || !recipientUuid.equals(online.getUniqueId()) || !online.isOnline()) {
            return;
        }
        Set<String> suppressedIds = suppressedOutboxRowIdsFor(
                recipientUuid, actor == null ? null : actor.getUniqueId(), committedIds);
        try {
            immediateOutboxDeliverer.accept(online, suppressedIds);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Immediate outbox delivery failed for " + recipientUuid
                            + " (rows stay pending for next login)", ex);
        }
    }

    /**
     * Ingredient-material owner: the loader ({@code state.ownerUuid}, or the
     * smoker job starter for aging snapshots), falling back to the station
     * placer only when no loader is known (P1-2 / R2-P2-1).
     */
    private UUID resolveIngredientOwnerUuid(StationRuntime runtime) {
        UUID owner = resolveIngredientRefundOwner(
                runtime.state.ownerUuid(),
                runtime.smokerJob != null ? parseUuid(runtime.smokerJob.ownerUuid()) : null);
        return resolveIngredientRefundOwner(owner, parseUuid(runtime.row.ownerUuid()));
    }

    /** Refundable snapshots still held by the pot; falls back to the persisted smoker-job JSON when state was lost (unload). */
    private List<ItemStack> collectRefundSnapshots(StationRuntime runtime) {
        List<ItemStack> refunds = runtime.state.refundSnapshots();
        if (!refunds.isEmpty() || runtime.smokerJob == null) {
            return refunds;
        }
        List<ItemStack> out = new ArrayList<>();
        out.addAll(decodeB64List(runtime.smokerJob.ingredientsJson()));
        out.addAll(decodeB64List(runtime.smokerJob.seasoningsJson()));
        return out;
    }

    /** Clears pot/minigame/memory state after the items were made durable elsewhere (outbox or pending rows). */
    private void clearPotStateAfterOutbox(StationRuntime runtime) {
        removeIngredientDisplays(runtime.state);
        runtime.state.clearIngredients();
        runtime.state.clearPendingFishConfirm();
        runtime.state.resetCookingState();
        runtime.cuttingSession = null;
        runtime.stoneSession = null;
        runtime.cafeSession = null;
        runtime.instantMode = false;
        runtime.pendingSmokerAiFuture = null;
        runtime.pendingSmokerMatch = null;
        // R3-P1-2: the refund batch is durable now — the next refund generation
        // must mint a fresh batch key (this is the ONLY place the key is cleared).
        runtime.pendingRefundBatchKey = null;
    }

    /**
     * Persists stacks as offline {@code item_b64:} pending deliveries addressed
     * to exactly {@code ownerUuid} (R3-P1-2): all entries go through ONE atomic
     * batch insert under the runtime's stable {@code pendingRefundBatchKey}, so a
     * failure rolls back the whole batch (no durable prefix) and every retry —
     * tick, quit or stop — reuses the same batch key with zero duplication and
     * zero growth. Returns false on failure; callers keep pot state and retry
     * rather than dropping anything naturally.
     */
    private boolean persistPendingStacks(
            StationRuntime runtime, UUID ownerUuid, List<ItemStack> stacks, boolean onShutdown) {
        List<CookingDatabase.OutboxEntry> entries = toItemOutboxEntries(ownerUuid, stacks);
        if (entries.isEmpty()) {
            return true;
        }
        String batchKey;
        if (runtime != null) {
            if (runtime.pendingRefundBatchKey == null) {
                runtime.pendingRefundBatchKey =
                        "refund:" + runtime.row.id() + ":" + UUID.randomUUID();
            }
            batchKey = runtime.pendingRefundBatchKey;
        } else {
            batchKey = "refund:unknown:" + UUID.randomUUID();
        }
        return persistPendingRefundBatchWithShutdownFallback(
                database,
                batchKey,
                entries,
                System.currentTimeMillis(),
                onShutdown,
                msg -> plugin.getLogger().log(Level.WARNING, msg));
    }

    private void refundUnfinishedIngredients(StationRuntime runtime, Player preferredRecipient) {
        refundUnfinishedIngredients(runtime, preferredRecipient, false);
    }

    private void refundUnfinishedIngredients(
            StationRuntime runtime, Player preferredRecipient, boolean onShutdown) {
        // P1-2 owner separation + R2-P1-2 §4: online owners receive directly;
        // offline owners get durable pending rows. If the pending insert fails
        // the pot state is KEPT for a later retry — materials are never lost
        // to a natural drop (unloaded chunks included). The preferred
        // recipient is honoured only when it is exactly the resolved owner.
        UUID ingredientOwnerUuid = resolveIngredientOwnerUuid(runtime);
        List<ItemStack> refunds = collectRefundSnapshots(runtime);
        if (refunds.isEmpty()) {
            clearPotStateAfterOutbox(runtime);
            if (runtime.smokerJob == null) {
                setDisplayModel(runtime, false);
            }
            return;
        }
        if (ingredientOwnerUuid != null) {
            Player target = resolveDeliverTarget(ingredientOwnerUuid, preferredRecipient);
            if (target == null) {
                Player online = plugin.getServer().getPlayer(ingredientOwnerUuid);
                if (online != null && ingredientOwnerUuid.equals(online.getUniqueId())) {
                    target = online;
                }
            }
            if (target != null && target.isOnline()) {
                for (ItemStack item : refunds) {
                    StationListener.giveOrDrop(target, item);
                }
                clearPotStateAfterOutbox(runtime);
                if (runtime.smokerJob == null) {
                    setDisplayModel(runtime, false);
                }
                return;
            }
            if (!persistPendingStacks(runtime, ingredientOwnerUuid, refunds, onShutdown)) {
                plugin.getLogger().log(Level.WARNING,
                        "Offline refund insert failed for " + ingredientOwnerUuid + " station="
                                + runtime.row.id() + "; keeping pot state for retry (no natural drop)");
                return;
            }
            clearPotStateAfterOutbox(runtime);
            if (runtime.smokerJob == null) {
                setDisplayModel(runtime, false);
            }
            return;
        }
        if (preferredRecipient != null && preferredRecipient.isOnline()) {
            for (ItemStack item : refunds) {
                StationListener.giveOrDrop(preferredRecipient, item);
            }
            clearPotStateAfterOutbox(runtime);
            if (runtime.smokerJob == null) {
                setDisplayModel(runtime, false);
            }
        } else {
            plugin.getLogger().log(Level.WARNING,
                    "No ingredient owner known for station=" + runtime.row.id()
                            + "; keeping pot state for retry");
        }
    }

    // ---- visuals ----

    private void syncLoadedStation(World world, StationRuntime runtime) {
        Block support = world.getBlockAt(runtime.row.x(), runtime.row.y(), runtime.row.z());
        if (!isValidSupport(support)) {
            removeStationRuntime(runtime, null, true, true, true);
            return;
        }
        ensureVisuals(world, runtime);
        if (runtime.smokerJob != null) {
            setDisplayModel(runtime, true);
            ensureTextDisplay(world, runtime);
            updateSmokerText(runtime, System.currentTimeMillis());
        }
    }

    private void ensureVisuals(World world, StationRuntime runtime) {
        ItemDisplay display = findEntity(runtime.displayUuid, ItemDisplay.class);
        if (display == null || !display.isValid()) {
            display = spawnStationDisplay(world, runtime);
            runtime.displayUuid = display.getUniqueId();
        } else if (runtime.smokerJob != null || runtime.isCookingMinigame()) {
            setDisplayModel(runtime, true);
        }
        Interaction hitbox = findEntity(runtime.interactionUuid, Interaction.class);
        if (hitbox == null || !hitbox.isValid()) {
            hitbox = spawnStationInteraction(world, runtime);
            runtime.interactionUuid = hitbox.getUniqueId();
        }
        ensureIngredientDisplays(world, runtime);
    }

    private void ensureIngredientDisplays(World world, StationRuntime runtime) {
        List<CookingPotState.AddedIngredient> items = runtime.state.ingredients();
        if (items.isEmpty()) {
            return;
        }
        boolean needsRespawn = false;
        for (CookingPotState.AddedIngredient ingredient : items) {
            UUID uuid = ingredient.displayEntityUuid();
            ItemDisplay display = uuid == null ? null : findEntity(uuid, ItemDisplay.class);
            if (display == null || !display.isValid()) {
                needsRespawn = true;
                break;
            }
        }
        if (!needsRespawn) {
            repositionIngredientDisplays(world, runtime);
            return;
        }
        List<CookingPotState.AddedIngredient> snapshot = new ArrayList<>(items);
        // CookingPotState.addIngredient refuses while cooking, so capture + restore the
        // cooking session around the display-UUID rebuild (e.g. chunk reload mid-cook).
        boolean wasCooking = runtime.state.isCooking();
        UUID cookOwner = runtime.state.ownerUuid();
        String cookOwnerName = runtime.state.ownerName();
        long cookStarted = runtime.state.startedAtMs();
        boolean cookSoul = runtime.state.isSoulCampfire();
        RecipeMatcher.MatchResult cookMatch = runtime.state.matchResult();
        FishBonusLogic.FishEvaluation cookFish = runtime.state.fishEvaluation();
        CompletableFuture<AiRecipeRecord> cookFuture = runtime.state.aiFuture();
        runtime.state.clearIngredients();
        if (wasCooking) {
            runtime.state.resetCookingState();
        }
        for (CookingPotState.AddedIngredient ingredient : snapshot) {
            int idx = runtime.state.totalCount();
            ItemDisplay display = spawnIngredientDisplay(world, runtime, ingredient.returnSnapshot(), idx);
            runtime.state.addIngredient(
                    ingredient.resolved(), ingredient.returnSnapshot(), ingredient.refundable(), display.getUniqueId());
        }
        if (wasCooking && cookOwner != null && cookMatch != null) {
            runtime.state.beginCooking(cookOwner, cookOwnerName, cookStarted, cookSoul, cookMatch, cookFish, cookFuture);
        }
        repositionIngredientDisplays(world, runtime);
    }

    private void addIngredientToStation(
            StationRuntime runtime,
            World world,
            UUID ownerUuid,
            ItemTokenResolver.ResolvedItem resolved,
            ItemStack snapshot,
            boolean refundable) {
        if (runtime.state.ownerUuid() == null && ownerUuid != null) {
            runtime.state.setOwnerUuid(ownerUuid);
        }
        // B-304: 元スタックの PDC がトークン化で消える前に練習タグを捕捉する。
        if (CookingItems.hasTrialKitTag(snapshot)) {
            runtime.state.noteTrialIngredientUsed();
        }
        int idx = runtime.state.totalCount();
        ItemDisplay display = spawnIngredientDisplay(world, runtime, snapshot, idx);
        runtime.state.addIngredient(resolved, snapshot, refundable, display.getUniqueId());
        repositionIngredientDisplays(world, runtime);
        Location fxLoc = stationTopLocation(world, runtime.row);
        world.playSound(fxLoc, Sound.BLOCK_WOOD_HIT, 0.5f, 1.3f);
        world.spawnParticle(Particle.SMOKE, fxLoc, 3, 0.12, 0.04, 0.12, 0.01);
    }

    private ItemDisplay spawnStationDisplay(World world, StationRuntime runtime) {
        Location loc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 1.5, runtime.row.z() + 0.5,
                runtime.row.yaw(), 0.0f);
        boolean active = runtime.smokerJob != null || runtime.isCookingMinigame();
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(CookingItems.createDisplayModelItem(
                    active ? runtime.utensil.activeModelId() : runtime.utensil.idleModelId()));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setViewRange(1.0f);
            tagEntity(display.getPersistentDataContainer(), ENTITY_KIND_STATION, runtime.row.id());
        });
    }

    private Interaction spawnStationInteraction(World world, StationRuntime runtime) {
        Location loc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 1.0, runtime.row.z() + 0.5);
        return world.spawn(loc, Interaction.class, interaction -> {
            interaction.setInteractionWidth(0.85f);
            interaction.setInteractionHeight(0.85f);
            interaction.setResponsive(true);
            interaction.setPersistent(false);
            interaction.setInvulnerable(true);
            tagEntity(interaction.getPersistentDataContainer(), ENTITY_KIND_STATION, runtime.row.id());
        });
    }

    private ItemDisplay spawnIngredientDisplay(World world, StationRuntime runtime, ItemStack snapshot, int index) {
        Location loc = ingredientRestLocation(world, runtime.row, index);
        ItemStack visual = snapshot == null ? new ItemStack(Material.PAPER) : snapshot.clone();
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(visual);
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setViewRange(0.75f);
            display.setTransformation(flatTransformation());
            tagEntity(display.getPersistentDataContainer(), ENTITY_KIND_STATION_ITEM, runtime.row.id());
        });
    }

    private TextDisplay ensureTextDisplay(World world, StationRuntime runtime) {
        TextDisplay text = findEntity(runtime.textUuid, TextDisplay.class);
        if (text != null && text.isValid()) {
            return text;
        }
        Location loc = new Location(world, runtime.row.x() + 0.5, runtime.row.y() + 2.05, runtime.row.z() + 0.5);
        TextDisplay spawned = world.spawn(loc, TextDisplay.class, display -> {
            display.text(Component.text("燻製中…", NamedTextColor.GOLD));
            display.setBillboard(Display.Billboard.CENTER);
            display.setAlignment(TextDisplay.TextAlignment.CENTER);
            display.setShadowed(true);
            display.setSeeThrough(false);
            display.setDefaultBackground(false);
            display.setBackgroundColor(Color.fromARGB(130, 26, 26, 28));
            display.setLineWidth(200);
            display.setViewRange(0.6f);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
            tagEntity(display.getPersistentDataContainer(), ENTITY_KIND_STATION_TEXT, runtime.row.id());
        });
        runtime.textUuid = spawned.getUniqueId();
        return spawned;
    }

    private void setDisplayModel(StationRuntime runtime, boolean active) {
        ItemDisplay display = findEntity(runtime.displayUuid, ItemDisplay.class);
        if (display == null || !display.isValid() || runtime.utensil == null) {
            return;
        }
        display.setItemStack(CookingItems.createDisplayModelItem(
                active ? runtime.utensil.activeModelId() : runtime.utensil.idleModelId()));
    }

    private void repositionIngredientDisplays(World world, StationRuntime runtime) {
        List<CookingPotState.AddedIngredient> items = runtime.state.ingredients();
        for (int i = 0; i < items.size(); i++) {
            ItemDisplay display = findEntity(items.get(i).displayEntityUuid(), ItemDisplay.class);
            if (display != null && display.isValid()) {
                display.teleport(ingredientRestLocation(world, runtime.row, i));
            }
        }
    }

    private void removeVisualsOnly(StationRuntime runtime) {
        removeIngredientDisplays(runtime.state);
        removeEntityByUuid(runtime.displayUuid);
        removeEntityByUuid(runtime.interactionUuid);
        removeEntityByUuid(runtime.textUuid);
        runtime.displayUuid = null;
        runtime.interactionUuid = null;
        runtime.textUuid = null;
    }

    private void removeIngredientDisplays(CookingPotState state) {
        for (UUID uuid : state.displayEntityUuids()) {
            removeEntityByUuid(uuid);
        }
    }

    private void cleanupOrphanEntitiesInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, Interaction.class, TextDisplay.class)) {
                if (isStationRelatedEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private static Location ingredientRestLocation(World world, PlacedStationRow row, int index) {
        if (index <= 0) {
            return new Location(world, row.x() + 0.5, row.y() + 1.08, row.z() + 0.5);
        }
        double angle = index * (2.0 * Math.PI / 5.0);
        double radius = 0.16;
        return new Location(
                world,
                row.x() + 0.5 + Math.cos(angle) * radius,
                row.y() + 1.08,
                row.z() + 0.5 + Math.sin(angle) * radius);
    }

    private static Location stationTopLocation(World world, PlacedStationRow row) {
        return new Location(world, row.x() + 0.5, row.y() + 1.15, row.z() + 0.5);
    }

    private static Transformation flatTransformation() {
        return new Transformation(
                new Vector3f(0f, 0f, 0f),
                new AxisAngle4f((float) (Math.PI / 2.0), 1f, 0f, 0f),
                new Vector3f(0.32f, 0.32f, 0.32f),
                new AxisAngle4f());
    }

    // ---- helpers ----

    private boolean overlapsExisting(World world, Block supportBlock, Block above) {
        try {
            if (database.findPlacedStationAt(world.getName(), supportBlock.getX(), supportBlock.getY(), supportBlock.getZ()).isPresent()) {
                return true;
            }
            if (database.findPlacedStationAt(world.getName(), above.getX(), above.getY(), above.getZ()).isPresent()) {
                return true;
            }
            if (database.findFeastAt(world.getName(), above.getX(), above.getY(), above.getZ()).isPresent()) {
                return true;
            }
            if (database.findCropAt(world.getName(), above.getX(), above.getY(), above.getZ()).isPresent()) {
                return true;
            }
            if (database.findSkilletAt(world.getName(), supportBlock.getX(), supportBlock.getY(), supportBlock.getZ()).isPresent()) {
                return true;
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to check station overlap", ex);
            return true;
        }
        return false;
    }

    private static boolean isValidSupport(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        if (type == Material.WATER_CAULDRON || type == Material.CAULDRON
                || type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE) {
            return false;
        }
        return type.isSolid();
    }

    private StationRuntime findCookingRuntimeForPlayer(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        for (StationRuntime runtime : runtimesById.values()) {
            if (runtime.isCookingMinigame() && uuid.equals(runtime.state.ownerUuid())) {
                return runtime;
            }
        }
        return null;
    }

    private static boolean canAddToStation(StationRuntime runtime, ItemTokenResolver.ResolvedItem resolved) {
        if (resolved == null || runtime.state.isCooking() || runtime.smokerJob != null) {
            return false;
        }
        if (resolved.token().kind() == IngredientToken.Kind.SEASONING) {
            return countSeasonings(runtime) < MAX_SEASONINGS;
        }
        return runtime.state.mainIngredientCount() < MAX_MAIN_INGREDIENTS;
    }

    private static int countSeasonings(StationRuntime runtime) {
        int count = 0;
        for (CookingPotState.AddedIngredient ingredient : runtime.state.ingredients()) {
            if (ingredient.isSeasoning()) {
                count++;
            }
        }
        return count;
    }

    private int loadRankLevel(UUID playerUuid, long nowMs) {
        try {
            return database.getOrCreateProfile(playerUuid, nowMs).rankLevel();
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load profile rank", ex);
            return 1;
        }
    }

    private int countOwnedInMemory(UUID ownerUuid, UtensilType utensil) {
        int count = 0;
        for (StationRuntime runtime : runtimesById.values()) {
            if (ownerUuid.toString().equals(runtime.row.ownerUuid()) && runtime.utensil == utensil) {
                count++;
            }
        }
        return count;
    }

    private static UUID parseUuid(String raw) {
        try {
            return raw == null || raw.isBlank() ? null : UUID.fromString(raw.strip());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String encodeItem(ItemStack item) {
        ItemStack copy = item.clone();
        copy.setAmount(1);
        return Base64.getEncoder().encodeToString(copy.serializeAsBytes());
    }

    private static String encodeB64List(List<String> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(values.get(i)).append('"');
        }
        return sb.append(']').toString();
    }

    private static List<ItemStack> decodeB64List(String json) {
        List<ItemStack> out = new ArrayList<>();
        for (String b64 : decodeStringList(json)) {
            try {
                ItemStack stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(b64.strip()));
                if (stack != null && !stack.getType().isAir()) {
                    out.add(stack);
                }
            } catch (RuntimeException ignored) {
            }
        }
        return out;
    }

    private static List<String> decodeStringList(String json) {
        List<String> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        String s = json.strip();
        int i = 0;
        while (i < s.length()) {
            if (s.charAt(i) == '"') {
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < s.length() && s.charAt(i) != '"') {
                    char c = s.charAt(i++);
                    if (c == '\\' && i < s.length()) {
                        sb.append(s.charAt(i++));
                    } else {
                        sb.append(c);
                    }
                }
                i++;
                out.add(sb.toString());
            } else {
                i++;
            }
        }
        return out;
    }

    private <T extends Entity> T findEntity(UUID uuid, Class<T> type) {
        if (uuid == null) {
            return null;
        }
        Entity entity = plugin.getServer().getEntity(uuid);
        return type.isInstance(entity) ? type.cast(entity) : null;
    }

    private void removeEntityByUuid(UUID uuid) {
        if (uuid == null) {
            return;
        }
        Entity entity = plugin.getServer().getEntity(uuid);
        if (entity != null) {
            entity.remove();
        }
    }

    private static void tagEntity(PersistentDataContainer pdc, String kind, String stationId) {
        pdc.set(CookingKeys.ENTITY_KIND, PersistentDataType.STRING, kind);
        pdc.set(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING, stationId);
    }

    private static boolean isStationRelatedEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        String kind = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_KIND, PersistentDataType.STRING);
        return ENTITY_KIND_STATION.equals(kind)
                || ENTITY_KIND_STATION_ITEM.equals(kind)
                || ENTITY_KIND_STATION_TEXT.equals(kind);
    }

    private static BlockPosKey keyOf(Block block) {
        return new BlockPosKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }
}
