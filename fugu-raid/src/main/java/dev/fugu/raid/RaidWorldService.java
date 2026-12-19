package dev.fugu.raid;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Dedicated void world + P3 multi-floor async synthesis, sparse chunk preload, evacuation, and batched placement. */
public final class RaidWorldService {
    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidLiftService elevator;
    private final int workerThreads;
    private final ExecutorService workerExecutor;
    private final RaidBuildLifecycle<Location> lifecycle = new RaidBuildLifecycle<>();
    private final Set<UUID> internalTeleportAllow = ConcurrentHashMap.newKeySet();
    private final AtomicLong generationSeq = new AtomicLong(0L);

    private volatile long activeGenerationId;
    private volatile Long buildingSeed;
    private volatile RaidBuildState state = RaidBuildState.IDLE;
    private volatile boolean built;
    private volatile boolean shuttingDown;
    private volatile RaidLayout layout;
    private volatile RaidBuildPlan currentPlan;
    private volatile List<Location> lootLocations = List.of();
    private volatile List<RaidChestSpec> lastChestSpecs = List.of();
    private volatile List<RaidMobSpec> lastMobSpecs = List.of();
    private volatile List<RaidExtractPoint> extractPoints = List.of();
    private volatile RaidBuildMetrics lastMetrics;
    private volatile List<RaidBuildBounds> dirtyRegions = List.of();
    private volatile int builtCellStride;
    private volatile int builtFloorY;
    private volatile int builtFloorSeparationX;
    private volatile BuildHandle activeHandle;
    private volatile RaidRunService runService;
    private volatile RaidMobService mobService;
    private volatile RaidBossService bossService;
    private volatile RaidDecorDisplayService decorService;
    private volatile RaidEncounterService encounterService;

    public record RunBuildRequest(long generationId, long seed) {}

    public RaidWorldService(
            JavaPlugin plugin, RaidConfig config, RaidLiftService elevator) {
        this(plugin, config, elevator, null);
    }

    public RaidWorldService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidLiftService elevator,
            RaidMobService mobService) {
        this.plugin = plugin;
        this.config = config;
        this.elevator = elevator;
        this.mobService = mobService;
        this.elevator.bindWorldGuard(this::isPlacing, this::teleportPlayer);
        this.workerThreads = config.workerThreads();
        this.builtCellStride = config.maxRoomSize();
        this.builtFloorY = config.bottomFloorY();
        this.builtFloorSeparationX = config.floorSeparationX();
        AtomicInteger threadNumber = new AtomicInteger(1);
        this.workerExecutor =
                Executors.newFixedThreadPool(
                        this.workerThreads,
                        runnable -> {
                            Thread thread =
                                    new Thread(
                                            runnable,
                                            "fugu-raid-worker-" + threadNumber.getAndIncrement());
                            thread.setDaemon(true);
                            return thread;
                        });
    }

    public void bindRunService(RaidRunService runService) {
        this.runService = runService;
    }

    public RaidLiftService liftService() {
        return elevator;
    }

    public void bindMobService(RaidMobService mobService) {
        this.mobService = mobService;
    }

    public void bindBossService(RaidBossService bossService) {
        this.bossService = bossService;
    }

    public void bindDecorService(RaidDecorDisplayService decorService) {
        this.decorService = decorService;
    }

    public void bindEncounterService(RaidEncounterService encounterService) {
        this.encounterService = encounterService;
    }

    public RaidBuildPlan currentBuildPlan() {
        return currentPlan;
    }

    public int uniqueTemplateCount() {
        RaidBuildPlan plan = currentPlan;
        return plan == null ? 0 : plan.uniqueTemplateIds().size();
    }

    public int plannedMobCount() {
        RaidBuildPlan plan = currentPlan;
        return plan == null ? 0 : plan.mobSpawns().size();
    }

    public int aliveMobCount() {
        RaidMobService mobs = mobService;
        return mobs == null ? 0 : mobs.aliveCount();
    }

    public World raidWorldOrNull() {
        return Bukkit.getServer() != null ? Bukkit.getWorld(config.worldName()) : null;
    }

    public World ensureWorld() {
        World existing = Bukkit.getWorld(config.worldName());
        if (existing != null) {
            configureWorld(existing);
            return existing;
        }
        WorldCreator creator = new WorldCreator(config.worldName());
        creator.generator(new VoidChunkGenerator());
        creator.generateStructures(false);
        creator.environment(World.Environment.NORMAL);
        creator.type(WorldType.NORMAL);
        World world = creator.createWorld();
        if (world == null) {
            throw new IllegalStateException("Could not create raid world " + config.worldName());
        }
        configureWorld(world);

        int width = config.layoutWidth();
        int depth = config.layoutDepth();
        // B-230: initial/test world floors align with the tier-unspecified build tier (T1).
        int floors = floorCountForBuild(null);
        int stride = config.maxRoomSize();
        int floorY = config.bottomFloorY();
        int interiorHeight = config.interiorHeight();
        int sepX =
                RaidCoordinates.effectiveFloorSeparationX(
                        config.floorSeparationX(), width * stride, Bukkit.getViewDistance());
        List<RaidBuildBounds> initialRegions = new ArrayList<>(floors);
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight() - 1;
        for (int f = 0; f < floors; f++) {
            initialRegions.add(
                    RaidBuildBounds.floorClearBounds(
                            RaidCoordinates.floorOriginX(f, sepX),
                            width,
                            depth,
                            stride,
                            floorY,
                            interiorHeight,
                            minY,
                            maxY));
        }
        applyWorldBorder(world, initialRegions);
        world.setSpawnLocation(
                RaidCoordinates.slotOriginX(0, 0, stride, sepX) + stride / 2,
                (int) RaidCoordinates.playerFeetY(floorY),
                RaidCoordinates.slotOriginZ(0, stride) + stride / 2);
        plugin.getLogger().info("Raid world created: " + world.getName());
        return world;
    }

    private static void configureWorld(World world) {
        if (Bukkit.getServer() != null && Bukkit.getVersion() != null) {
            world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
            world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
            world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
            world.setGameRule(GameRule.KEEP_INVENTORY, true);
        }
        world.setAutoSave(false);
        world.setDifficulty(Difficulty.NORMAL);
        world.setTime(18_000L);
        world.setStorm(false);
        world.setThundering(false);
    }

    public void rebuild(Long requestedSeed) {
        rebuildAsync(requestedSeed, null);
    }

    public RunBuildRequest startRunBuild(
            Long requestedSeed, java.util.function.BiConsumer<Long, Long> onAssigned) {
        return startRunBuild(requestedSeed, null, onAssigned);
    }

    public RunBuildRequest startRunBuild(
            Long requestedSeed,
            RaidTier tier,
            java.util.function.BiConsumer<Long, Long> onAssigned) {
        long seed = rebuildAsyncInternal(requestedSeed, tier, null, onAssigned);
        return new RunBuildRequest(activeGenerationId, seed);
    }

    public long rebuildAsync(Long requestedSeed, UUID requesterUuid) {
        if (runService != null && runService.isBusy()) {
            if (requesterUuid != null) {
                Player requester = Bukkit.getPlayer(requesterUuid);
                if (requester != null && requester.isOnline()) {
                    requester.sendMessage(
                            "§cレイドラン進行中は再生成できません。先に /raid end を実行してください。");
                }
            }
            return requestedSeed == null ? 0L : requestedSeed;
        }
        return rebuildAsyncInternal(requestedSeed, null, requesterUuid, null);
    }

    private long rebuildAsyncInternal(
            Long requestedSeed,
            RaidTier tier,
            UUID requesterUuid,
            java.util.function.BiConsumer<Long, Long> onAssigned) {
        long seed =
                requestedSeed == null
                        ? ThreadLocalRandom.current().nextLong()
                        : requestedSeed;
        if (shuttingDown) {
            return seed;
        }

        BuildHandle previous = activeHandle;
        if (previous != null) {
            previous.cancel();
            activeHandle = null;
        }

        List<RaidBuildLifecycle.PendingTeleport> dropped = lifecycle.onSupersede(seed);
        for (RaidBuildLifecycle.PendingTeleport droppedEntry : dropped) {
            Player droppedPlayer = Bukkit.getPlayer(droppedEntry.uuid());
            if (droppedPlayer != null && droppedPlayer.isOnline()) {
                droppedPlayer.sendMessage("§e別シードでの再生成が開始されたため、待機を解除しました。");
            }
        }

        long generationId = generationSeq.incrementAndGet();
        activeGenerationId = generationId;
        buildingSeed = seed;
        state = RaidBuildState.SYNTHESIZING;
        if (onAssigned != null) {
            onAssigned.accept(seed, generationId);
        }

        long buildStartNanos = System.nanoTime();
        int width = config.layoutWidth();
        int depth = config.layoutDepth();
        // B-230: tier-unspecified builds (/raid test, /raid rebuild) are T1-equivalent
        // (2F), matching the TIER_1 decor/spawn path in join/onSynthesisFinished instead of
        // the unrelated config.layoutFloors()/run-duration defaults.
        RaidTier effectiveTier = effectiveTierForBuild(tier);
        int floorCount = effectiveTier.floors();
        int minRoomSize = config.minRoomSize();
        int maxRoomSize = config.maxRoomSize();
        int configuredSepX = config.floorSeparationX();
        int viewDistance = Bukkit.getViewDistance();
        int floorSpanX = width * maxRoomSize;
        int floorSeparationX =
                RaidCoordinates.effectiveFloorSeparationX(
                        configuredSepX, floorSpanX, viewDistance);
        if (floorSeparationX != configuredSepX) {
            plugin.getLogger()
                    .info(
                            "Adjusted floor-separation-x from "
                                    + configuredSepX
                                    + " to "
                                    + floorSeparationX
                                    + " (floorSpanX="
                                    + floorSpanX
                                    + ", viewDistance="
                                    + viewDistance
                                    + ")");
        }
        int floorY = config.bottomFloorY();
        int interiorHeight = config.interiorHeight();
        double budgetMs = config.batchBudgetMillis();
        long budgetNanos = Math.max(1L, Math.round(budgetMs * 1_000_000.0));
        int maxBlocksPerTick = config.maxBlocksPerTick();
        List<RaidBuildBounds> previousRegions = List.copyOf(this.dirtyRegions);

        BuildHandle handle =
                new BuildHandle(
                        generationId,
                        seed,
                        buildStartNanos,
                        maxRoomSize,
                        floorY,
                        floorSeparationX,
                        budgetMs,
                        budgetNanos,
                        maxBlocksPerTick);
        activeHandle = handle;

        try {
            long ensureStart = System.nanoTime();
            World world = ensureWorld();
            handle.worldPrepareNanos += Math.max(0L, System.nanoTime() - ensureStart);
            if (mobService != null) {
                mobService.stopNewDrops();
                mobService.purgeOwnedEntities(world, false);
            }
            if (encounterService != null) {
                encounterService.purgeOwnedEntities(world);
            }
            if (decorService != null) {
                decorService.shutdown(world);
            }

            int worldMinY = world.getMinHeight();
            int worldMaxY = world.getMaxHeight() - 1;
            RaidSynthesisTask task =
                    RaidModuleSynthesizer.startAsync(
                            width,
                            depth,
                            floorCount,
                            minRoomSize,
                            maxRoomSize,
                            floorSeparationX,
                            floorY,
                            interiorHeight,
                            seed,
                            previousRegions,
                            worldMinY,
                            worldMaxY,
                            config.secondaryExtractEnabled(),
                            config.maxMobsPerFloor(),
                            effectiveTier,
                            workerExecutor,
                            workerThreads,
                            () -> handle.isInactive(activeGenerationId, shuttingDown));
            handle.synthesisTask = task;

            if (handle.isInactive(activeGenerationId, shuttingDown)) {
                task.cancel();
                return seed;
            }

            task.planFuture()
                    .whenComplete(
                            (plan, error) -> {
                                if (handle.isInactive(activeGenerationId, shuttingDown)
                                        || !plugin.isEnabled()) {
                                    return;
                                }
                                scheduleMain(
                                        () ->
                                                onSynthesisFinished(
                                                        handle, world, plan, error, requesterUuid));
                            });
        } catch (Throwable error) {
            failGeneration(handle, requesterUuid, error);
        }
        return seed;
    }

    public boolean isReadyLayoutAvailable() {
        return state == RaidBuildState.READY && built;
    }

    long activeGenerationId() {
        return activeGenerationId;
    }

    public void join(Player player) {
        join(player, null);
    }

    public void join(Player player, Long seed) {
        if (shuttingDown || player == null) {
            return;
        }
        if (runService != null && runService.isBusy()) {
            player.sendMessage(
                    "§cレイドラン進行中は /raid test を使用できません。参加は同一パーティのみ /raid join 可（ソロ開始ランは不可）、終了は /raid end を使用してください。");
            return;
        }
        boolean isAdmin = player.hasPermission("fugu.raid.admin");
        if (seed != null && !isAdmin) {
            player.sendMessage("§cseed指定テストはOPのみ使用できます（/raid test で参加）");
            return;
        }
        if (state == RaidBuildState.READY && built && seed == null) {
            try {
                World world = ensureWorld();
                if (teleportToRaidEntrance(player, entranceLocation(world))) {
                    RaidBuildPlan readyPlan = currentPlan;
                    if (decorService != null
                            && readyPlan != null
                            && readyPlan.layout().floorCount() >= 2
                            && decorService.activeDisplayCount() == 0) {
                        decorService.spawnForPlan(
                                world,
                                readyPlan,
                                RaidTier.TIER_1,
                                "test-" + activeGenerationId,
                                null);
                    }
                    if (mobService != null
                            && config.mobsEnabled()
                            && config.mobsSpawnInTest()
                            && readyPlan != null
                            && readyPlan.layout().floorCount() >= 2
                            && mobService.aliveCount() == 0) {
                        mobService.spawnPlannedMobs(
                                world,
                                readyPlan.layout(),
                                readyPlan,
                                "test-" + activeGenerationId,
                                false);
                    }
                    RaidLayout current = layout;
                    player.sendMessage(
                            "§aレイドへ移動しました。seed="
                                    + (current == null ? "?" : current.seed())
                                    + " floors="
                                    + (current == null ? 0 : current.floorCount())
                                    + " modules="
                                    + (current == null ? 0 : current.cells().size()));
                } else {
                    player.sendMessage("§cレイドへの移動に失敗しました。");
                }
            } catch (Throwable error) {
                plugin.getLogger().log(Level.SEVERE, "Failed to join ready raid", error);
                player.sendMessage("§cレイドへの移動に失敗しました。");
            }
            return;
        }

        if (!isAdmin) {
            player.sendMessage("§cテストレイドの生成・再生成はOPのみ実行できます。");
            return;
        }

        Long currentBuilding = buildingSeed;
        boolean inFlight =
                state == RaidBuildState.SYNTHESIZING || state == RaidBuildState.PLACING;
        if (inFlight && (seed == null || (currentBuilding != null && currentBuilding.equals(seed)))) {
            lifecycle.enqueue(player.getUniqueId(), seed, false);
            player.sendMessage("§eレイドを生成中です…完了後に自動で移動します。");
            return;
        }

        lifecycle.enqueue(player.getUniqueId(), seed, false);
        player.sendMessage("§eレイドを生成中です…完了後に自動で移動します。");
        rebuildAsync(seed, null);
    }

    public void leave(Player player) {
        UUID uuid = player.getUniqueId();
        RaidBuildLifecycle.LeaveResult<Location> result = lifecycle.onLeave(uuid, isInRaid(player));
        if (!result.wasInRaid()) {
            if (result.cancelledWait()) {
                player.sendMessage("§aレイド生成の待機をキャンセルしました。");
                return;
            }
            player.sendMessage("§eレイドの中にいません。");
            return;
        }
        Location back = result.returnLocation();
        if (back == null || back.getWorld() == null) {
            back = defaultSafeSpawnLocation();
        }
        if (!teleportPlayer(player, back)) {
            if (result.returnLocation() != null) {
                lifecycle.saveReturnIfAbsent(uuid, result.returnLocation());
            }
            player.sendMessage("§cレイドからの移動がキャンセルされました。");
            return;
        }
        player.sendMessage("§aレイドから戻りました。");
        cleanupTestMobsIfEmpty(null);
    }

    public void onPlayerQuit(UUID uuid) {
        lifecycle.onPlayerQuit(uuid);
        cleanupTestMobsIfEmpty(uuid);
    }

    /**
     * Cleans up owned {@code /raid test} entities whenever no players remain inside
     * {@code fugu_raid} and no active/starting/finishing raid run is in progress (P1-08).
     */
    private void cleanupTestMobsIfEmpty(UUID excludingUuid) {
        if (runService != null && runService.isBusy()) {
            return;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (excludingUuid != null && excludingUuid.equals(online.getUniqueId())) {
                continue;
            }
            if (isInRaid(online)) {
                return;
            }
        }
        RaidMobService mobs = this.mobService;
        World raidWorld = raidWorldOrNull();
        if (mobs != null && raidWorld != null) {
            mobs.stopNewDrops();
            mobs.purgeOwnedEntities(raidWorld, false);
        }
        RaidBossService bosses = this.bossService;
        if (bosses != null && raidWorld != null) {
            bosses.purgeOwnedEntities(raidWorld);
        }
        RaidEncounterService encounters = this.encounterService;
        if (encounters != null && raidWorld != null) {
            encounters.purgeOwnedEntities(raidWorld);
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null && raidWorld != null) {
            decor.shutdown(raidWorld);
        }
    }

    public void handleJoinDuringPlacing(Player player) {
        if (player == null || !isPlacing() || !isInRaid(player)) {
            return;
        }
        player.closeInventory();
        Location safe = safeHoldingLocation(player);
        boolean evacuated =
                lifecycle.onLateJoinDuringPlacing(
                        player.getUniqueId(),
                        uuid -> teleportPlayer(player, safe) && !isInRaid(player));
        if (evacuated) {
            player.sendMessage("§eレイド再生成中のため一時退避しました。完了後に自動で戻ります。");
            return;
        }
        failGeneration(
                activeHandle,
                null,
                new IllegalStateException(
                        "Failed to evacuate late-joining player during PLACING: "
                                + player.getUniqueId()));
    }

    public Location handleRespawnDuringPlacing(Player player) {
        Location saved = lifecycle.onRespawnDuringPlacing(player.getUniqueId());
        if (saved != null && saved.getWorld() != null && !isRaidWorld(saved.getWorld())) {
            return saved;
        }
        return defaultSafeSpawnLocation();
    }

    public Location safeHoldingLocation(Player player) {
        Location saved = player == null ? null : lifecycle.getReturn(player.getUniqueId());
        if (saved != null && saved.getWorld() != null && !isRaidWorld(saved.getWorld())) {
            return saved;
        }
        return defaultSafeSpawnLocation();
    }

    public boolean isInRaid(Player player) {
        return player != null && isRaidWorld(player.getWorld());
    }

    public boolean isRaidWorld(World world) {
        return world != null && config.worldName().equals(world.getName());
    }

    public boolean isPlacing() {
        return state == RaidBuildState.PLACING;
    }

    public boolean isInternalTeleportAllowed(UUID uuid) {
        return uuid != null && internalTeleportAllow.contains(uuid);
    }

    public int raidPlayerCount() {
        return (int) Bukkit.getOnlinePlayers().stream().filter(this::isInRaid).count();
    }

    public int floorCount() {
        RaidLayout current = layout;
        return current != null ? current.floorCount() : floorCountForBuild(null);
    }

    /**
     * B-230: tier-unspecified test builds resolve to {@link RaidTier#TIER_1} (2 floors,
     * 900s-equivalent), so {@code /raid test} no longer mixes T1 decor/spawn tier with a
     * config-default 3-floor layout.
     */
    static RaidTier effectiveTierForBuild(RaidTier tier) {
        return tier != null ? tier : RaidTier.TIER_1;
    }

    static int floorCountForBuild(RaidTier tier) {
        return effectiveTierForBuild(tier).floors();
    }

    public Location entranceLocation(World world) {
        if (layout == null) {
            return cellCenter(world, new RaidCell(0, 0, 0));
        }
        RaidCell entrance = layout.entrance();
        Location loc = cellCenter(world, entrance);
        Set<RaidDirection> conns = layout.connections(entrance);
        RaidDirection lookDir = null;
        for (RaidDirection candidate : RaidDirection.values()) {
            if (conns.contains(candidate)) {
                lookDir = candidate;
                break;
            }
        }
        if (lookDir != null) {
            float yaw =
                    switch (lookDir) {
                        case NORTH -> 180f;
                        case SOUTH -> 0f;
                        case WEST -> 90f;
                        case EAST -> -90f;
                    };
            loc.setYaw(yaw);
            loc.setPitch(-12f);
        }
        return loc;
    }

    public Location exitLocation(World world) {
        if (layout == null) {
            return entranceLocation(world);
        }
        return cellCenter(world, layout.exit());
    }

    public List<RaidExtractPoint> extractPoints() {
        return extractPoints;
    }

    public boolean teleportToEntranceForRun(Player player, World world) {
        return teleportToRaidEntrance(player, entranceLocation(world));
    }

    /** Pure read: whether a return location is currently saved for {@code uuid} (nothing consumed). */
    public boolean hasReturnLocation(UUID uuid) {
        return uuid != null && lifecycle.getReturn(uuid) != null;
    }

    public Location peekReturnOrDefault(UUID uuid) {
        Location back = lifecycle.getReturn(uuid);
        if (back != null && back.getWorld() != null && !isRaidWorld(back.getWorld())) {
            return back;
        }
        return defaultSafeSpawnLocation();
    }

    public Location consumeReturnOrDefault(UUID uuid) {
        Location back = lifecycle.removeReturn(uuid);
        if (back != null && back.getWorld() != null && !isRaidWorld(back.getWorld())) {
            return back;
        }
        return defaultSafeSpawnLocation();
    }

    public boolean teleportBackToReturn(Player player) {
        if (player == null) {
            return false;
        }
        return teleportPlayer(player, consumeReturnOrDefault(player.getUniqueId()));
    }

    public void cancelWaiting(UUID uuid) {
        lifecycle.cancelWait(uuid);
    }

    /**
     * B-230 L6 minimal integration: cancels the in-flight run build generation (STARTING
     * all-left abort). A generation id {@code <= 0} cancels whatever build is active.
     * Delayed synthesis/placement callbacks observe the cancelled handle and no-op, so a
     * late completion cannot resurrect an aborted run.
     *
     * @return true if an active build handle was cancelled
     */
    public boolean cancelActiveRunBuild(long generationId) {
        BuildHandle handle = activeHandle;
        if (handle == null) {
            return false;
        }
        if (generationId > 0 && handle.generationId != generationId) {
            return false;
        }
        handle.cancel();
        if (activeHandle == handle) {
            activeHandle = null;
        }
        if (state == RaidBuildState.SYNTHESIZING || state == RaidBuildState.PLACING) {
            state = RaidBuildState.FAILED;
            built = false;
        }
        return true;
    }

    public void purgeRaidItemEntities() {
        World world = raidWorldOrNull();
        if (world == null) {
            return;
        }
        RaidMobService mobs = mobService;
        if (mobs != null) {
            mobs.purgeOwnedEntities(world, false);
            return;
        }
        for (org.bukkit.entity.Item item : world.getEntitiesByClass(org.bukkit.entity.Item.class)) {
            if (RaidLootTag.isRaidLoot(item.getItemStack())
                    && !RaidMobService.isPendingSelfDrop(item)) {
                item.remove();
            }
        }
    }

    public int floorAtX(double x) {
        RaidLayout current = layout;
        if (current == null) {
            return -1;
        }
        int floors = current.floorCount();
        int sepX = current.floorSeparationX();
        int spanX = current.width() * current.cellStride();
        for (int f = 0; f < floors; f++) {
            int originX = RaidCoordinates.floorOriginX(f, sepX);
            if (x >= originX - 8.0 && x <= originX + spanX + 8.0) {
                return f;
            }
        }
        return -1;
    }

    public Location defaultSafeSpawn() {
        return defaultSafeSpawnLocation();
    }

    public String status() {
        World world = Bukkit.getWorld(config.worldName());
        RaidBuildMetrics metrics = lastMetrics;
        RaidLayout currentLayout = layout;
        String metricsFragment =
                metrics != null
                        ? metrics.toStatusFragment()
                        : String.format(
                                Locale.ROOT,
                                "ticks=0 synthMs=0 batchMs=0 maxTickMs=0.00 budgetMs=%.2f"
                                        + " overBudgetTicks=0 workers=%d",
                                config.batchBudgetMillis(),
                                workerThreads);
        Long currentBuilding = buildingSeed;
        String buildingSeedValue =
                (state == RaidBuildState.SYNTHESIZING || state == RaidBuildState.PLACING)
                                && currentBuilding != null
                        ? Long.toString(currentBuilding)
                        : "none";
        String sizeRange =
                currentLayout == null
                        ? config.minRoomSize() + "-" + config.maxRoomSize()
                        : currentLayout.minRoomSize() + "-" + currentLayout.maxRoomSize();
        int floorSepX =
                currentLayout == null
                        ? builtFloorSeparationX
                        : currentLayout.floorSeparationX();
        return "world="
                + config.worldName()
                + " loaded="
                + (world != null)
                + " built="
                + built
                + " state="
                + state.name()
                + " buildingSeed="
                + buildingSeedValue
                + " seed="
                + (currentLayout == null ? "?" : currentLayout.seed())
                + " floors="
                + (currentLayout == null ? 0 : currentLayout.floorCount())
                + " modules="
                + (currentLayout == null ? 0 : currentLayout.cells().size())
                + " chests="
                + lootLocations.size()
                + " elevators="
                + elevator.sensorCount()
                + " players="
                + raidPlayerCount()
                + " entrance="
                + (currentLayout == null ? "?" : formatCell(currentLayout.entrance()))
                + " exit="
                + (currentLayout == null ? "?" : formatCell(currentLayout.exit()))
                + " sizeRange="
                + sizeRange
                + " floorSepX="
                + floorSepX
                + " "
                + metricsFragment
                + " extracts="
                + extractPoints.size()
                + " run="
                + (runService == null ? RaidRunState.IDLE.name() : runService.state().name())
                + " runId="
                + (runService == null || runService.activeRunId() == null
                        ? "none"
                        : runService.activeRunId())
                + " remainingSec="
                + (runService == null ? 0L : runService.remainingSeconds())
                + " participants="
                + (runService == null ? 0 : runService.participantCount())
                + " "
                + RaidCommand.formatP5StatusSuffix(
                        uniqueTemplateCount(), aliveMobCount(), plannedMobCount());
    }

    public String metricsLine() {
        if (state == RaidBuildState.SYNTHESIZING || state == RaidBuildState.PLACING) {
            Long currentBuilding = buildingSeed;
            return "metrics=building gen="
                    + activeGenerationId
                    + " seed="
                    + (currentBuilding == null ? "?" : currentBuilding);
        }
        RaidBuildMetrics metrics = lastMetrics;
        return metrics == null ? "metrics=none" : metrics.formatLog();
    }

    public List<String> mapLines() {
        return mapLines(null);
    }

    public List<String> mapLines(Integer floorFilter) {
        RaidLayout currentLayout = layout;
        if (currentLayout == null) {
            return List.of("map=empty");
        }
        if (floorFilter != null
                && (floorFilter < 0 || floorFilter >= currentLayout.floorCount())) {
            return List.of("階層は 1〜" + currentLayout.floorCount() + " の数字で指定");
        }
        List<String> lines = new ArrayList<>();
        lines.add(
                "seed="
                        + currentLayout.seed()
                        + " floors="
                        + currentLayout.floorCount()
                        + " modules="
                        + currentLayout.cells().size()
                        + " floorSepX="
                        + currentLayout.floorSeparationX()
                        + " sizeRange="
                        + currentLayout.minRoomSize()
                        + "-"
                        + currentLayout.maxRoomSize());
        for (RaidCell cell : currentLayout.cells()) {
            if (floorFilter != null && cell.floor() != floorFilter) {
                continue;
            }
            StringBuilder links = new StringBuilder();
            for (RaidDirection direction : currentLayout.connections(cell)) {
                if (!links.isEmpty()) {
                    links.append(',');
                }
                links.append(direction.name().charAt(0));
            }
            RaidRoomSize roomSize = currentLayout.roomSize(cell);
            lines.add(
                    RaidCommand.formatCellLine(
                            cell, currentLayout.type(cell), roomSize, links.toString()));
        }
        int stride = builtCellStride;
        int sepX = builtFloorSeparationX;
        int sensorY = RaidCoordinates.detectorY(builtFloorY);
        for (RaidCell elevCell : currentLayout.elevatorCells()) {
            if (floorFilter != null && elevCell.floor() != floorFilter) {
                continue;
            }
            int ex = RaidCoordinates.detectorX(elevCell, stride, sepX);
            int ez = RaidCoordinates.detectorZ(elevCell, stride);
            boolean up = elevator.hasUp(ex, sensorY, ez);
            boolean down = elevator.hasDown(ex, sensorY, ez);
            lines.add(
                    "elevator="
                            + ex
                            + ","
                            + sensorY
                            + ","
                            + ez
                            + " floor="
                            + elevCell.floor()
                            + " up="
                            + up
                            + " down="
                            + down);
        }
        for (RaidChestSpec chest : lastChestSpecs) {
            if (floorFilter != null && chest.cell().floor() != floorFilter) {
                continue;
            }
            lines.add(RaidCommand.formatChestLine(chest));
        }
        for (RaidExtractPoint point : extractPoints) {
            if (floorFilter != null && point.floor() != floorFilter) {
                continue;
            }
            lines.add(
                    "extract="
                            + point.x()
                            + ","
                            + point.y()
                            + ","
                            + point.z()
                            + " floor="
                            + point.floor()
                            + " id="
                            + point.id()
                            + " x="
                            + point.x()
                            + " y="
                            + point.y()
                            + " z="
                            + point.z());
        }
        for (RaidMobSpec mob : lastMobSpecs) {
            if (floorFilter != null && mob.floor() != floorFilter) {
                continue;
            }
            lines.add(RaidCommand.formatMobLine(mob));
        }
        return lines;
    }

    public void shutdown() {
        shuttingDown = true;
        activeGenerationId = generationSeq.incrementAndGet();
        buildingSeed = null;
        BuildHandle handle = activeHandle;
        activeHandle = null;
        if (handle != null) {
            handle.cancel();
        }
        workerExecutor.shutdownNow();
        lifecycle.drainAll();
        lifecycle.clearReturns();
        internalTeleportAllow.clear();
        dirtyRegions = List.of();
    }

    private void onSynthesisFinished(
            BuildHandle handle,
            World world,
            RaidBuildPlan plan,
            Throwable error,
            UUID requesterUuid) {
        if (handle.isInactive(activeGenerationId, shuttingDown)) {
            return;
        }
        try {
            if (error != null || plan == null) {
                failGeneration(handle, requesterUuid, error);
                return;
            }

            long preloadStart = System.nanoTime();
            Set<Long> seenChunks = new HashSet<>();
            List<CompletableFuture<?>> chunkFutures = new ArrayList<>();
            for (RaidBuildBounds region : plan.clearRegions()) {
                int minChunkX = Math.floorDiv(region.minX(), 16);
                int maxChunkX = Math.floorDiv(region.maxX(), 16);
                int minChunkZ = Math.floorDiv(region.minZ(), 16);
                int maxChunkZ = Math.floorDiv(region.maxZ(), 16);
                for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                    for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                        long chunkKey = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
                        if (seenChunks.add(chunkKey)) {
                            chunkFutures.add(world.getChunkAtAsync(cx, cz));
                        }
                    }
                }
            }
            handle.chunkFutures = List.copyOf(chunkFutures);
            CompletableFuture<Void> preloadFuture =
                    CompletableFuture.allOf(chunkFutures.toArray(CompletableFuture[]::new));
            handle.chunkPreloadFuture = preloadFuture;
            if (handle.isInactive(activeGenerationId, shuttingDown)) {
                handle.cancel();
                return;
            }
            preloadFuture.whenComplete(
                    (ignored, preloadError) -> {
                        handle.worldPrepareNanos += Math.max(0L, System.nanoTime() - preloadStart);
                        if (handle.isInactive(activeGenerationId, shuttingDown)
                                || !plugin.isEnabled()) {
                            return;
                        }
                        scheduleMain(
                                () ->
                                        onChunksPreloaded(
                                                handle, world, plan, preloadError, requesterUuid));
                    });
        } catch (Throwable ex) {
            failGeneration(handle, requesterUuid, ex);
        }
    }

    private void onChunksPreloaded(
            BuildHandle handle,
            World world,
            RaidBuildPlan plan,
            Throwable preloadError,
            UUID requesterUuid) {
        if (handle.isInactive(activeGenerationId, shuttingDown)) {
            return;
        }
        try {
            if (preloadError != null) {
                failGeneration(handle, requesterUuid, preloadError);
                return;
            }

            evacuateInRaidPlayersOrFail();
            if (hasPlayersInRaid()) {
                throw new IllegalStateException("Player remained in raid before PLACING");
            }
            if (mobService != null) {
                mobService.stopNewDrops();
                mobService.purgeOwnedEntities(world, false);
            } else {
                purgeRaidItemEntities();
            }
            if (bossService != null) {
                bossService.purgeOwnedEntities(world);
            }
            if (encounterService != null) {
                encounterService.purgeOwnedEntities(world);
            }
            if (decorService != null) {
                decorService.shutdown(world);
            }

            purgeExplosiveEntities(world);
            elevator.clear();
            applyWorldBorder(world, plan.clearRegions());
            dirtyRegions = List.copyOf(plan.clearRegions());
            state = RaidBuildState.PLACING;

            boolean customTreasure = config.customTreasureEnabled();
            double rollsMultiplier = config.lootRollsMultiplier();
            PaperRaidBlockApplier applier =
                    new PaperRaidBlockApplier(world, customTreasure, rollsMultiplier);
            RaidBlockBatcher batcher =
                    new RaidBlockBatcher(
                            plan,
                            applier,
                            handle.budgetNanos,
                            handle.maxBlocksPerTick,
                            System::nanoTime,
                            customTreasure,
                            rollsMultiplier);
            handle.batcher = batcher;
            handle.batchTask =
                    Bukkit.getScheduler()
                            .runTaskTimer(
                                    plugin,
                                    () -> {
                                        if (handle.isInactive(activeGenerationId, shuttingDown)
                                                || batcher.isCancelled()) {
                                            handle.cancel();
                                            if (activeHandle == handle) {
                                                activeHandle = null;
                                            }
                                            return;
                                        }
                                        try {
                                            if (hasPlayersInRaid()) {
                                                evacuateInRaidPlayersOrFail();
                                                if (hasPlayersInRaid()) {
                                                    throw new IllegalStateException(
                                                            "Player remained in raid before batch"
                                                                    + " tick");
                                                }
                                            }
                                            boolean done = batcher.stepTick();
                                            if (done) {
                                                if (handle.batchTask != null) {
                                                    handle.batchTask.cancel();
                                                    handle.batchTask = null;
                                                }
                                                onBatchCompleted(
                                                        handle, world, plan, batcher, requesterUuid);
                                            }
                                        } catch (Throwable tickError) {
                                            failGeneration(handle, requesterUuid, tickError);
                                        }
                                    },
                                    0L,
                                    1L);
        } catch (Throwable ex) {
            failGeneration(handle, requesterUuid, ex);
        }
    }

    private void onBatchCompleted(
            BuildHandle handle,
            World world,
            RaidBuildPlan plan,
            RaidBlockBatcher batcher,
            UUID requesterUuid) {
        if (handle.isInactive(activeGenerationId, shuttingDown)) {
            return;
        }
        try {
            if (batcher.chestsPlaced() != plan.chests().size()) {
                throw new IllegalStateException(
                        "Chest placement mismatch: placed="
                                + batcher.chestsPlaced()
                                + " expected="
                                + plan.chests().size());
            }

            long totalWallNanos = System.nanoTime() - handle.buildStartNanos;
            RaidBuildMetrics metrics =
                    batcher.buildMetrics(
                            handle.generationId,
                            handle.worldPrepareNanos,
                            totalWallNanos,
                            handle.budgetMs);
            RaidLayout nextLayout = plan.layout();

            List<Location> nextChests = new ArrayList<>(plan.chests().size());
            for (RaidChestSpec spec : plan.chests()) {
                nextChests.add(new Location(world, spec.x(), spec.y(), spec.z()));
            }

            layout = nextLayout;
            currentPlan = plan;
            lootLocations = List.copyOf(nextChests);
            lastChestSpecs = List.copyOf(plan.chests());
            lastMobSpecs = List.copyOf(plan.mobSpawns());
            extractPoints = List.copyOf(plan.extractPoints());
            builtCellStride = handle.cellStride;
            builtFloorY = handle.floorY;
            builtFloorSeparationX = handle.floorSeparationX;
            dirtyRegions = List.copyOf(plan.floorClearRegions());
            lastMetrics = metrics;
            built = true;
            buildingSeed = null;

            elevator.registerAll(plan.elevatorLinks());
            applyWorldBorder(world, plan.floorClearRegions());

            RaidCell entranceCell = nextLayout.entrance();
            world.setSpawnLocation(
                    RaidCoordinates.slotOriginX(
                                    entranceCell.floor(),
                                    entranceCell.x(),
                                    builtCellStride,
                                    builtFloorSeparationX)
                            + builtCellStride / 2,
                    (int) RaidCoordinates.playerFeetY(builtFloorY),
                    RaidCoordinates.slotOriginZ(entranceCell.z(), builtCellStride)
                            + builtCellStride / 2);

            if (mobService != null) {
                mobService.stopNewDrops();
                mobService.purgeOwnedEntities(world, false);
                mobService.setPlannedCount(plan.mobSpawns().size());
            } else {
                purgeRaidItemEntities();
            }
            state = RaidBuildState.READY;
            if (activeHandle == handle) {
                activeHandle = null;
            }

            plugin.getLogger().info(metrics.formatLog());

            RaidRunService activeRunService = this.runService;
            boolean handledByRun =
                    activeRunService != null
                            && activeRunService.onRunBuildReady(
                                    handle.generationId, world, metrics.seed(), plan);

            List<RaidBuildLifecycle.PendingTeleport> queued = lifecycle.drainAll();
            Set<UUID> handledPending = new HashSet<>();
            Location entrance = entranceLocation(world);
            String joinedMessage =
                    "§aレイドへ移動しました。seed="
                            + metrics.seed()
                            + " floors="
                            + metrics.floorCount()
                            + " modules="
                            + metrics.moduleCount();

            for (RaidBuildLifecycle.PendingTeleport entry : queued) {
                handledPending.add(entry.uuid());
                if (handledByRun) {
                    if (!activeRunService.isActiveParticipant(entry.uuid())
                            && entry.evacuatedFromRaid()) {
                        lifecycle.removeReturn(entry.uuid());
                        Player evacuated = Bukkit.getPlayer(entry.uuid());
                        if (evacuated != null && evacuated.isOnline()) {
                            evacuated.sendMessage(
                                    "§e新しいレイドランが開始されたため、レイド外へ退避しました。参加は同一パーティのみ /raid join 可（ソロ開始ランは不可）です。");
                        }
                    }
                    continue;
                }
                Player player = Bukkit.getPlayer(entry.uuid());
                if (player != null && player.isOnline()) {
                    if (teleportToRaidEntrance(player, entrance)) {
                        player.sendMessage(joinedMessage);
                    } else {
                        player.sendMessage("§cレイドへの移動に失敗しました。");
                    }
                }
            }

            if (!handledByRun) {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (isInRaid(player) && !handledPending.contains(player.getUniqueId())) {
                        if (teleportToRaidEntrance(player, entrance)) {
                            player.sendMessage(joinedMessage);
                        } else {
                            player.sendMessage("§cレイドへの移動に失敗しました。");
                        }
                    }
                }
                if (decorService != null
                        && nextLayout.floorCount() >= 2
                        && (!queued.isEmpty() || hasPlayersInRaid())) {
                    decorService.spawnForPlan(
                            world, plan, RaidTier.TIER_1, "test-" + handle.generationId, null);
                }
                if (mobService != null
                        && config.mobsEnabled()
                        && config.mobsSpawnInTest()
                        && nextLayout.floorCount() >= 2
                        && (!queued.isEmpty() || hasPlayersInRaid())) {
                    mobService.spawnPlannedMobs(
                            world, nextLayout, plan, "test-" + handle.generationId, false);
                }
            }

            if (requesterUuid != null && !handledPending.contains(requesterUuid)) {
                Player requester = Bukkit.getPlayer(requesterUuid);
                if (requester != null && requester.isOnline()) {
                    requester.sendMessage(
                            String.format(
                                    Locale.ROOT,
                                    "§aレイドの再生成が完了しました。seed=%d floors=%d ticks=%d"
                                            + " maxTickMs=%.2f",
                                    metrics.seed(),
                                    metrics.floorCount(),
                                    metrics.ticks(),
                                    metrics.maxTickMs()));
                }
            }
        } catch (Throwable ex) {
            failGeneration(handle, requesterUuid, ex);
        }
    }

    private void failGeneration(BuildHandle handle, UUID requesterUuid, Throwable cause) {
        if (handle != null) {
            handle.cancel();
            if (activeHandle == handle) {
                activeHandle = null;
            }
            if (shuttingDown || handle.generationId != activeGenerationId) {
                return;
            }
        } else if (shuttingDown) {
            return;
        }

        state = RaidBuildState.FAILED;
        built = false;
        buildingSeed = null;
        elevator.clear();
        if (mobService != null) {
            mobService.stopNewDrops();
            mobService.purgeOwnedEntities(raidWorldOrNull(), false);
        }
        if (bossService != null) {
            bossService.purgeOwnedEntities(raidWorldOrNull());
        }
        if (encounterService != null) {
            encounterService.purgeOwnedEntities(raidWorldOrNull());
        }
        if (decorService != null) {
            decorService.shutdown(raidWorldOrNull());
        }
        plugin.getLogger().log(Level.SEVERE, "Raid P5 build failed", cause);
        RaidRunService activeRunService = this.runService;
        if (activeRunService != null) {
            activeRunService.onRunBuildFailed(handle == null ? -1L : handle.generationId, cause);
        }

        List<RaidBuildLifecycle.PendingTeleport> queued = lifecycle.onBuildFailed();
        Set<UUID> notified = new HashSet<>();
        for (RaidBuildLifecycle.PendingTeleport entry : queued) {
            notified.add(entry.uuid());
            Player pending = Bukkit.getPlayer(entry.uuid());
            if (pending != null && pending.isOnline()) {
                pending.sendMessage("§cレイドの生成に失敗しました。");
            }
        }
        if (requesterUuid != null && !notified.contains(requesterUuid)) {
            Player requester = Bukkit.getPlayer(requesterUuid);
            if (requester != null && requester.isOnline()) {
                requester.sendMessage("§cレイドの生成に失敗しました。");
            }
        }
    }

    private static void applyWorldBorder(World world, List<RaidBuildBounds> regions) {
        if (world == null || regions == null || regions.isEmpty()) {
            return;
        }
        RaidCoordinates.WorldBorderSpec spec = RaidCoordinates.worldBorderFor(regions);
        WorldBorder border = world.getWorldBorder();
        border.setCenter(spec.centerX(), spec.centerZ());
        border.setSize(spec.size());
    }

    private static String formatCell(RaidCell cell) {
        return cell.floor() + ":" + cell.x() + "," + cell.z();
    }

    private void evacuateInRaidPlayersOrFail() {
        List<UUID> inRaidUuids = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isRaidInventory(player.getOpenInventory().getTopInventory())) {
                player.closeInventory();
            }
            if (isInRaid(player)) {
                inRaidUuids.add(player.getUniqueId());
            }
        }
        if (inRaidUuids.isEmpty()) {
            return;
        }
        RaidBuildLifecycle.EvacuationResult result =
                lifecycle.evacuateInRaidPlayers(
                        inRaidUuids,
                        uuid -> {
                            Player target = Bukkit.getPlayer(uuid);
                            if (target == null || !target.isOnline() || !isInRaid(target)) {
                                return true;
                            }
                            target.closeInventory();
                            Location safe = safeHoldingLocation(target);
                            return teleportPlayer(target, safe) && !isInRaid(target);
                        });
        if (!result.allSucceeded()) {
            throw new IllegalStateException(
                    "Failed to evacuate player " + result.failedUuid() + " before raid placement");
        }
        for (UUID evacuatedUuid : result.evacuatedUuids()) {
            Player evacuated = Bukkit.getPlayer(evacuatedUuid);
            if (evacuated != null && evacuated.isOnline()) {
                evacuated.sendMessage("§eレイド再生成のため一時退避しました。完了後に自動で戻ります。");
            }
        }
    }

    private boolean hasPlayersInRaid() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isInRaid(player)) {
                return true;
            }
        }
        return false;
    }

    private boolean isRaidInventory(Inventory inventory) {
        if (inventory == null) {
            return false;
        }
        Location location = inventory.getLocation();
        return location != null && isRaidWorld(location.getWorld());
    }

    private Location defaultSafeSpawnLocation() {
        for (World candidate : Bukkit.getWorlds()) {
            if (!isRaidWorld(candidate)) {
                return candidate.getSpawnLocation();
            }
        }
        return Bukkit.getWorlds().get(0).getSpawnLocation();
    }

    private boolean teleportToRaidEntrance(Player player, Location entrance) {
        UUID uuid = player.getUniqueId();
        Location savedThisTime = null;
        if (!isInRaid(player)) {
            Location candidate = player.getLocation().clone();
            if (lifecycle.saveReturnIfAbsent(uuid, candidate) == null) {
                savedThisTime = candidate;
            }
        }
        boolean ok = teleportPlayer(player, entrance);
        if (!ok && savedThisTime != null) {
            lifecycle.removeReturnIfMatches(uuid, savedThisTime);
        }
        return ok;
    }

    public boolean teleportPlayer(Player player, Location target) {
        UUID uuid = player.getUniqueId();
        internalTeleportAllow.add(uuid);
        try {
            boolean ok = player.teleport(target);
            if (ok) {
                player.setFallDistance(0);
            }
            return ok;
        } finally {
            internalTeleportAllow.remove(uuid);
        }
    }

    private static void purgeExplosiveEntities(World world) {
        if (world == null) {
            return;
        }
        for (org.bukkit.entity.Entity entity : world.getEntities()) {
            if (entity instanceof org.bukkit.entity.TNTPrimed
                    || entity instanceof org.bukkit.entity.minecart.ExplosiveMinecart) {
                entity.remove();
            }
        }
    }

    private void scheduleMain(Runnable task) {
        if (shuttingDown || !plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled during async handoff
        }
    }

    private Location cellCenter(World world, RaidCell cell) {
        return new Location(
                world,
                RaidCoordinates.cellCenterX(cell, builtCellStride, builtFloorSeparationX),
                RaidCoordinates.playerFeetY(builtFloorY),
                RaidCoordinates.cellCenterZ(cell, builtCellStride),
                0,
                0);
    }

    private static final class BuildHandle {
        final long generationId;
        final long seed;
        final long buildStartNanos;
        final int cellStride;
        final int floorY;
        final int floorSeparationX;
        final double budgetMs;
        final long budgetNanos;
        final int maxBlocksPerTick;
        volatile long worldPrepareNanos;
        volatile boolean cancelled;
        volatile RaidSynthesisTask synthesisTask;
        volatile List<CompletableFuture<?>> chunkFutures = List.of();
        volatile CompletableFuture<Void> chunkPreloadFuture;
        volatile RaidBlockBatcher batcher;
        volatile BukkitTask batchTask;

        BuildHandle(
                long generationId,
                long seed,
                long buildStartNanos,
                int cellStride,
                int floorY,
                int floorSeparationX,
                double budgetMs,
                long budgetNanos,
                int maxBlocksPerTick) {
            this.generationId = generationId;
            this.seed = seed;
            this.buildStartNanos = buildStartNanos;
            this.cellStride = cellStride;
            this.floorY = floorY;
            this.floorSeparationX = floorSeparationX;
            this.budgetMs = budgetMs;
            this.budgetNanos = budgetNanos;
            this.maxBlocksPerTick = maxBlocksPerTick;
        }

        boolean isInactive(long activeGenId, boolean shuttingDown) {
            return shuttingDown || cancelled || generationId != activeGenId;
        }

        void cancel() {
            cancelled = true;
            RaidSynthesisTask task = synthesisTask;
            if (task != null) {
                task.cancel();
            }
            List<CompletableFuture<?>> chunks = chunkFutures;
            if (chunks != null) {
                for (CompletableFuture<?> chunkFuture : chunks) {
                    chunkFuture.cancel(true);
                }
            }
            CompletableFuture<Void> preload = chunkPreloadFuture;
            if (preload != null) {
                preload.cancel(true);
            }
            RaidBlockBatcher b = batcher;
            if (b != null) {
                b.cancel();
            }
            BukkitTask bt = batchTask;
            if (bt != null) {
                bt.cancel();
            }
        }
    }
}
