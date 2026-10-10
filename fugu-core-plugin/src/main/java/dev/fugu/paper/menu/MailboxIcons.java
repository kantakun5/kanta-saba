package dev.fugu.paper.menu;

import java.util.List;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Same envelope models as {@code /menu} (resource pack {@code fugu:mailbox*}). */
public final class MailboxIcons {
    public static final int CMD_EMPTY = 11001;
    public static final int CMD_PENDING = 11002;
    public static final NamespacedKey MODEL_EMPTY = new NamespacedKey("fugu", "mailbox");
    public static final NamespacedKey MODEL_PENDING = new NamespacedKey("fugu", "mailbox_pending");

    private MailboxIcons() {}

    public static ItemStack button(
            NamespacedKey actionKey,
            String action,
            String title,
            boolean pending,
            List<String> lore) {
        ItemStack stack =
                MenuItems.button(
                        actionKey,
                        Material.PAPER,
                        action,
                        title,
                        pending ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                        lore);
        ItemMeta meta = stack.getItemMeta();
        meta.setItemModel(pending ? MODEL_PENDING : MODEL_EMPTY);
        meta.setCustomModelData(pending ? CMD_PENDING : CMD_EMPTY);
        stack.setItemMeta(meta);
        return stack;
    }
}
