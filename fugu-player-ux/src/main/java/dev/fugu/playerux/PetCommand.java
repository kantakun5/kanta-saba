package dev.fugu.playerux;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Explains how to open pet gear. The screen itself is sneak + empty-hand right-click. */
public final class PetCommand implements CommandExecutor {
    private final PetGearTexts texts;

    public PetCommand(PetGearTexts texts) {
        this.texts = texts;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(texts.playersOnly());
            return true;
        }
        player.sendMessage(texts.helpLine1());
        player.sendMessage(texts.helpLine2());
        return true;
    }
}
