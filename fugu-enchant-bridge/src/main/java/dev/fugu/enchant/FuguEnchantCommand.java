package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class FuguEnchantCommand implements CommandExecutor, TabCompleter {
    private final FuguEnchantBridgePlugin plugin;

    public FuguEnchantCommand(FuguEnchantBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (args.length == 0) {
            usage(sender);
            return true;
        }
        if ("give".equalsIgnoreCase(args[0])) {
            return give(sender, args);
        }
        usage(sender);
        return true;
    }

    private void usage(CommandSender sender) {
        sender.sendMessage("/fuguenchant give <material> <enchant> <level> [player]");
    }

    private boolean give(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.enchant.admin")) {
            sender.sendMessage("§c権限がありません (fugu.enchant.admin)");
            return true;
        }
        if (args.length < 4) {
            usage(sender);
            return true;
        }
        Material material = EnchantGiveItems.resolveMaterial(args[1]);
        if (material == null) {
            sender.sendMessage("§c不明または禁止されたアイテム: " + args[1]);
            return true;
        }
        Enchantment enchant = EnchantGiveItems.resolveEnchantment(args[2]);
        if (enchant == null) {
            sender.sendMessage("§c不明なエンチャント: " + args[2]);
            return true;
        }
        int level;
        try {
            level = Integer.parseInt(args[3]);
        } catch (NumberFormatException ex) {
            sender.sendMessage("§cレベルは整数で指定してください");
            return true;
        }
        if (level < 1) {
            sender.sendMessage("§cレベルは 1 以上");
            return true;
        }

        Player target;
        if (args.length >= 5) {
            target = Bukkit.getPlayerExact(args[4]);
            if (target == null) {
                sender.sendMessage("§cオンラインでない: " + args[4]);
                return true;
            }
        } else if (sender instanceof Player self) {
            target = self;
        } else {
            sender.sendMessage("§cコンソールはプレイヤー指定が必要です");
            return true;
        }

        ItemStack stack =
                EnchantGiveItems.build(
                        material,
                        enchant,
                        level,
                        plugin.bridgeConfig(),
                        plugin,
                        plugin.loreService());
        var leftover = target.getInventory().addItem(stack);
        for (ItemStack drop : leftover.values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), drop);
        }

        String enchantLabel = enchant.getKey().getKey();
        sender.sendMessage(
                "§a"
                        + material.name().toLowerCase(Locale.ROOT)
                        + " + "
                        + enchantLabel
                        + " Lv"
                        + level
                        + " → "
                        + target.getName());
        if (!sender.equals(target)) {
            target.sendMessage(
                    "§a運営付与: "
                            + material.name().toLowerCase(Locale.ROOT)
                            + " "
                            + enchantLabel
                            + " Lv"
                            + level);
        }
        return true;
    }

    @Override
    public @Nullable List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (!sender.hasPermission("fugu.enchant.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return filter(List.of("give"), args[0]);
        }
        if (args.length == 2 && "give".equalsIgnoreCase(args[0])) {
            return filterMaterials(args[1]);
        }
        if (args.length == 3 && "give".equalsIgnoreCase(args[0])) {
            return filterEnchants(args[2]);
        }
        if (args.length == 4 && "give".equalsIgnoreCase(args[0])) {
            return filter(List.of("1", "10", "255", "2048"), args[3]);
        }
        if (args.length == 5 && "give".equalsIgnoreCase(args[0])) {
            return filterOnlinePlayers(args[4]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }

    private static List<String> filterMaterials(String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (Material material : Material.values()) {
            if (!EnchantGiveItems.allowedMaterial(material)) {
                continue;
            }
            String name = material.name().toLowerCase(Locale.ROOT);
            if (name.startsWith(p)) {
                out.add(name);
                if (out.size() >= 40) {
                    break;
                }
            }
        }
        return out;
    }

    private static List<String> filterEnchants(String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (Enchantment enchantment : org.bukkit.Registry.ENCHANTMENT) {
            String key = enchantment.getKey().getKey();
            if (key.startsWith(p)) {
                out.add(key);
                if (out.size() >= 40) {
                    break;
                }
            }
        }
        return out;
    }

    private static List<String> filterOnlinePlayers(String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return Bukkit.getOnlinePlayers().stream()
                .map(Player::getName)
                .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(p))
                .toList();
    }
}
