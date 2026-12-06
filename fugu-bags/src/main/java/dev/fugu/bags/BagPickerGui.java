package dev.fugu.bags;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Picker GUI shown when a player runs {@code /bag} with 2 or more carried backpacks. */
public final class BagPickerGui {
    static final String ACT_OPEN = "open_bag";
    static final String ACT_CLOSE = "close";
    static final NamespacedKey ACTION_KEY = NamespacedKey.fromString("fugu:bag_pick_act");
    static final NamespacedKey SLOT_KEY = NamespacedKey.fromString("fugu:bag_pick_slot");
    static final NamespacedKey INSTANCE_KEY = NamespacedKey.fromString("fugu:bag_pick_id");

    public record CarriedBag(int inventorySlot, ItemStack stack) {}

    static int inventorySizeFor(int bagCount) {
        return bagCount > 18 ? 54 : 27;
    }

    static List<Integer> findBagSlots(ItemStack[] contents) {
        if (contents == null) {
            return List.of();
        }
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < contents.length; i++) {
            if (BagItems.isBag(contents[i])) {
                slots.add(i);
            }
        }
        return slots;
    }

    public void open(Player player, BagService bags, List<CarriedBag> carried) {
        if (player == null || carried == null || carried.isEmpty()) {
            return;
        }
        int size = inventorySizeFor(carried.size());
        int maxEntries = size - 9;
        Holder holder = new Holder(player.getUniqueId());
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        size,
                        Component.text("バッグを選択 (" + carried.size() + "個)", NamedTextColor.GOLD)
                                .decoration(TextDecoration.BOLD, true));
        holder.inventory = inv;

        ItemStack filler = filler();
        for (int i = 0; i < size; i++) {
            inv.setItem(i, filler);
        }

        int limit = Math.min(carried.size(), maxEntries);
        for (int i = 0; i < limit; i++) {
            CarriedBag entry = carried.get(i);
            ItemStack icon = entry.stack().clone();
            BagInstance instance = bags.resolve(entry.stack());
            UUID instanceId = BagItems.instanceId(entry.stack()).orElse(null);
            ItemMeta meta = icon.getItemMeta();
            if (meta != null && instanceId != null) {
                List<Component> lore =
                        meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
                lore.add(Component.empty());
                if (instance != null) {
                    lore.add(
                            Component.text(
                                            "使用枠: " + instance.usedSlots() + "/" + instance.slotCount(),
                                            NamedTextColor.AQUA)
                                    .decoration(TextDecoration.ITALIC, false));
                    List<BagInstance.PreviewLine> preview = instance.previewLines(3);
                    for (BagInstance.PreviewLine line : preview) {
                        if (line.translationKey() == null || line.translationKey().isEmpty()) {
                            lore.add(
                                    Component.text(" …ほか " + line.count() + " 枠", NamedTextColor.DARK_GRAY)
                                            .decoration(TextDecoration.ITALIC, false));
                        } else {
                            lore.add(
                                    Component.text(" - ", NamedTextColor.GRAY)
                                            .append(Component.translatable(line.translationKey()).color(NamedTextColor.GRAY))
                                            .append(Component.text(" ×" + line.count(), NamedTextColor.GRAY))
                                            .decoration(TextDecoration.ITALIC, false));
                        }
                    }
                }
                lore.add(
                        Component.text("クリックで開く（枠 #" + (entry.inventorySlot() + 1) + "）", NamedTextColor.GREEN)
                                .decoration(TextDecoration.ITALIC, false));
                meta.lore(lore);
                var pdc = meta.getPersistentDataContainer();
                pdc.set(ACTION_KEY, PersistentDataType.STRING, ACT_OPEN);
                pdc.set(SLOT_KEY, PersistentDataType.INTEGER, entry.inventorySlot());
                pdc.set(INSTANCE_KEY, PersistentDataType.STRING, instanceId.toString());
                icon.setItemMeta(meta);
            }
            inv.setItem(i, icon);
        }

        ItemStack close = new ItemStack(Material.BARRIER);
        ItemMeta closeMeta = close.getItemMeta();
        if (closeMeta != null) {
            closeMeta.displayName(
                    Component.text("閉じる", NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
            closeMeta.getPersistentDataContainer().set(ACTION_KEY, PersistentDataType.STRING, ACT_CLOSE);
            close.setItemMeta(closeMeta);
        }
        inv.setItem(size - 1, close);
        player.openInventory(inv);
    }

    private static ItemStack filler() {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = pane.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            pane.setItemMeta(meta);
        }
        return pane;
    }

    public static final class Holder implements InventoryHolder {
        private final UUID playerId;
        private Inventory inventory;

        Holder(UUID playerId) {
            this.playerId = playerId;
        }

        public UUID playerId() {
            return playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
