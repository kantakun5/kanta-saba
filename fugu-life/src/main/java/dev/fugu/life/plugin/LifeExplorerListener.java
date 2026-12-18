package dev.fugu.life.plugin;

import dev.fugu.life.activity.LifeExplorerRules;
import dev.fugu.life.companion.LifeCompanionUiService;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToLongFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Explorer activity capture (B-245b Slice 3): first chunk discovery, first
 * natural loot-container opening, and completed suspicious-block brushing
 * are forwarded to {@link LifeCompanionUiService} on the DB executor — the
 * main thread only captures immutable values and submits, so queue
 * saturation or a recording failure never blocks the tick. All three
 * behaviours fail closed unless the world UID is allow-listed (an empty
 * allow-list records nothing anywhere), and every handler swallows
 * runtime failures at FINE as a last resort.
 */
public final class LifeExplorerListener implements Listener {

    /** Loot/open correlation TTL: both halves must arrive within 2000 ms. */
    private static final long LOOT_CORRELATION_TTL_NANOS = 2_000L * 1_000_000L;

    /** Hard cap per pending correlation map; the oldest entry is dropped first. */
    private static final int MAX_PENDING_CORRELATIONS = 1024;

    /** Brush watch deadline in server ticks (10 seconds at 2-tick period). */
    private static final int BRUSH_MAX_TICKS = 200;

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final LifePlacedBlockStore placedBlocks;
    private final Set<UUID> allowedWorlds;
    private final Logger logger;

    private final Map<UUID, String> lastChunk = new ConcurrentHashMap<>();
    private final Map<String, Long> pendingLootGenerations = new ConcurrentHashMap<>();
    private final Map<String, PendingOpen> pendingInventoryOpens = new ConcurrentHashMap<>();
    private final Map<String, ActiveBrush> activeBrushes = new ConcurrentHashMap<>();

    /** Half of the loot/open correlation: who opened, and when (nanoTime). */
    private record PendingOpen(UUID playerId, long nanoTime) {
    }

    /** One in-progress suspicious-block brushing watch. */
    private static final class ActiveBrush {

        private final String sessionKey;
        private final UUID playerId;
        private final UUID worldUid;
        private final String worldId;
        private final int x;
        private final int y;
        private final int z;
        private final String originalMaterial;
        private volatile BukkitTask task;
        private int elapsedTicks;

        private ActiveBrush(String sessionKey, UUID playerId, UUID worldUid, String worldId,
                            int x, int y, int z, String originalMaterial) {
            this.sessionKey = sessionKey;
            this.playerId = playerId;
            this.worldUid = worldUid;
            this.worldId = worldId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.originalMaterial = originalMaterial;
        }
    }

    public LifeExplorerListener(JavaPlugin plugin, LifeCompanionUiService service,
                                LifePluginRuntime runtime, LifePlacedBlockStore placedBlocks,
                                Set<UUID> allowedWorlds, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.placedBlocks = Objects.requireNonNull(placedBlocks, "placedBlocks");
        // A null allow-list normalises to empty: fail closed in every world.
        // Null elements are dropped first so Set.copyOf cannot NPE.
        if (allowedWorlds == null) {
            this.allowedWorlds = Set.of();
        } else {
            Set<UUID> copy = new HashSet<>();
            for (UUID worldId : allowedWorlds) {
                if (worldId != null) {
                    copy.add(worldId);
                }
            }
            this.allowedWorlds = Set.copyOf(copy);
        }
        this.logger = logger != null ? logger : Logger.getLogger(LifeExplorerListener.class.getName());
    }

    /**
     * First-entry detection per chunk: only a chunk-key change submits a
     * first-discovery recording. Moves in non-allow-listed worlds neither
     * record nor touch the cache, so returning to the cached chunk later
     * does not re-record either (the DB side dedupes permanently anyway).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        try {
            handleChunkEntry(event.getPlayer(), event.getTo());
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer move handling skipped", ex);
        }
    }

    /**
     * Records chunk entry on teleport as first-entry too: Bukkit delivers
     * {@code PlayerTeleportEvent} through a separate handler list, so a
     * teleport (e.g. {@code /tp}) into a new chunk never reaches
     * {@link #onMove(PlayerMoveEvent)}. Shares the chunk-change detection
     * with {@code onMove} via {@link #handleChunkEntry(Player, Location)}.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        try {
            handleChunkEntry(event.getPlayer(), event.getTo());
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer teleport handling skipped", ex);
        }
    }

    /** Shared chunk-entry detection for walking and teleporting into a chunk. */
    private void handleChunkEntry(Player player, Location to) {
        if (to == null || to.getWorld() == null) {
            return;
        }
        if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }
        UUID worldUid = to.getWorld().getUID();
        if (!LifeExplorerRules.isAllowedWorld(worldUid, allowedWorlds)) {
            return;
        }
        int chunkX = to.getBlockX() >> 4;
        int chunkZ = to.getBlockZ() >> 4;
        String chunkKey = worldUid + ":" + chunkX + ":" + chunkZ;
        UUID playerId = player.getUniqueId();
        if (chunkKey.equals(lastChunk.get(playerId))) {
            return;
        }
        lastChunk.put(playerId, chunkKey);
        submitFirstDiscovery(playerId, worldUid, chunkX, chunkZ);
    }

    /**
     * Records a natural loot container opening. On Paper 26.2 the
     * generation entity for a chest opening is the opening player, so a
     * player entity is rewarded directly (survival only, no correlation
     * map); a generation without any entity falls back to the two-way
     * correlation with the inventory-open half, and any other entity
     * (mob etc.) is ignored.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLootGenerate(LootGenerateEvent event) {
        try {
            if (event.isPlugin()) {
                return;
            }
            LootTable table = event.getLootTable();
            if (table == null || table.getKey() == null) {
                return;
            }
            if (!LifeExplorerRules.isAllowedLootTableKey(table.getKey().toString())) {
                return;
            }
            Location location = event.getLootContext() != null
                    ? event.getLootContext().getLocation() : null;
            if (location == null || location.getWorld() == null) {
                return;
            }
            UUID worldUid = location.getWorld().getUID();
            if (!LifeExplorerRules.isAllowedWorld(worldUid, allowedWorlds)) {
                return;
            }
            Block block = location.getBlock();
            if (block == null || block.getType() == null) {
                return;
            }
            if (!LifeExplorerRules.isNaturalContainerBlock(block.getType().name())) {
                return;
            }
            if (placedBlocks.originOf(block) != LifePlacedBlockStore.Origin.NATURAL) {
                return;
            }
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            String worldId = worldUid.toString();
            Entity entity = event.getEntity();
            if (entity instanceof Player opener) {
                if (opener.getGameMode() != GameMode.SURVIVAL) {
                    return;
                }
                submitLootChest(opener.getUniqueId(), worldId, x, y, z);
                return;
            }
            if (entity != null) {
                return;
            }
            String key = worldUid + ":" + x + ":" + y + ":" + z;
            long nowNanos = System.nanoTime();
            pruneExpired(pendingLootGenerations, nowNanos, value -> value);
            pruneExpired(pendingInventoryOpens, nowNanos, PendingOpen::nanoTime);
            PendingOpen pendingOpen = pendingInventoryOpens.remove(key);
            if (pendingOpen != null) {
                submitLootChest(pendingOpen.playerId(), worldId, x, y, z);
                return;
            }
            pendingLootGenerations.put(key, nowNanos);
            enforceBound(pendingLootGenerations, value -> value);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer loot generation handling skipped", ex);
        }
    }

    /**
     * Records a container opening awaiting its loot generation; if the
     * generation was already seen (Generate-before-Open order), both
     * halves are consumed immediately and the opener is rewarded.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        try {
            if (!(event.getPlayer() instanceof Player player)) {
                return;
            }
            if (player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Location location = event.getInventory().getLocation();
            if (location == null || location.getWorld() == null) {
                return;
            }
            UUID worldUid = location.getWorld().getUID();
            if (!LifeExplorerRules.isAllowedWorld(worldUid, allowedWorlds)) {
                return;
            }
            Block block = location.getBlock();
            if (block == null || block.getType() == null) {
                return;
            }
            if (!LifeExplorerRules.isNaturalContainerBlock(block.getType().name())) {
                return;
            }
            if (placedBlocks.originOf(block) != LifePlacedBlockStore.Origin.NATURAL) {
                return;
            }
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            String worldId = worldUid.toString();
            String key = worldUid + ":" + x + ":" + y + ":" + z;
            long nowNanos = System.nanoTime();
            pruneExpired(pendingLootGenerations, nowNanos, value -> value);
            pruneExpired(pendingInventoryOpens, nowNanos, PendingOpen::nanoTime);
            if (pendingLootGenerations.remove(key) != null) {
                submitLootChest(player.getUniqueId(), worldId, x, y, z);
                return;
            }
            pendingInventoryOpens.put(key, new PendingOpen(player.getUniqueId(), nowNanos));
            enforceBound(pendingInventoryOpens, PendingOpen::nanoTime);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer inventory open handling skipped", ex);
        }
    }

    /**
     * Starts a brush watch for a main-hand survival brush right-click on a
     * naturally originated suspicious block. One watch per block
     * coordinate (worldUid:x:y:z) across all players — a second player
     * cannot start a competing watch on the same block; completion is
     * detected by the periodic task observing the suspicious-to-plain
     * material transition.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        try {
            if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
                return;
            }
            if (event.getHand() != EquipmentSlot.HAND) {
                return;
            }
            Player player = event.getPlayer();
            if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            ItemStack item = event.getItem();
            if (item == null || item.getType() != Material.BRUSH) {
                return;
            }
            Block block = event.getClickedBlock();
            if (block == null || block.getType() == null) {
                return;
            }
            String materialName = block.getType().name();
            if (!LifeExplorerRules.isBrushableBlock(materialName)) {
                return;
            }
            if (block.getWorld() == null) {
                return;
            }
            UUID worldUid = block.getWorld().getUID();
            if (!LifeExplorerRules.isAllowedWorld(worldUid, allowedWorlds)) {
                return;
            }
            if (placedBlocks.originOf(block) != LifePlacedBlockStore.Origin.NATURAL) {
                return;
            }
            UUID playerId = player.getUniqueId();
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            String worldId = worldUid.toString();
            String sessionKey = worldUid + ":" + x + ":" + y + ":" + z;
            ActiveBrush session = new ActiveBrush(sessionKey, playerId, worldUid, worldId,
                    x, y, z, materialName);
            if (activeBrushes.putIfAbsent(sessionKey, session) != null) {
                return;
            }
            BukkitTask task;
            try {
                task = plugin.getServer().getScheduler()
                        .runTaskTimer(plugin, () -> tickBrush(session), 2L, 2L);
            } catch (RuntimeException ex) {
                activeBrushes.remove(sessionKey, session);
                logger.log(Level.FINE, "life explorer brush watch scheduling failed", ex);
                return;
            }
            session.task = task;
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer interact handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        try {
            Player player = event.getPlayer();
            if (player == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            lastChunk.remove(playerId);
            pendingInventoryOpens.entrySet().removeIf(
                    entry -> entry.getValue().playerId().equals(playerId));
            for (ActiveBrush session : activeBrushes.values()) {
                if (session.playerId.equals(playerId)) {
                    endBrush(session);
                }
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer quit handling skipped", ex);
        }
    }

    /** Cancels every brush watch task and clears all in-memory state. */
    public void shutdown() {
        for (ActiveBrush session : activeBrushes.values()) {
            cancelQuietly(session);
        }
        activeBrushes.clear();
        lastChunk.clear();
        pendingLootGenerations.clear();
        pendingInventoryOpens.clear();
    }

    /**
     * One brush-watch tick (every 2 ticks, deadline {@link #BRUSH_MAX_TICKS}):
     * rewards exactly once when the watched block turns from its original
     * suspicious material into the plain material; ends the watch silently
     * when the owner leaves survival/offline, moves to another world or
     * beyond 6.0 blocks from the block centre, the block is replaced or
     * destroyed, the session was already dropped, or the deadline passes.
     */
    private void tickBrush(ActiveBrush session) {
        try {
            if (activeBrushes.get(session.sessionKey) != session) {
                cancelQuietly(session);
                return;
            }
            Player player = plugin.getServer().getPlayer(session.playerId);
            if (player == null || !player.isOnline()
                    || player.getGameMode() != GameMode.SURVIVAL) {
                endBrush(session);
                return;
            }
            if (player.getWorld() == null
                    || !player.getWorld().getUID().equals(session.worldUid)) {
                endBrush(session);
                return;
            }
            Location playerLocation = player.getLocation();
            double dx = playerLocation.getX() - (session.x + 0.5);
            double dy = playerLocation.getY() - (session.y + 0.5);
            double dz = playerLocation.getZ() - (session.z + 0.5);
            double distanceSquared = dx * dx + dy * dy + dz * dz;
            if (distanceSquared > 36.0) {
                endBrush(session);
                return;
            }
            var world = plugin.getServer().getWorld(session.worldUid);
            if (world == null) {
                endBrush(session);
                return;
            }
            Block block = world.getBlockAt(session.x, session.y, session.z);
            if (block == null || block.getType() == null) {
                endBrush(session);
                return;
            }
            String currentMaterial = block.getType().name();
            if (LifeExplorerRules.brushTurnedInto(session.originalMaterial, currentMaterial)) {
                endBrush(session);
                submitBrush(session.playerId, session.worldId, session.x, session.y, session.z);
                return;
            }
            if (!LifeExplorerRules.isBrushableBlock(currentMaterial)) {
                endBrush(session);
                return;
            }
            session.elapsedTicks += 2;
            if (session.elapsedTicks > BRUSH_MAX_TICKS) {
                endBrush(session);
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer brush watch skipped", ex);
            endBrush(session);
        }
    }

    private void endBrush(ActiveBrush session) {
        activeBrushes.remove(session.sessionKey, session);
        cancelQuietly(session);
    }

    private void cancelQuietly(ActiveBrush session) {
        BukkitTask task = session.task;
        if (task == null) {
            return;
        }
        try {
            task.cancel();
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer brush watch cancel failed", ex);
        }
    }

    private void submitFirstDiscovery(UUID playerId, UUID worldUid, int chunkX, int chunkZ) {
        Instant completedAt = Instant.now();
        boolean accepted;
        try {
            accepted = runtime.submitDbTask(() -> {
                try {
                    service.recordFirstDiscoveryActivity(playerId, worldUid, chunkX, chunkZ,
                            completedAt);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "life explorer chunk activity recording skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer chunk activity submit failed", ex);
            return;
        }
        if (!accepted) {
            logger.log(Level.FINE, "life explorer chunk activity dropped (db queue saturated)");
        }
    }

    private void submitLootChest(UUID playerId, String worldId, int x, int y, int z) {
        Instant completedAt = Instant.now();
        boolean accepted;
        try {
            accepted = runtime.submitDbTask(() -> {
                try {
                    service.recordLootChestActivity(playerId, worldId, x, y, z, completedAt);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "life explorer loot chest activity recording skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer loot chest activity submit failed", ex);
            return;
        }
        if (!accepted) {
            logger.log(Level.FINE, "life explorer loot chest activity dropped (db queue saturated)");
        }
    }

    private void submitBrush(UUID playerId, String worldId, int x, int y, int z) {
        Instant completedAt = Instant.now();
        boolean accepted;
        try {
            accepted = runtime.submitDbTask(() -> {
                try {
                    service.recordBrushActivity(playerId, worldId, x, y, z, completedAt);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "life explorer brush activity recording skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life explorer brush activity submit failed", ex);
            return;
        }
        if (!accepted) {
            logger.log(Level.FINE, "life explorer brush activity dropped (db queue saturated)");
        }
    }

    /** Drops entries older than the correlation TTL (nanoTime-diff based). */
    private static <V> void pruneExpired(Map<String, V> pending, long nowNanos,
                                         ToLongFunction<V> nanoTime) {
        pending.entrySet().removeIf(entry ->
                nowNanos - nanoTime.applyAsLong(entry.getValue()) > LOOT_CORRELATION_TTL_NANOS);
    }

    /** Bounds the map by evicting the oldest entries first. */
    private static <V> void enforceBound(Map<String, V> pending, ToLongFunction<V> nanoTime) {
        while (pending.size() > MAX_PENDING_CORRELATIONS) {
            String oldestKey = null;
            long oldestNanos = Long.MAX_VALUE;
            for (Map.Entry<String, V> entry : pending.entrySet()) {
                long entryNanos = nanoTime.applyAsLong(entry.getValue());
                if (entryNanos < oldestNanos) {
                    oldestNanos = entryNanos;
                    oldestKey = entry.getKey();
                }
            }
            if (oldestKey == null) {
                return;
            }
            pending.remove(oldestKey);
        }
    }
}
