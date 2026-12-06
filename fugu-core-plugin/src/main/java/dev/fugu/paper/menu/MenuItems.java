package dev.fugu.paper.menu;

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

public final class MenuItems {
    private MenuItems() {}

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
        return button(actionKey, material, action, title, color, loreLines, false);
    }

    public static ItemStack button(
            NamespacedKey actionKey,
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines,
            boolean glint) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String line : loreLines) {
            lore.add(
                    line.isBlank()
                            ? Component.empty()
                            : Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        if (glint) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    public static String read(NamespacedKey actionKey, ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    public static void click(Player player) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
    }

    public static void run(JavaPlugin plugin, Player player, String commandLine) {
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

    /** Sub-menu close returns to {@code /menu} instead of leaving the player with no GUI. */
    public static void closeToHub(JavaPlugin plugin, Player player) {
        player.closeInventory();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (plugin.getServer().getPluginManager().isPluginEnabled("FuguCommandHub")) {
                                player.performCommand("menu");
                            }
                        });
    }

    public static void fill(org.bukkit.inventory.Inventory inv) {
        ItemStack filler = filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
    }
}
