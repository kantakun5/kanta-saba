package dev.fugu.crafting;

import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

final class CraftLevelCommand implements CommandExecutor, TabCompleter {
    private final CraftTables tables;
    private final PlayerCraftProgress progress;
    private final CraftLevelGui gui;

    CraftLevelCommand(CraftTables tables, PlayerCraftProgress progress, CraftLevelGui gui) {
        this.tables = tables;
        this.progress = progress;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("help")) {
            for (String line : CraftTexts.help()) {
                sender.sendMessage(line);
            }
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(CraftTexts.playersOnly());
            return true;
        }
        if (args.length == 0 && gui != null) {
            gui.open(player);
            return true;
        }
        int count = progress.count(player);
        int level = CraftLevel.level(count, tables.thresholds());
        int toNext = CraftLevel.craftsToNext(count, tables.thresholds());
        for (String line : CraftTexts.craftLevel(level, count, toNext)) {
            player.sendMessage(line);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && "help".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("help");
        }
        return List.of();
    }
}
