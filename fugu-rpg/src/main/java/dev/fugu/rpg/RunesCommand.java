package dev.fugu.rpg;

import java.util.Set;
import java.util.function.BooleanSupplier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Attack spoke GUI (D-065). {@code /runes unlock} still works from chat. */
public final class RunesCommand implements CommandExecutor {
    private final SkillPointService skillPoints;
    private final AttackTreeService attackTree;
    private final AttackReachService attackReach;
    private final AttackDirectionalReach directionalReach;
    private final RunesGui gui;
    private final BooleanSupplier delegatedSupplier;

    public RunesCommand(
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            AttackReachService attackReach,
            AttackDirectionalReach directionalReach,
            RunesGui gui) {
        this(skillPoints, attackTree, attackReach, directionalReach, gui, () -> false);
    }

    public RunesCommand(
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            AttackReachService attackReach,
            AttackDirectionalReach directionalReach,
            RunesGui gui,
            BooleanSupplier delegatedSupplier) {
        this.skillPoints = skillPoints;
        this.attackTree = attackTree;
        this.attackReach = attackReach;
        this.directionalReach = directionalReach;
        this.gui = gui;
        this.delegatedSupplier = delegatedSupplier == null ? () -> false : delegatedSupplier;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        if (delegatedSupplier.getAsBoolean()) {
            if (args.length >= 1 && args[0].equalsIgnoreCase("unlock")) {
                player.sendMessage("§e攻撃ルーンは /passives（統合戦闘ツリー）へ統合されました");
            }
            player.performCommand("passives");
            return true;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("unlock")) {
            String result = attackTree.tryUnlock(player.getUniqueId(), args[1], skillPoints);
            sender.sendMessage(result);
            if (result.startsWith("OK:")) {
                attackReach.apply(player);
                sendReachSummary(player);
            }
            return true;
        }
        gui.open(player);
        return true;
    }

    private void sendReachSummary(Player player) {
        Set<String> have = attackTree.unlocked(player.getUniqueId());
        double bonus = attackReach.currentBonus(player);
        double forward = directionalReach.forwardExtra(have);
        player.sendMessage(
                String.format(
                        java.util.Locale.ROOT,
                        "現在リーチ +%.2f blk%s",
                        bonus,
                        forward > 0
                                ? String.format(
                                        java.util.Locale.ROOT,
                                        " / 突き +%.2f（前方のみ）",
                                        forward)
                                : ""));
    }
}
