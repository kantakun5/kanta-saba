package dev.fugu.trade;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

final class TradeCommand implements CommandExecutor, TabCompleter {
    private final TradeService service;

    TradeCommand(TradeService service) {
        this.service = service;
    }

    @Override
    public boolean onCommand(
            CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤー専用");
            return true;
        }
        if (args.length == 0) {
            service.openPickerOrResume(player);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("cancel") || sub.equals("キャンセル")) {
            service.cancelByPlayer(player);
            return true;
        }
        if (sub.equals("accept") || sub.equals("承認")) {
            service.acceptInvite(player, args.length >= 2 ? args[1] : null);
            return true;
        }
        if (sub.equals("deny") || sub.equals("拒否")) {
            service.denyInvite(player, args.length >= 2 ? args[1] : null);
            return true;
        }
        if (sub.equals("request") || sub.equals("req")) {
            if (args.length < 2) {
                player.sendMessage("使い方: /trade request <プレイヤー>");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                player.sendMessage("相手がオンラインではありません");
                return true;
            }
            service.requestTrade(player, target);
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            player.sendMessage("相手がオンラインではありません");
            return true;
        }
        service.start(player, target);
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String keyword : List.of("accept", "deny", "request", "cancel")) {
                if (keyword.startsWith(prefix)) {
                    out.add(keyword);
                }
            }
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (sender instanceof Player self && online.getUniqueId().equals(self.getUniqueId())) {
                    continue;
                }
                if (online.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(online.getName());
                }
            }
        } else if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("accept") || sub.equals("deny") || sub.equals("request") || sub.equals("req")) {
                String prefix = args[1].toLowerCase(Locale.ROOT);
                for (Player online : Bukkit.getOnlinePlayers()) {
                    if (sender instanceof Player self && online.getUniqueId().equals(self.getUniqueId())) {
                        continue;
                    }
                    if (online.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                        out.add(online.getName());
                    }
                }
            }
        }
        return out;
    }
}
