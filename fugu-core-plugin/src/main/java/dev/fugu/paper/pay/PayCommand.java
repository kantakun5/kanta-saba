package dev.fugu.paper.pay;

import dev.fugu.paper.notice.JoinNotices;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** {@code /pay} command: opens {@link PayGui} with no args, or transfers directly with {@code <player> <amount>}. */
public final class PayCommand implements CommandExecutor, TabCompleter {
    private static final List<String> PRESET_AMOUNTS =
            List.of("10", "100", "500", "1000", "5000", "10000");

    private final Plugin plugin;
    private final PayService payService;
    private final PayGui payGui;

    public PayCommand(Plugin plugin, PayService payService, PayGui payGui) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.payService = Objects.requireNonNull(payService, "payService");
        this.payGui = Objects.requireNonNull(payGui, "payGui");
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("プレイヤー専用コマンドです。", NamedTextColor.RED));
            return true;
        }
        if (!player.hasPermission("fugu.pay.use")) {
            player.sendMessage(Component.text("権限がありません (fugu.pay.use)", NamedTextColor.RED));
            return true;
        }
        if (!payService.isEconomyActive()) {
            player.sendMessage(Component.text(JoinNotices.MAINTENANCE, NamedTextColor.YELLOW));
            return true;
        }
        if (payService.isInRaidWorld(player.getUniqueId())) {
            player.sendMessage(Component.text("レイドワールド内からは送金できません。", NamedTextColor.RED));
            return true;
        }
        if (args.length == 0) {
            payGui.open(player);
            return true;
        }
        if (args.length == 1 && ("help".equalsIgnoreCase(args[0]) || "gui".equalsIgnoreCase(args[0]))) {
            if ("gui".equalsIgnoreCase(args[0])) {
                payGui.open(player);
                return true;
            }
            sendUsage(player);
            return true;
        }
        if (args.length < 2) {
            sendUsage(player);
            return true;
        }

        PayService.TargetLookup lookup = payService.resolveTarget(player.getUniqueId(), args[0]);
        switch (lookup.status()) {
            case EMPTY_INPUT -> {
                sendUsage(player);
                return true;
            }
            case SELF -> {
                player.sendMessage(Component.text("自分自身には送金できません。", NamedTextColor.RED));
                return true;
            }
            case NOT_FOUND -> {
                player.sendMessage(
                        Component.text(
                                "相手が見つかりません（オンラインまたは接続履歴のある名前のみ指定可能）: " + args[0],
                                NamedTextColor.RED));
                return true;
            }
            case FOUND -> {}
        }

        OptionalLong minorOpt = payService.parseAmountMinor(args[1]);
        if (minorOpt.isEmpty()) {
            player.sendMessage(
                    Component.text("正しい正の金額を指定してください（例: 100 または 100.5）", NamedTextColor.RED));
            return true;
        }
        long amountMinor = minorOpt.getAsLong();
        if (amountMinor < payService.minMinor()) {
            player.sendMessage(
                    Component.text(
                            "最小送金額は " + payService.formatCoins(payService.minMinor()) + " ふぐコインです。",
                            NamedTextColor.RED));
            return true;
        }
        if (amountMinor > payService.maxMinor()) {
            player.sendMessage(
                    Component.text(
                            "1回あたりの送金上限（"
                                    + payService.formatCoins(payService.maxMinor())
                                    + " ふぐコイン）を超えています。",
                            NamedTextColor.RED));
            return true;
        }

        PayService.TargetInfo target = lookup.target();
        UUID senderId = player.getUniqueId();
        payService
                .transferAsync(senderId, player.getName(), target.playerId(), target.name(), amountMinor)
                .whenComplete(
                        (outcome, err) -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            try {
                                plugin.getServer()
                                        .getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    Player online = Bukkit.getPlayer(senderId);
                                                    if (online == null || !online.isOnline()) {
                                                        return;
                                                    }
                                                    if (err != null) {
                                                        online.sendMessage(
                                                                Component.text(
                                                                        "送金に失敗しました: " + err.getMessage(),
                                                                        NamedTextColor.RED));
                                                        return;
                                                    }
                                                    if (outcome != null && outcome.ok()) {
                                                        String msg = outcome.message();
                                                        if (outcome.newBalanceMinor() >= 0L) {
                                                            msg +=
                                                                    " (残高: "
                                                                            + payService.formatCoins(
                                                                                    outcome.newBalanceMinor())
                                                                            + ")";
                                                        }
                                                        online.sendMessage(
                                                                Component.text(msg, NamedTextColor.GREEN));
                                                    } else {
                                                        online.sendMessage(
                                                                Component.text(
                                                                        outcome == null
                                                                                ? "送金に失敗しました。"
                                                                                : outcome.message(),
                                                                        NamedTextColor.RED));
                                                    }
                                                });
                            } catch (RuntimeException ignored) {
                                // Plugin disabling.
                            }
                        });
        return true;
    }

    private static void sendUsage(Player player) {
        player.sendMessage(Component.text("使い方: /pay (GUIを開く) | /pay <プレイヤー名> <金額>", NamedTextColor.GRAY));
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (!(sender instanceof Player player) || !player.hasPermission("fugu.pay.use")) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return payService.listOnlineTargets(player.getUniqueId()).stream()
                    .map(PayService.TargetInfo::name)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return PRESET_AMOUNTS.stream().filter(a -> a.startsWith(prefix)).toList();
        }
        return List.of();
    }
}
