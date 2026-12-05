package dev.fugu.raid;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/** B-130 P0: modular raid map prototype. */
public final class FuguRaidPlugin extends JavaPlugin {
    private boolean enabled;
    private RaidWorldService world;
    private RaidElevatorService elevator;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        RaidConfig config = new RaidConfig(this);
        enabled = config.enabled();
        if (!enabled) {
            getLogger().info("FuguRaid disabled by config.");
            return;
        }
        elevator =
                new RaidElevatorService(
                        config.worldName(), config.elevatorCooldownMillis());
        world = new RaidWorldService(this, config, elevator);
        getServer().getPluginManager().registerEvents(elevator, this);
        getServer()
                .getPluginManager()
                .registerEvents(new RaidProtectionListener(config.worldName()), this);

        RaidCommand command = new RaidCommand(world);
        PluginCommand raid = getCommand("raid");
        if (raid == null) {
            getLogger().warning("command missing: raid");
        } else {
            raid.setExecutor(command);
            raid.setTabCompleter(command);
        }
        getLogger()
                .info(
                        "FuguRaid enabled (P1 layout, world="
                                + config.worldName()
                                + ", grid="
                                + config.layoutWidth()
                                + "x"
                                + config.layoutDepth()
                                + ", module="
                                + config.moduleSize()
                                + "x"
                                + config.moduleSize()
                                + "x"
                                + config.interiorHeight()
                                + ")");
    }

    @Override
    public void onDisable() {
        if (elevator != null) {
            elevator.clear();
        }
        if (world != null) {
            world.shutdown();
        }
    }
}
