package dev.fugu.paper.pay;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * {@code /pay} entry point. This command never moves money itself: every path goes through
 * {@link PayRuntime} and {@link PayService}, the same code B-135's detail screen will call.
 *
 * <p>Subcommands: {@code /pay <target> <amount>}, {@code /pay confirm <intentId>},
 * {@code /pay cancel [intentId]}, {@code /pay status [intentId]}, {@code /pay history [page]}.
 */
public final class PayCommand implements CommandExecutor, TabCompleter {
    private static final String USAGE =
            "使い方: /pay <相手> <金額> | /pay confirm <id> | /pay cancel [id] | /pay status [id] | /pay history [ページ]";

    private final JavaPlugin plugin;
    private final PayRuntime runtime;

    public PayCommand(JavaPlugin plugin, PayRuntime runtime) {
        this.plugin = plugin;
        this.runtime = runtime;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("このコマンドはゲーム内のプレイヤーだけが使えます。");
            return true;
        }
        if (!player.hasPermission("fugu.pay.use")) {
            player.sendMessage("送金の権限がありません（fugu.pay.use）。");
            return true;
        }
        if (args.length == 0) {
            player.sendMessage(USAGE);
            return true;
        }
        String sub = args[0].toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
            case "confirm" -> {
                if (args.length != 2) {
                    player.sendMessage("使い方: /pay confirm <操作ID>");
                    return true;
                }
                UUID intentId = parseId(player, args[1]);
                if (intentId == null) {
                    return true;
                }
                reply(player, runtime.confirm(player, intentId));
                return true;
            }
            case "cancel" -> {
                UUID intentId = null;
                if (args.length >= 2) {
                    intentId = parseId(player, args[1]);
                    if (intentId == null) {
                        return true;
                    }
                }
                reply(player, runtime.cancel(player, intentId));
                return true;
            }
            case "status" -> {
                UUID intentId = null;
                if (args.length >= 2) {
                    intentId = parseId(player, args[1]);
                    if (intentId == null) {
                        return true;
                    }
                }
                reply(player, runtime.status(player, intentId));
                return true;
            }
            case "history" -> {
                int page = 1;
                if (args.length >= 2) {
                    try {
                        page = Math.max(1, Integer.parseInt(args[1]));
                    } catch (NumberFormatException ex) {
                        player.sendMessage("ページは数字で指定してください。");
                        return true;
                    }
                }
                reply(player, runtime.history(player, page));
                return true;
            }
            default -> {
                if (args.length != 2) {
                    player.sendMessage(USAGE);
                    return true;
                }
                reply(player, runtime.start(player, args[0], args[1]));
            }
        }
        return true;
    }

    private UUID parseId(Player player, String raw) {
        try {
            return UUID.fromString(raw.strip());
        } catch (IllegalArgumentException ex) {
            player.sendMessage("操作IDの形式が正しくありません: " + raw);
            return null;
        }
    }

    private void reply(Player player, CompletableFuture<PayRuntime.Reply> future) {
        future.whenComplete(
                (reply, error) -> {
                    Runnable task =
                            () -> {
                                if (error != null) {
                                    player.sendMessage(
                                            "送金の処理に失敗しました。もう一度 /pay status で確認してください。");
                                    plugin.getLogger()
                                            .log(Level.WARNING, "pay command failed", error);
                                    return;
                                }
                                if (reply == null) {
                                    return;
                                }
                                List<String> lines =
                                        reply.lines() == null ? List.of() : reply.lines();
                                for (String line : lines) {
                                    if (line != null && !line.isBlank()) {
                                        player.sendMessage(line);
                                    }
                                }
                            };
                    if (Bukkit.isPrimaryThread()) {
                        task.run();
                    } else {
                        Bukkit.getScheduler().runTask(plugin, task);
                    }
                });
    }

    @Override
    public List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>(List.of("confirm", "cancel", "status", "history"));
            String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.getName().toLowerCase(java.util.Locale.ROOT).startsWith(prefix)) {
                    options.add(online.getName());
                }
            }
            return options.stream()
                    .filter(option -> option.toLowerCase(java.util.Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase(java.util.Locale.ROOT);
            if (sub.equals("history")) {
                return List.of("1", "2", "3");
            }
            if (sub.equals("confirm") || sub.equals("cancel") || sub.equals("status")) {
                return List.of();
            }
            return List.of("1", "10", "100");
        }
        return List.of();
    }
}
