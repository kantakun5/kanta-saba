package dev.fugu.soundboard;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MusicInstrumentMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

final class SoundboardGui {
    private final NamespacedKey menuKey;
    private final NamespacedKey volumeTargetKey;
    private final org.bukkit.MusicInstrument silent;
    private final int guiSize;

    SoundboardGui(JavaPlugin plugin, org.bukkit.MusicInstrument silent, int guiSize) {
        this.menuKey = new NamespacedKey(plugin, "menu_sound");
        this.volumeTargetKey = new NamespacedKey(plugin, "volume_target");
        this.silent = silent;
        this.guiSize = guiSize;
    }

    void open(
            Player player,
            HeldHorn horn,
            List<String> sounds,
            String currentKey,
            int selfVolume,
            int othersVolume) {
        Holder holder = new Holder(horn);
        Inventory inventory = Bukkit.createInventory(holder, guiSize, SoundboardMessages.guiTitle());
        holder.inventory = inventory;
        fill(inventory, sounds, currentKey, selfVolume, othersVolume);
        player.openInventory(inventory);
    }

    void refresh(Player player, List<String> sounds, String currentKey, int selfVolume, int othersVolume) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder)) {
            return;
        }
        fill(player.getOpenInventory().getTopInventory(), sounds, currentKey, selfVolume, othersVolume);
    }

    String soundKey(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        String raw = stack.getItemMeta().getPersistentDataContainer().get(menuKey, PersistentDataType.STRING);
        return HornAssignmentCodec.decodeSoundKey(raw);
    }

    String volumeTarget(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        String raw = stack.getItemMeta().getPersistentDataContainer().get(volumeTargetKey, PersistentDataType.STRING);
        if ("self".equals(raw) || "others".equals(raw)) {
            return raw;
        }
        return null;
    }

    private void fill(Inventory inventory, List<String> sounds, String currentKey, int selfVolume, int othersVolume) {
        ItemStack filler = filler();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
        int limit = Math.min(sounds.size(), PlayerVolumes.soundSlots(inventory.getSize()));
        for (int slot = 0; slot < limit; slot++) {
            inventory.setItem(slot, icon(sounds.get(slot), sounds.get(slot).equals(currentKey)));
        }
        int selfSlot = inventory.getSize() - 3;
        int othersSlot = inventory.getSize() - 2;
        if (selfSlot >= 0) {
            inventory.setItem(selfSlot, volumeControl("self", selfVolume));
        }
        if (othersSlot >= 0) {
            inventory.setItem(othersSlot, volumeControl("others", othersVolume));
        }
    }

    private ItemStack volumeControl(String target, int volume) {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        String name = "self".equals(target) ? SoundboardTexts.ownVolumeName() : SoundboardTexts.othersVolumeName();
        List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
        lore.add(SoundboardMessages.gray(SoundboardTexts.volumeNow(volume)));
        lore.add(SoundboardMessages.aqua(SoundboardTexts.volumeUp()));
        lore.add(SoundboardMessages.darkAqua(SoundboardTexts.volumeDown()));
        stack.editMeta(meta -> {
            meta.displayName(SoundboardMessages.itemName(name));
            meta.lore(lore);
            meta.getPersistentDataContainer().set(volumeTargetKey, PersistentDataType.STRING, target);
        });
        return stack;
    }

    private ItemStack icon(String soundKey, boolean current) {
        ItemStack stack = new ItemStack(Material.GOAT_HORN);
        List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
        String description = SoundboardTexts.description(soundKey);
        if (!description.isEmpty()) {
            lore.add(SoundboardMessages.gray(description));
        }
        lore.add(SoundboardMessages.blankLine());
        lore.add(SoundboardMessages.aqua(SoundboardTexts.clickAssign()));
        lore.add(SoundboardMessages.darkAqua(SoundboardTexts.clickPreview()));
        lore.add(SoundboardMessages.gray(SoundboardTexts.previewAlways()));
        if (current) {
            lore.add(SoundboardMessages.marker());
        }
        stack.editMeta(meta -> {
            meta.displayName(SoundboardMessages.itemName(SoundboardTexts.displayName(soundKey)));
            meta.lore(lore);
            meta.setEnchantmentGlintOverride(current);
            meta.getPersistentDataContainer().set(menuKey, PersistentDataType.STRING, soundKey);
        });
        if (silent != null) {
            stack.editMeta(MusicInstrumentMeta.class, meta -> meta.setInstrument(silent));
        }
        stack.setData(
                DataComponentTypes.TOOLTIP_DISPLAY,
                TooltipDisplay.tooltipDisplay().addHiddenComponents(DataComponentTypes.INSTRUMENT));
        return stack;
    }

    private static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        stack.editMeta(meta -> {
            meta.displayName(net.kyori.adventure.text.Component.empty());
            meta.setHideTooltip(true);
        });
        return stack;
    }

    static final class Holder implements InventoryHolder {
        private final HeldHorn horn;
        private Inventory inventory;

        Holder(HeldHorn horn) {
            this.horn = horn;
        }

        HeldHorn horn() {
            return horn;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

}
