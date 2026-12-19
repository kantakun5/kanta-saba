package dev.fugu.hub;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class GuiUtil {
    private GuiUtil() {}

    public static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    public static ItemStack button(
            NamespacedKey actionKey,
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String line : loreLines) {
            if (line == null || line.isBlank()) {
                lore.add(Component.empty());
            } else {
                lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            }
        }
        meta.lore(lore);
        if (action != null && !action.isBlank()) {
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    public static String readAction(NamespacedKey actionKey, ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    public static void clickSound(Player player) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
    }

    /** Close the chest first, then run the command on the next tick so nested GUIs can open. */
    public static void runCommand(JavaPlugin plugin, Player player, String commandLine) {
        String expectedWorld = HubSecurity.worldNameOf(player);
        player.closeInventory();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            String currentWorld = HubSecurity.worldNameOf(player);
                            if (HubSecurity.decideBoundary(currentWorld)
                                    != HubSecurity.BoundaryDecision.ALLOW) {
                                player.sendMessage(
                                        Component.text(
                                                HubSecurity.RAID_OPERATION_DENIED,
                                                NamedTextColor.RED));
                                return;
                            }
                            if (expectedWorld == null || !expectedWorld.equals(currentWorld)) {
                                return;
                            }
                            player.performCommand(commandLine);
                        });
    }
}
