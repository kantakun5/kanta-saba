package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaTraderSeeder;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * B-304「冒険者広場」北街区9商人屋台シード（設計 §3.1/§3.6、Dot R1〜R3安全契約）。
 *
 * <p>安全契約: 単一ロックで排他実行し、Core準備ゲート（ACTIVE＋principalHandle非null）を
 * 通らない場合は一切変更しない。他ワールドactive商人は保護し、チャンク未ロードを消失扱い
 * してrevokeしたり近隣の未知村人を掃除したりしない。plaza内activeはbind/revokeせず
 * applyLoadedのみで再利用し、個体が確認できない部分状態は自動revokeせずhaltedとして停止する。
 *
 * <p>実サービス（TraderCatalog/TraderSpawnService/TraderAuthorityStore/Bukkitワールド）への
 * 依存は内部ポートに切り出しており、MockBukkit無しで全分岐を単体テストできる。生成時のbindは
 * 実環境では {@code TraderSpawnService.spawnAt(Location,String)} 内部（route ①）で行われるため、
 * 本シーダが別途bindを呼ぶことはない（二重bindでregGenを進めない）。
 */
public final class PlazaTraderSeederImpl implements PlazaTraderSeeder {

    /** 屋台座標からの位置ずれ許容半径（これ以上ずれていれば屋台座標へ補正する）。 */
    static final double POSITION_TOLERANCE_METERS = 0.25;

    /** 広場所有エンティティPDCキー（{@code fugu:plaza_owned_entity}、STRING）。 */
    static final NamespacedKey PLAZA_OWNED_ENTITY_KEY =
            namespacedKeyFromConstant(AdventurePlazaConstants.PLAZA_OWNED_ENTITY_KEY);

    // ---- 内部ポート（テスト用コラボレータ抽象） ----

    interface CoreGate {
        boolean isReady();
    }

    record ActiveAuthority(String traderId, String entityUuid, String worldName, long regGen) {}

    /**
     * 権威ポートは findActive と syncAllToCore のみに限定する。bind は生成内部
     * （TraderSpawnService.spawnAt）でのみ行われ、revoke は自動実行しないため
     * シーダからは到達不能とし、安全契約を構造で保証する。
     */
    interface AuthorityPort {
        Optional<ActiveAuthority> findActive(String traderId);

        void syncAllToCore();
    }

    interface CatalogPort {
        boolean exists(String traderId);
    }

    interface WorldPort {
        Optional<WorldHandle> resolve(UUID worldUid, String worldName);
    }

    interface WorldHandle {
        boolean tryEnsureChunkLoaded(double x, double z);

        Optional<EntityHandle> findVillager(String entityUuid);
    }

    interface EntityHandle {
        String uuid();

        boolean isAliveInWorld(UUID worldUid);

        double x();

        double y();

        double z();

        /** 実環境では {@code spawnService.applyLoaded(villager)}（定義は村人PDCのtrader_idから解決）。 */
        void applyLoaded(String traderId);

        void teleportTo(double x, double y, double z, float yaw);

        void setPlazaOwned(String value);
    }

    interface SpawnPort {
        /** 生成＋bindまでを担う（実環境は TraderSpawnService.spawnAt 内部bind）。 */
        EntityHandle spawnAt(StallSpec spec);
    }

    private final CoreGate coreGate;
    private final AuthorityPort authority;
    private final CatalogPort catalog;
    private final WorldPort worlds;
    private final SpawnPort spawner;
    private final Logger logger;

    /** テスト用ポートコンストラクタ。 */
    PlazaTraderSeederImpl(
            CoreGate coreGate,
            AuthorityPort authority,
            CatalogPort catalog,
            WorldPort worlds,
            SpawnPort spawner,
            Logger logger) {
        this.coreGate = Objects.requireNonNull(coreGate, "coreGate");
        this.authority = Objects.requireNonNull(authority, "authority");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.worlds = Objects.requireNonNull(worlds, "worlds");
        this.spawner = Objects.requireNonNull(spawner, "spawner");
        this.logger = logger == null ? Logger.getLogger(PlazaTraderSeederImpl.class.getName()) : logger;
    }

    /** 実環境コンストラクタ（プラグイン配線用）。協調対象が欠ける場合はゲートでFail-Closedにする。 */
    public PlazaTraderSeederImpl(
            FuguVillagerBridgePlugin plugin,
            TraderCatalog catalog,
            TraderSpawnService spawnService,
            TraderAuthorityStore authorityStore) {
        this(
                pluginCoreGate(plugin, catalog, spawnService, authorityStore),
                productionAuthority(authorityStore),
                traderId -> catalog != null && catalog.get(traderId).isPresent(),
                productionWorlds(spawnService),
                productionSpawner(spawnService),
                plugin == null ? null : plugin.getLogger());
    }

    @Override
    public synchronized SeedReport ensureTraders(List<StallSpec> stalls) {
        Objects.requireNonNull(stalls, "stalls");
        for (StallSpec spec : stalls) {
            Objects.requireNonNull(spec, "stall element");
        }
        // Core準備ゲート: ACTIVE＋principalHandle非nullでない場合は一切変更しない。
        // principalHandle==nullのままbindするとCore未同期となり対面解放NEWLY_UNLOCKEDが死ぬ。
        if (!coreGate.isReady()) {
            return new SeedReport(0, 0, 0, stalls.size(), 0);
        }

        int spawnedOrBound = 0;
        int reusedInPlaza = 0;
        int skippedForeignAuthority = 0;
        int pendingNotReady = 0;
        int haltedAmbiguous = 0;

        for (StallSpec spec : stalls) {
            try {
                // 1. ワールド所有UID一致検証。
                Optional<WorldHandle> worldOpt = worlds.resolve(spec.worldUid(), spec.worldName());
                if (worldOpt.isEmpty()) {
                    haltedAmbiguous++;
                    logger.warning("plaza trader seed halted (world uid/name mismatch) trader="
                            + spec.traderId() + " world=" + spec.worldName());
                    continue;
                }
                WorldHandle world = worldOpt.get();

                Optional<ActiveAuthority> activeOpt = authority.findActive(spec.traderId());
                if (activeOpt.isPresent()) {
                    ActiveAuthority active = activeOpt.get();
                    // 2a. 別ワールド名でactive: 既存権威商人を絶対保護（強制移行・revoke禁止）。
                    if (!spec.worldName().equals(active.worldName())) {
                        skippedForeignAuthority++;
                        continue;
                    }
                    // 2b. 広場内active: チャンク未ロードを消失扱いせずpendingで待機（revokeしない）。
                    if (!world.tryEnsureChunkLoaded(spec.x(), spec.z())) {
                        pendingNotReady++;
                        continue;
                    }
                    Optional<EntityHandle> found = world.findVillager(active.entityUuid());
                    if (found.isEmpty()
                            || !active.entityUuid().equals(found.get().uuid())
                            || !found.get().isAliveInWorld(spec.worldUid())) {
                        // ロード済みなのに個体が確認できない部分/不整合状態。
                        // 自動revokeも近隣の未知村人掃除も一切行わず、安全停止する。
                        haltedAmbiguous++;
                        logger.warning("plaza trader seed halted (active entity not confirmed) trader="
                                + spec.traderId() + " entity=" + active.entityUuid()
                                + "; no revoke/bind performed");
                        continue;
                    }
                    EntityHandle villager = found.get();
                    // bindもrevokeも絶対呼ばない（regGenを進めない）。applyLoadedのみ再適用する。
                    villager.applyLoaded(spec.traderId());
                    if (isAtLeastToleranceAway(
                            villager.x(), villager.y(), villager.z(), spec.x(), spec.y(), spec.z())) {
                        villager.teleportTo(spec.x(), spec.y(), spec.z(), spec.yaw());
                    }
                    reusedInPlaza++;
                    continue;
                }

                // 3. 未登録（findActive空が確定）の場合のみ生成する。
                if (!catalog.exists(spec.traderId())) {
                    haltedAmbiguous++;
                    logger.warning("plaza trader seed halted (unknown trader id) trader="
                            + spec.traderId());
                    continue;
                }
                if (!world.tryEnsureChunkLoaded(spec.x(), spec.z())) {
                    pendingNotReady++;
                    continue;
                }
                // 近隣の未知村人の削除・掃除は一切行わない。spawnAt内部で生成＋bindされる。
                EntityHandle spawned = spawner.spawnAt(spec);
                if (spawned == null) {
                    haltedAmbiguous++;
                    logger.warning("plaza trader seed halted (spawn returned no entity) trader="
                            + spec.traderId());
                    continue;
                }
                spawned.setPlazaOwned(
                        spec.worldUid() + ":" + spec.blueprintGeneration() + ":" + spec.traderId());
                if (authority.findActive(spec.traderId()).isEmpty()) {
                    haltedAmbiguous++;
                    logger.warning("plaza trader seed halted (spawned entity not bound) trader="
                            + spec.traderId() + " entity=" + spawned.uuid());
                    continue;
                }
                spawnedOrBound++;
            } catch (RuntimeException ex) {
                haltedAmbiguous++;
                logger.log(Level.WARNING,
                        "plaza trader seed halted (unexpected failure) trader=" + spec.traderId(), ex);
            }
        }

        if (spawnedOrBound > 0 || reusedInPlaza > 0) {
            authority.syncAllToCore();
        }
        return new SeedReport(
                spawnedOrBound, reusedInPlaza, skippedForeignAuthority, pendingNotReady, haltedAmbiguous);
    }

    static boolean isAtLeastToleranceAway(
            double entityX, double entityY, double entityZ, double stallX, double stallY, double stallZ) {
        double dx = entityX - stallX;
        double dy = entityY - stallY;
        double dz = entityZ - stallZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz) >= POSITION_TOLERANCE_METERS;
    }

    static NamespacedKey namespacedKeyFromConstant(String namespaced) {
        int idx = namespaced.indexOf(':');
        if (idx <= 0 || idx == namespaced.length() - 1) {
            throw new IllegalArgumentException("invalid namespaced key: " + namespaced);
        }
        return new NamespacedKey(namespaced.substring(0, idx), namespaced.substring(idx + 1));
    }

    // ---- 実環境アダプタ ----

    private static CoreGate pluginCoreGate(
            FuguVillagerBridgePlugin plugin,
            TraderCatalog catalog,
            TraderSpawnService spawnService,
            TraderAuthorityStore authorityStore) {
        return () -> {
            if (plugin == null || catalog == null || spawnService == null || authorityStore == null) {
                return false;
            }
            if (plugin.principalHandle() == null) {
                return false;
            }
            try {
                RegisteredServiceProvider<ControlPlaneService> rsp =
                        Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
                if (rsp == null) {
                    return false;
                }
                ControlPlaneService.StatusResult status = rsp.getProvider().status();
                return status != null
                        && status.errorCode() == FuguErrorCode.OK
                        && status.localState() == CoreLocalState.ACTIVE;
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
        };
    }

    private static AuthorityPort productionAuthority(TraderAuthorityStore store) {
        return new AuthorityPort() {
            @Override
            public Optional<ActiveAuthority> findActive(String traderId) {
                if (store == null) {
                    return Optional.empty();
                }
                return store.findActive(traderId)
                        .map(row -> new ActiveAuthority(
                                row.traderId(), row.npcEntityUuid(), row.worldName(), row.regGen()));
            }

            @Override
            public void syncAllToCore() {
                if (store != null) {
                    store.syncAllToCore();
                }
            }
        };
    }

    private static WorldPort productionWorlds(TraderSpawnService spawnService) {
        return (worldUid, worldName) -> {
            try {
                World world = Bukkit.getWorld(worldUid);
                if (world == null || !world.getName().equals(worldName)) {
                    return Optional.empty();
                }
                return Optional.of(new BukkitWorldHandle(world, spawnService));
            } catch (RuntimeException | LinkageError ex) {
                return Optional.empty();
            }
        };
    }

    private static SpawnPort productionSpawner(TraderSpawnService spawnService) {
        return spec -> {
            World world = Bukkit.getWorld(spec.worldUid());
            if (world == null || spawnService == null) {
                return null;
            }
            Location location = new Location(
                    world, spec.x(), spec.y(), spec.z(), spec.yaw(), 0.0f);
            // TraderSpawnService.spawnAt(Location,String) は定義解決・trader PDC付与・
            // authority bind（route ①）までを内部で行う。本シーダが別途bindはしない。
            Villager villager = spawnService.spawnAt(location, spec.traderId());
            return new BukkitVillagerHandle(villager, spawnService);
        };
    }

    private static final class BukkitWorldHandle implements WorldHandle {
        private final World world;
        private final TraderSpawnService spawnService;

        BukkitWorldHandle(World world, TraderSpawnService spawnService) {
            this.world = world;
            this.spawnService = spawnService;
        }

        @Override
        public boolean tryEnsureChunkLoaded(double x, double z) {
            Location loc = new Location(world, x, 0.0, z);
            Chunk chunk = world.getChunkAt(loc);
            if (!chunk.isLoaded()) {
                chunk.load(false);
            }
            return chunk.isLoaded();
        }

        @Override
        public Optional<EntityHandle> findVillager(String entityUuid) {
            UUID uuid;
            try {
                uuid = UUID.fromString(entityUuid);
            } catch (RuntimeException ex) {
                return Optional.empty();
            }
            Entity entity = Bukkit.getEntity(uuid);
            if (!(entity instanceof Villager villager)) {
                return Optional.empty();
            }
            World entityWorld = villager.getLocation().getWorld();
            if (entityWorld == null || !entityWorld.getUID().equals(world.getUID())) {
                return Optional.empty();
            }
            return Optional.of(new BukkitVillagerHandle(villager, spawnService));
        }
    }

    private static final class BukkitVillagerHandle implements EntityHandle {
        private final Villager villager;
        private final TraderSpawnService spawnService;

        BukkitVillagerHandle(Villager villager, TraderSpawnService spawnService) {
            this.villager = villager;
            this.spawnService = spawnService;
        }

        @Override
        public String uuid() {
            return villager.getUniqueId().toString();
        }

        @Override
        public boolean isAliveInWorld(UUID worldUid) {
            World entityWorld = villager.getLocation().getWorld();
            return villager.isValid()
                    && !villager.isDead()
                    && entityWorld != null
                    && worldUid.equals(entityWorld.getUID());
        }

        @Override
        public double x() {
            return villager.getLocation().getX();
        }

        @Override
        public double y() {
            return villager.getLocation().getY();
        }

        @Override
        public double z() {
            return villager.getLocation().getZ();
        }

        @Override
        public void applyLoaded(String traderId) {
            // TraderSpawnService.applyLoaded(Villager) は村人の trader_id PDC から定義を解決する。
            if (spawnService != null) {
                spawnService.applyLoaded(villager);
            }
        }

        @Override
        public void teleportTo(double x, double y, double z, float yaw) {
            Location current = villager.getLocation();
            villager.teleport(new Location(current.getWorld(), x, y, z, yaw, current.getPitch()));
        }

        @Override
        public void setPlazaOwned(String value) {
            villager.getPersistentDataContainer()
                    .set(PLAZA_OWNED_ENTITY_KEY, PersistentDataType.STRING, value);
        }
    }
}
