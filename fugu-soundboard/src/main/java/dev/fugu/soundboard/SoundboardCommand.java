package dev.fugu.soundboard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

final class SoundboardCommand implements io.papermc.paper.command.brigadier.BasicCommand {
    private static final String ADMIN_PERMISSION = "fugu.soundboard.admin";
    private static final List<String> PLAYER_SUBS = List.of("help", "volume");
    private static final List<String> ADMIN_SUBS = List.of("reload", "importdiscord");
    private final FuguSoundboardPlugin plugin;

    SoundboardCommand(FuguSoundboardPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(io.papermc.paper.command.brigadier.CommandSourceStack stack, String[] args) {
        CommandSender sender = stack.getSender();
        SoundboardRuntime runtime = plugin.runtime();
        if (runtime == null) {
            plugin.getLogger().warning("soundboard was used before the plugin finished enabling");
            return;
        }
        if (args.length == 0) {
            open(sender, runtime);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("help")) {
            help(sender);
            return;
        }
        if (sub.equals("volume")) {
            volume(sender, runtime, args);
            return;
        }
        if (sub.equals("reload")) {
            if (!requireAdmin(sender)) {
                return;
            }
            if (plugin.reloadAll()) {
                sender.sendMessage(SoundboardMessages.success(SoundboardTexts.reloadDone()));
            }
            return;
        }
        if (sub.equals("importdiscord")) {
            if (!requireAdmin(sender)) {
                return;
            }
            plugin.discordImporter().importAsync(sender);
            return;
        }
        help(sender);
    }

    static boolean isAdmin(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN_PERMISSION) || sender.isOp());
    }

    @Override
    public java.util.Collection<String> suggest(
            io.papermc.paper.command.brigadier.CommandSourceStack stack, String[] args) {
        CommandSender sender = stack == null ? null : stack.getSender();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0];
            List<String> options = new ArrayList<>(PLAYER_SUBS);
            if (isAdmin(sender)) {
                options.addAll(ADMIN_SUBS);
            }
            return starting(options, prefix);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("volume")) {
            return starting(List.of("self", "others", "0", "100"), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("volume") && isCategory(args[1])) {
            return starting(List.of("0", "100"), args[2]);
        }
        return List.of();
    }

    @Override
    public boolean canUse(CommandSender sender) {
        return true;
    }

    private void open(CommandSender sender, SoundboardRuntime runtime) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.playersOnly()));
            return;
        }
        HeldHorn horn = findHorn(player);
        ItemStack stack = handStack(player, horn);
        String current = stack.getType() == Material.GOAT_HORN ? runtime.horns.readSound(stack) : null;
        runtime.gui.open(
                player,
                horn,
                runtime.sounds,
                current,
                runtime.horns.volumeSelf(player),
                runtime.horns.volumeOthers(player));
    }

    private void volume(CommandSender sender, SoundboardRuntime runtime, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.playersOnly()));
            return;
        }
        if (args.length == 1) {
            player.sendMessage(SoundboardMessages.info(
                    SoundboardTexts.volumeShow(runtime.horns.volumeSelf(player), runtime.horns.volumeOthers(player))));
            return;
        }
        if (args.length == 2) {
            Integer parsed = HornAssignmentCodec.parseVolume(
                    args[1], runtime.settings.minVolume, runtime.settings.maxVolume);
            if (parsed == null) {
                invalidVolume(player);
                return;
            }
            applyOthers(player, runtime, parsed);
            return;
        }
        if (args.length == 3 && isCategory(args[1])) {
            Integer parsed = HornAssignmentCodec.parseVolume(
                    args[2], runtime.settings.minVolume, runtime.settings.maxVolume);
            if (parsed == null) {
                invalidVolume(player);
                return;
            }
            if (args[1].equalsIgnoreCase("self")) {
                applySelf(player, runtime, parsed);
            } else {
                applyOthers(player, runtime, parsed);
            }
            return;
        }
        invalidVolume(player);
    }

    private static void applySelf(Player player, SoundboardRuntime runtime, int volume) {
        runtime.horns.setSelf(player, volume);
        if (volume == 0) {
            player.sendMessage(SoundboardMessages.success(SoundboardTexts.volumeMutedSelf()));
        } else {
            player.sendMessage(SoundboardMessages.success(SoundboardTexts.volumeSetSelf(volume)));
        }
        refreshIfOpen(player, runtime);
    }

    private static void applyOthers(Player player, SoundboardRuntime runtime, int volume) {
        runtime.horns.setOthers(player, volume);
        if (volume == 0) {
            player.sendMessage(SoundboardMessages.success(SoundboardTexts.volumeMutedOthers()));
        } else {
            player.sendMessage(SoundboardMessages.success(SoundboardTexts.volumeSetOthers(volume)));
        }
        refreshIfOpen(player, runtime);
    }

    private static void refreshIfOpen(Player player, SoundboardRuntime runtime) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof SoundboardGui.Holder holder)) {
            return;
        }
        ItemStack stack = handStack(player, holder.horn());
        String current = stack.getType() == Material.GOAT_HORN ? runtime.horns.readSound(stack) : null;
        runtime.gui.refresh(
                player,
                runtime.sounds,
                current,
                runtime.horns.volumeSelf(player),
                runtime.horns.volumeOthers(player));
    }

    private static void invalidVolume(Player player) {
        player.sendMessage(SoundboardMessages.failure(SoundboardTexts.volumeInvalid()));
        player.sendMessage(SoundboardMessages.gray(SoundboardTexts.volumeUsageSelf()));
        player.sendMessage(SoundboardMessages.gray(SoundboardTexts.volumeUsageOthers()));
    }

    private static void help(CommandSender sender) {
        sender.sendMessage(SoundboardMessages.warning(SoundboardTexts.helpTitle()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpAssign()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpVolumeShow()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpVolumeSelf()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpVolumeOthers()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpVolumeSet()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpReload()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpImportDiscord()));
    }

    private static boolean requireAdmin(CommandSender sender) {
        if (sender.hasPermission(ADMIN_PERMISSION)) {
            return true;
        }
        sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.adminOnly()));
        return false;
    }

    private static boolean isCategory(String token) {
        return token != null && (token.equalsIgnoreCase("self") || token.equalsIgnoreCase("others"));
    }

    private static ItemStack handStack(Player player, HeldHorn horn) {
        if (horn == null) {
            return ItemStack.empty();
        }
        if (horn.hand == EquipmentSlot.OFF_HAND) {
            return player.getInventory().getItemInOffHand();
        }
        ItemStack stack = player.getInventory().getItem(horn.hotbarSlot);
        return stack == null ? ItemStack.empty() : stack;
    }

    private static HeldHorn findHorn(Player player) {
        if (player.getInventory().getItemInMainHand().getType() == Material.GOAT_HORN) {
            return new HeldHorn(EquipmentSlot.HAND, player.getInventory().getHeldItemSlot());
        }
        if (player.getInventory().getItemInOffHand().getType() == Material.GOAT_HORN) {
            return new HeldHorn(EquipmentSlot.OFF_HAND, -1);
        }
        return null;
    }

    private static List<String> starting(List<String> options, String prefix) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> matched = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(needle)) {
                matched.add(option);
            }
        }
        return matched;
    }
}
