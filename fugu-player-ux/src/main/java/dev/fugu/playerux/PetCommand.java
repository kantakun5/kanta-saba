package dev.fugu.playerux;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** D-069 stub: full GUI comes next; opens help for Shift+RMB on pets. */
public final class PetCommand implements CommandExecutor {
    private final FuguPlayerUxPlugin plugin;

    public PetCommand(FuguPlayerUxPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        player.sendMessage("ペット: 飼いならしたペットを見て Shift+右クリック で装備GUI");
        player.sendMessage("抱っこ／リュックはGUIから。下ろしは Shift+Q。馬系は非対応。");
        return true;
    }
}
