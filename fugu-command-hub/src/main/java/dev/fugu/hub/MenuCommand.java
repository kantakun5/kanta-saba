package dev.fugu.hub;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class MenuCommand implements CommandExecutor {
    private final HubGui gui;

    public MenuCommand(HubGui gui) {
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーだけが /menu を開けます");
            return true;
        }
        if (!player.hasPermission("fugu.hub.use")) {
            player.sendMessage("権限がありません (fugu.hub.use)");
            return true;
        }
        gui.open(player);
        return true;
    }
}
