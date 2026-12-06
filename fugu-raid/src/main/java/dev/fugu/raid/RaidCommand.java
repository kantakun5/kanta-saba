package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /raid commands. B-133: admin-only generation, disabled by default. */
public final class RaidCommand implements CommandExecutor, TabCompleter {
    public static final String PERMISSION_ADMIN = "fugu.raid.admin";

    private static final String USAGE = "§e/raid [test|leave|status|map|rebuild] [seed]";
    private static final List<String> SUBCOMMANDS =
            List.of("test", "leave", "status", "map", "rebuild");

    private final boolean enabled;
    private final RaidWorldService world;
    private final Logger logger;

    /** @param world null when the plugin is disabled (no world is created). */
    public RaidCommand(boolean enabled, RaidWorldService world, Logger logger) {
        this.enabled = enabled;
        this.world = world;
        this.logger = logger;
    }

    @Override
    public boolean onCommand(
            CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§eこのコマンドはプレイヤーのみ実行できます。");
            return true;
        }
        RaidAccess.Subcommand subcommand = RaidAccess.parse(args);
        RaidAccess.Decision decision =
                RaidAccess.decide(
                        subcommand,
                        enabled,
                        player.hasPermission(PERMISSION_ADMIN),
                        isInRaid(player));
        switch (decision) {
            case DISABLED -> {
                player.sendMessage("§eレイドは無効です（raid.enabled=false）。");
                return true;
            }
            case DENY -> {
                if (subcommand == RaidAccess.Subcommand.LEAVE
                        || subcommand == RaidAccess.Subcommand.STATUS) {
                    player.sendMessage("§eレイドの中にいません。");
                } else {
                    player.sendMessage("§cこのコマンドは管理者専用です。");
                }
                return true;
            }
            case ALLOW -> {
                // fall through
            }
        }
        if (world == null) {
            player.sendMessage("§eレイドは無効です（raid.enabled=false）。");
            return true;
        }
        switch (subcommand) {
            case TEST -> {
                Long seed = seedArg(player, args);
                if (seed == null && args.length >= 2) {
                    return true;
                }
                runJoin(player, seed);
            }
            case LEAVE -> world.leave(player);
            case STATUS -> player.sendMessage("§e" + world.status());
            case MAP -> {
                for (String line : world.mapLines()) {
                    player.sendMessage("§7" + line);
                }
            }
            case REBUILD -> {
                Long seed = seedArg(player, args);
                if (seed == null && args.length >= 2) {
                    return true;
                }
                if (world.rebuild(seed)) {
                    player.sendMessage("§aレイドP1を再生成しました。");
                } else {
                    player.sendMessage("§cレイドに参加者がいるため再生成できません。");
                }
            }
            case HELP -> player.sendMessage(USAGE);
        }
        return true;
    }

    private void runJoin(Player player, Long seed) {
        try {
            world.join(player, seed);
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Raid join failed for " + player.getName(), ex);
            player.sendMessage("§cレイドの生成に失敗しました。管理者にログを確認してもらってください。");
        }
    }

    private boolean isInRaid(Player player) {
        return world != null && world.isInRaid(player);
    }

    /** Returns null when absent, or when the argument is not a number. */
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

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        if (!enabled) {
            return List.of();
        }
        boolean admin = sender.hasPermission(PERMISSION_ADMIN);
        boolean inRaid = sender instanceof Player player && isInRaid(player);
        String prefix = args[0] == null ? "" : args[0].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : SUBCOMMANDS) {
            RaidAccess.Subcommand subcommand = RaidAccess.parse(new String[] {option});
            if (RaidAccess.decide(subcommand, true, admin, inRaid)
                    != RaidAccess.Decision.ALLOW) {
                continue;
            }
            if (option.startsWith(prefix)) {
                out.add(option);
            }
        }
        return out;
    }
}
