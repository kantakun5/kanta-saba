package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /slot place|remove|odds|luck|<amount> */
public final class SlotCommand implements CommandExecutor, TabCompleter {
    private final SlotService service;
    private final SlotMachineManager machines;

    public SlotCommand(SlotService service, SlotMachineManager machines) {
        this.service = service;
        this.machines = machines;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && isLuck(args[0])) {
            if (!sender.hasPermission("fugu.casino.admin")) {
                sender.sendMessage("§cテスト運は fugu.casino.admin が必要です");
                return true;
            }
            String[] rest = new String[args.length - 1];
            System.arraycopy(args, 1, rest, 0, rest.length);
            for (String line : SlotLuck.current().apply(rest)) {
                sender.sendMessage(line);
            }
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cプレイヤーのみ実行できます");
            return true;
        }
        if (!service.enabled()) {
            player.sendMessage("スロットは未開放です（config slot-enabled）");
            return true;
        }
        if (args.length == 0) {
            player.sendMessage("/slot place|remove|odds|luck|<金額>");
            player.sendMessage("§7床の上に立って /slot place。設置は fugu.casino.admin");
            if (player.hasPermission("fugu.casino.admin")) {
                player.sendMessage("§8テスト: /slot luck x10 | 50% | totem | ticket ultimate | peka | off");
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "odds", "help" -> service.odds(player);
            case "place", "set", "put" -> {
                if (!player.hasPermission("fugu.casino.admin")) {
                    player.sendMessage("§c設置は fugu.casino.admin が必要です");
                    return true;
                }
                machines.place(player);
            }
            case "remove", "break", "del" -> {
                if (!player.hasPermission("fugu.casino.admin")) {
                    player.sendMessage("§c撤去は fugu.casino.admin が必要です");
                    return true;
                }
                machines.removeNearest(player);
            }
            default -> {
                if (!machines.spinTypedAmount(player, args[0])) {
                    service.spin(player, args[0]);
                }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            List<String> opts = new ArrayList<>(List.of("odds", "100.00", "500.00", "1000.00", "5000.00", "10000.00"));
            if (sender.hasPermission("fugu.casino.admin")) {
                opts.add(0, "place");
                opts.add(1, "remove");
                opts.add(2, "luck");
            }
            return opts.stream().filter(s -> s.startsWith(prefix)).toList();
        }
        if (args.length >= 2 && isLuck(args[0]) && sender.hasPermission("fugu.casino.admin")) {
            String[] rest = new String[args.length - 1];
            System.arraycopy(args, 1, rest, 0, rest.length);
            return SlotLuck.tabHints(rest).stream()
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    private static boolean isLuck(String token) {
        if (token == null) {
            return false;
        }
        String s = token.toLowerCase(Locale.ROOT);
        return s.equals("luck") || s.equals("test") || s.equals("運");
    }
}
