package dev.fugu.paper.reward;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import java.time.LocalDate;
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

/** /loginreward — D-032 claim UX + announcement GUI (DEF-002 thin). */
public final class LoginRewardCommand implements CommandExecutor, TabCompleter {
    private final LoginRewardService service;
    private final LoginRewardGui gui;

    public LoginRewardCommand(LoginRewardService service, LoginRewardGui gui) {
        this.service = Objects.requireNonNull(service, "service");
        this.gui = Objects.requireNonNull(gui, "gui");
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
        return switch (sub) {
            case "gui", "open" -> {
                gui.open(player);
                try {
                    AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH2_LOGIN);
                } catch (Throwable ignored) {
                    // guide is optional; never affect the primary action
                }
                yield true;
            }
            case "status", "list" -> {
                showStatus(player);
                yield true;
            }
            case "claim" -> {
                if (args.length >= 2 && "all".equalsIgnoreCase(args[1])) {
                    claimAllFromGui(player);
                } else {
                    claimOneFromGui(player, false);
                }
                yield true;
            }
            case "smoke-uncommon" -> {
                if (!player.hasPermission("fugu.admin")) {
                    player.sendMessage("権限がありません (fugu.admin)。");
                    yield true;
                }
                claimOneFromGui(player, true);
                yield true;
            }
            case "smoke-milestone" -> {
                if (!player.hasPermission("fugu.admin")) {
                    player.sendMessage("権限がありません (fugu.admin)。");
                    yield true;
                }
                int days = LoginRewardService.MILESTONE_RARE_DAYS;
                if (args.length >= 2) {
                    try {
                        days = Integer.parseInt(args[1]);
                    } catch (NumberFormatException ex) {
                        player.sendMessage("usage: /loginreward smoke-milestone [7|30]");
                        yield true;
                    }
                }
                if (days != LoginRewardService.MILESTONE_RARE_DAYS
                        && days != LoginRewardService.MILESTONE_EPIC_DAYS) {
                    player.sendMessage("days は 7 または 30");
                    yield true;
                }
                var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
                try {
                    var result = service.smokeMilestone(playerId, days);
                    if (result.alreadyHad()) {
                        player.sendMessage("§eマイルストーン " + days + "日 は受取済み");
                    } else {
                        player.sendMessage(
                                "§e smoke-milestone "
                                        + days
                                        + ": seeded+"
                                        + result.seededClaims()
                                        + " Rare×"
                                        + result.rareGranted()
                                        + " Epic×"
                                        + result.epicGranted()
                                        + " — /fugu claim");
                    }
                    showStatus(player);
                } catch (IllegalArgumentException ex) {
                    player.sendMessage("§c" + ex.getMessage());
                }
                yield true;
            }
            case "help" -> {
                help(player);
                yield true;
            }
            default -> {
                player.sendMessage("不明なサブコマンド。 /loginreward help");
                yield true;
            }
        };
    }

    private void help(Player player) {
        player.sendMessage("§e/loginreward§r — お知らせGUIを開く");
        player.sendMessage("§e/loginreward status§r — テキストで未受取と streak");
        player.sendMessage("§e/loginreward claim§r — いちばん古い未受取を1日分");
        player.sendMessage("§e/loginreward claim all§r — バックログをまとめて受け取る");
        player.sendMessage(
                "§7報酬: §7コモン§r×1 + "
                        + service.uncommonChancePercent()
                        + "% §aアンコモン§r / 累計7→レア・30→エピック");
        player.sendMessage("§7チケット手渡し: /gacha ticket give <rarity> [amount]");
        player.sendMessage("§7日区切り: Asia/Tokyo 02:00（D-032）");
        if (player.hasPermission("fugu.admin")) {
            player.sendMessage("§e/loginreward smoke-uncommon§r — OP: Uncommon強制でclaim");
            player.sendMessage("§e/loginreward smoke-milestone [7|30]§r — OP: 累計seed+マイルストーン付与");
        }
    }

    void claimOneFromGui(Player player, boolean forceUncommon) {
        var outcome =
                service.claimOldest(
                        new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString()),
                        forceUncommon);
        report(player, outcome);
    }

    void claimAllFromGui(Player player) {
        var outcomes =
                service.claimAll(new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString()));
        if (outcomes.isEmpty()) {
            player.sendMessage("受け取り待ちはありません（period=" + service.currentPeriod() + "）。");
            return;
        }
        int ok = 0;
        int common = 0;
        int uncommon = 0;
        int rare = 0;
        int epic = 0;
        for (var o : outcomes) {
            if (o.kind() == LoginRewardService.ClaimOutcome.Kind.OK) {
                ok++;
                common += o.commonTickets();
                uncommon += o.uncommonTickets();
                rare += o.rareTickets();
                epic += o.epicTickets();
            } else if (o.kind() == LoginRewardService.ClaimOutcome.Kind.FAILED) {
                player.sendMessage(
                        "§c途中で失敗: period=" + o.period() + " detail=" + o.detail());
                break;
            }
        }
        StringBuilder tickets = new StringBuilder("§7コモン§r×" + common);
        if (uncommon > 0) {
            tickets.append(" + §aアンコモン§r×").append(uncommon);
        }
        if (rare > 0) {
            tickets.append(" + Rare×").append(rare);
        }
        if (epic > 0) {
            tickets.append(" + Epic×").append(epic);
        }
        player.sendMessage(
                "§aログイン報酬 claim all§r " + ok + "日分 / " + tickets + "（/fugu claim）");
        showStatus(player);
    }

    private void showStatus(Player player) {
        var status = service.status(new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString()));
        player.sendMessage(
                "§aログイン報酬§r  period="
                        + status.currentPeriod()
                        + "  未受取="
                        + status.unclaimed().size()
                        + "日");
        player.sendMessage(
                "連続 "
                        + status.consecutiveStreak()
                        + "日（猶予あり） / 累計 "
                        + status.cumulativeDays()
                        + "日");
        player.sendMessage(
                "マイルストーン: Rare7 "
                        + (status.rareMilestoneDone() ? "受取済" : "未 (" + status.cumulativeDays() + "/7)")
                        + " / Epic30 "
                        + (status.epicMilestoneDone()
                                ? "受取済"
                                : "未 (" + status.cumulativeDays() + "/30)"));
        List<LocalDate> unclaimed = status.unclaimed();
        if (unclaimed.isEmpty()) {
            player.sendMessage("§7受け取り待ちはありません。");
            return;
        }
        int show = Math.min(5, unclaimed.size());
        StringBuilder sb = new StringBuilder("未受取: ");
        for (int i = 0; i < show; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(unclaimed.get(i));
        }
        if (unclaimed.size() > show) {
            sb.append(" …他").append(unclaimed.size() - show).append("日");
        }
        player.sendMessage(sb.toString());
        player.sendMessage("§e/loginreward§r でGUI受け取り");
    }

    private void report(Player player, LoginRewardService.ClaimOutcome outcome) {
        switch (outcome.kind()) {
            case NONE -> player.sendMessage(
                    "受け取り待ちはありません（period=" + outcome.period() + "）。");
            case ALREADY -> player.sendMessage("period=" + outcome.period() + " は受取済みです。");
            case FAILED -> player.sendMessage(
                    "§c失敗: period=" + outcome.period() + " detail=" + outcome.detail());
            case OK -> {
                player.sendMessage(
                        "§aログイン報酬§r period="
                                + outcome.period()
                                + " "
                                + outcome.ticketSummary()
                                + (outcome.replay() ? " (replay)" : "")
                                + " — /fugu claim");
                var status =
                        service.status(
                                new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString()));
                player.sendMessage(
                        "残り未受取 "
                                + status.unclaimed().size()
                                + "日 / 連続 "
                                + status.consecutiveStreak()
                                + " / 累計 "
                                + status.cumulativeDays());
            }
        }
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
                base = List.of("gui", "status", "claim", "help", "smoke-uncommon", "smoke-milestone");
            }
            return filter(base, args[0]);
        }
        if (args.length == 2 && "claim".equalsIgnoreCase(args[0])) {
            return filter(List.of("all"), args[1]);
        }
        if (args.length == 2 && "smoke-milestone".equalsIgnoreCase(args[0])) {
            return filter(List.of("7", "30"), args[1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.startsWith(p)).toList();
    }
}
