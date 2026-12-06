package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Non-mod chest GUI for /pet: lists loaded pets in the current world, calls, and opens gear/upgrade. */
public final class PetListGui implements Listener {
    public static final Component TITLE =
            Component.text("ペット一覧", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int SIZE = 54;
    static final int MAX_LIST = 45;
    static final int SELECTED_INFO_SLOT = 45;
    static final int REFRESH_SLOT = 46;
    static final int CALL_SLOT = 47;
    static final int GEAR_SLOT = 49;
    static final int UPGRADE_SLOT = 51;
    static final int CLOSE_SLOT = 53;

    private final PetGearGui gearGui;
    private final PetUpgradeGui upgradeGui;
    private final PetGearTexts texts;
    private final NamespacedKey actionKey;

    public PetListGui(
            JavaPlugin plugin, PetGearGui gearGui, PetUpgradeGui upgradeGui, PetGearTexts texts) {
        this.gearGui = gearGui;
        this.upgradeGui = upgradeGui;
        this.texts = texts;
        this.actionKey = new NamespacedKey(plugin, "pet_list_action");
    }

    public void open(Player player) {
        Holder holder = new Holder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, SIZE, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    private void fill(Player player, Holder holder, Inventory inv) {
        inv.clear();
        List<PetScanner.PetInfo> pets = PetScanner.scanSameWorld(player);
        holder.pets = pets;
        if (holder.selectedPetId == null && !pets.isEmpty()) {
            holder.selectedPetId = pets.get(0).entityId();
        } else if (holder.selectedPetId != null) {
            boolean stillPresent = pets.stream().anyMatch(p -> p.entityId().equals(holder.selectedPetId));
            if (!stillPresent) {
                holder.selectedPetId = pets.isEmpty() ? null : pets.get(0).entityId();
            }
        }

        ItemStack filler = button(Material.BLACK_STAINED_GLASS_PANE, "noop", " ", NamedTextColor.DARK_GRAY, List.of(), false);
        for (int i = MAX_LIST; i < SIZE; i++) {
            inv.setItem(i, filler);
        }

        if (pets.isEmpty()) {
            inv.setItem(
                    22,
                    button(
                            Material.GRAY_DYE,
                            "noop",
                            "同じワールドにロード済みのペットが見つかりません",
                            NamedTextColor.GRAY,
                            List.of("ペットがいるチャンクに近づいて再スキャンしてください"),
                            false));
        } else {
            for (int i = 0; i < Math.min(MAX_LIST, pets.size()); i++) {
                PetScanner.PetInfo pet = pets.get(i);
                boolean selected = pet.entityId().equals(holder.selectedPetId);
                List<String> lore = new ArrayList<>();
                lore.add("種類: " + pet.speciesJa());
                lore.add(String.format(Locale.ROOT, "HP: %.1f / %.1f", pet.health(), pet.maxHealth()));
                lore.add(String.format(Locale.ROOT, "距離: %.1fm", pet.distance()));
                lore.add("状態: " + (pet.sitting() ? "お座り中" : "追従中"));
                lore.add(pet.horseFamily() ? "装備/強化: 馬系は対象外" : "装備/強化: 対応");
                lore.add(selected ? "▶ 選択中" : "クリックで選択");
                inv.setItem(
                        i,
                        button(
                                pet.icon(),
                                "select:" + i,
                                (selected ? "▶ " : "") + pet.name(),
                                selected ? NamedTextColor.GREEN : NamedTextColor.AQUA,
                                lore,
                                selected));
            }
        }

        PetScanner.PetInfo selectedInfo =
                pets.stream().filter(p -> p.entityId().equals(holder.selectedPetId)).findFirst().orElse(null);
        inv.setItem(
                SELECTED_INFO_SLOT,
                button(
                        Material.PAPER,
                        "noop",
                        selectedInfo == null ? "未選択" : "選択中: " + selectedInfo.name(),
                        NamedTextColor.YELLOW,
                        selectedInfo == null
                                ? List.of("ペットが見つかりません")
                                : List.of(
                                        selectedInfo.speciesJa(),
                                        String.format(Locale.ROOT, "距離 %.1fm", selectedInfo.distance())),
                        false));
        inv.setItem(
                REFRESH_SLOT,
                button(Material.CLOCK, "refresh", "再スキャン", NamedTextColor.WHITE, List.of("現在ワールドのペットを再検索"), false));
        inv.setItem(
                CALL_SLOT,
                button(
                        Material.ENDER_PEARL,
                        "call_pet",
                        "足元へ呼び寄せる",
                        selectedInfo != null ? NamedTextColor.GREEN : NamedTextColor.DARK_GRAY,
                        List.of("お座りを解除して自分の足元へワープ"),
                        false));
        inv.setItem(
                GEAR_SLOT,
                button(
                        Material.IRON_CHESTPLATE,
                        "open_gear",
                        "装備画面を開く",
                        selectedInfo != null && selectedInfo.canGear() ? NamedTextColor.AQUA : NamedTextColor.DARK_GRAY,
                        List.of("選択ペットの装備GUIを開きます"),
                        false));
        inv.setItem(
                UPGRADE_SLOT,
                button(
                        Material.ANVIL,
                        "open_upgrade",
                        "ペット強化を開く",
                        selectedInfo != null && selectedInfo.canGear() ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.DARK_GRAY,
                        List.of("選択ペットの強化GUIを開きます"),
                        false));
        inv.setItem(CLOSE_SLOT, button(Material.BARRIER, "close", "閉じる", NamedTextColor.RED, List.of(), false));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder)) {
            return;
        }
        if (PetGearClicks.dragHitsTop(event.getRawSlots(), top.getSize())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        String action = readAction(event.getCurrentItem());
        if (action == null || "noop".equals(action)) {
            return;
        }
        if ("close".equals(action)) {
            player.closeInventory();
            return;
        }
        if ("refresh".equals(action)) {
            fill(player, holder, top);
            return;
        }
        if (action.startsWith("select:")) {
            try {
                int idx = Integer.parseInt(action.substring("select:".length()));
                if (idx >= 0 && idx < holder.pets.size()) {
                    holder.selectedPetId = holder.pets.get(idx).entityId();
                    fill(player, holder, top);
                }
            } catch (NumberFormatException ignored) {
            }
            return;
        }
        if ("call_pet".equals(action)) {
            PetScanner.CallResult res = PetScanner.callPet(player, holder.selectedPetId);
            player.sendMessage(Component.text(res.message(), res.ok() ? NamedTextColor.GREEN : NamedTextColor.RED));
            fill(player, holder, top);
            return;
        }
        if ("open_gear".equals(action) || "open_upgrade".equals(action)) {
            LivingEntity pet = PetScanner.resolveOwnedGearPet(player, holder.selectedPetId);
            if (pet == null) {
                if (holder.selectedPetId != null) {
                    var entity = Bukkit.getEntity(holder.selectedPetId);
                    if (entity != null && PetSpecies.isHorseFamily(entity.getType())) {
                        player.sendMessage(texts.horseExcluded());
                        return;
                    }
                }
                player.sendMessage(Component.text("対象のペットが見つかりません", NamedTextColor.RED));
                return;
            }
            if ("open_gear".equals(action)) {
                if (gearGui != null) {
                    gearGui.open(player, pet);
                }
            } else if (upgradeGui != null) {
                upgradeGui.open(player, pet, false);
            }
        }
    }

    private String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    private ItemStack button(
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines,
            boolean glint) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        if (loreLines != null && !loreLines.isEmpty()) {
            List<Component> lore = new ArrayList<>(loreLines.size());
            for (String line : loreLines) {
                lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
        }
        if (glint) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    static final class Holder implements InventoryHolder {
        private final UUID playerId;
        private Inventory inventory;
        private List<PetScanner.PetInfo> pets = List.of();
        private UUID selectedPetId;

        Holder(UUID playerId) {
            this.playerId = playerId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
