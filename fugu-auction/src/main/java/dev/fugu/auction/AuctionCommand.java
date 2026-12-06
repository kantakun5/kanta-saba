package dev.fugu.auction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

final class AuctionCommand implements CommandExecutor, TabCompleter {
    private final AuctionService service;
    private final AuctionGui gui;

    AuctionCommand(AuctionService service, AuctionGui gui) {
        this.service = service;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(AuctionTexts.consoleOnly());
            return true;
        }
        if (!player.hasPermission("fugu.auction.use")) {
            player.sendMessage(AuctionTexts.noPermission());
            return true;
        }
        if (args.length == 0) {
            if (gui != null) {
                gui.open(player);
            } else {
                service.status(player);
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("status")) {
            service.status(player);
            return true;
        }
        if (sub.equals("sell")) {
            if (args.length < 2) {
                player.sendMessage(AuctionTexts.usageSell());
                return true;
            }
            service.sell(player, args[1]);
            return true;
        }
        if (sub.equals("join")) {
            service.join(player);
            return true;
        }
        if (sub.equals("cancel")) {
            service.cancel(player);
            return true;
        }
        player.sendMessage(AuctionTexts.usage());
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            for (String option : List.of("sell", "join", "cancel")) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
        }
        return out;
    }
}
