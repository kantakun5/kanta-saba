package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** P0 raid commands. */
public final class RaidCommand implements CommandExecutor, TabCompleter {
    private final RaidWorldService world;

    public RaidCommand(RaidWorldService world) {
        this.world = world;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        if (!player.hasPermission("fugu.raid.use")) {
            player.sendMessage("§cpermission denied");
            return true;
        }
        String sub = args.length == 0 ? "test" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "test" -> {
                if (!canUseTestSubcommand(args, isAdminOrOp(player))) {
                    player.sendMessage("§cOPのみ");
                    return true;
                }
                world.join(player, seedArg(player, args));
            }
            case "leave" -> world.leave(player);
            case "status" -> player.sendMessage("§e" + world.status());
            case "map" -> {
                for (String line : world.mapLines()) {
                    player.sendMessage("§7" + line);
                }
            }
            case "rebuild" -> {
                if (!isAdminOrOp(player)) {
                    player.sendMessage("§cOPのみ");
                    return true;
                }
                world.rebuild(seedArg(player, args));
                player.sendMessage("§aレイドP1を再生成しました。");
            }
            default -> player.sendMessage("§e/raid [test|leave|status|map|rebuild] [seed]");
        }
        return true;
    }

    static boolean isAdminOrOp(Player player) {
        return player != null && (player.isOp() || player.hasPermission("fugu.raid.admin"));
    }

    static boolean canUseTestSubcommand(String[] args, boolean isAdminOrOp) {
        boolean hasSeedArg = args != null && args.length >= 2;
        return hasTestSeedPermission(hasSeedArg, isAdminOrOp);
    }

    static boolean hasTestSeedPermission(boolean hasSeedArg, boolean isAdminOrOp) {
        return !hasSeedArg || isAdminOrOp;
    }

    private static Long seedArg(Player player, String[] args) {
        if (args.length < 2) {
            return null;
        }
        try {
            return Long.parseLong(args[1]);
        } catch (NumberFormatException ex) {
            player.sendMessage("§eseedは数字で指定");
            return null;
        }
    }

    static List<String> tabOptions(boolean isAdminOrOp) {
        return isAdminOrOp
                ? List.of("test", "leave", "status", "map", "rebuild")
                : List.of("test", "leave", "status", "map");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0] == null ? "" : args[0].toLowerCase(Locale.ROOT);
            boolean admin = sender != null && (sender.isOp() || sender.hasPermission("fugu.raid.admin"));
            List<String> out = new ArrayList<>();
            for (String option : tabOptions(admin)) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        return List.of();
    }
}
