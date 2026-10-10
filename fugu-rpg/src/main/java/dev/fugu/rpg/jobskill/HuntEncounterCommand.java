package dev.fugu.rpg.jobskill;

import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** OP thin hunt encounter gate (Mythic hunt deferred). */
public final class HuntEncounterCommand implements CommandExecutor, TabCompleter {
    private final EncounterGate gate;

    public HuntEncounterCommand(EncounterGate gate) {
        this.gate = gate;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("fugu.hunt.encounter")) {
            sender.sendMessage("§cpermission denied");
            return true;
        }
        if (args.length < 2 || !"encounter".equalsIgnoreCase(args[0])) {
            sender.sendMessage("§e/hunt encounter <start|stop|status> [player]");
            return true;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "start" -> {
                if (args.length >= 3) {
                    Player p = Bukkit.getPlayerExact(args[2]);
                    if (p == null) {
                        sender.sendMessage("§cplayer not found");
                        return true;
                    }
                    gate.add(p.getUniqueId());
                    sender.sendMessage("§aencounter ON for " + p.getName());
                    p.sendMessage("§a[Hunt] encounter started");
                } else {
                    gate.startGlobal();
                    sender.sendMessage("§aglobal encounter ON");
                }
            }
            case "stop" -> {
                if (args.length >= 3) {
                    Player p = Bukkit.getPlayerExact(args[2]);
                    if (p == null) {
                        sender.sendMessage("§cplayer not found");
                        return true;
                    }
                    gate.remove(p.getUniqueId());
                    sender.sendMessage("§eencounter OFF for " + p.getName());
                } else {
                    gate.stopGlobal();
                    sender.sendMessage("§eglobal encounter OFF");
                }
            }
            case "status" -> sender.sendMessage(
                    "§eencounter global="
                            + gate.globalActive()
                            + " members="
                            + gate.members().size());
            default -> sender.sendMessage("§e/hunt encounter <start|stop|status> [player]");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("encounter");
        }
        if (args.length == 2) {
            return List.of("start", "stop", "status");
        }
        if (args.length == 3) {
            String p = args[2].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(p))
                    .toList();
        }
        return List.of();
    }
}
