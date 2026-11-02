package dev.fugu.paper.reward;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** /onlinebonus — D-025 / D-056 GUI + claim. */
public final class OnlineBonusCommand implements CommandExecutor, TabCompleter {
    private final OnlineBonusService service;
    private final OnlineBonusGui gui;
    private final int currencyScale;

    public OnlineBonusCommand(OnlineBonusService service, OnlineBonusGui gui, int currencyScale) {
        this.service = Objects.requireNonNull(service);
        this.gui = Objects.requireNonNull(gui);
        this.currencyScale = Math.max(0, currencyScale);
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーのみ使えます。");
            return true;
        }
        if (!player.hasPermission("fugu.rewards.use")) {
            player.sendMessage("権限がありません (fugu.rewards.use)。");
            return true;
        }
        String sub = args.length == 0 ? "gui" : args[0].toLowerCase(Locale.ROOT);
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        return switch (sub) {
            case "gui", "open" -> {
                gui.open(player);
                yield true;
            }
            case "status", "list" -> {
                show(player, playerId);
                yield true;
            }
            case "claim" -> {
                claimFromGui(player);
                yield true;
            }
            case "smoke-credit" -> {
                if (!player.hasPermission("fugu.admin")) {
                    player.sendMessage("権限がありません (fugu.admin)。");
                    yield true;
                }
                service.smokeCredit(playerId);
                player.sendMessage("§e smoke-credit: pending 15/60 を加算（cap内）");
                show(player, playerId);
                if (player.getOpenInventory().getTopInventory().getHolder()
                        instanceof OnlineBonusGui.Holder) {
                    gui.refresh(player);
                }
                yield true;
            }
            case "help" -> {
                player.sendMessage("§e/onlinebonus§r — お知らせGUIを開く");
                player.sendMessage("§e/onlinebonus status§r — テキストで残り時間・cap");
                player.sendMessage("§e/onlinebonus claim§r — 未受取を受け取る");
                player.sendMessage("§7切断で連続タイマーはリセット。未受取pendingは残る（D-025）");
                if (player.hasPermission("fugu.admin")) {
                    player.sendMessage("§e/onlinebonus smoke-credit§r — OP: pending加算");
                }
                yield true;
            }
            default -> {
                player.sendMessage("不明なサブコマンド。 /onlinebonus help");
                yield true;
            }
        };
    }

    void claimFromGui(Player player) {
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        var result = service.claim(playerId);
        if (!result.ok()) {
            if ("NONE".equals(result.detail())) {
                player.sendMessage("受け取り待ちはありません。接続を続けてから /onlinebonus claim");
            } else {
                player.sendMessage("§c失敗: " + result.detail());
            }
            show(player, playerId);
            return;
        }
        player.sendMessage(
                "§a連続接続ボーナス§r 15分枠×"
                        + result.granted15()
                        + " (+"
                        + CoinText.format(result.coinMinor(), currencyScale)
                        + " coin) / 60分枠×"
                        + result.granted60()
                        + " Common ticket — /fugu claim");
        show(player, playerId);
    }

    private void show(Player player, dev.fugu.contracts.ids.PlayerId playerId) {
        var s = service.snapshot(playerId);
        long nextSec = Math.max(0L, s.next15InMs() / 1000L);
        player.sendMessage(
                "§a連続接続§r period="
                        + s.periodId()
                        + " session="
                        + (s.sessionMs() / 60_000L)
                        + "分  次の15分まで "
                        + nextSec
                        + "秒");
        player.sendMessage(
                "未受取: 15分枠 "
                        + s.pending15()
                        + " / 60分枠 "
                        + s.pending60()
                        + "  → §e/onlinebonus claim");
        player.sendMessage(
                "今日: 15分 "
                        + s.claimed15()
                        + "/"
                        + s.cap15()
                        + "  60分 "
                        + s.claimed60()
                        + "/"
                        + s.cap60()
                        + "  upgrade段 "
                        + s.upgradeTier()
                        + "  累計接続 "
                        + (s.cumulativeOnlineMs() / 3_600_000L)
                        + "h");
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            List<String> base = List.of("gui", "status", "claim", "help");
            if (sender.hasPermission("fugu.admin")) {
                base = List.of("gui", "status", "claim", "help", "smoke-credit");
            }
            String p = args[0].toLowerCase(Locale.ROOT);
            return base.stream().filter(o -> o.startsWith(p)).toList();
        }
        return List.of();
    }
}
