package dev.fugu.gacha;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** PvP coinflip: challenge / accept / deny with Core dual-hold escrow. */
public final class CoinflipCommand implements CommandExecutor {
    private final CoinflipService service;
    private final CoinflipGui gui;

    public CoinflipCommand(CoinflipService service, CoinflipGui gui) {
        this.service = service;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤーのみ実行できます");
            return true;
        }
        if (args.length == 0) {
            gui.open(player);
            return true;
        }
        if (args[0].equalsIgnoreCase("accept")) {
            service.accept(player);
            return true;
        }
        if (args[0].equalsIgnoreCase("deny")) {
            service.deny(player);
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("/coinflip <相手> <金額>");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            sender.sendMessage("相手がオンラインではありません");
            return true;
        }
        service.challenge(player, target, args[1]);
        return true;
    }
}
