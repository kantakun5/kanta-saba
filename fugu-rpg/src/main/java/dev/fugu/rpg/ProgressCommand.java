package dev.fugu.rpg;

import dev.fugu.rpg.catchup.CatchUpBonus;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class ProgressCommand implements CommandExecutor {
    private final LifetimeXpStore xpStore;
    private final SkillPointService skillPoints;
    private final AttackTreeService attackTree;
    private final CatchUpBonus catchUp;

    public ProgressCommand(
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp) {
        this.xpStore = xpStore;
        this.skillPoints = skillPoints;
        this.attackTree = attackTree;
        this.catchUp = catchUp;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("grant")) {
            return grant(sender, args);
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("set")) {
            return setXp(sender, args);
        }
        if (args.length == 0 && sender instanceof Player player) {
            return show(player, player);
        }
        if (args.length == 1) {
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage("プレイヤーが見つかりません: " + args[0]);
                return true;
            }
            return show(sender, target);
        }
        sender.sendMessage("/progress [grant <amount>|set <amount>|<player>]");
        return true;
    }

    private boolean show(CommandSender sender, Player target) {
        int spent = attackTree.spentSp(target.getUniqueId());
        int earned = skillPoints.totalSpEarned(target.getUniqueId());
        sender.sendMessage(
                "生涯XP="
                        + xpStore.get(target.getUniqueId())
                        + " SP="
                        + earned
                        + " (使用 "
                        + spent
                        + " / 残 "
                        + Math.max(0, earned - spent)
                        + ")");
        sender.sendMessage("攻撃ノード: " + attackTree.unlocked(target.getUniqueId()));
        for (String line : catchUp.lines(target.getUniqueId())) {
            sender.sendMessage(line);
        }
        return true;
    }

    private boolean grant(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.progress.grant")) {
            sender.sendMessage("権限がありません (fugu.progress.grant)");
            return true;
        }
        Subject subject = subject(sender, args, "/progress grant <amount> または /progress grant <player> <amount>");
        if (subject == null) {
            return true;
        }
        if (subject.amount <= 0) {
            sender.sendMessage("amount は正の整数");
            return true;
        }
        long total = xpStore.add(subject.player.getUniqueId(), subject.amount);
        xpStore.save();
        int earned = skillPoints.totalSpEarned(subject.player.getUniqueId());
        sender.sendMessage("生涯XP付与 +" + subject.amount + " → 合計=" + total + " SP=" + earned);
        return true;
    }

    private boolean setXp(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.progress.grant")) {
            sender.sendMessage("権限がありません (fugu.progress.grant)");
            return true;
        }
        Subject subject = subject(sender, args, "/progress set <amount> または /progress set <player> <amount>");
        if (subject == null) {
            return true;
        }
        if (subject.amount < 0) {
            sender.sendMessage("amount は 0 以上");
            return true;
        }
        catchUp.setProgress(subject.player.getUniqueId(), subject.amount);
        int earned = skillPoints.totalSpEarned(subject.player.getUniqueId());
        sender.sendMessage(
                "生涯XPを "
                        + subject.amount
                        + " にした → 合計="
                        + xpStore.get(subject.player.getUniqueId())
                        + " SP="
                        + earned
                        + " (追いつきの進捗も "
                        + subject.amount
                        + ")");
        return true;
    }

    private Subject subject(CommandSender sender, String[] args, String usage) {
        if (args.length == 2 && sender instanceof Player player) {
            Long amount = parseAmount(sender, args[1]);
            if (amount == null) {
                return null;
            }
            return new Subject(player, amount);
        }
        if (args.length == 3) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("プレイヤーが見つかりません: " + args[1]);
                return null;
            }
            Long amount = parseAmount(sender, args[2]);
            if (amount == null) {
                return null;
            }
            return new Subject(target, amount);
        }
        sender.sendMessage(usage);
        return null;
    }

    private static Long parseAmount(CommandSender sender, String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            sender.sendMessage("数値が不正: " + text);
            return null;
        }
    }

    private static final class Subject {
        private final Player player;
        private final long amount;

        private Subject(Player player, long amount) {
            this.player = player;
            this.amount = amount;
        }
    }
}
