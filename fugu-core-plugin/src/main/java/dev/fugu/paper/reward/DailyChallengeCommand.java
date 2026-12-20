package dev.fugu.paper.reward;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.paper.menu.DailyChallengeGui;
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

/** /daily — D-033 status + claim + GUI. */
public final class DailyChallengeCommand implements CommandExecutor, TabCompleter {
    private final DailyChallengeService service;
    private final DailyChallengeGui gui;
    private final int currencyScale;

    public DailyChallengeCommand(
            DailyChallengeService service, DailyChallengeGui gui, int currencyScale) {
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
                try {
                    AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH2_DAILY);
                } catch (Throwable ignored) {
                    // guide is optional; never affect the primary action
                }
                yield true;
            }
            case "status" -> {
                show(player, playerId);
                yield true;
            }
            case "claim" -> {
                DailyChallengeService.ClaimTarget target;
                try {
                    target = DailyChallengeService.ClaimTarget.ALL;
                    if (args.length >= 2) {
                        try {
                            target = DailyChallengeService.ClaimTarget.parse(args[1]);
                        } catch (IllegalArgumentException ex) {
                            player.sendMessage("不明な対象。 shared|personal1|personal2|bonus|all");
                            yield true;
                        }
                    }
                } catch (NoClassDefFoundError ex) {
                    player.sendMessage("§cデイリーが壊れています。FuguCore.jar を差し替えたあとは Paper を完全再起動してください。");
                    yield true;
                }
                applyClaim(player, playerId, target);
                yield true;
            }
            case "smoke-complete" -> {
                if (!player.hasPermission("fugu.admin")) {
                    player.sendMessage("権限がありません (fugu.admin)。");
                    yield true;
                }
                DailyChallengeService.ClaimTarget target = DailyChallengeService.ClaimTarget.ALL;
                if (args.length >= 2) {
                    try {
                        target = DailyChallengeService.ClaimTarget.parse(args[1]);
                    } catch (IllegalArgumentException ex) {
                        player.sendMessage("不明な対象。 shared|personal1|personal2|all");
                        yield true;
                    }
                }
                service.smokeComplete(playerId, target);
                player.sendMessage("§e smoke-complete: " + target.name());
                show(player, playerId);
                yield true;
            }
            case "help" -> {
                player.sendMessage("§e/daily§r — GUI");
                player.sendMessage("§e/daily status§r — テキスト");
                player.sendMessage("§e/daily claim [shared|personal1|personal2|bonus|all]§r");
                player.sendMessage("§7区切りはログイン報酬と同じ Tokyo 02:00（D-033）");
                yield true;
            }
            default -> {
                player.sendMessage("不明なサブコマンド。 /daily help");
                yield true;
            }
        };
    }

    private void show(Player player, dev.fugu.contracts.ids.PlayerId playerId) {
        var s = service.snapshot(playerId);
        player.sendMessage("§aデイリー§r period=" + s.periodId());
        line(player, "共同", s.shared());
        line(player, "個人1", s.personal0());
        line(player, "個人2", s.personal1());
        String bonus =
                s.claimedBonus()
                        ? "受取済"
                        : (s.allCompleted() ? "§eclaim可§r" : "3件クリア後");
        player.sendMessage("ボーナス(Uncommon): " + bonus + "  → §e/daily claim");
    }

    private static void line(Player player, String label, DailyChallengeService.SlotView slot) {
        String state =
                slot.claimed()
                        ? "受取済"
                        : (slot.completed()
                                ? "§eclaim可§r"
                                : (slot.progress() + "/" + slot.targetN()));
        player.sendMessage(label + ": " + slot.displayJa() + " " + state);
    }

    public void claimFromGui(Player player, String rawTarget) {
        DailyChallengeService.ClaimTarget target;
        try {
            target = DailyChallengeService.ClaimTarget.parse(rawTarget);
        } catch (IllegalArgumentException | NoClassDefFoundError ex) {
            player.sendMessage("不明な対象");
            return;
        }
        var playerId = new dev.fugu.contracts.ids.PlayerId(player.getUniqueId().toString());
        applyClaim(player, playerId, target);
    }

    private void applyClaim(
            Player player,
            dev.fugu.contracts.ids.PlayerId playerId,
            DailyChallengeService.ClaimTarget target) {
        var batch = service.claim(playerId, target);
        if (!batch.anyOk()) {
            player.sendMessage("§c受け取りできるものがありません（未完了 or 済）。");
        } else {
            for (var r : batch.results()) {
                if (!r.ok()) {
                    continue;
                }
                StringBuilder msg = new StringBuilder("§aデイリー§r ").append(r.claimKey());
                if (r.coinMinor() > 0) {
                    msg.append(" +")
                            .append(CoinText.format(r.coinMinor(), currencyScale))
                            .append(" coin");
                }
                if (r.commonTicket()) {
                    msg.append(" +Common ticket");
                }
                if (r.uncommonTicket()) {
                    msg.append(" +Uncommon ticket");
                }
                msg.append(" — /fugu claim");
                player.sendMessage(msg.toString());
            }
        }
        show(player, playerId);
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
                base = List.of("gui", "status", "claim", "help", "smoke-complete");
            }
            String p = args[0].toLowerCase(Locale.ROOT);
            return base.stream().filter(o -> o.startsWith(p)).toList();
        }
        if (args.length == 2
                && ("claim".equalsIgnoreCase(args[0]) || "smoke-complete".equalsIgnoreCase(args[0]))) {
            String p = args[1].toLowerCase(Locale.ROOT);
            return List.of("shared", "personal1", "personal2", "bonus", "all").stream()
                    .filter(o -> o.startsWith(p))
                    .toList();
        }
        return List.of();
    }
}
