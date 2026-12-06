package dev.fugu.gacha;

import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /blackjack <amount>|hit|stand|double|insurance|no|status */
public final class BlackjackCommand implements CommandExecutor, TabCompleter {
    private final BlackjackService service;
    private final BlackjackGui gui;

    public BlackjackCommand(BlackjackService service, BlackjackGui gui) {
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
        if (!service.enabled()) {
            player.sendMessage("ブラックジャックは未開放です（config blackjack-enabled）");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "hit", "h" -> service.hit(player);
            case "stand", "s" -> service.stand(player);
            case "double", "d", "dbl" -> service.doubleDown(player);
            case "surrender", "sur", "降参" -> service.surrender(player);
            case "smoke-ins", "smokeins", "si" -> {
                if (args.length < 2) {
                    player.sendMessage("/blackjack smoke-ins <金額>  （必ずディーラー表A）");
                } else {
                    service.dealForceAce(player, args[1]);
                }
            }
            case "insurance", "ins", "i", "保険" -> service.takeInsurance(player);
            case "no", "decline", "n", "なし" -> service.declineInsurance(player);
            case "status", "st" -> service.status(player);
            case "help" ->
                    player.sendMessage("/blackjack <金額>|hit|stand|double|surrender|insurance|no|status");
            default -> service.deal(player, args[0]);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of(
                            "100",
                            "500",
                            "1000",
                            "hit",
                            "stand",
                            "double",
                            "surrender",
                            "insurance",
                            "no",
                            "smoke-ins",
                            "status")
                    .stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }
}
