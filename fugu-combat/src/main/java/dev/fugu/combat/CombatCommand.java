package dev.fugu.combat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** GUI-centric commands. Admin/test subcommands stay behind /elite. */
public final class CombatCommand implements CommandExecutor, TabCompleter {
    private final CombatGui gui;
    private final SkillService skills;
    private final CrazyEliteService crazy;

    public CombatCommand(CombatGui gui, SkillService skills, CrazyEliteService crazy) {
        this.gui = gui;
        this.skills = skills;
        this.crazy = crazy;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        if (!player.hasPermission("fugu.combat.use")) {
            player.sendMessage("§cpermission denied");
            return true;
        }
        String name = command.getName().toLowerCase(Locale.ROOT);
        switch (name) {
            case "class" -> gui.openClass(player);
            case "loadout" -> gui.openLoadout(player);
            case "passives" -> gui.openPassives(player);
            case "fuguskill" -> cast(player, args);
            case "elite" -> elite(player, args);
            default -> {
                return true;
            }
        }
        return true;
    }

    private void cast(Player player, String[] args) {
        if (args.length != 1) {
            player.sendMessage("§e/fuguskill <1-6>");
            return;
        }
        try {
            int slot = Integer.parseInt(args[0]);
            if (slot < 1 || slot > 6) {
                player.sendMessage("§e1〜6");
                return;
            }
            skills.castFromSlot(player, slot - 1);
        } catch (NumberFormatException ex) {
            player.sendMessage("§e数字で指定");
        }
    }

    private void elite(Player player, String[] args) {
        if (args.length == 0) {
            gui.openElite(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("status".equals(sub)) {
            player.sendMessage("§e" + crazy.describe());
            return;
        }
        if (!player.hasPermission("fugu.combat.admin")) {
            player.sendMessage("§cOPのみ");
            return;
        }
        if ("spawn".equals(sub)) {
            crazy.spawnTest(player);
            return;
        }
        player.sendMessage("§e/elite [spawn|status]");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ("fuguskill".equals(name) && args.length == 1) {
            return filter(List.of("1", "2", "3", "4", "5", "6"), args[0]);
        }
        if ("elite".equals(name)) {
            if (args.length == 1) {
                return filter(List.of("spawn", "status"), args[0]);
            }
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(option);
            }
        }
        return out;
    }
}
