package dev.fugu.playerux;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class MirrorCommand implements CommandExecutor {
    private final FuguPlayerUxPlugin plugin;

    public MirrorCommand(FuguPlayerUxPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        MirrorService.run(plugin, player);
        return true;
    }
}
