package dev.fugu.soundboard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
    private final NamespacedKey pageKey;
    private final org.bukkit.MusicInstrument silent;
    private final int guiSize;
    private final CustomSoundCatalog custom;
    private final Map<UUID, Integer> lastPage = new ConcurrentHashMap<>();

    SoundboardGui(
            JavaPlugin plugin,
            org.bukkit.MusicInstrument silent,
            int guiSize,
            CustomSoundCatalog custom) {
        this.menuKey = new NamespacedKey(plugin, "menu_sound");
        this.volumeTargetKey = new NamespacedKey(plugin, "volume_target");
        this.pageKey = new NamespacedKey(plugin, "menu_page");
        this.silent = silent;
        this.guiSize = guiSize;
        this.custom = custom;
    }

    void open(
            Player player,
            HeldHorn horn,
            List<String> sounds,
            String currentKey,
            int selfVolume,
            int othersVolume) {
        Holder holder = new Holder(horn, player.getUniqueId());
        net.kyori.adventure.text.Component title = horn == null
                ? SoundboardMessages.itemName("角笛サウンドボード (視聴・音量モード)")
                : SoundboardMessages.guiTitle();
        Inventory inventory = Bukkit.createInventory(holder, guiSize, title);
        holder.inventory = inventory;
        holder.page = lastPage.getOrDefault(player.getUniqueId(), 0);
        fill(holder, inventory, sounds, currentKey, selfVolume, othersVolume);
        player.openInventory(inventory);
    }

    void refresh(Player player, List<String> sounds, String currentKey, int selfVolume, int othersVolume) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        fill(holder, holder.getInventory(), sounds, currentKey, selfVolume, othersVolume);
    }

    /** Forces one page change on an already-open menu. */
    boolean turnPage(Player player, int delta, List<String> sounds, String currentKey, int self, int others) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder)) {
            return false;
        }
        int perPage = SoundboardPaging.perPage(holder.getInventory().getSize());
        int next = SoundboardPaging.clampPage(holder.page + delta, sounds.size(), perPage);
        if (next == holder.page) {
            return false;
        }
        holder.page = next;
        fill(holder, holder.getInventory(), sounds, currentKey, self, others);
        return true;
    }

    String pageAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(pageKey, PersistentDataType.STRING);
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

    private void fill(
            Holder holder,
            Inventory inventory,
            List<String> sounds,
            String currentKey,
            int selfVolume,
            int othersVolume) {
        ItemStack filler = filler();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
        int perPage = SoundboardPaging.perPage(inventory.getSize());
        int page = SoundboardPaging.clampPage(holder.page, sounds.size(), perPage);
        holder.page = page;
        if (holder.getInventory() != null) {
            lastPage.put(holder.playerId, page);
        }
        int from = SoundboardPaging.from(page, perPage);
        int to = SoundboardPaging.to(page, perPage, sounds.size());
        boolean hasHorn = holder.horn != null;
        for (int i = from; i < to; i++) {
            inventory.setItem(i - from, icon(sounds.get(i), sounds.get(i).equals(currentKey), hasHorn));
        }
        int pages = SoundboardPaging.pageCount(sounds.size(), perPage);
        if (pages > 1 && perPage + 2 < inventory.getSize() - 3) {
            if (page > 0) {
                inventory.setItem(perPage, pageButton("prev", "前のページ", Material.ARROW));
            }
            inventory.setItem(perPage + 1, pageIndicator(page + 1, pages));
            if (page < pages - 1) {
                inventory.setItem(perPage + 2, pageButton("next", "次のページ", Material.ARROW));
            }
        }
        int selfSlot = inventory.getSize() - 3;
        int othersSlot = inventory.getSize() - 2;
        if (selfSlot >= 0) {
            inventory.setItem(selfSlot, volumeControl("self", selfVolume));
        }
        if (othersSlot >= 0) {
            inventory.setItem(othersSlot, volumeControl("others", othersVolume));
        }
        inventory.setItem(inventory.getSize() - 1, closeButton());
    }

    private ItemStack closeButton() {
        ItemStack stack = new ItemStack(Material.BARRIER);
        stack.editMeta(meta -> {
            meta.displayName(SoundboardMessages.itemName("閉じる"));
            meta.getPersistentDataContainer().set(pageKey, PersistentDataType.STRING, "close");
        });
        return stack;
    }

    private ItemStack pageButton(String action, String name, Material material) {
        ItemStack stack = new ItemStack(material);
        stack.editMeta(meta -> {
            meta.displayName(SoundboardMessages.itemName(name));
            meta.getPersistentDataContainer().set(pageKey, PersistentDataType.STRING, action);
        });
        return stack;
    }

    private ItemStack pageIndicator(int page, int pages) {
        ItemStack stack = new ItemStack(Material.PAPER);
        stack.editMeta(meta -> {
            meta.displayName(SoundboardMessages.itemName("ページ " + page + "/" + pages));
            meta.lore(List.of(SoundboardMessages.gray("矢印で前後に移動")));
        });
        return stack;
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

    private ItemStack icon(String soundKey, boolean current, boolean hasHorn) {
        ItemStack stack = new ItemStack(Material.GOAT_HORN);
        List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
        String customDescription = custom.description(soundKey);
        String description = customDescription == null || customDescription.isBlank()
                ? SoundboardTexts.description(soundKey)
                : customDescription;
        if (!description.isEmpty()) {
            lore.add(SoundboardMessages.gray(description));
        }
        lore.add(SoundboardMessages.blankLine());
        lore.add(hasHorn
                ? SoundboardMessages.aqua(SoundboardTexts.clickAssign())
                : SoundboardMessages.gray("※角笛を手に持つと左クリックで割り当てできます"));
        lore.add(SoundboardMessages.darkAqua(SoundboardTexts.clickPreview()));
        lore.add(SoundboardMessages.gray(SoundboardTexts.previewAlways()));
        if (current) {
            lore.add(SoundboardMessages.marker());
        }
        stack.editMeta(meta -> {
            String customName = custom.displayName(soundKey);
            String display = customName == null || customName.isBlank()
                    ? SoundboardTexts.displayName(soundKey)
                    : customName;
            meta.displayName(SoundboardMessages.itemName(display));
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
        private final UUID playerId;
        private Inventory inventory;
        private int page;

        Holder(HeldHorn horn, UUID playerId) {
            this.horn = horn;
            this.playerId = playerId;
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
