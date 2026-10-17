package dev.fugu.servershop;

import dev.fugu.api.economy.PriceOracleService;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

/** Op command: overwrite stored oracle prices with the approved table and pause automatic JEV. */
public final class FuguPriceCommand implements CommandExecutor, TabCompleter {
    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Tokyo"));

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!allowed(sender)) {
            sender.sendMessage("権限がありません");
            return true;
        }
        if (args.length < 2 || !"reset-to-table".equalsIgnoreCase(args[0])) {
            sender.sendMessage("使い方: /fuguprice reset-to-table [--all|アイテム]");
            return true;
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            sender.sendMessage("値段表が使えません（FuguCore）");
            return true;
        }
        String target = args[1];
        PriceOracleService.TableReset result;
        try {
            result = oracle.resetToTable(target);
        } catch (RuntimeException ex) {
            sender.sendMessage("値段表へ戻せませんでした");
            return true;
        }
        if (result.written() < 1) {
            sender.sendMessage("表に無いアイテムです: " + target);
            return true;
        }
        String when = WHEN.format(Instant.ofEpochSecond(result.pausedUntilEpochSec()));
        sender.sendMessage(
                "値段表へ戻しました（" + result.written() + "件）。自動の値段調整は " + when + " まで止まります");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!allowed(sender)) {
            return List.of();
        }
        if (args.length == 1) {
            return filter(List.of("reset-to-table"), args[0]);
        }
        if (args.length == 2 && "reset-to-table".equalsIgnoreCase(args[0])) {
            List<String> options = new ArrayList<>();
            options.add("--all");
            PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
            if (oracle != null) {
                for (PriceOracleService.BasePrice row : oracle.baseTable()) {
                    options.add(row.targetId());
                }
            }
            return filter(options, args[1]);
        }
        return List.of();
    }

    static boolean allowed(CommandSender sender) {
        return sender.isOp()
                || sender.hasPermission("fugu.servershop.admin")
                || sender.hasPermission("fugu.admin");
    }

    private static List<String> filter(List<String> options, String prefix) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(needle)).toList();
    }
}
