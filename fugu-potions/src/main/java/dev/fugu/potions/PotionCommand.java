package dev.fugu.potions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

final class PotionCommand implements CommandExecutor, TabCompleter {
    private static final String PERMISSION = "fugu.potions.admin";
    private static final List<String> SUBS = List.of("give", "clear", "givecauldron");

    private final PotionService service;

    PotionCommand(PotionService service) {
        this.service = service;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.noPermission()));
            return true;
        }
        if (args.length < 1) {
            usage(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("give")) {
            give(sender, args);
            return true;
        }
        if (sub.equals("clear")) {
            clear(sender, args);
            return true;
        }
        if (sub.equals("givecauldron")) {
            giveCauldron(sender, args);
            return true;
        }
        usage(sender);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }
        if (args.length == 1) {
            return starting(SUBS, args[0]);
        }
        if (args.length == 2) {
            return starting(onlineNames(), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            return starting(kindIds(), args[2]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("givecauldron")) {
            return starting(List.of("1", "4", "16"), args[2]);
        }
        return List.of();
    }

    private void give(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.giveUsage()));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.playerMissing()));
            return;
        }
        PotionKind kind = PotionKind.byId(args[2]);
        if (kind == null || (kind.isBossPrep() && !service.isBossPotionsEnabled())) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.unknownKind()));
            return;
        }
        int count = 1;
        if (args.length == 4) {
            Integer parsed = countOf(args[3]);
            if (parsed == null) {
                sender.sendMessage(PotionFeedback.chat(PotionTexts.badCount()));
                return;
            }
            count = parsed;
        }
        int placed = 0;
        int remaining = count;
        while (remaining > 0) {
            int size = Math.min(64, remaining);
            ItemStack stack = service.createItem(kind, size);
            HashMap<Integer, ItemStack> leftover = target.getInventory().addItem(stack);
            int left = 0;
            for (ItemStack item : leftover.values()) {
                left += item.getAmount();
                target.getWorld().dropItemNaturally(target.getLocation(), item);
            }
            placed += size - left;
            remaining -= size;
        }
        if (placed == count) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.gave(target.getName(), kind, count)));
        } else {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.inventoryFull(target.getName())));
        }
        if (placed > 0) {
            target.sendMessage(PotionFeedback.chat(PotionTexts.received(kind, placed)));
        }
    }

    private void clear(CommandSender sender, String[] args) {
        if (args.length != 2) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.clearUsage()));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.playerMissing()));
            return;
        }
        List<PotionKind> kinds = service.discard(target);
        if (kinds.isEmpty()) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.clearedNone(target.getName())));
            return;
        }
        sender.sendMessage(PotionFeedback.chat(PotionTexts.clearedSender(target.getName(), kinds)));
        if (target != sender) {
            target.sendMessage(PotionFeedback.chat(PotionTexts.clearedTarget(kinds)));
        }
    }

    private void giveCauldron(CommandSender sender, String[] args) {
        if (args.length < 2 || args.length > 3) {
            sender.sendMessage(PotionFeedback.chat("使い方: /fugupotion givecauldron <player> [個数]"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(PotionFeedback.chat(PotionTexts.playerMissing()));
            return;
        }
        int count = 1;
        if (args.length == 3) {
            Integer parsed = countOf(args[2]);
            if (parsed == null) {
                sender.sendMessage(PotionFeedback.chat(PotionTexts.badCount()));
                return;
            }
            count = parsed;
        }
        int remaining = count;
        while (remaining > 0) {
            int size = Math.min(64, remaining);
            ItemStack stack = service.items().createCauldronItem(size);
            HashMap<Integer, ItemStack> leftover = target.getInventory().addItem(stack);
            for (ItemStack item : leftover.values()) {
                target.getWorld().dropItemNaturally(target.getLocation(), item);
            }
            remaining -= size;
        }
        sender.sendMessage(PotionFeedback.chat(target.getName() + " に禁断の錬金炉 ×" + count + " を渡しました"));
        if (target != sender) {
            target.sendMessage(PotionFeedback.chat("禁断の錬金炉 ×" + count + " をインベントリに入れました"));
        }
    }

    private static void usage(CommandSender sender) {
        sender.sendMessage(PotionFeedback.chat(PotionTexts.giveUsage()));
        sender.sendMessage(PotionFeedback.chat(PotionTexts.clearUsage()));
        sender.sendMessage(PotionFeedback.chat("使い方: /fugupotion givecauldron <player> [個数]"));
    }

    private static Integer countOf(String raw) {
        if (raw == null || raw.length() > 9 || !raw.matches("[0-9]+")) {
            return null;
        }
        int count;
        try {
            count = Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (count < 1 || count > 2304) {
            return null;
        }
        return count;
    }

    private static List<String> onlineNames() {
        ArrayList<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            names.add(player.getName());
        }
        return names;
    }

    private List<String> kindIds() {
        ArrayList<String> ids = new ArrayList<>();
        for (PotionKind kind : PotionKind.values()) {
            if (kind.isBossPrep() && !service.isBossPotionsEnabled()) {
                continue;
            }
            ids.add(kind.id());
        }
        return ids;
    }

    private static List<String> starting(List<String> options, String prefix) {
        String needle = prefix.toLowerCase(Locale.ROOT);
        ArrayList<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(needle)) {
                out.add(option);
            }
        }
        return out;
    }
}
