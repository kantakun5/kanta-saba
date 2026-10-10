package dev.fugu.servershop;

import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class ShopCommand implements CommandExecutor, TabCompleter {
    private final ShopGui gui;

    public ShopCommand(ShopGui gui) {
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーだけが /shop を開けます");
            return true;
        }
        ShopGui.Mode mode = ShopGui.Mode.BUY;
        if (args.length > 0 && "sell".equalsIgnoreCase(args[0])) {
            mode = ShopGui.Mode.SELL;
        }
        gui.open(player, mode);
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            return List.of("buy", "sell").stream().filter(s -> s.startsWith(p)).toList();
        }
        return List.of();
    }
}
