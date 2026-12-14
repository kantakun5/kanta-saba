package dev.fugu.rpg.hunt;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class HuntCommand implements CommandExecutor, TabCompleter {
    private final HuntService hunt;
    private final HuntGui gui;

    public HuntCommand(HuntService hunt, HuntGui gui) {
        this.hunt = hunt;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player player) {
                gui.open(player);
                return true;
            }
            sender.sendMessage(hunt.statusLine());
            return true;
        }
        if ("status".equalsIgnoreCase(args[0])) {
            sender.sendMessage(hunt.statusLine());
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("encounter".equals(sub) && args.length >= 2) {
            return onCommand(sender, command, label, shift(args));
        }
        switch (sub) {
            case "join" -> {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("players only");
                    return true;
                }
                sender.sendMessage(hunt.join(p));
            }
            case "leave" -> {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("players only");
                    return true;
                }
                sender.sendMessage(hunt.leave(p));
            }
            case "start", "force" -> {
                if (!sender.hasPermission("fugu.hunt.use")) {
                    sender.sendMessage("§cpermission denied");
                    return true;
                }
                HuntKitKind kit =
                        sender instanceof Player p
                                ? hunt.selectedKit(p.getUniqueId())
                                : hunt.defaultKit();
                if (args.length >= 2) {
                    Optional<HuntKitKind> parsed = HuntKitKind.parse(args[1]);
                    if (parsed.isEmpty()) {
                        sender.sendMessage(
                                "§c不明なボス: "
                                        + args[1]
                                        + " (nikillum|chogath|ignis_rex|glacies_mech|ashvald)");
                        return true;
                    }
                    kit = parsed.get();
                    if (sender instanceof Player p) {
                        hunt.selectKit(p, kit);
                    }
                }
                sender.sendMessage(hunt.start(sender.getName(), kit));
            }
            case "vote" -> {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("players only");
                    return true;
                }
                sender.sendMessage(hunt.vote(p));
            }
            case "claim" ->
                    sender.sendMessage(
                            HuntService.PREFIX + "報酬は郵便です。/fugu claim または /menu の郵便");
            case "arena" -> {
                if (!sender.hasPermission("fugu.hunt.admin")) {
                    sender.sendMessage("§cOP のみ: /hunt arena [here|colosseum]");
                    return true;
                }
                if (args.length >= 2 && "colosseum".equalsIgnoreCase(args[1])) {
                    sender.sendMessage(hunt.setArenaColosseum());
                    return true;
                }
                if (!(sender instanceof Player p) || args.length < 2 || !"here".equalsIgnoreCase(args[1])) {
                    sender.sendMessage("§e/hunt arena [here|colosseum]");
                    return true;
                }
                sender.sendMessage(hunt.setArenaHere(p));
            }
            case "stop" -> {
                if (!sender.hasPermission("fugu.hunt.admin")) {
                    sender.sendMessage("§cOP のみ");
                    return true;
                }
                sender.sendMessage(hunt.stop("admin"));
            }
            case "force-move" -> {
                if (!sender.hasPermission("fugu.hunt.admin")) {
                    sender.sendMessage("§cOP のみ: /hunt force-move <move_name>");
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage("§e/hunt force-move <move_name>（例: MOLTEN_JUDGMENT）");
                    return true;
                }
                sender.sendMessage(hunt.forceAshvaldMove(args[1]));
            }
            default ->
                    sender.sendMessage(
                            "§e/hunt [status|join|leave|start [nikillum|chogath|ignis_rex|glacies_mech|ashvald]|vote|claim|arena [here|colosseum]|stop|force-move <move_name>]");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(
                    List.of(
                            "status",
                            "join",
                            "leave",
                            "start",
                            "vote",
                            "claim",
                            "arena",
                            "stop",
                            "force-move",
                            "encounter"),
                    args[0]);
        }
        if (args.length == 2
                && ("start".equalsIgnoreCase(args[0]) || "force".equalsIgnoreCase(args[0]))) {
            List<String> kits = Arrays.stream(HuntKitKind.values()).map(HuntKitKind::id).toList();
            return filter(kits, args[1]);
        }
        if (args.length == 2 && "force-move".equalsIgnoreCase(args[0])) {
            List<String> moves =
                    Arrays.stream(HuntAshvaldMove.values()).map(HuntAshvaldMove::name).toList();
            return filter(moves, args[1]);
        }
        if (args.length == 2 && "arena".equalsIgnoreCase(args[0])) {
            return filter(List.of("here", "colosseum"), args[1]);
        }
        if (args.length == 2 && "encounter".equalsIgnoreCase(args[0])) {
            return filter(List.of("start", "stop", "status"), args[1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }

    private static String[] shift(String[] args) {
        String[] next = new String[args.length - 1];
        System.arraycopy(args, 1, next, 0, next.length);
        return next;
    }
}
