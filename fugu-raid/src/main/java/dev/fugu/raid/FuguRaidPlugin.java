package dev.fugu.raid;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/** B-130 P0: modular raid map prototype. B-133: disabled by default, admin only. */
public final class FuguRaidPlugin extends JavaPlugin {
    private RaidWorldService world;
    private RaidElevatorService elevator;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        RaidConfig config = new RaidConfig(this);
        boolean raidEnabled = config.enabled();
        if (raidEnabled) {
            elevator =
                    new RaidElevatorService(
                            config.worldName(), config.elevatorCooldownMillis());
            world = new RaidWorldService(this, config, elevator);
            getServer().getPluginManager().registerEvents(elevator, this);
        } else {
            getLogger()
                    .info(
                            "FuguRaid disabled by config (raid.enabled / legacy enabled is false)."
                                    + " No raid world is created.");
        }

        // Always register the command so disabled servers answer every
        // subcommand with the "disabled" message instead of a missing command.
        RaidCommand command = new RaidCommand(raidEnabled, world, getLogger());
        PluginCommand raid = getCommand("raid");
        if (raid == null) {
            getLogger().warning("command missing: raid");
        } else {
            raid.setExecutor(command);
            raid.setTabCompleter(command);
        }
        if (raidEnabled) {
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
                                    + ", admin-only)");
        }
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
