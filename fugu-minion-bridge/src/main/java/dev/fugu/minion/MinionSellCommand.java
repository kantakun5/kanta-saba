package dev.fugu.minion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

final class MinionSellCommand implements CommandExecutor, TabCompleter {
    private static final List<String> PLAYER_SUBS = List.of("on", "off", "status");

    private final FuguMinionBridgePlugin plugin;

    MinionSellCommand(FuguMinionBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            return toggle(sender, null);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "on" -> toggle(sender, true);
            case "off" -> toggle(sender, false);
            case "status" -> status(sender);
            case "run" -> run(sender);
            default -> {
                sender.sendMessage(MinionTexts.usage());
                yield true;
            }
        };
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        ArrayList<String> out = new ArrayList<>();
        for (String option : PLAYER_SUBS) {
            if (option.startsWith(prefix)) {
                out.add(option);
            }
        }
        if (sender.hasPermission("fugu.minion.admin") && "run".startsWith(prefix)) {
            out.add("run");
        }
        return out;
    }

    private boolean toggle(CommandSender sender, Boolean force) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MinionTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.minion.sell")) {
            player.sendMessage(MinionTexts.noPermission());
            return true;
        }
        player.sendMessage(plugin.toggle(player.getUniqueId(), force));
        return true;
    }

    private boolean status(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MinionTexts.playersOnly());
            return true;
        }
        player.sendMessage(plugin.status(player.getUniqueId()));
        return true;
    }

    private boolean run(CommandSender sender) {
        if (!sender.hasPermission("fugu.minion.admin")) {
            sender.sendMessage(MinionTexts.noPermission());
            return true;
        }
        sender.sendMessage(plugin.runNow());
        return true;
    }
}
