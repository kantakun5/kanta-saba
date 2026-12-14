package dev.fugu.map.death;

import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.map.core.death.DeathRecordStateMachine;
import dev.fugu.map.db.MapDatabase;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 死亡記録の追跡サービス（B-242b §2.3 / §3.8）。
 *
 * <p>{@link DeathRecordStateMachine} を遷移エンジンとして使い、地面アイテム実体の追跡集合・
 * デスポーン残りティック・DB 永続化を {@code fugu-map} 側で管理する。直接ドロップは
 * 一時マーカー PDC {@code fugu:tmp_death_id} をスタックへ付け、{@link ItemSpawnEvent} で
 * 即剥離してエンティティ PDC {@code fugu:death_record_id} へ移設する（スタック互換性 100%）。</p>
 *
 * <p>計数はすべて {@link DeathRecordStateMachine} 単一経路で行う。再発見実体は
 * {@code registerTrackedEntities} へ登録してから処理し、50 件プルーニングの退避は
 * {@code evictedDeathId} によりメモリと SQLite の両方から必ず削除する。起動時は
 * 全状態を {@code restoreRecord} でverbatim復元する。</p>
 */
public final class DeathTrackingService implements DeathLifecycleSpi, Listener {

    public static final String TMP_DEATH_ID_KEY = "fugu:tmp_death_id";
    public static final String DEATH_RECORD_ID_KEY = "fugu:death_record_id";
    public static final int ITEM_DESPAWN_TICKS = 6000;
    public static final long DESPAWN_BATCH_INTERVAL_MS = 10_000L;

    private static final NamespacedKey TMP_KEY = Objects.requireNonNull(NamespacedKey.fromString(TMP_DEATH_ID_KEY));
    private static final NamespacedKey DEATH_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(DEATH_RECORD_ID_KEY));

    private final JavaPlugin plugin;
    private volatile MapDatabase database;
    private final DeathRecordStateMachine machine = new DeathRecordStateMachine();
    private final Map<UUID, TrackedDeath> deathsById = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> escrowToDeath = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> entityToDeath = new ConcurrentHashMap<>();
    private final Set<UUID> despawnDirty = ConcurrentHashMap.newKeySet();
    private volatile LongSupplier nowSupplier = System::currentTimeMillis;

    private volatile boolean started;
    private BukkitTask despawnTimerTask;
    private BukkitTask despawnBatchTask;

    /** MEMO §2.3 契約コンストラクタ。plugin / database が null の場合はメモリ専用（テスト・縮退）で動作する。 */
    public DeathTrackingService(JavaPlugin plugin, MapDatabase database) {
        this.plugin = plugin;
        this.database = database;
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() {
        if (started) {
            return;
        }
        started = true;
        MapDatabase db = database;
        if (db != null) {
            try {
                restoreFromRows(db.loadAllDeathRecords());
            } catch (RuntimeException | LinkageError ignored) {
                // DB 復元失敗時は空で継続（起動自体は止めない）。
            }
        }
        // イベント登録は所有者（FuguMapPlugin）が registerEvents で行う。二重登録は
        // 拾得・除去ハンドラの二重計上に直結するため、ここでは行わない。
        if (plugin != null) {
            try {
                despawnTimerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshDespawnTimers, 20L, 20L);
                despawnBatchTask = Bukkit.getScheduler().runTaskTimer(plugin, this::flushDespawnBatch, 200L, 200L);
            } catch (RuntimeException | LinkageError ignored) {
                // スケジューラ不使用環境（テスト等）ではタイマなしに縮退。
            }
        }
    }

    public void stop() {
        if (!started) {
            return;
        }
        started = false;
        try {
            flushDespawnBatch();
        } catch (RuntimeException | LinkageError ignored) {
            // 終了時処理の失敗は握り潰す（次回起動時の DB 復元で再照合）。
        }
        if (despawnTimerTask != null) {
            despawnTimerTask.cancel();
            despawnTimerTask = null;
        }
        if (despawnBatchTask != null) {
            despawnBatchTask.cancel();
            despawnBatchTask = null;
        }
        try {
            HandlerList.unregisterAll(this);
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境では無視。
        }
    }

    /** テスト用: DB を差し替える（null 可）。 */
    void setDatabaseForTesting(MapDatabase database) {
        this.database = database;
    }

    /** テスト／運用用: 時刻供給を差し替える。 */
    void setNowSupplier(LongSupplier supplier) {
        this.nowSupplier = supplier != null ? supplier : System::currentTimeMillis;
    }

    private long nowMs() {
        try {
            return nowSupplier.getAsLong();
        } catch (RuntimeException ignored) {
            return System.currentTimeMillis();
        }
    }

    private static long currentTickSafe() {
        try {
            if (Bukkit.getServer() != null) {
                return Bukkit.getCurrentTick();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境。
        }
        return 0L;
    }

    // ---------------------------------------------------------------- queries (§2.3)

    public List<MapDatabase.DeathRecordRow> listDeaths(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        List<MapDatabase.DeathRecordRow> out = new ArrayList<>();
        for (TrackedDeath death : deathsById.values()) {
            if (playerUuid.equals(death.playerUuid)) {
                out.add(toRow(death));
            }
        }
        out.sort(Comparator.comparingLong(MapDatabase.DeathRecordRow::diedAtMs).reversed()
                .thenComparing(r -> r.deathId().toString()));
        return List.copyOf(out);
    }

    public Optional<MapDatabase.DeathRecordRow> findMostUrgentActiveDeath(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        TrackedDeath best = null;
        for (TrackedDeath death : deathsById.values()) {
            if (!playerUuid.equals(death.playerUuid) || !death.state.isActive()) {
                continue;
            }
            if (best == null || urgencyRank(death.state) < urgencyRank(best.state)
                    || (urgencyRank(death.state) == urgencyRank(best.state)
                            && death.diedAtMs < best.diedAtMs)) {
                best = death;
            }
        }
        return best == null ? Optional.empty() : Optional.of(toRow(best));
    }

    private static int urgencyRank(DeathRecordStateMachine.State state) {
        return state == DeathRecordStateMachine.State.DROPPED_ON_GROUND ? 0 : 1;
    }

    public boolean markManuallyRecovered(UUID playerUuid, UUID deathId) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(deathId, "deathId");
        TrackedDeath death = deathsById.get(deathId);
        if (death == null || !playerUuid.equals(death.playerUuid) || !death.state.isActive()) {
            return false;
        }
        ensureInMachine(death);
        Set<UUID> trackedBefore = Set.copyOf(death.tracked);
        var resolved = machine.markManuallyRecovered(deathId);
        if (resolved.isPresent()) {
            syncFromSnapshotInto(death, resolved.get());
        } else if (death.state.isActive()) {
            death.recoveredStacks += death.remainingStacks;
            death.remainingStacks = 0;
            death.remainingItems = 0;
            death.state = DeathRecordStateMachine.State.RECOVERED;
        }
        consumeTracked(death, trackedBefore);
        despawnDirty.remove(deathId);
        death.updatedAtMs = nowMs();
        persist(death);
        return true;
    }

    /** 追跡中だった実体を完全消費として記録し逆引きから外す。 */
    private void consumeTracked(TrackedDeath death, java.util.Collection<UUID> entityIds) {
        if (death == null || entityIds == null) {
            return;
        }
        for (UUID entityId : entityIds) {
            if (entityId != null) {
                death.consumedEntities.add(entityId);
                entityToDeath.remove(entityId);
            }
        }
    }

    /** 非アクティブ状態または消費済み実体への再登録・再減算を防ぐガード。 */
    private static boolean isInactiveOrConsumed(TrackedDeath death, UUID entityId) {
        return death == null || !death.state.isActive()
                || (entityId != null && death.consumedEntities.contains(entityId));
    }

    // ---------------------------------------------------------------- DeathLifecycleSpi

    @Override
    public void onDeathEscrowCreated(DeathEscrowCreatedEvent event) {
        Objects.requireNonNull(event, "event");
        UUID deathId = UUID.randomUUID();
        TrackedDeath death = new TrackedDeath(deathId, event.playerUuid(), event.worldName(),
                event.x(), event.y(), event.z(), event.cause(), event.diedAtMs());
        death.escrowId = event.escrowId();
        death.escrowExpiresAtMs = event.expiresAtMs();
        death.keyItemsJson = DeathItemSummaryExtractor.toJson(event.keyItems());
        DeathRecordStateMachine.CreateResult result;
        if (event.totalStacks() > 0) {
            result = machine.createEscrow(deathId, event.playerUuid(), event.worldName(),
                    event.x(), event.y(), event.z(), event.cause(), event.diedAtMs(),
                    currentTickSafe(), event.escrowId(), event.totalStacks(), event.totalItems());
        } else {
            result = machine.createEmptyDeath(deathId, event.playerUuid(), event.worldName(),
                    event.x(), event.y(), event.z(), event.cause(), event.diedAtMs());
        }
        if (!result.recorded()) {
            return;
        }
        result.snapshot().ifPresent(s -> syncFromSnapshotInto(death, s));
        deathsById.put(deathId, death);
        escrowToDeath.put(event.escrowId(), deathId);
        applyEviction(result);
        persist(death);
    }

    @Override
    public void onDeathEscrowDropped(DeathEscrowDroppedEvent event) {
        Objects.requireNonNull(event, "event");
        UUID deathId = escrowToDeath.get(event.escrowId());
        TrackedDeath death = deathId == null ? null : deathsById.get(deathId);
        Set<UUID> spawned = new LinkedHashSet<>(event.spawnedItemEntityIds());
        // 状態機械の制約（spawned <= droppedStacks）へ防御的に丸める。
        if (spawned.size() > event.droppedStacks()) {
            spawned = new LinkedHashSet<>(spawned.stream().limit(event.droppedStacks()).toList());
        }
        if (death == null) {
            deathId = UUID.randomUUID();
            death = new TrackedDeath(deathId, event.playerUuid(), event.worldName(),
                    event.x(), event.y(), event.z(), "escrow_dropped", event.droppedAtMs());
            death.escrowId = event.escrowId();
            death.totalStacks = event.droppedStacks();
            death.remainingStacks = event.droppedStacks();
            death.remainingItems = event.droppedItems();
            death.state = event.droppedStacks() > 0
                    ? DeathRecordStateMachine.State.DROPPED_ON_GROUND
                    : DeathRecordStateMachine.State.RECOVERED;
            if (event.droppedStacks() > 0) {
                // フォールバックでも50件上限を迂回しない（createDropped＋退避処理）。
                var created = machine.createDropped(deathId, event.playerUuid(), event.worldName(),
                        event.x(), event.y(), event.z(), "escrow_dropped", event.droppedAtMs(),
                        event.droppedStacks(), event.droppedItems(), spawned);
                if (!created.recorded()) {
                    return;
                }
                TrackedDeath fallbackDeath = death;
                created.snapshot().ifPresent(s -> syncFromSnapshotInto(fallbackDeath, s));
                deathsById.put(deathId, death);
                escrowToDeath.put(event.escrowId(), deathId);
                applyEviction(created);
            } else {
                death.tracked.addAll(spawned);
                machine.restoreRecord(snapshotOf(death));
                syncFromSnapshotInto(death, machine.get(deathId).orElseThrow());
                deathsById.put(deathId, death);
                escrowToDeath.put(event.escrowId(), deathId);
            }
        } else {
            ensureInMachine(death);
            var snap = machine.get(deathId);
            if (snap.isPresent()
                    && snap.get().state() == DeathRecordStateMachine.State.ESCROW_HELD) {
                machine.onEscrowDropped(deathId, event.droppedStacks(), event.droppedItems(), spawned)
                        .ifPresent(this::syncFromSnapshot);
            } else if (snap.isPresent()
                    && snap.get().state() == DeathRecordStateMachine.State.DROPPED_ON_GROUND) {
                machine.registerTrackedEntities(deathId, spawned).ifPresent(this::syncFromSnapshot);
            }
        }
        if (!event.droppedKeyItems().isEmpty()) {
            death.keyItemsJson = DeathItemSummaryExtractor.toJson(event.droppedKeyItems());
        }
        death.updatedAtMs = nowMs();
        // 同一メインスレッド上で実体を解決して PDC を刻印（SPI は同期通知）。
        for (UUID entityId : spawned) {
            entityToDeath.put(entityId, deathId);
            stampEntityDeathId(entityId, deathId);
        }
        persist(death);
    }

    @Override
    public void onDeathEscrowResolved(DeathEscrowResolvedEvent event) {
        Objects.requireNonNull(event, "event");
        UUID deathId = escrowToDeath.get(event.escrowId());
        if (deathId == null) {
            return;
        }
        TrackedDeath death = deathsById.get(deathId);
        if (death == null) {
            return;
        }
        ensureInMachine(death);
        Set<UUID> trackedBefore = Set.copyOf(death.tracked);
        var resolved = machine.onEscrowResolved(deathId, event.fullyRecovered());
        if (resolved.isPresent()) {
            syncFromSnapshotInto(death, resolved.get());
        } else if (death.state == DeathRecordStateMachine.State.ESCROW_HELD) {
            if (event.fullyRecovered()) {
                death.recoveredStacks = death.totalStacks;
                death.state = DeathRecordStateMachine.State.RECOVERED;
            } else {
                death.lostStacks += Math.max(0, death.totalStacks - death.recoveredStacks);
                death.state = DeathRecordStateMachine.State.LOST;
            }
            death.remainingStacks = 0;
            death.remainingItems = 0;
        } else {
            return;
        }
        consumeTracked(death, trackedBefore);
        death.tracked.clear();
        despawnDirty.remove(deathId);
        death.updatedAtMs = nowMs();
        persist(death);
    }

    // ---------------------------------------------------------------- PlayerDeathEvent

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (player == null) {
            return;
        }
        UUID playerUuid = player.getUniqueId();
        Location loc = safeLocation(player);
        String worldName = loc != null && loc.getWorld() != null ? loc.getWorld().getName() : "world";
        double x = loc != null ? loc.getX() : 0.0;
        double y = loc != null ? loc.getY() : 0.0;
        double z = loc != null ? loc.getZ() : 0.0;
        String cause = deathCauseOf(player);
        long diedAt = nowMs();
        List<ItemStack> drops = new ArrayList<>();
        try {
            if (event.getDrops() != null) {
                for (ItemStack stack : event.getDrops()) {
                    if (stack != null && stack.getType() != null && !stack.getType().isAir()
                            && stack.getAmount() > 0) {
                        drops.add(stack);
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // ドロップ列挙不能時は空として扱う。
        }
        if (!drops.isEmpty()) {
            UUID deathId = UUID.randomUUID();
            int items = 0;
            for (ItemStack stack : drops) {
                items += stack.getAmount();
            }
            // 追跡実体は ItemSpawn 時点で registerTrackedEntities するため、空集合で即時作成する。
            DeathRecordStateMachine.CreateResult result;
            try {
                result = machine.createDropped(deathId, playerUuid, worldName, x, y, z, cause, diedAt,
                        drops.size(), items, Set.of());
            } catch (RuntimeException | LinkageError ignored) {
                return;
            }
            if (!result.recorded()) {
                return;
            }
            for (ItemStack stack : drops) {
                stampTmpDeathId(stack, deathId);
            }
            TrackedDeath death = new TrackedDeath(deathId, playerUuid, worldName, x, y, z, cause, diedAt);
            result.snapshot().ifPresent(s -> syncFromSnapshotInto(death, s));
            death.keyItemsJson = DeathItemSummaryExtractor.toJson(
                    DeathItemSummaryExtractor.extractFromBukkit(drops));
            deathsById.put(deathId, death);
            applyEviction(result);
            persist(death);
            return;
        }
        // ドロップなし: 同一 (playerUuid, tick) でエスクロー作成済みなら EMPTY_DEATH は作らない。
        UUID deathId = UUID.randomUUID();
        var result = machine.createEmptyDeath(deathId, playerUuid, worldName, x, y, z, cause, diedAt,
                currentTickSafe());
        if (!result.recorded()) {
            return;
        }
        TrackedDeath death = new TrackedDeath(deathId, playerUuid, worldName, x, y, z, cause, diedAt);
        result.snapshot().ifPresent(s -> syncFromSnapshotInto(death, s));
        deathsById.put(deathId, death);
        applyEviction(result);
        persist(death);
    }

    private static String deathCauseOf(Player player) {
        try {
            var last = player.getLastDamageCause();
            if (last != null && last.getCause() != null) {
                return last.getCause().name().toLowerCase(Locale.ROOT);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 原因なし。
        }
        return "unknown";
    }

    // ---------------------------------------------------------------- ItemSpawn / tmp 移設

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemSpawn(ItemSpawnEvent event) {
        Item item = event.getEntity();
        if (item == null) {
            return;
        }
        UUID tmpDeathId = readTmpDeathId(item);
        if (tmpDeathId == null) {
            // エンティティ側に既に刻印済みの場合は再照合だけ行う。
            UUID stamped = readEntityDeathId(item);
            if (stamped != null) {
                handleItemSpawned(stamped, item.getUniqueId());
            }
            return;
        }
        // 一時マーカーを ItemStack から即剥離（スタック互換性 100%）し、エンティティ本体へ移設する。
        stripTmpDeathId(item);
        stampEntityDeathId(item, tmpDeathId);
        handleItemSpawned(tmpDeathId, item.getUniqueId());
    }

    /** スポーン実体の捕捉。再発見実体は状態機械へ登録して単一経路で計数する。 */
    void handleItemSpawned(UUID deathId, UUID entityId) {
        if (deathId == null || entityId == null) {
            return;
        }
        TrackedDeath death = deathsById.get(deathId);
        if (isInactiveOrConsumed(death, entityId)) {
            return;
        }
        entityToDeath.put(entityId, deathId);
        ensureInMachine(death);
        ensureTracked(deathId, entityId);
    }

    /** 状態機械に記録が無いサービス側レコードを restoreRecord でverbatim投入する。 */
    private void ensureInMachine(TrackedDeath death) {
        if (death == null || machine.get(death.deathId).isPresent()) {
            return;
        }
        var restored = machine.restoreRecord(snapshotOf(death));
        syncFromSnapshotInto(death, restored);
    }

    /**
     * 実体を状態機械の追跡集合へ冪等登録する（既に追跡中なら何もしない）。
     * 逆引き（entityToDeath）に残っている実体のみを再発見として登録し、
     * 拾得・除去処理済みで逆引きが外れた実体の再登録（再計数）は行わない。
     */
    private void ensureTracked(UUID deathId, UUID entityId) {
        if (deathId == null || entityId == null || machine.isTrackedEntity(deathId, entityId)) {
            return;
        }
        TrackedDeath death = deathsById.get(deathId);
        if (isInactiveOrConsumed(death, entityId)) {
            return;
        }
        if (!deathId.equals(entityToDeath.get(entityId))) {
            return;
        }
        machine.registerTrackedEntities(deathId, Set.of(entityId)).ifPresent(this::syncFromSnapshot);
    }

    private DeathRecordStateMachine.DeathSnapshot snapshotOf(TrackedDeath death) {
        return new DeathRecordStateMachine.DeathSnapshot(death.deathId, death.playerUuid, death.world,
                death.x, death.y, death.z, death.cause, death.state,
                Optional.ofNullable(death.escrowId), death.diedAtMs, death.totalStacks,
                death.remainingStacks, death.remainingItems, death.recoveredStacks, death.lostStacks,
                Set.copyOf(death.tracked));
    }

    /** 50件プルーニング退避レコードをメモリと SQLite から必ず削除する。 */
    private void applyEviction(DeathRecordStateMachine.CreateResult result) {
        if (result == null) {
            return;
        }
        result.evictedDeathId().ifPresent(evictedId -> {
            TrackedDeath evicted = deathsById.remove(evictedId);
            despawnDirty.remove(evictedId);
            if (evicted != null) {
                for (UUID entityId : evicted.tracked) {
                    entityToDeath.remove(entityId);
                }
                escrowToDeath.values().removeIf(evictedId::equals);
            }
            MapDatabase db = database;
            if (db != null) {
                try {
                    db.deleteDeathRecord(evictedId);
                } catch (RuntimeException | LinkageError ignored) {
                    // DB削除失敗時は次回起動時の loadAllDeathRecords で再照合される。
                }
            }
        });
    }

    // ---------------------------------------------------------------- pickup / remove / merge

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPickupItem(EntityPickupItemEvent event) {
        Item item = event.getItem();
        if (item == null) {
            return;
        }
        UUID deathId = resolveDeathId(item);
        if (deathId == null) {
            return;
        }
        int remaining = Math.max(0, event.getRemaining());
        int before = safeStackAmount(item);
        int picked = Math.max(0, before - remaining);
        UUID picker = event.getEntity() == null ? null : event.getEntity().getUniqueId();
        handleEntityPickup(deathId, item.getUniqueId(), picker, picked, remaining);
    }

    /** 純粋寄りの拾得処理（本人/他者分離・部分拾得対応）。すべて状態機械単一経路。 */
    void handleEntityPickup(UUID deathId, UUID entityId, UUID pickerUuid, int pickedItems,
            int remainingOnGround) {
        TrackedDeath death = deathsById.get(deathId);
        if (death == null || pickerUuid == null || isInactiveOrConsumed(death, entityId)) {
            return;
        }
        ensureInMachine(death);
        ensureTracked(deathId, entityId);
        machine.onEntityPickup(deathId, entityId, pickerUuid, death.playerUuid,
                pickedItems, remainingOnGround).ifPresent(this::syncFromSnapshot);
        if (remainingOnGround <= 0) {
            death.consumedEntities.add(entityId);
            entityToDeath.remove(entityId);
            death.tracked.remove(entityId);
        }
        death.updatedAtMs = nowMs();
        persist(death);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryPickupItem(InventoryPickupItemEvent event) {
        Item item = event.getItem();
        if (item == null) {
            return;
        }
        UUID deathId = resolveDeathId(item);
        if (deathId == null) {
            return;
        }
        UUID entityId = item.getUniqueId();
        int before = safeStackAmount(item);
        if (plugin != null) {
            // ホッパー移動後に残個数を実測して部分吸引を判定する。
            try {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    Entity now = safeGetEntity(entityId);
                    int remaining = now instanceof Item it ? safeStackAmount(it) : 0;
                    reconcileHopperPickup(deathId, entityId, before, remaining);
                }, 1L);
                return;
            } catch (RuntimeException | LinkageError ignored) {
                // スケジューラ不可時は即時判定へ縮退。
            }
        }
        reconcileHopperPickup(deathId, entityId, before, 0);
    }

    /** 吸引前後個数からホッパー処理を適用する（部分吸引対応）。 */
    void reconcileHopperPickup(UUID deathId, UUID entityId, int beforeAmount, int remainingOnGround) {
        int moved = Math.max(0, beforeAmount - Math.max(0, remainingOnGround));
        handleHopperPickup(deathId, entityId, moved, remainingOnGround);
        if (remainingOnGround <= 0) {
            entityToDeath.remove(entityId);
        }
    }

    void handleHopperPickup(UUID deathId, UUID entityId, int movedItems, int remainingOnGround) {
        TrackedDeath death = deathsById.get(deathId);
        if (death == null || isInactiveOrConsumed(death, entityId)) {
            return;
        }
        ensureInMachine(death);
        ensureTracked(deathId, entityId);
        machine.onHopperPickup(deathId, entityId, movedItems, remainingOnGround)
                .ifPresent(this::syncFromSnapshot);
        if (remainingOnGround <= 0) {
            death.consumedEntities.add(entityId);
            entityToDeath.remove(entityId);
        }
        death.updatedAtMs = nowMs();
        persist(death);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityRemove(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof Item item)) {
            return;
        }
        UUID deathId = resolveDeathId(item);
        if (deathId == null) {
            return;
        }
        handleEntityRemoved(deathId, item.getUniqueId(), mapRemoveCause(event.getCause()));
    }

    /** 純粋寄りの除去処理。UNLOAD / MERGE / PICKUP は必ず除外する。 */
    void handleEntityRemoved(UUID deathId, UUID entityId, DeathRecordStateMachine.RemoveCause cause) {
        TrackedDeath death = deathsById.get(deathId);
        if (death == null || cause == null) {
            return;
        }
        if (cause == DeathRecordStateMachine.RemoveCause.UNLOAD
                || cause == DeathRecordStateMachine.RemoveCause.MERGE
                || cause == DeathRecordStateMachine.RemoveCause.PICKUP) {
            return;
        }
        if (isInactiveOrConsumed(death, entityId)) {
            return;
        }
        ensureInMachine(death);
        ensureTracked(deathId, entityId);
        machine.onEntityRemoved(deathId, entityId, cause).ifPresent(this::syncFromSnapshot);
        death.consumedEntities.add(entityId);
        entityToDeath.remove(entityId);
        death.tracked.remove(entityId);
        death.updatedAtMs = nowMs();
        persist(death);
    }

    static DeathRecordStateMachine.RemoveCause mapRemoveCause(EntityRemoveEvent.Cause cause) {
        if (cause == null) {
            return DeathRecordStateMachine.RemoveCause.OTHER;
        }
        return switch (cause) {
            case UNLOAD -> DeathRecordStateMachine.RemoveCause.UNLOAD;
            case MERGE -> DeathRecordStateMachine.RemoveCause.MERGE;
            case PICKUP -> DeathRecordStateMachine.RemoveCause.PICKUP;
            case DESPAWN -> DeathRecordStateMachine.RemoveCause.DESPAWN;
            case OUT_OF_WORLD -> DeathRecordStateMachine.RemoveCause.VOID;
            case EXPLODE -> DeathRecordStateMachine.RemoveCause.EXPLOSION;
            case DEATH, DROP, ENTER_BLOCK, HIT, DISCARD, PLUGIN, TRANSFORMATION, PLAYER_QUIT ->
                    DeathRecordStateMachine.RemoveCause.OTHER;
        };
    }

    /**
     * 合体ガード: 死亡追跡中アイテムが絡む合体のうち同一 death_id 同士以外はキャンセルする。
     * 両者とも通常ドロップ（death_id なし）同士の合体はキャンセルしない。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemMergeGuard(ItemMergeEvent event) {
        Item source = event.getEntity();
        Item target = event.getTarget();
        if (source == null || target == null) {
            return;
        }
        UUID sourceDeath = resolveDeathId(source);
        UUID targetDeath = resolveDeathId(target);
        if ((sourceDeath != null || targetDeath != null)
                && !DeathRecordStateMachine.canMergeItems(
                        Optional.ofNullable(sourceDeath), Optional.ofNullable(targetDeath))) {
            event.setCancelled(true);
        }
    }

    /** 合体確定（MONITOR）: 同一 death_id 同士のみ消滅側を状態機械で計数する。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemMergeConfirmed(ItemMergeEvent event) {
        Item source = event.getEntity();
        Item target = event.getTarget();
        if (source == null || target == null) {
            return;
        }
        UUID sourceDeath = resolveDeathId(source);
        UUID targetDeath = resolveDeathId(target);
        if (sourceDeath != null && sourceDeath.equals(targetDeath)) {
            handleItemMerged(sourceDeath, source.getUniqueId());
        }
    }

    void handleItemMerged(UUID deathId, UUID mergedAwayEntityId) {
        TrackedDeath death = deathsById.get(deathId);
        if (death == null || isInactiveOrConsumed(death, mergedAwayEntityId)) {
            return;
        }
        ensureInMachine(death);
        ensureTracked(deathId, mergedAwayEntityId);
        machine.onEntityMerged(deathId, mergedAwayEntityId).ifPresent(this::syncFromSnapshot);
        death.consumedEntities.add(mergedAwayEntityId);
        entityToDeath.remove(mergedAwayEntityId);
        death.tracked.remove(mergedAwayEntityId);
        death.updatedAtMs = nowMs();
        persist(death);
    }

    // ---------------------------------------------------------------- Entities load/unload

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (event.getChunk() == null || event.getEntities() == null) {
            return;
        }
        int loadedCx = event.getChunk().getX();
        int loadedCz = event.getChunk().getZ();
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Item item) {
                UUID deathId = resolveDeathId(item);
                if (deathId != null) {
                    handleItemSpawned(deathId, item.getUniqueId());
                }
            }
        }
        // 隣接 3x3 チャンクの死亡記録も再照合対象にする（自己修復）。
        for (TrackedDeath death : deathsById.values()) {
            if (death.state != DeathRecordStateMachine.State.DROPPED_ON_GROUND) {
                continue;
            }
            int dcx = (int) Math.floor(death.x) >> 4;
            int dcz = (int) Math.floor(death.z) >> 4;
            if (Math.abs(dcx - loadedCx) > 1 || Math.abs(dcz - loadedCz) > 1) {
                continue;
            }
            for (Entity entity : event.getEntities()) {
                if (entity instanceof Item item && death.deathId.equals(resolveDeathId(item))) {
                    handleItemSpawned(death.deathId, item.getUniqueId());
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        if (event.getEntities() == null) {
            return;
        }
        Set<UUID> affected = new LinkedHashSet<>();
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Item item) {
                UUID deathId = entityToDeath.get(item.getUniqueId());
                if (deathId == null) {
                    deathId = readEntityDeathId(item);
                }
                if (deathId != null) {
                    affected.add(deathId);
                }
            }
        }
        for (UUID deathId : affected) {
            applyDespawnReading(deathId, null);
        }
        if (!affected.isEmpty()) {
            flushDespawnBatch();
        }
    }

    // ---------------------------------------------------------------- despawn timer

    /** 残りティック計算: {@code min(6000 - ticksLived)} の実測値（下限 0）。 */
    public static int computeDespawnRemaining(int ticksLived) {
        return Math.max(0, ITEM_DESPAWN_TICKS - ticksLived);
    }

    /**
     * 実測ティックから最短残り時間を算出する。残りは {@code 6000 - ticksLived} の最小値であり、
     * 実装上は最大の ticksLived に対する {@link #computeDespawnRemaining} と同値。
     */
    static Integer maxTicksLived(java.util.Collection<Integer> livedValues) {
        if (livedValues == null || livedValues.isEmpty()) {
            return null;
        }
        Integer maxTicks = null;
        for (Integer lived : livedValues) {
            if (lived != null) {
                maxTicks = maxTicks == null ? lived : Math.max(maxTicks, lived);
            }
        }
        return maxTicks;
    }

    void applyDespawnReading(UUID deathId, Integer maxTicksLived) {
        TrackedDeath death = deathsById.get(deathId);
        if (death == null) {
            return;
        }
        int newTicks = death.despawnRemainingTicks;
        boolean newLoaded = death.chunkLoaded;
        if (maxTicksLived == null) {
            newLoaded = false;
        } else {
            newLoaded = true;
            newTicks = computeDespawnRemaining(maxTicksLived);
        }
        if (newTicks != death.despawnRemainingTicks || newLoaded != death.chunkLoaded) {
            death.despawnRemainingTicks = newTicks;
            death.chunkLoaded = newLoaded;
            despawnDirty.add(deathId);
        }
        death.updatedAtMs = nowMs();
    }

    void refreshDespawnTimers() {
        if (safeServer() == null) {
            return;
        }
        for (TrackedDeath death : deathsById.values()) {
            if (death.state != DeathRecordStateMachine.State.DROPPED_ON_GROUND
                    || death.tracked.isEmpty()) {
                continue;
            }
            List<Integer> livedValues = new ArrayList<>();
            for (UUID entityId : death.tracked) {
                Entity entity = safeGetEntity(entityId);
                if (entity instanceof Item item) {
                    livedValues.add(safeTicksLived(item));
                }
            }
            applyDespawnReading(death.deathId, maxTicksLived(livedValues));
        }
    }

    /** 変化した DROPPED_ON_GROUND レコード（dirty）のみをバッチ保存する。 */
    void flushDespawnBatch() {
        MapDatabase db = database;
        if (db == null || despawnDirty.isEmpty()) {
            return;
        }
        Map<UUID, MapDatabase.DespawnSnapshot> updates = new LinkedHashMap<>();
        long now = nowMs();
        for (UUID deathId : List.copyOf(despawnDirty)) {
            TrackedDeath death = deathsById.get(deathId);
            if (death == null || death.state != DeathRecordStateMachine.State.DROPPED_ON_GROUND) {
                despawnDirty.remove(deathId);
                continue;
            }
            updates.put(deathId, new MapDatabase.DespawnSnapshot(
                    death.despawnRemainingTicks, death.chunkLoaded, now));
        }
        if (updates.isEmpty()) {
            return;
        }
        try {
            db.batchUpdateDespawnTicks(updates);
            despawnDirty.removeAll(updates.keySet());
        } catch (RuntimeException | LinkageError ignored) {
            // バッチ失敗時は dirty を保持して次周期へ持ち越す。
        }
    }

    // ---------------------------------------------------------------- restore

    /** DB 行一覧から状態機械＋サービス側記録を復元する（start からも呼ばれる）。 */
    void restoreFromRows(List<MapDatabase.DeathRecordRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        // 起動時点でロード済みチャンクの生存 Item を PDC から先行発見する。
        Map<UUID, Set<UUID>> discovered = discoverLoadedItemEntities(rows);
        for (MapDatabase.DeathRecordRow row : rows) {
            if (row == null || row.deathId() == null || row.playerUuid() == null) {
                continue;
            }
            TrackedDeath death = new TrackedDeath(row.deathId(), row.playerUuid(),
                    row.world() == null ? "world" : row.world(), row.x(), row.y(), row.z(),
                    row.cause() == null ? "unknown" : row.cause(), row.diedAtMs());
            death.state = parseState(row.state(), row);
            death.escrowId = row.escrowId();
            death.escrowExpiresAtMs = row.escrowExpiresAtMs();
            death.totalStacks = row.totalStacks();
            death.remainingStacks = row.remainingStacks();
            death.remainingItems = row.remainingItems();
            death.recoveredStacks = row.recoveredStacks();
            death.lostStacks = row.lostStacks();
            death.keyItemsJson = row.keyItemsJson() == null || row.keyItemsJson().isBlank()
                    ? "[]" : row.keyItemsJson();
            death.despawnRemainingTicks = row.despawnRemainingTicks();
            death.chunkLoaded = row.chunkLoaded();
            death.updatedAtMs = row.updatedAtMs();
            Set<UUID> tracked = discovered.getOrDefault(row.deathId(), Set.of());
            death.tracked.addAll(tracked);
            for (UUID entityId : tracked) {
                entityToDeath.put(entityId, row.deathId());
            }
            if (row.escrowId() != null) {
                escrowToDeath.put(row.escrowId(), row.deathId());
            }
            // 全状態を状態機械へ verbatim 復元し、50件プルーニング判定の土台を統一する。
            try {
                var restored = machine.restoreRecord(snapshotOf(death));
                syncFromSnapshotInto(death, restored);
            } catch (RuntimeException | LinkageError ignored) {
                // 状態機械復元失敗時はサービス側記録（DB 値）のみで継続する。
            }
            deathsById.put(row.deathId(), death);
        }
    }

    private static DeathRecordStateMachine.State parseState(String raw, MapDatabase.DeathRecordRow row) {
        if (raw != null) {
            try {
                return DeathRecordStateMachine.State.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // 不明な状態名は行の実績から推定する。
            }
        }
        if (row.escrowId() != null && row.remainingStacks() > 0) {
            return DeathRecordStateMachine.State.ESCROW_HELD;
        }
        return row.remainingStacks() > 0
                ? DeathRecordStateMachine.State.DROPPED_ON_GROUND
                : DeathRecordStateMachine.State.EMPTY_DEATH;
    }

    private Map<UUID, Set<UUID>> discoverLoadedItemEntities(List<MapDatabase.DeathRecordRow> rows) {
        Map<UUID, Set<UUID>> out = new LinkedHashMap<>();
        if (safeServer() == null) {
            return out;
        }
        Set<UUID> wanted = new LinkedHashSet<>();
        for (MapDatabase.DeathRecordRow row : rows) {
            if (row != null && row.deathId() != null) {
                wanted.add(row.deathId());
            }
        }
        if (wanted.isEmpty()) {
            return out;
        }
        try {
            for (org.bukkit.World world : Bukkit.getWorlds()) {
                if (world == null) {
                    continue;
                }
                for (Entity entity : world.getEntities()) {
                    if (entity instanceof Item item) {
                        UUID deathId = readEntityDeathId(item);
                        if (deathId != null && wanted.contains(deathId)) {
                            out.computeIfAbsent(deathId, k -> new LinkedHashSet<>()).add(item.getUniqueId());
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // スキャン不能時は EntitiesLoadEvent の遅延再照合に委ねる。
        }
        return out;
    }

    // ---------------------------------------------------------------- PDC helpers

    /** 読み取り専用: PDC刻印→逆引きの順で死亡IDを解決する（副作用なし）。 */
    private UUID resolveDeathId(Item item) {
        UUID byEntity = readEntityDeathId(item);
        if (byEntity != null) {
            return byEntity;
        }
        return entityToDeath.get(item.getUniqueId());
    }

    private static UUID readEntityDeathId(Item item) {
        try {
            PersistentDataContainer pdc = item.getPersistentDataContainer();
            if (pdc == null || !pdc.has(DEATH_ID_KEY, PersistentDataType.STRING)) {
                return null;
            }
            String raw = pdc.get(DEATH_ID_KEY, PersistentDataType.STRING);
            return parseUuid(raw);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static UUID readTmpDeathId(Item item) {
        try {
            ItemStack stack = item.getItemStack();
            if (stack == null || !stack.hasItemMeta()) {
                return null;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return null;
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc == null || !pdc.has(TMP_KEY, PersistentDataType.STRING)) {
                return null;
            }
            return parseUuid(pdc.get(TMP_KEY, PersistentDataType.STRING));
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void stampTmpDeathId(ItemStack stack, UUID deathId) {
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return;
            }
            meta.getPersistentDataContainer().set(TMP_KEY, PersistentDataType.STRING, deathId.toString());
            stack.setItemMeta(meta);
        } catch (RuntimeException | LinkageError ignored) {
            // メタ不可時はスタンプなしで継続（PDC なし実体は追跡対象外）。
        }
    }

    private static void stripTmpDeathId(Item item) {
        try {
            ItemStack stack = item.getItemStack();
            if (stack == null || !stack.hasItemMeta()) {
                return;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return;
            }
            meta.getPersistentDataContainer().remove(TMP_KEY);
            stack.setItemMeta(meta);
            item.setItemStack(stack);
        } catch (RuntimeException | LinkageError ignored) {
            // 剥離失敗時もエンティティ刻印は継続する。
        }
    }

    private static void stampEntityDeathId(Item item, UUID deathId) {
        try {
            item.getPersistentDataContainer().set(DEATH_ID_KEY, PersistentDataType.STRING, deathId.toString());
        } catch (RuntimeException | LinkageError ignored) {
            // 刻印失敗時はメモリ側追跡のみで継続。
        }
    }

    private static void stampEntityDeathId(UUID entityId, UUID deathId) {
        Entity entity = safeGetEntity(entityId);
        if (entity instanceof Item item) {
            stampEntityDeathId(item, deathId);
        }
    }

    // ---------------------------------------------------------------- Bukkit safe helpers

    private static org.bukkit.Server safeServer() {
        try {
            return Bukkit.getServer();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static Entity safeGetEntity(UUID entityId) {
        if (entityId == null || safeServer() == null) {
            return null;
        }
        try {
            return Bukkit.getEntity(entityId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Location safeLocation(Player player) {
        try {
            return player.getLocation();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static int safeStackAmount(Item item) {
        try {
            ItemStack stack = item.getItemStack();
            return stack == null ? 0 : Math.max(0, stack.getAmount());
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    private static int safeTicksLived(Item item) {
        try {
            return Math.max(0, item.getTicksLived());
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- sync / persist

    private void syncFromSnapshot(DeathRecordStateMachine.DeathSnapshot snapshot) {
        TrackedDeath death = deathsById.get(snapshot.deathId());
        if (death != null) {
            syncFromSnapshotInto(death, snapshot);
            death.updatedAtMs = nowMs();
        }
    }

    private void syncFromSnapshotInto(TrackedDeath death, DeathRecordStateMachine.DeathSnapshot s) {
        death.state = s.state();
        death.totalStacks = s.totalStacks();
        death.remainingStacks = s.remainingStacks();
        death.remainingItems = s.remainingItems();
        death.recoveredStacks = s.recoveredStacks();
        death.lostStacks = s.lostStacks();
        death.tracked.clear();
        death.tracked.addAll(s.trackedEntityIds());
        s.escrowId().ifPresent(id -> {
            death.escrowId = id;
            escrowToDeath.put(id, s.deathId());
        });
    }

    private MapDatabase.DeathRecordRow toRow(TrackedDeath death) {
        return new MapDatabase.DeathRecordRow(
                death.deathId,
                death.playerUuid,
                death.world,
                death.x,
                death.y,
                death.z,
                death.cause,
                death.state.name(),
                death.escrowId,
                death.escrowExpiresAtMs,
                death.totalStacks,
                death.remainingStacks,
                death.remainingItems,
                death.recoveredStacks,
                death.lostStacks,
                death.keyItemsJson == null ? "[]" : death.keyItemsJson,
                death.despawnRemainingTicks,
                death.chunkLoaded,
                death.diedAtMs,
                death.updatedAtMs);
    }

    private void persist(TrackedDeath death) {
        MapDatabase db = database;
        if (db == null || death == null) {
            return;
        }
        death.updatedAtMs = nowMs();
        try {
            db.upsertDeathRecord(toRow(death));
        } catch (RuntimeException | LinkageError ignored) {
            // 永続化失敗時はメモリ記録を正とし、次回遷移で再試行される。
        }
    }

    /** サービス側記録（テスト／診断用に tracked 集合のコピーを返す）。 */
    Set<UUID> trackedEntityIdsOf(UUID deathId) {
        TrackedDeath death = deathsById.get(deathId);
        return death == null ? Set.of() : Set.copyOf(death.tracked);
    }

    Optional<MapDatabase.DeathRecordRow> findRow(UUID deathId) {
        TrackedDeath death = deathsById.get(deathId);
        return death == null ? Optional.empty() : Optional.of(toRow(death));
    }

    private static final class TrackedDeath {
        final UUID deathId;
        final UUID playerUuid;
        final String world;
        final double x;
        final double y;
        final double z;
        final String cause;
        final long diedAtMs;
        DeathRecordStateMachine.State state = DeathRecordStateMachine.State.EMPTY_DEATH;
        UUID escrowId;
        Long escrowExpiresAtMs;
        int totalStacks;
        int remainingStacks;
        int remainingItems;
        int recoveredStacks;
        int lostStacks;
        String keyItemsJson = "[]";
        int despawnRemainingTicks = ITEM_DESPAWN_TICKS;
        boolean chunkLoaded = true;
        long updatedAtMs;
        final Set<UUID> tracked = new LinkedHashSet<>();
        /** 完全消費済み実体（二度と登録・減算しない）。 */
        final Set<UUID> consumedEntities = ConcurrentHashMap.newKeySet();

        TrackedDeath(UUID deathId, UUID playerUuid, String world, double x, double y, double z,
                String cause, long diedAtMs) {
            this.deathId = deathId;
            this.playerUuid = playerUuid;
            this.world = world == null ? "world" : world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.cause = cause == null ? "unknown" : cause;
            this.diedAtMs = diedAtMs;
            this.updatedAtMs = diedAtMs;
        }
    }
}
