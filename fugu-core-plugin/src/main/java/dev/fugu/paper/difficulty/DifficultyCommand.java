package dev.fugu.paper.difficulty;

import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.paper.menu.DifficultyGui;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** /difficulty — operating day, plus HP/attack and drop/XP multipliers capped with LevelledMobs. */
public final class DifficultyCommand implements CommandExecutor, TabCompleter {
    private final ServerDayService service;
    private final DifficultyGui gui;
    private final MobDayCap scaling;

    public DifficultyCommand(ServerDayService service, DifficultyGui gui, MobDayCap scaling) {
        this.service = Objects.requireNonNull(service, "service");
        this.gui = Objects.requireNonNull(gui, "gui");
        this.scaling = Objects.requireNonNull(scaling, "scaling");
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (args.length == 0) {
            if (sender instanceof org.bukkit.entity.Player player) {
                gui.open(player);
                return true;
            }
            sendStatus(sender);
            return true;
        }
        if (args[0].equalsIgnoreCase("status")) {
            sendStatus(sender);
            return true;
        }
        if (args[0].equalsIgnoreCase("help")) {
            sender.sendMessage(
                    "/difficulty — 稼働日。体力・攻撃は "
                            + scaling.capDay()
                            + " 日で"
                            + scaling.capLabel()
                            + "。ドロップ・経験値も同じ日（+"
                            + scaling.dropPercentPerDay()
                            + "%/日）");
            if (sender.hasPermission("fugu.difficulty.admin")) {
                sender.sendMessage("/difficulty setday <n> — OP: 稼働日を強制設定（スモーク用）");
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("setday")) {
            if (!sender.hasPermission("fugu.difficulty.admin")) {
                sender.sendMessage("permission denied (fugu.difficulty.admin)");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage("/difficulty setday <n>");
                return true;
            }
            int day;
            try {
                day = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                sender.sendMessage("invalid day: " + args[1]);
                return true;
            }
            ServerDayCore.State s = service.setDay(day);
            sender.sendMessage(
                    "server-day set day="
                            + s.currentDay()
                            + " difficulty=+"
                            + s.difficultyPercent()
                            + "% (no cap)");
            return true;
        }
        sender.sendMessage("/difficulty [status|help|setday <n>]");
        return true;
    }

    private void sendStatus(CommandSender sender) {
        ServerDayCore.State s = service.snapshot();
        long remMs = ServerDayCore.MS_PER_DAY - (s.cumulativeUptimeMs() % ServerDayCore.MS_PER_DAY);
        if (remMs == ServerDayCore.MS_PER_DAY) {
            remMs = 0L;
        }
        long remH = remMs / (60L * 60L * 1000L);
        long remM = (remMs / (60L * 1000L)) % 60L;
        sender.sendMessage(scaling.statusLine(s.currentDay()));
        sender.sendMessage(
                String.format(
                        Locale.ROOT,
                        "次の日まで 約 %dh %dm（サーバー停止中は進まない）",
                        remH,
                        remM));
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            if (sender.hasPermission("fugu.difficulty.admin")) {
                return List.of("status", "help", "setday");
            }
            return List.of("status", "help");
        }
        return List.of();
    }
}
