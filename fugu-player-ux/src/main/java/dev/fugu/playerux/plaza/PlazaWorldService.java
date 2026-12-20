package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import dev.fugu.playerux.plaza.PlazaOwnershipStore.StartupVerdict;
import java.io.File;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 専用ワールド {@code fugu_hub} の所有証明・生成・建築敷設・実効可用性公開（B-304 §3.2）。
 *
 * <p>Fail-Closed 契約: {@code plaza.enabled=false} または {@link PlazaStore} が不健全な
 * ときはワールド作成・ロード・{@code plaza-ownership.yml} 作成を一切行わない。
 * 所有確認（{@link PlazaOwnershipStore}）が成立した場合にのみチャンク
 * {@code [-4..4, -4..4]} をロードし {@link PlazaBlueprint#buildBlocks()} を敷設する。
 */
public final class PlazaWorldService implements PlazaAvailabilitySpi {

    private final JavaPlugin plugin;
    private final PlazaConfig config;
    private final PlazaStore plazaStore;
    private final PlazaOwnershipStore ownershipStore;

    private volatile World activeWorld;
    private volatile UUID activeWorldUid;
    private volatile boolean started;
    private volatile boolean serviceRegistered;

    public PlazaWorldService(JavaPlugin plugin, PlazaConfig config, PlazaStore plazaStore,
            PlazaOwnershipStore ownershipStore) {
        this.plugin = plugin;
        this.config = config;
        this.plazaStore = plazaStore;
        this.ownershipStore = ownershipStore;
    }

    /** 起動時一度だけ呼ぶ。実効有効になった場合は {@code true}。 */
    public synchronized boolean start() {
        if (started) {
            return isPlazaAvailable();
        }
        started = true;
        if (!config.enabled()) {
            plugin.getLogger().info(
                    "B-304 adventure plaza disabled by config (plaza.enabled=false); "
                            + "/hub keeps legacy /menu behavior");
            return false;
        }
        if (!plazaStore.isHealthy()) {
            plugin.getLogger().warning(
                    "B-304 plaza store is unhealthy; plaza world is not created or loaded");
            return false;
        }
        String name = config.worldName();
        File worldContainer = Bukkit.getWorldContainer();
        File primaryWorldFolder = !Bukkit.getWorlds().isEmpty() ? Bukkit.getWorlds().get(0).getWorldFolder() : new File(worldContainer, "world");
        File levelRoot = resolveLevelRoot(primaryWorldFolder);
        if (levelRoot == null && worldContainer != null) {
            levelRoot = resolveLevelRoot(new File(worldContainer, "world"));
        }
        if (levelRoot == null && worldContainer == null) {
            // level root も world container も得られない異常環境では、ワールド作成へ進まない。
            plugin.getLogger().warning(
                    "B-304 plaza level root could not be resolved and world container is unavailable; "
                            + "stopping fail-closed without creating the plaza world");
            activeWorld = null;
            activeWorldUid = null;
            return false;
        }
        boolean dirExists = resolvePlazaWorldDirExists(worldContainer, primaryWorldFolder, name);
        StartupVerdict verdict = ownershipStore.inspectBeforeWorldLoad(dirExists);
        switch (verdict) {
            case HALTED_UNOWNED_OR_CORRUPT -> {
                // 同名の未知/破損ワールドは一切触らず停止する（activeWorldUid は null のまま）。
                plugin.getLogger().warning(
                        "B-304 plaza ownership check halted for world '" + name
                                + "'; plaza is unavailable and the world was not touched");
                activeWorld = null;
                activeWorldUid = null;
                return false;
            }
            case CREATE_NEW_ALLOWED -> {
                if (Bukkit.getWorld(name) != null) {
                    plugin.getLogger().warning(
                            "B-304 plaza world '" + name + "' is already loaded without an ownership "
                                    + "record; stopping fail-closed without touching it");
                    return false;
                }
                World created = createPlazaWorld(name);
                if (created == null) {
                    return false;
                }
                boolean recorded = ownershipStore.recordNewlyCreatedWorld(
                        created.getName(), created.getUID(),
                        AdventurePlazaConstants.BLUEPRINT_GENERATION,
                        AdventurePlazaConstants.CONFIG_GENERATION);
                if (!recorded) {
                    plugin.getLogger().severe(
                            "B-304 failed to record ownership for newly created plaza world '"
                                    + name + "'; unloading the unrecorded world and stopping");
                    unloadQuietly(created);
                    activeWorld = null;
                    activeWorldUid = null;
                    return false;
                }
                finishSetup(created);
                return isPlazaAvailable();
            }
            case OWNED_CANDIDATE -> {
                if (!name.equals(ownershipStore.worldName())) {
                    plugin.getLogger().warning(
                            "B-304 recorded plaza world name '" + ownershipStore.worldName()
                                    + "' differs from configured '" + name + "'; stopping");
                    return false;
                }
                World world = Bukkit.getWorld(name);
                boolean loadedByUs = false;
                if (world == null) {
                    if (!dirExists) {
                        // 所有記録あり・ワールドフォルダ削除済み: 空ワールドを新規生成しない。
                        plugin.getLogger().warning(
                                "B-304 recorded plaza world '" + name
                                        + "' folder is missing; stopping fail-closed "
                                        + "without creating an empty world");
                        activeWorld = null;
                        activeWorldUid = null;
                        return false;
                    }
                    world = createPlazaWorld(name);
                    loadedByUs = true;
                }
                if (world == null) {
                    return false;
                }
                if (!ownershipStore.verifyLoadedWorld(world.getName(), world.getUID())) {
                    plugin.getLogger().warning(
                            "B-304 plaza world UID mismatch for '" + name + "'; stopping");
                    if (loadedByUs) {
                        unloadQuietly(world);
                    }
                    activeWorld = null;
                    activeWorldUid = null;
                    return false;
                }
                finishSetup(world);
                return isPlazaAvailable();
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * {@code worldFolder} から最大8階層まで親へ遡り、{@code players/} ディレクトリまたは
     * {@code level.dat} ファイルを持つ最初のディレクトリを level root として返す
     * （見つからなければ {@code null}）。
     *
     * <p>Paper 26.2 では {@link World#getWorldFolder()} が
     * {@code <levelRoot>/dimensions/minecraft/overworld} を返すため、そのままでは
     * level root 相対のカスタムワールド配置を検知できない（{@code PlayerdataPaths} と同規則）。
     */
    static File resolveLevelRoot(File worldFolder) {
        if (worldFolder == null) {
            return null;
        }
        File p = worldFolder;
        for (int i = 0; i < 8 && p != null; i++) {
            if (new File(p, "players").isDirectory() || new File(p, "level.dat").isFile()) {
                return p;
            }
            p = p.getParentFile();
        }
        return null;
    }

    /**
     * Paper 26.2 のカスタムワールド保存レイアウトに対応する存在判定（純粋静的・null/blank安全）。
     * {@code primaryWorldFolder} から解決した level root 配下の
     * {@code dimensions/minecraft/<name>}、{@code dimensions/bukkit/<name>}、および旧レイアウト
     * {@code <worldContainer>/<name>} のいずれかがディレクトリなら true。
     */
    static boolean resolvePlazaWorldDirExists(File worldContainer, File primaryWorldFolder,
            String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return false;
        }
        File levelRoot = resolveLevelRoot(primaryWorldFolder);
        if (levelRoot == null && worldContainer != null) {
            levelRoot = resolveLevelRoot(new File(worldContainer, "world"));
        }
        if (levelRoot != null
                && new File(levelRoot, "dimensions/minecraft/" + worldName).isDirectory()) {
            return true;
        }
        if (levelRoot != null
                && new File(levelRoot, "dimensions/bukkit/" + worldName).isDirectory()) {
            return true;
        }
        if (worldContainer != null && new File(worldContainer, worldName).isDirectory()) {
            return true;
        }
        return false;
    }

    private World createPlazaWorld(String name) {
        try {
            World world = new WorldCreator(name)
                    .generator(new PlazaVoidGenerator())
                    .environment(World.Environment.NORMAL)
                    .generateStructures(false)
                    .createWorld();
            if (world == null) {
                plugin.getLogger().warning(
                        "B-304 plaza world creation returned null for '" + name + "'");
            }
            return world;
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "B-304 plaza world creation failed for '" + name + "'", ex);
            return null;
        }
    }

    private void unloadQuietly(World world) {
        try {
            if (world != null && Bukkit.getWorld(world.getUID()) != null) {
                Bukkit.unloadWorld(world, false);
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 failed to unload unrecorded plaza world '" + world.getName() + "'", ex);
        }
    }

    /** 所有確認成立後にのみ呼ぶ: チャンクロード→建築敷設→GameRule/スポーン→SPI公開。 */
    private void finishSetup(World world) {
        activeWorld = world;
        activeWorldUid = world.getUID();
        for (int cx = PlazaBlueprint.MIN_CHUNK; cx <= PlazaBlueprint.MAX_CHUNK; cx++) {
            for (int cz = PlazaBlueprint.MIN_CHUNK; cz <= PlazaBlueprint.MAX_CHUNK; cz++) {
                try {
                    world.getChunkAt(cx, cz);
                    world.setChunkForceLoaded(cx, cz, true);
                } catch (RuntimeException ex) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "B-304 plaza chunk load failed at " + cx + "," + cz, ex);
                }
            }
        }
        applyBlueprint(world);
        applyGameRulesAndSpawn(world);
        registerAvailabilityService();
        notifyAvailabilityChanged();
        plugin.getLogger().info("B-304 adventure plaza world ready: name=" + world.getName()
                + ", uid=" + world.getUID());
    }

    private void applyBlueprint(World world) {
        for (PlazaBlueprint.BlockSpec spec : PlazaBlueprint.buildBlocks()) {
            Material material = Material.matchMaterial(spec.material());
            if (material == null) {
                plugin.getLogger().warning(
                        "B-304 blueprint material not found: " + spec.material());
                continue;
            }
            BlockData data;
            try {
                data = Bukkit.createBlockData(material);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "B-304 blueprint BlockData failed: " + spec.material(), ex);
                continue;
            }
            if (data instanceof Ageable ageable) {
                int age = Math.max(0, Math.min(ageable.getMaximumAge(), spec.age()));
                ageable.setAge(age);
            }
            if (data instanceof Farmland farmland) {
                // BlockSpec.age は farmland では湿潤度を運ぶ（最大値 = 完全湿潤）。
                int moisture = Math.max(0,
                        Math.min(farmland.getMaximumMoisture(), spec.age()));
                farmland.setMoisture(moisture);
            }
            if (data instanceof Levelled levelled) {
                int level = Math.max(levelled.getMinimumLevel(),
                        Math.min(levelled.getMaximumLevel(), spec.level()));
                levelled.setLevel(level);
            }
            if (data instanceof Lightable lightable) {
                // Campfire も Lightable を継承するため lit="spec.lit" を正確に反映する。
                lightable.setLit(spec.lit());
            }
            if (data instanceof Directional directional && !spec.facing().isBlank()) {
                try {
                    BlockFace face = BlockFace.valueOf(spec.facing());
                    if (directional.getFaces().contains(face)) {
                        directional.setFacing(face);
                    }
                } catch (IllegalArgumentException ignored) {
                    // 未知の facing 名は設計図の既定方向のままにする。
                }
            }
            if (data instanceof Waterlogged waterlogged) {
                try {
                    waterlogged.setWaterlogged(spec.waterlogged());
                } catch (IllegalArgumentException ignored) {
                    // 水没不可な BlockData は既定のまま。
                }
            }
            Block block = world.getBlockAt(spec.x(), spec.y(), spec.z());
            block.setBlockData(data, false);
        }
    }

    private void applyGameRulesAndSpawn(World world) {
        // 設計メモ §3.2 正本列挙に完全一致させる（ANNOUNCE_ADVANCEMENTS は
        // 冒険ガイド実績通知を妨げうるため変更しない）。
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_PATROL_SPAWNING, false);
        world.setGameRule(GameRule.DO_TRADER_SPAWNING, false);
        world.setGameRule(GameRule.DO_WARDEN_SPAWNING, false);
        world.setGameRule(GameRule.DO_INSOMNIA, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.MOB_GRIEFING, false);
        world.setGameRule(GameRule.KEEP_INVENTORY, true);
        world.setGameRule(GameRule.SPAWN_RADIUS, 0);
        world.setGameRule(GameRule.RANDOM_TICK_SPEED, 0);
        world.setTime(6000L);
        world.setStorm(false);
        world.setThundering(false);
        world.setWeatherDuration(1_000_000);
        world.setThunderDuration(1_000_000);
        world.setSpawnLocation(0, 65, 0);
    }

    private void registerAvailabilityService() {
        if (serviceRegistered || plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        try {
            Bukkit.getServicesManager().register(
                    PlazaAvailabilitySpi.class, this, plugin, ServicePriority.Normal);
            serviceRegistered = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 failed to register PlazaAvailabilitySpi", ex);
        }
    }

    /**
     * 稼働中にランタイムが利用不可になった際、SPI登録（所有UID保護照会）は維持したまま
     * 全員へコマンド再送を通知する（isPlazaAvailable は false に縮退）。
     */
    public synchronized void onRuntimeUnavailable(String reason) {
        if (plugin != null) {
            plugin.getLogger().warning("B-304 plaza runtime unavailable: " + reason);
        }
        notifyAvailabilityChanged();
    }

    /** 状態変化時にオンライン全員へコマンド再送を通知する（Companion 可用性連動）。 */
    public void notifyAvailabilityChanged() {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            try {
                player.updateCommands();
            } catch (RuntimeException ignored) {
                // 1人の失敗で全体を止めない。
            }
        }
    }

    // ------------------------------------------------------------------ SPI

    @Override
    public boolean isPlazaAvailable() {
        return config.enabled()
                && plazaStore.isHealthy()
                && activeWorld != null
                && activeWorldUid != null
                && ownershipStore.isVerifiedOwned()
                && !ownershipStore.isHalted();
    }

    @Override
    public boolean isPlazaAvailableFor(UUID playerId) {
        if (playerId == null || !isPlazaAvailable()) {
            return false;
        }
        Player player = Bukkit.getPlayer(playerId);
        return player != null && player.isOnline()
                && player.hasPermission(AdventurePlazaConstants.PERM_USE);
    }

    @Override
    public boolean isOwnedPlazaWorld(UUID worldUid) {
        return isOwnedPlazaUid(worldUid);
    }

    // ------------------------------------------------------------------ accessors

    public PlazaConfig config() {
        return config;
    }

    public PlazaStore plazaStore() {
        return plazaStore;
    }

    public PlazaOwnershipStore ownershipStore() {
        return ownershipStore;
    }

    public String worldName() {
        return config.worldName();
    }

    public World activeWorld() {
        return activeWorld;
    }

    public Optional<World> plazaWorld() {
        return Optional.ofNullable(activeWorld);
    }

    public Optional<UUID> activeWorldUid() {
        return Optional.ofNullable(activeWorldUid);
    }

    /** 所有確認済み広場ワールド自身かどうか（名前だけの同名ワールドは対象外）。 */
    public boolean isOwnedPlazaWorld(World world) {
        return world != null && isOwnedPlazaUid(world.getUID())
                && config.worldName().equals(world.getName());
    }

    boolean isOwnedPlazaUid(UUID worldUid) {
        return worldUid != null && activeWorldUid != null && activeWorldUid.equals(worldUid);
    }

    void attachVerifiedWorldForTest(World world, UUID worldUid, boolean registered) {
        this.activeWorld = world;
        this.activeWorldUid = worldUid;
        this.started = true;
        this.serviceRegistered = registered;
    }

    boolean isServiceRegisteredForTest() {
        return serviceRegistered;
    }

    /** 名前が広場設定名と一致するワールド（無効化時の残留検出用。所有は保証しない）。 */
    public boolean isPlazaNamedWorld(World world) {
        return world != null && config.worldName().equals(world.getName());
    }

    public Location plazaSpawnLocation() {
        World world = activeWorld;
        if (world == null) {
            return null;
        }
        return new Location(world, PlazaBlueprint.SPAWN_X, PlazaBlueprint.SPAWN_Y,
                PlazaBlueprint.SPAWN_Z, PlazaBlueprint.SPAWN_YAW, PlazaBlueprint.SPAWN_PITCH);
    }

    /** 停止処理: SPI 登録解除と可用性状態のリセット（所有ワールド自体はアンロードしない）。 */
    public synchronized void shutdown() {
        started = false;
        if (serviceRegistered) {
            if (Bukkit.getServer() != null) {
                try {
                    Bukkit.getServicesManager().unregister(PlazaAvailabilitySpi.class, this);
                } catch (RuntimeException ignored) {
                    // 停止時の解除失敗は致命的でない。
                }
            }
            serviceRegistered = false;
        }
        activeWorld = null;
        activeWorldUid = null;
        if (plugin != null && plugin.isEnabled()) {
            notifyAvailabilityChanged();
        }
    }
}
