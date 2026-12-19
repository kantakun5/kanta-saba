package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

final class CraftLevelCommand implements CommandExecutor, TabCompleter {
    /** Mirrors {@code plugin.yml} ({@code fugucrafting.use}, default true = prior behaviour). */
    static final String PERMISSION = "fugucrafting.use";
    private static final List<String> SUBCOMMANDS = List.of("gui", "reroll", "text", "help");

    private final CraftTables tables;
    private final PlayerCraftProgress progress;
    private final CraftGui craftGui;

    CraftLevelCommand(CraftTables tables, PlayerCraftProgress progress, CraftGui craftGui) {
        this.tables = tables;
        this.progress = progress;
        this.craftGui = craftGui;
    }

    /** Fail-closed permission check (B-257 / B222-D260): unjudgeable permission denies. */
    static boolean hasCraftPermission(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return player.hasPermission(PERMISSION);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player && !hasCraftPermission(player)) {
            player.sendMessage("§c[作業台熟練度] このコマンドを使う権限がありません");
            return true;
        }
        String sub = args.length >= 1 ? args[0].toLowerCase(Locale.ROOT) : "";
        if ("help".equals(sub)) {
            for (String line : CraftTexts.help()) {
                sender.sendMessage(line);
            }
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(CraftTexts.playersOnly());
            return true;
        }
        if ("gui".equals(sub) || "reroll".equals(sub)) {
            craftGui.openMain(player);
            return true;
        }
        int count = progress.count(player);
        int level = CraftLevel.level(count, tables.thresholds());
        int toNext = CraftLevel.craftsToNext(count, tables.thresholds());
        for (String line : CraftTexts.craftLevel(level, count, toNext)) {
            player.sendMessage(line);
        }
        if (!"text".equals(sub)) {
            craftGui.openMain(player);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        ArrayList<String> matches = new ArrayList<>();
        for (String sub : SUBCOMMANDS) {
            if (sub.startsWith(prefix)) {
                matches.add(sub);
            }
        }
        return matches;
    }
}
