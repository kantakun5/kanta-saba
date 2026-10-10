package dev.fugu.holdings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

final class HoldingsCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBS = List.of("scan", "status");

    private final FuguHoldingsPlugin plugin;

    HoldingsCommand(FuguHoldingsPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("fugu.holdings.admin")) {
            sender.sendMessage(HoldingsTexts.noPermission());
            return true;
        }
        if (args.length < 1) {
            sender.sendMessage(HoldingsTexts.usage());
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("scan")) {
            plugin.scan(sender);
            return true;
        }
        if (sub.equals("status")) {
            plugin.status(sender);
            return true;
        }
        sender.sendMessage(HoldingsTexts.usage());
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("fugu.holdings.admin") || args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        ArrayList<String> out = new ArrayList<>();
        for (String option : SUBS) {
            if (option.startsWith(prefix)) {
                out.add(option);
            }
        }
        return out;
    }
}
