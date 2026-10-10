package dev.fugu.rpg;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class ProgressCommand implements CommandExecutor {
    private final LifetimeXpStore xpStore;
    private final SkillPointService skillPoints;
    private final AttackTreeService attackTree;

    public ProgressCommand(
            LifetimeXpStore xpStore, SkillPointService skillPoints, AttackTreeService attackTree) {
        this.xpStore = xpStore;
        this.skillPoints = skillPoints;
        this.attackTree = attackTree;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("grant")) {
            return grant(sender, player, args);
        }
        int spent = attackTree.spentSp(player.getUniqueId());
        int earned = skillPoints.totalSpEarned(player.getUniqueId());
        sender.sendMessage(
                "生涯XP="
                        + xpStore.get(player.getUniqueId())
                        + " SP="
                        + earned
                        + " (使用 "
                        + spent
                        + " / 残 "
                        + Math.max(0, earned - spent)
                        + ")");
        sender.sendMessage("攻撃ノード: " + attackTree.unlocked(player.getUniqueId()));
        return true;
    }

    private boolean grant(CommandSender sender, Player player, String[] args) {
        if (!sender.hasPermission("fugu.progress.grant")) {
            sender.sendMessage("権限がありません (fugu.progress.grant)");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("/progress grant <amount>");
            return true;
        }
        final long amount;
        try {
            amount = Long.parseLong(args[1]);
        } catch (NumberFormatException ex) {
            sender.sendMessage("数値が不正: " + args[1]);
            return true;
        }
        if (amount <= 0) {
            sender.sendMessage("amount は正の整数");
            return true;
        }
        long total = xpStore.add(player.getUniqueId(), amount);
        xpStore.save();
        int earned = skillPoints.totalSpEarned(player.getUniqueId());
        sender.sendMessage("生涯XP付与 +" + amount + " → 合計=" + total + " SP=" + earned);
        return true;
    }
}
