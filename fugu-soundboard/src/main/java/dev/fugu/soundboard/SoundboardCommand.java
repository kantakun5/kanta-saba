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
        help(sender);
    }

    @Override
    public java.util.Collection<String> suggest(
            io.papermc.paper.command.brigadier.CommandSourceStack stack, String[] args) {
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0];
            return starting(List.of("help", "volume"), prefix);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("volume")) {
            return starting(List.of("0", "100"), args[1]);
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
        if (horn == null) {
            player.sendMessage(SoundboardMessages.failure(SoundboardTexts.needHorn()));
            return;
        }
        ItemStack stack = horn.hand == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItem(horn.hotbarSlot);
        String current = stack == null ? null : runtime.horns.readSound(stack);
        runtime.gui.open(player, horn, runtime.sounds, current);
    }

    private void volume(CommandSender sender, SoundboardRuntime runtime, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.playersOnly()));
            return;
        }
        if (args.length == 1) {
            player.sendMessage(SoundboardMessages.info(SoundboardTexts.volumeShow(runtime.horns.volume(player))));
            return;
        }
        if (args.length != 2) {
            invalidVolume(player);
            return;
        }
        Integer parsed = HornAssignmentCodec.parseVolume(
                args[1], runtime.settings.minVolume, runtime.settings.maxVolume);
        if (parsed == null) {
            invalidVolume(player);
            return;
        }
        runtime.horns.setVolume(player, parsed);
        if (parsed == 0) {
            player.sendMessage(SoundboardMessages.success(SoundboardTexts.volumeMuted()));
        } else {
            player.sendMessage(SoundboardMessages.success(SoundboardTexts.volumeSet(parsed)));
        }
    }

    private static void invalidVolume(Player player) {
        player.sendMessage(SoundboardMessages.failure(SoundboardTexts.volumeInvalid()));
        player.sendMessage(SoundboardMessages.gray(SoundboardTexts.volumeUsage()));
    }

    private static void help(CommandSender sender) {
        sender.sendMessage(SoundboardMessages.warning(SoundboardTexts.helpTitle()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpAssign()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpVolumeShow()));
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.helpVolumeSet()));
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
