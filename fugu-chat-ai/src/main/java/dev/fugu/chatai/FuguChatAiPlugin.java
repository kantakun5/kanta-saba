package dev.fugu.chatai;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-270 L0 skeleton entry point.
 *
 * <p>Startup, command handling and basic chat must not link Core API types: those are confined
 * to optional adapters (for example {@code core/ActionBarLease}). L1 fills in the wiring.
 */
public class FuguChatAiPlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        // L0 skeleton: no wiring, database initialization or API connection yet.
    }

    @Override
    public void onDisable() {
        // L0 skeleton: nothing to shut down yet.
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // L0 skeleton: real dispatch lives in ChatAiCommand (L1).
        return false;
    }
}
