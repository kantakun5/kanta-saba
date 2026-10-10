package dev.fugu.rpg.jobskill;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class JobSkillCommand implements CommandExecutor, TabCompleter {
    private final JobSkillService service;
    private final JobSkillGui gui;

    public JobSkillCommand(JobSkillService service, JobSkillGui gui) {
        this.service = service;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ("js1".equals(name)) {
            return finishUse(player, null, null, 1);
        }
        if ("js2".equals(name)) {
            return finishUse(player, null, null, 2);
        }

        if (args.length == 0 || (args.length >= 1 && "info".equalsIgnoreCase(args[0]))) {
            gui.open(player);
            return true;
        }
        if (args.length >= 1 && "bind".equalsIgnoreCase(args[0])) {
            if (args.length < 3) {
                player.sendMessage("§c/jobskill bind <1|2> <職>");
                return true;
            }
            int slot;
            try {
                slot = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                player.sendMessage("§cスロットは 1 か 2");
                return true;
            }
            Optional<JobSkillType> skill = JobSkillType.fromJobName(args[2]);
            if (skill.isEmpty() && "generic".equalsIgnoreCase(args[2])) {
                skill = Optional.of(JobSkillType.GENERIC);
            }
            if (skill.isEmpty()) {
                player.sendMessage("§c未知の職: " + args[2]);
                return true;
            }
            JobSkillService.UseResult result = service.bind(player, slot, skill.get());
            player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
            return true;
        }
        if (args.length >= 1 && "slot".equalsIgnoreCase(args[0])) {
            if (args.length < 2) {
                player.sendMessage("§c/jobskill slot <1|2> [味方]");
                return true;
            }
            int slot;
            try {
                slot = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                player.sendMessage("§cスロットは 1 か 2");
                return true;
            }
            Player target = null;
            if (args.length >= 3) {
                target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    player.sendMessage("§cプレイヤーが見つかりません: " + args[2]);
                    return true;
                }
            }
            return finishUse(player, target, null, slot);
        }
        if (args.length >= 1 && "use".equalsIgnoreCase(args[0])) {
            if (args.length < 2) {
                player.sendMessage("§c/jobskill use <職> [味方]");
                return true;
            }
            Optional<JobSkillType> skill = JobSkillType.fromJobName(args[1]);
            if (skill.isEmpty() && "generic".equalsIgnoreCase(args[1])) {
                skill = Optional.of(JobSkillType.GENERIC);
            }
            if (skill.isEmpty()) {
                player.sendMessage("§c未知の職: " + args[1]);
                return true;
            }
            Player target = null;
            if (args.length >= 3) {
                target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    player.sendMessage("§cプレイヤーが見つかりません: " + args[2]);
                    return true;
                }
            }
            return finishUse(player, target, skill.get(), 0);
        }
        Player target = null;
        if (args.length >= 1) {
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                Optional<JobSkillType> asJob = JobSkillType.fromJobName(args[0]);
                if (asJob.isPresent()) {
                    return finishUse(player, null, asJob.get(), 0);
                }
                player.sendMessage("§cプレイヤーが見つかりません: " + args[0]);
                return true;
            }
        }
        return finishUse(player, target, null, 0);
    }

    private boolean finishUse(Player player, Player target, JobSkillType preferred, int slot) {
        JobSkillService.UseResult result =
                slot == 1 || slot == 2
                        ? service.useSlot(player, slot, target)
                        : service.use(player, target, preferred);
        player.sendMessage((result.ok() ? "§a" : "§c") + "[JobSkill] " + result.message());
        if (result.ok() && target != null && !target.equals(player)) {
            target.sendMessage(
                    "§a[JobSkill] " + player.getName() + " から支援: " + result.skill().displayJa());
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ("js1".equals(name) || "js2".equals(name)) {
            return List.of();
        }
        if (args.length == 1) {
            String p = args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String s : List.of("info", "use", "bind", "slot")) {
                if (s.startsWith(p)) {
                    out.add(s);
                }
            }
            for (JobSkillType t : JobSkillType.values()) {
                if (t.jobName().toLowerCase(Locale.ROOT).startsWith(p)) {
                    out.add(t.jobName());
                }
            }
            for (Player pl : Bukkit.getOnlinePlayers()) {
                if (pl.getName().toLowerCase(Locale.ROOT).startsWith(p)) {
                    out.add(pl.getName());
                }
            }
            return out;
        }
        if (args.length == 2
                && ("bind".equalsIgnoreCase(args[0]) || "slot".equalsIgnoreCase(args[0]))) {
            return filter(List.of("1", "2"), args[1]);
        }
        if (args.length == 2 && "use".equalsIgnoreCase(args[0])) {
            String p = args[1].toLowerCase(Locale.ROOT);
            return Arrays.stream(JobSkillType.values())
                    .map(JobSkillType::jobName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(p))
                    .collect(Collectors.toList());
        }
        if (args.length == 3 && "bind".equalsIgnoreCase(args[0])) {
            String p = args[2].toLowerCase(Locale.ROOT);
            return Arrays.stream(JobSkillType.values())
                    .map(JobSkillType::jobName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(p))
                    .collect(Collectors.toList());
        }
        if (args.length == 3
                && ("use".equalsIgnoreCase(args[0]) || "slot".equalsIgnoreCase(args[0]))) {
            String p = args[2].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(p))
                    .toList();
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.startsWith(p)).toList();
    }
}
