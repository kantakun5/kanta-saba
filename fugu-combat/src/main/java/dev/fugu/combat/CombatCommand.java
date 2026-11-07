package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatRoll;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** GUI-centric commands. Admin/test subcommands stay behind /elite. */
public final class CombatCommand implements CommandExecutor, TabCompleter {
    private final CombatGui gui;
    private final SkillService skills;
    private final CrazyEliteService crazy;
    private final ClassService classes;
    private final SkillItemFactory items;
    private final CooldownService cooldowns;
    private final SoulService souls;
    private final SkillForgeGui forge;
    private final SkillForgeService forgeService;

    public CombatCommand(
            CombatGui gui,
            SkillService skills,
            CrazyEliteService crazy,
            ClassService classes,
            SkillItemFactory items,
            CooldownService cooldowns,
            SoulService souls,
            SkillForgeGui forge,
            SkillForgeService forgeService) {
        this.gui = gui;
        this.skills = skills;
        this.crazy = crazy;
        this.classes = classes;
        this.items = items;
        this.cooldowns = cooldowns;
        this.souls = souls;
        this.forge = forge;
        this.forgeService = forgeService;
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
            case "class" -> {
                if (args.length >= 1) {
                    CombatJob.fromId(args[0])
                            .ifPresentOrElse(
                                    job -> classes.select(player, job),
                                    () -> player.sendMessage("§e/class hunter"));
                } else {
                    gui.openClass(player);
                }
            }
            case "loadout" -> {
                if (args.length >= 3 && "set".equalsIgnoreCase(args[0])) {
                    try {
                        int slot = Integer.parseInt(args[1]);
                        if (slot < 1 || slot > 6) {
                            player.sendMessage("§eスロットは 1〜6");
                        } else {
                            gui.setLoadoutSlot(player, slot - 1, args[2]);
                        }
                    } catch (NumberFormatException ex) {
                        player.sendMessage("§eスロットは 1〜6");
                    }
                } else {
                    gui.openLoadout(player);
                }
            }
            case "passives" -> gui.openPassives(player);
            case "fuguskill" -> cast(player, args);
            case "skillforge" -> skillforge(player, args);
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

    private void skillforge(Player player, String[] args) {
        if (args.length == 0) {
            forge.openList(player);
            return;
        }
        int slot = player.getInventory().getHeldItemSlot();
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "upgrade" -> report(player, forgeService.upgrade(player, slot));
            case "evolve" -> report(player, forgeService.evolve(player, slot));
            case "dismantle" -> report(player, forgeService.dismantle(player, slot));
            case "status" -> player.sendMessage("§e" + forgeService.status(player, slot));
            default -> player.sendMessage("§e/skillforge [upgrade|evolve|dismantle|status]");
        }
    }

    private static void report(Player player, SkillForgeService.Result result) {
        player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
    }

    private void elite(Player player, String[] args) {        if (args.length == 0) {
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
        if ("give".equals(sub)) {
            giveSkill(player, args);
            return;
        }
        if ("cd".equals(sub)) {
            cooldown(player, args);
            return;
        }
        if ("souls".equals(sub)) {
            setSouls(player, args);
            return;
        }
        if ("proofs".equals(sub)) {
            setProofs(player, args);
            return;
        }
        player.sendMessage("§e/elite [spawn|give|cd|souls|proofs|status]");
    }

    private void setProofs(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("§e/elite proofs <0-999>");
            return;
        }
        try {
            int amount = Integer.parseInt(args[1]);
            forgeService.setProofs(player, amount);
            player.sendMessage("§a狩人の証 = " + forgeService.proofs(player));
        } catch (NumberFormatException ex) {
            player.sendMessage("§e数字で指定");
        }
    }

    private void setSouls(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("§e/elite souls <0-100>");
            return;
        }
        try {
            int amount = Integer.parseInt(args[1]);
            souls.set(player, amount);
            player.sendMessage("§aソウル = " + souls.souls(player) + "/" + souls.cap(player));
        } catch (NumberFormatException ex) {
            player.sendMessage("§e数字で指定");
        }
    }

    private void cooldown(Player player, String[] args) {
        if (args.length < 2) {
            for (SkillDefinition definition : HunterSkills.all()) {
                long remaining =
                        cooldowns.remainingMillis(player.getUniqueId(), definition.id());
                player.sendMessage(
                        "§e"
                                + definition.name()
                                + " CD "
                                + String.format(Locale.ROOT, "%.1fs", remaining / 1000.0));
            }
            return;
        }
        SkillDefinition definition =
                HunterSkills.all().stream()
                        .filter(d -> d.id().equalsIgnoreCase(args[1]) || d.name().equalsIgnoreCase(args[1]))
                        .findFirst()
                        .orElse(null);
        if (definition == null) {
            player.sendMessage("§c未知のスキル: " + args[1]);
            return;
        }
        long remaining = cooldowns.remainingMillis(player.getUniqueId(), definition.id());
        player.sendMessage(
                "§e"
                        + definition.name()
                        + " CD "
                        + String.format(Locale.ROOT, "%.1fs", remaining / 1000.0));
    }

    private void giveSkill(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("§e/elite give <skill> [level] [rarity]");
            return;
        }
        String skillId = args[1];
        SkillDefinition definition =
                HunterSkills.byId(skillId)
                        .orElseGet(
                                () ->
                                        HunterSkills.all().stream()
                                                .filter(d -> d.name().equalsIgnoreCase(skillId))
                                                .findFirst()
                                                .orElse(null));
        if (definition == null) {
            player.sendMessage("§c未知のスキル: " + skillId);
            return;
        }
        int level = 1;
        if (args.length >= 3) {
            try {
                level = Math.max(1, Math.min(5, Integer.parseInt(args[2])));
            } catch (NumberFormatException ex) {
                player.sendMessage("§eレベルは1〜5");
                return;
            }
        }
        Rarity rarity = args.length >= 4 ? Rarity.fromId(args[3]) : Rarity.COMMON;
        boolean noStats = args.length >= 5 && "nostats".equalsIgnoreCase(args[4]);
        SkillItem item =
                new SkillItem(
                        definition.id(),
                        level,
                        rarity,
                        rarity.uniqueTier(),
                        noStats
                                ? Map.of()
                                : StatRoll.roll(rarity, ThreadLocalRandom.current()));
        ItemStack stack = items.create(item);
        if (stack == null) {
            player.sendMessage("§cスキルアイテムの生成に失敗しました");
            return;
        }
        if (!player.getInventory().addItem(stack).isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack);
        }
        player.sendMessage(
                "§aスキルを付与: "
                        + rarity.display()
                        + " "
                        + definition.name()
                        + " Lv."
                        + level);
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ("class".equals(name) && args.length == 1) {
            return filter(List.of("hunter", "farmer", "miner"), args[0]);
        }
        if ("loadout".equals(name) && args.length == 1) {
            return filter(List.of("set"), args[0]);
        }
        if ("loadout".equals(name) && args.length == 2 && "set".equalsIgnoreCase(args[0])) {
            return filter(List.of("1", "2", "3", "4", "5", "6"), args[1]);
        }
        if ("loadout".equals(name) && args.length == 3 && "set".equalsIgnoreCase(args[0])) {
            return filter(HunterSkills.all().stream().map(SkillDefinition::id).toList(), args[2]);
        }
        if ("fuguskill".equals(name) && args.length == 1) {
            return filter(List.of("1", "2", "3", "4", "5", "6"), args[0]);
        }
        if ("skillforge".equals(name) && args.length == 1) {
            return filter(List.of("upgrade", "evolve", "dismantle", "status"), args[0]);
        }
        if ("elite".equals(name)) {
            if (args.length == 1) {
                return filter(List.of("spawn", "give", "cd", "souls", "proofs", "status"), args[0]);
            }
            if (args.length == 2 && "give".equalsIgnoreCase(args[0])) {
                return filter(HunterSkills.all().stream().map(SkillDefinition::id).toList(), args[1]);
            }
            if (args.length == 2 && "cd".equalsIgnoreCase(args[0])) {
                return filter(HunterSkills.all().stream().map(SkillDefinition::id).toList(), args[1]);
            }
            if (args.length == 2 && "souls".equalsIgnoreCase(args[0])) {
                return filter(List.of("100"), args[1]);
            }
            if (args.length == 2 && "proofs".equalsIgnoreCase(args[0])) {
                return filter(List.of("0", "12", "100"), args[1]);
            }
            if (args.length == 3 && "give".equalsIgnoreCase(args[0])) {
                return filter(List.of("1", "2", "3", "4", "5"), args[2]);
            }
            if (args.length == 4 && "give".equalsIgnoreCase(args[0])) {
                return filter(List.of("common", "rare", "epic", "legendary"), args[3]);
            }
            if (args.length == 5 && "give".equalsIgnoreCase(args[0])) {
                return filter(List.of("nostats", "stats"), args[4]);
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
