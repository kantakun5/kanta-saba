package dev.fugu.raid;

import dev.fugu.api.hub.HubPanelProvider;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** B-130 P5: themed 36-room interiors, 4-tier treasure, floor-scaled mobs, and P4 raid loop. */
public final class FuguRaidPlugin extends JavaPlugin implements Listener {
    private boolean enabled;
    private RaidWorldService world;
    private RaidElevatorService elevator;
    private RaidMobService mobService;
    private RaidRunService runService;
    private RaidHubPanelProvider hubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        RaidConfig config = new RaidConfig(this);
        enabled = config.enabled();
        if (!enabled) {
            hubPanelProvider = new RaidHubPanelProvider(this, false, null, null, null);
            getServer().getPluginManager().registerEvents(hubPanelProvider, this);
            getServer()
                    .getServicesManager()
                    .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
            getLogger().info("FuguRaid disabled by config.");
            return;
        }
        elevator =
                new RaidElevatorService(
                        config.worldName(), config.elevatorCooldownMillis());
        mobService = new RaidMobService(this, config);
        world = new RaidWorldService(this, config, elevator, mobService);
        RaidMailboxFallback mailboxFallback = new RaidMailboxFallback(this);
        runService = new RaidRunService(this, config, world, mailboxFallback, mobService);
        getServer().getPluginManager().registerEvents(elevator, this);
        getServer().getPluginManager().registerEvents(mobService, this);
        getServer().getPluginManager().registerEvents(new RaidBuildGuardListener(world), this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidSessionGuardListener(config, world, runService), this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidDeathListener(world, runService), this);
        getServer().getPluginManager().registerEvents(this, this);

        RaidCommand command = new RaidCommand(world, runService, mobService);
        PluginCommand raid = getCommand("raid");
        if (raid == null) {
            getLogger().warning("command missing: raid");
        } else {
            raid.setExecutor(command);
            raid.setTabCompleter(command);
        }
        hubPanelProvider = new RaidHubPanelProvider(this, true, world, runService, mobService);
        getServer().getPluginManager().registerEvents(hubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        int swept = sweepResidualOnEnable();
        if (swept > 0) {
            getLogger().info("FuguRaid startup sweep removed " + swept + " residual owned entities.");
        }
        getLogger()
                .info(
                        "FuguRaid enabled (P5 content + P4 raid loop + multi-floor async/batch, world="
                                + config.worldName()
                                + ", grid="
                                + config.layoutWidth()
                                + "x"
                                + config.layoutDepth()
                                + ", floors="
                                + config.layoutFloors()
                                + ", floorSepX="
                                + config.floorSeparationX()
                                + ", sizeRange="
                                + config.minRoomSize()
                                + "-"
                                + config.maxRoomSize()
                                + ", height="
                                + config.interiorHeight()
                                + ", workers="
                                + config.workerThreads()
                                + ", budgetMs="
                                + config.batchBudgetMillis()
                                + ", maxBlocksPerTick="
                                + config.maxBlocksPerTick()
                                + ", customTreasure="
                                + config.customTreasureEnabled()
                                + ", rollsMultiplier="
                                + config.lootRollsMultiplier()
                                + ", mobsEnabled="
                                + config.mobsEnabled()
                                + ", maxMobsPerFloor="
                                + config.maxMobsPerFloor()
                                + ")");
    }

    /** Returns true if {@code playerId} is currently an active participant in a raid run. */
    public boolean isActiveRaidParticipant(UUID playerId) {
        if (playerId == null || !enabled) {
            return false;
        }
        RaidRunService run = this.runService;
        return run != null && run.isActiveParticipant(playerId);
    }

    /**
     * Sweeps residual owned raid entities from an already-loaded {@code fugu_raid} world on
     * plugin enable so restart leftovers are removed immediately without waiting for chunk load
     * events (P1-08).
     */
    int sweepResidualOnEnable() {
        return sweepResidualOnEnable(world, mobService);
    }

    static int sweepResidualOnEnable(RaidWorldService worldService, RaidMobService mobService) {
        if (worldService == null || mobService == null) {
            return 0;
        }
        World existingWorld = worldService.raidWorldOrNull();
        if (existingWorld == null) {
            return 0;
        }
        mobService.stopNewDrops();
        return mobService.purgeOwnedEntities(existingWorld, false);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (runService != null) {
            runService.onPlayerQuit(event.getPlayer());
        }
        if (world != null) {
            world.onPlayerQuit(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider.clearAll();
            hubPanelProvider = null;
        }
        World raidWorld = world != null ? world.raidWorldOrNull() : null;
        if (runService != null) {
            runService.shutdown();
        }
        if (mobService != null) {
            mobService.shutdown(raidWorld);
        }
        if (elevator != null) {
            elevator.clear();
        }
        if (world != null) {
            world.shutdown();
        }
    }
}
