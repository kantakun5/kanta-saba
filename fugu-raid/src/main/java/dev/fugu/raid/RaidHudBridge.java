package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Streams 4 Hz (5-tick) {@code fugu:raid_hud_s2c} ({@code FRH1} v1) HUD snapshots to active
 * raid participants and clears HUD state immediately upon exit, settlement, or shutdown.
 */
public final class RaidHudBridge {
    private static final long BROADCAST_PERIOD_TICKS = 5L;

    private final JavaPlugin plugin;
    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private final RaidMobService mobService;
    private final RaidBossService bossService;
    private volatile RaidGimmickService gimmickService;
    private volatile RaidDownedService downedService;
    private final Map<UUID, Set<RaidCell>> visitedCellsByPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> hudActivePlayers = ConcurrentHashMap.newKeySet();

    private volatile BukkitTask broadcastTask;
    private volatile boolean channelRegistered;

    public RaidHudBridge(
            JavaPlugin plugin,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMobService mobService,
            RaidBossService bossService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.mobService = mobService;
        this.bossService = bossService;
    }

    public void bindWave3Services(
            RaidGimmickService gimmickService, RaidDownedService downedService) {
        this.gimmickService = gimmickService;
        this.downedService = downedService;
    }

    public void registerChannel() {
        if (channelRegistered || Bukkit.getServer() == null || plugin.getServer() == null) {
            return;
        }
        try {
            plugin.getServer()
                    .getMessenger()
                    .registerOutgoingPluginChannel(plugin, RaidHudWireCodec.CHANNEL);
            channelRegistered = true;
        } catch (Throwable ignored) {
            // Test doubles without full messenger
        }
    }

    public void unregisterChannel() {
        if (!channelRegistered || Bukkit.getServer() == null || plugin.getServer() == null) {
            return;
        }
        channelRegistered = false;
        try {
            plugin.getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(plugin, RaidHudWireCodec.CHANNEL);
        } catch (Throwable ignored) {
            // Test doubles without full messenger
        }
    }

    public void start() {
        stopTask();
        registerChannel();
        if (!plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        try {
            broadcastTask =
                    Bukkit.getScheduler()
                            .runTaskTimer(
                                    plugin,
                                    this::tickBroadcast,
                                    BROADCAST_PERIOD_TICKS,
                                    BROADCAST_PERIOD_TICKS);
        } catch (IllegalPluginAccessException ignored) {
            // Disabled during shutdown race
        }
    }

    public void stopTask() {
        BukkitTask existing = broadcastTask;
        broadcastTask = null;
        if (existing != null) {
            existing.cancel();
        }
    }

    public void resetForRun(RaidLayout layout, List<UUID> participants) {
        visitedCellsByPlayer.clear();
        if (layout != null && participants != null) {
            RaidCell entrance = layout.entrance();
            for (UUID id : participants) {
                if (id != null) {
                    markVisited(id, entrance);
                }
            }
        }
    }

    public void markVisited(UUID playerId, RaidCell cell) {
        if (playerId == null || cell == null) {
            return;
        }
        visitedCellsByPlayer
                .computeIfAbsent(playerId, ignored -> ConcurrentHashMap.newKeySet())
                .add(cell);
    }

    public Set<RaidCell> visitedCells(UUID playerId) {
        if (playerId == null) {
            return Set.of();
        }
        Set<RaidCell> set = visitedCellsByPlayer.get(playerId);
        return set == null ? Set.of() : Set.copyOf(set);
    }

    public void sendInactive(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        hudActivePlayers.remove(uuid);
        visitedCellsByPlayer.remove(uuid);
        sendRaw(player, RaidHudWireCodec.encodeInactive());
    }

    public void sendInactiveToAllAndReset() {
        stopTask();
        byte[] inactive = RaidHudWireCodec.encodeInactive();
        for (UUID uuid : List.copyOf(hudActivePlayers)) {
            Player player = Bukkit.getServer() != null ? Bukkit.getPlayer(uuid) : null;
            if (player != null && player.isOnline()) {
                sendRaw(player, inactive);
            }
        }
        hudActivePlayers.clear();
        visitedCellsByPlayer.clear();
    }

    public void shutdown() {
        sendInactiveToAllAndReset();
        unregisterChannel();
    }

    void tickBroadcast() {
        if (!runService.isRunActive()) {
            if (!hudActivePlayers.isEmpty()) {
                sendInactiveToAllAndReset();
            } else {
                stopTask();
            }
            return;
        }
        List<UUID> participants = runService.activeParticipants();
        if (participants.isEmpty()) {
            sendInactiveToAllAndReset();
            return;
        }
        long nowNanos = System.nanoTime();
        RaidBuildPlan plan = worldService.currentBuildPlan();
        RaidLayout layout = plan != null ? plan.layout() : null;
        for (UUID uuid : participants) {
            Player viewer = Bukkit.getPlayer(uuid);
            if (viewer == null || !viewer.isOnline() || !worldService.isInRaid(viewer)) {
                continue;
            }
            try {
                RaidHudWireCodec.Snapshot snapshot =
                        buildActiveSnapshot(viewer, participants, layout, nowNanos);
                byte[] encoded = RaidHudWireCodec.encode(snapshot);
                hudActivePlayers.add(uuid);
                sendRaw(viewer, encoded);
            } catch (Throwable ex) {
                plugin.getLogger()
                        .log(Level.WARNING, "Failed encoding raid HUD for player " + uuid, ex);
            }
        }
    }

    RaidHudWireCodec.Snapshot buildActiveSnapshot(
            Player viewer, List<UUID> participants, RaidLayout layout, long nowNanos) {
        UUID viewerId = viewer.getUniqueId();
        RaidTier tier = runService.activeTier() != null ? runService.activeTier() : RaidTier.TIER_1;
        // FRH1 v1 wire protocol enforces tier in 1..3; TIER_4 encodes wire tier=3 with displayName "Tier 4 深淵" and floorCount=4.
        int tierNum =
                switch (tier) {
                    case TIER_1 -> 1;
                    case TIER_2 -> 2;
                    case TIER_3, TIER_4 -> 3;
                };
        int remainingSec = (int) Math.max(0L, runService.remainingSeconds());
        int totalSec = Math.max(remainingSec, runService.activeDurationSeconds());

        int floorCount = layout != null ? Math.max(1, Math.min(4, layout.floorCount())) : 1;
        Location loc = viewer.getLocation();
        int detectedFloor = loc != null ? worldService.floorAtX(loc.getX()) : 0;
        int floorIndex = Math.max(0, Math.min(floorCount - 1, detectedFloor >= 0 ? detectedFloor : 0));

        int gridW = layout != null ? Math.max(0, Math.min(RaidHudWireCodec.MAX_GRID_SIZE, layout.width())) : 0;
        int gridD = layout != null ? Math.max(0, Math.min(RaidHudWireCodec.MAX_GRID_SIZE, layout.depth())) : 0;
        int playerCellX = -1;
        int playerCellZ = -1;
        String currentRoomName = "";
        if (layout != null && loc != null && gridW > 0 && gridD > 0) {
            int stride = Math.max(1, layout.cellStride());
            int cx =
                    Math.floorDiv(
                            loc.getBlockX()
                                    - RaidCoordinates.floorOriginX(
                                            floorIndex, layout.floorSeparationX()),
                            stride);
            int cz = Math.floorDiv(loc.getBlockZ(), stride);
            RaidCell currentCell =
                    (cx >= 0 && cx < gridW && cz >= 0 && cz < gridD)
                            ? layout.cellAt(floorIndex, cx, cz)
                            : null;
            if (currentCell != null) {
                playerCellX = cx;
                playerCellZ = cz;
                markVisited(viewerId, currentCell);
                currentRoomName = layout.type(currentCell).display();
            }
        }

        Set<RaidCell> visited = visitedCellsByPlayer.getOrDefault(viewerId, Set.of());
        List<RaidHudWireCodec.MapCell> mapCells =
                buildFloorMapCells(layout, floorIndex, gridW, gridD, visited, gimmickService);

        long minorPerCoin = runService != null ? runService.minorPerCoin() : RaidArtifactCatalog.MINOR_PER_COIN;
        LootSummary loot = scanCarriedLoot(viewer, minorPerCoin);

        int extractState = RaidHudWireCodec.EXTRACT_NONE;
        int extractRemainingMs = 0;
        int extractTotalMs = 0;
        RaidExtractionTracker.ActiveProgress extractProgress =
                runService.activeExtractionProgress(viewerId, nowNanos);
        if (extractProgress != null) {
            extractState =
                    extractProgress.point().isSecondary()
                            ? RaidHudWireCodec.EXTRACT_SECONDARY
                            : RaidHudWireCodec.EXTRACT_PRIMARY;
            extractRemainingMs = extractProgress.remainingMs();
            extractTotalMs = extractProgress.totalMs();
        } else {
            RaidLiftService lift = worldService.liftService();
            RaidLiftService.ActiveCharge liftCharge =
                    lift != null ? lift.activeCharge(viewerId) : null;
            if (liftCharge != null) {
                extractState = RaidHudWireCodec.EXTRACT_LIFT_CHARGING;
                long elapsed = Math.max(0L, nowNanos - liftCharge.startNanos());
                long remNanos = Math.max(0L, liftCharge.durationNanos() - elapsed);
                extractRemainingMs = (int) Math.min(Integer.MAX_VALUE, remNanos / 1_000_000L);
                extractTotalMs =
                        (int) Math.min(Integer.MAX_VALUE, liftCharge.durationNanos() / 1_000_000L);
            }
        }

        boolean defenseAlarm = runService.isPrimaryDefenseAlarmActive();
        boolean alarmActive = defenseAlarm || (mobService != null && mobService.isAlarmActive());
        int bossFloor = Math.max(0, floorCount - 1);
        boolean bossActive =
                floorIndex == bossFloor && bossService != null && bossService.isBossActive();
        String bossName = bossActive ? bossService.bossDisplayName() : "";
        double bossHp =
                bossActive ? sanitizeFiniteNonNegative(bossService.bossHp()) : 0.0;
        double bossMaxHp =
                bossActive ? sanitizeFiniteNonNegative(bossService.bossMaxHp()) : 0.0;
        int bossPhase =
                bossActive ? Math.max(0, Math.min(127, bossService.bossPhase())) : 0;

        int keyCount = RaidGimmickService.countKeys(viewer, runService.activeRunId());
        int gimmickThreat = gimmickService != null ? gimmickService.threatBonus() : 0;
        double elapsedRatio =
                totalSec > 0
                        ? Math.max(0.0, Math.min(1.0, (double) (totalSec - remainingSec) / totalSec))
                        : 0.0;
        int threatPercent =
                defenseAlarm
                        ? 100
                        : (int)
                                Math.max(
                                        0,
                                        Math.min(
                                                100,
                                                Math.round(elapsedRatio * 65.0)
                                                        + (alarmActive ? 25 : 0)
                                                        + (bossActive ? 10 : 0)
                                                        + gimmickThreat));
        String mutatorLabel = RaidMutator.formatLabel(runService.activeMutators());
        if (mutatorLabel.isEmpty() && tier.hasMutator()) {
            mutatorLabel = "深層変異";
        }
        RaidDownedService downed = this.downedService;
        boolean selfDowned = downed != null && downed.isDowned(viewerId);
        int selfDownedMs = selfDowned ? downed.downedRemainingMs(viewerId) : 0;

        List<RaidHudWireCodec.PartyMember> teammates =
                buildPartyMembers(viewerId, loc, floorCount, participants);

        return new RaidHudWireCodec.Snapshot(
                true,
                tierNum,
                RaidHudWireCodec.truncateString(tier.displayName()),
                remainingSec,
                totalSec,
                floorIndex,
                floorCount,
                RaidHudWireCodec.truncateString(formatFloorTheme(floorIndex, floorCount)),
                RaidHudWireCodec.truncateString(currentRoomName),
                loot.estimatedCoins(),
                loot.itemCount(),
                keyCount,
                threatPercent,
                RaidHudWireCodec.truncateString(mutatorLabel),
                extractState,
                extractRemainingMs,
                extractTotalMs,
                alarmActive,
                bossActive,
                RaidHudWireCodec.truncateString(bossName),
                bossHp,
                bossMaxHp,
                bossPhase,
                selfDowned,
                selfDownedMs,
                teammates,
                gridW,
                gridD,
                playerCellX,
                playerCellZ,
                mapCells);
    }

    private static List<RaidHudWireCodec.MapCell> buildFloorMapCells(
            RaidLayout layout,
            int floorIndex,
            int gridW,
            int gridD,
            Set<RaidCell> visited,
            RaidGimmickService gimmickService) {
        if (layout == null || gridW <= 0 || gridD <= 0) {
            return List.of();
        }
        List<RaidHudWireCodec.MapCell> cells = new ArrayList<>();
        for (RaidCell cell : layout.cellsOnFloor(floorIndex)) {
            if (cells.size() >= RaidHudWireCodec.MAX_MAP_CELLS) {
                break;
            }
            if (cell.x() < 0 || cell.x() >= gridW || cell.z() < 0 || cell.z() >= gridD) {
                continue;
            }
            boolean isVisited = visited.contains(cell);
            int cellType =
                    isVisited
                            ? (gimmickService != null
                                    ? gimmickService.minimapCellType(cell, layout.type(cell))
                                    : RaidHudWireCodec.cellTypeForModule(layout.type(cell)))
                            : RaidHudWireCodec.CELL_UNVISITED;
            int linkMask =
                    isVisited
                            ? RaidHudWireCodec.linkMaskForDirections(layout.connections(cell))
                            : 0;
            cells.add(new RaidHudWireCodec.MapCell(cell.x(), cell.z(), cellType, linkMask, isVisited));
        }
        return List.copyOf(cells);
    }

    private List<RaidHudWireCodec.PartyMember> buildPartyMembers(
            UUID viewerId, Location viewerLoc, int floorCount, List<UUID> participants) {
        List<RaidHudWireCodec.PartyMember> out = new ArrayList<>();
        for (UUID memberId : participants) {
            if (out.size() >= RaidHudWireCodec.MAX_PARTY_MEMBERS) {
                break;
            }
            if (memberId == null || memberId.equals(viewerId)) {
                continue;
            }
            Player member = Bukkit.getPlayer(memberId);
            if (member == null || !member.isOnline()) {
                continue;
            }
            Location mLoc = member.getLocation();
            int mFloor = 0;
            double dist = 0.0;
            if (mLoc != null) {
                int rawFloor = worldService.floorAtX(mLoc.getX());
                mFloor = Math.max(0, Math.min(floorCount - 1, rawFloor >= 0 ? rawFloor : 0));
                if (viewerLoc != null
                        && viewerLoc.getWorld() != null
                        && mLoc.getWorld() != null
                        && viewerLoc.getWorld().equals(mLoc.getWorld())) {
                    dist = viewerLoc.distance(mLoc);
                }
            }
            RaidDownedService downed = this.downedService;
            boolean mDowned = downed != null && downed.isDowned(memberId);
            int mDownedMs = mDowned ? downed.downedRemainingMs(memberId) : 0;
            out.add(
                    new RaidHudWireCodec.PartyMember(
                            RaidHudWireCodec.truncateString(member.getName()),
                            mFloor,
                            sanitizeFiniteNonNegative(dist),
                            mDowned,
                            mDownedMs));
        }
        return List.copyOf(out);
    }

    private record LootSummary(long estimatedCoins, int itemCount) {}

    static long estimateCarriedLootCoins(Player player) {
        return estimateCarriedLootCoins(player, RaidArtifactCatalog.MINOR_PER_COIN);
    }

    static long estimateCarriedLootCoins(Player player, long minorPerCoin) {
        return scanCarriedLoot(player, minorPerCoin).estimatedCoins();
    }

    private static LootSummary scanCarriedLoot(Player player, long minorPerCoin) {
        if (player.getInventory() == null) {
            return new LootSummary(0L, 0);
        }
        double totalCoins = 0.0;
        int totalItems = 0;
        ItemStack[] contents = player.getInventory().getStorageContents();
        if (contents != null) {
            for (ItemStack stack : contents) {
                if (stack == null || stack.getType().isAir() || !RaidLootTag.isRaidLoot(stack)) {
                    continue;
                }
                int amt = Math.max(0, stack.getAmount());
                totalItems += amt;
                totalCoins += amt * unitDisplayCoins(stack, minorPerCoin);
            }
        }
        ItemStack offHand = player.getInventory().getItemInOffHand();
        if (offHand != null && !offHand.getType().isAir() && RaidLootTag.isRaidLoot(offHand)) {
            int amt = Math.max(0, offHand.getAmount());
            totalItems += amt;
            totalCoins += amt * unitDisplayCoins(offHand, minorPerCoin);
        }
        return new LootSummary(Math.max(0L, Math.round(totalCoins)), Math.max(0, totalItems));
    }

    private static double unitDisplayCoins(ItemStack stack, long minorPerCoin) {
        long artifactMinor = RaidArtifactItems.readAnyArtifactValueMinor(stack);
        if (artifactMinor > 0L) {
            return artifactMinor / (double) Math.max(1L, minorPerCoin);
        }
        return RaidTreasureGenerator.oracleUnitPrice(stack.getType());
    }

    private static double sanitizeFiniteNonNegative(double val) {
        return Double.isFinite(val) && val > 0.0 ? val : 0.0;
    }

    private static String formatFloorTheme(int floorIndex, int floorCount) {
        RaidFloorTheme theme = RaidFloorTheme.forFloor(floorIndex, floorCount);
        int displayFloor = floorIndex + 1;
        if (theme == null) {
            return displayFloor + "F";
        }
        return switch (theme) {
            case FACILITY -> displayFloor + "F 施設区画";
            case ARCHIVE -> displayFloor + "F 古書庫";
            case VAULT_FORGE -> displayFloor + "F 深層金庫";
            case ABYSS_SANCTUM -> displayFloor + "F 深淵聖域";
        };
    }

    private void sendRaw(Player player, byte[] payload) {
        if (player == null || payload == null || payload.length == 0) {
            return;
        }
        try {
            player.sendPluginMessage(plugin, RaidHudWireCodec.CHANNEL, payload);
        } catch (Throwable ignored) {
            // Mock players or unsubscribed clients
        }
    }
}
