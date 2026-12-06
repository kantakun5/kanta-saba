package dev.fugu.holdings;

import dev.fugu.api.economy.ItemHoldingsService;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguHoldingsPlugin extends JavaPlugin {
    private static final long JOIN_DELAY_TICKS = 20L * 60L;
    private static final long PLAYER_SWEEP_TICKS = 20L * 60L * 10L;
    private static final long CHUNK_SWEEP_TICKS = 20L * 60L * 30L;

    private final ArrayDeque<ChunkJob> chunkQueue = new ArrayDeque<>();
    private final Set<String> reportedChunks = new HashSet<>();
    private long lastSweepMillis;
    private boolean drainQueued;
    private HoldingsOpHubPanelProvider opPanelProvider;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(new HoldingsListener(this), this);
        if (getCommand("fuguholdings") != null) {
            HoldingsCommand command = new HoldingsCommand(this);
            getCommand("fuguholdings").setExecutor(command);
            getCommand("fuguholdings").setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, this::countOnlinePlayers, PLAYER_SWEEP_TICKS, PLAYER_SWEEP_TICKS);
        getServer().getScheduler().runTaskTimer(this, this::enqueueSweep, CHUNK_SWEEP_TICKS, CHUNK_SWEEP_TICKS);
        opPanelProvider = new HoldingsOpHubPanelProvider(this);
        getServer().getPluginManager().registerEvents(opPanelProvider, this);
        getServer().getServicesManager().register(HubPanelProvider.class, opPanelProvider, this, ServicePriority.Normal);
        getLogger().info("FuguHoldings enabled");
    }

    @Override
    public void onDisable() {
        if (opPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, opPanelProvider);
            opPanelProvider.clearState();
            opPanelProvider = null;
        }
    }

    void countPlayerNow(Player player) {
        ItemHoldingsService service = service();
        Set<String> tracked = tracked(service);
        if (tracked == null || player == null) {
            return;
        }
        reportPlayer(service, tracked, player);
    }

    void scheduleJoinCount(UUID playerId) {
        getServer().getScheduler().runTaskLater(this, () -> countIfOnline(playerId), JOIN_DELAY_TICKS);
    }

    void countUnloading(Chunk chunk) {
        if (chunk == null || !chunk.isLoaded()) {
            return;
        }
        ItemHoldingsService service = service();
        Set<String> tracked = tracked(service);
        if (tracked == null) {
            return;
        }
        reportChunk(service, tracked, chunk, chunk.getWorld().getName());
    }

    void scan(CommandSender sender) {
        ItemHoldingsService service = service();
        if (service == null) {
            sender.sendMessage(HoldingsTexts.noService());
            return;
        }
        Set<String> tracked = tracked(service);
        if (tracked == null) {
            sender.sendMessage(HoldingsTexts.noTargets());
            return;
        }
        int players = reportOnline(service, tracked);
        ScanSession session = new ScanSession(sender, players);
        enqueueLoaded(session);
        if (session.chunks() == 0) {
            sender.sendMessage(HoldingsTexts.scanDone(players, 0));
        }
    }

    void status(CommandSender sender) {
        sender.sendMessage(HoldingsTexts.status(lastSweepMillis, chunkQueue.size(), ZoneId.systemDefault()));
    }

    record StatusSnapshot(
            long lastSweepMillis,
            int queueSize,
            int reportedChunks,
            boolean serviceAvailable,
            int trackedItems) {}

    StatusSnapshot snapshotStatus() {
        ItemHoldingsService service = service();
        Set<String> ids = service == null ? null : service.trackedIds();
        return new StatusSnapshot(
                lastSweepMillis,
                chunkQueue.size(),
                reportedChunks.size(),
                service != null,
                ids == null ? 0 : ids.size());
    }

    private void countIfOnline(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        countPlayerNow(player);
    }

    private void countOnlinePlayers() {
        ItemHoldingsService service = service();
        Set<String> tracked = tracked(service);
        if (tracked == null) {
            return;
        }
        reportOnline(service, tracked);
    }

    private int reportOnline(ItemHoldingsService service, Set<String> tracked) {
        int players = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            reportPlayer(service, tracked, player);
            players++;
        }
        return players;
    }

    private void reportPlayer(ItemHoldingsService service, Set<String> tracked, Player player) {
        PlayerInventory inventory = player.getInventory();
        List<HoldingsLogic.Stack> piles =
                StackReader.fromPlayer(
                        inventory.getStorageContents(),
                        inventory.getArmorContents(),
                        inventory.getItemInOffHand(),
                        player.getItemOnCursor(),
                        player.getEnderChest().getStorageContents());
        service.report(ItemHoldingsService.PLAYER, player.getUniqueId().toString(), HoldingsLogic.count(piles, tracked));
    }

    private void enqueueSweep() {
        lastSweepMillis = System.currentTimeMillis();
        enqueueLoaded(null);
    }

    private void enqueueLoaded(ScanSession session) {
        for (World world : Bukkit.getWorlds()) {
            String worldName = world.getName();
            UUID worldId = world.getUID();
            for (Chunk chunk : world.getLoadedChunks()) {
                chunkQueue.addLast(new ChunkJob(worldId, worldName, chunk.getX(), chunk.getZ(), session));
                if (session != null) {
                    session.addChunk();
                }
            }
        }
        kickDrain();
    }

    private void kickDrain() {
        if (drainQueued || chunkQueue.isEmpty()) {
            return;
        }
        drainQueued = true;
        getServer().getScheduler().runTask(this, this::runDrain);
    }

    private void runDrain() {
        drainQueued = false;
        if (!isEnabled() || chunkQueue.isEmpty()) {
            return;
        }
        List<ChunkJob> batch = HoldingsLogic.pollBatch(chunkQueue, HoldingsLogic.CHUNKS_PER_TICK);
        ItemHoldingsService service = service();
        Set<String> tracked = tracked(service);
        for (int i = 0; i < batch.size(); i++) {
            ChunkJob job = batch.get(i);
            boolean reported = tracked != null && countJob(service, tracked, job);
            if (job.session() != null) {
                job.session().finish(reported);
            }
        }
        kickDrain();
    }

    private boolean countJob(ItemHoldingsService service, Set<String> tracked, ChunkJob job) {
        World world = Bukkit.getWorld(job.worldId());
        if (world == null || !world.isChunkLoaded(job.x(), job.z())) {
            return false;
        }
        Chunk chunk = world.getChunkAt(job.x(), job.z());
        return reportChunk(service, tracked, chunk, job.worldName());
    }

    private boolean reportChunk(ItemHoldingsService service, Set<String> tracked, Chunk chunk, String worldName) {
        List<HoldingsLogic.Stack> piles = StackReader.fromChunk(chunk);
        if (piles == null) {
            return false;
        }
        String key = HoldingsLogic.chunkKey(worldName, chunk.getX(), chunk.getZ());
        Map<String, Long> counts = HoldingsLogic.count(piles, tracked);
        if (!HoldingsLogic.trackChunkReport(
                reportedChunks, key, counts.isEmpty(), StackReader.hasContainer(chunk))) {
            return false;
        }
        service.report(ItemHoldingsService.CONTAINER, key, counts);
        return true;
    }

    private static ItemHoldingsService service() {
        return Bukkit.getServicesManager().load(ItemHoldingsService.class);
    }

    private static Set<String> tracked(ItemHoldingsService service) {
        if (service == null) {
            return null;
        }
        Set<String> ids = service.trackedIds();
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        return ids;
    }

    private record ChunkJob(UUID worldId, String worldName, int x, int z, ScanSession session) {}

    private static final class ScanSession {
        private final CommandSender sender;
        private final int players;
        private int remaining;
        private int reported;

        private ScanSession(CommandSender sender, int players) {
            this.sender = sender;
            this.players = players;
        }

        private void addChunk() {
            remaining++;
        }

        private int chunks() {
            return remaining;
        }

        private void finish(boolean reportedChunk) {
            if (reportedChunk) {
                reported++;
            }
            remaining--;
            if (remaining == 0) {
                sender.sendMessage(HoldingsTexts.scanDone(players, reported));
            }
        }
    }
}
