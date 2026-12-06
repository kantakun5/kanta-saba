package dev.fugu.gacha;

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

final class GachaGuiItems {
    private GachaGuiItems() {}

    static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    static ItemStack button(
            NamespacedKey actionKey,
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines) {
        return button(actionKey, material, action, title, color, false, loreLines);
    }

    static ItemStack boldButton(
            NamespacedKey actionKey,
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines) {
        return button(actionKey, material, action, title, color, true, loreLines);
    }

    private static ItemStack button(
            NamespacedKey actionKey,
            Material material,
            String action,
            String title,
            NamedTextColor color,
            boolean bold,
            List<String> loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        Component name = Component.text(title, color).decoration(TextDecoration.ITALIC, false);
        if (bold) {
            name = name.decoration(TextDecoration.BOLD, true);
        }
        meta.displayName(name);
        List<Component> lore = new ArrayList<>();
        for (String line : loreLines) {
            lore.add(
                    line.isBlank()
                            ? Component.empty()
                            : Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    static String read(NamespacedKey actionKey, ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    static void click(Player player) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
    }

    static void run(JavaPlugin plugin, Player player, String commandLine) {
        player.closeInventory();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                player.performCommand(commandLine);
                            }
                        });
    }

    static void closeToHub(JavaPlugin plugin, Player player) {
        player.closeInventory();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()
                                    && plugin.getServer().getPluginManager().isPluginEnabled("FuguCommandHub")) {
                                player.performCommand("menu");
                            }
                        });
    }
}
