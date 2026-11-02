package dev.fugu.combat;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Small chest-GUI helpers. */
public final class GuiUtil {
    private static final NamespacedKey ACTION = NamespacedKey.fromString("fugucombat:gui_action");

    private GuiUtil() {}

    public static void filler(Inventory inventory, Material material) {
        ItemStack filler = item(material, " ", List.of(), "");
        for (int i = 0; i < inventory.getSize(); i++) {
            if (inventory.getItem(i) == null) {
                inventory.setItem(i, filler);
            }
        }
    }

    public static ItemStack item(Material material, String name, List<String> lore, String action) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        meta.displayName(
                Component.text(name, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
        if (!lore.isEmpty()) {
            meta.lore(
                    lore.stream()
                            .map(line -> Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                            .toList());
        }
        if (action != null && !action.isBlank() && ACTION != null) {
            meta.getPersistentDataContainer().set(ACTION, PersistentDataType.STRING, action);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    public static String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta() || ACTION == null) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return "";
        }
        return meta.getPersistentDataContainer().getOrDefault(ACTION, PersistentDataType.STRING, "");
    }
}
