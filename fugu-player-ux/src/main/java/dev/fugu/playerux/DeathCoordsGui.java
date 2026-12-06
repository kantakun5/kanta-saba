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

/** Non-mod chest GUI for /deathcoords (recent 5 deaths + /deathkeep shortcut). */
public final class DeathCoordsGui implements Listener {
    public static final Component TITLE =
            Component.text("死亡座標（直近5件）", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final int SIZE = 27;
    static final int INFO_SLOT = 4;
    static final int FIRST_ENTRY_SLOT = 11;
    static final int DEATHKEEP_SLOT = 20;
    static final int CLOSE_SLOT = 24;

    private final DeathLocationStore deaths;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui deathKeepGui;
    private final DeathKeepService deathKeepService;
    private final NamespacedKey actionKey;

    public DeathCoordsGui(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui deathKeepGui,
            DeathKeepService deathKeepService) {
        this.deaths = deaths;
        this.escrowStore = escrowStore;
        this.deathKeepGui = deathKeepGui;
        this.deathKeepService = deathKeepService;
        this.actionKey = new NamespacedKey(plugin, "deathcoords_action");
    }

    public void open(Player player) {
        List<DeathLocationStore.Entry> recent = deaths.recent(player.getUniqueId());
        Holder holder = new Holder(player.getUniqueId(), recent);
        Inventory inv = Bukkit.createInventory(holder, SIZE, TITLE);
        holder.inventory = inv;
        fill(player, recent, inv);
        player.openInventory(inv);
    }

    private void fill(Player player, List<DeathLocationStore.Entry> recent, Inventory inv) {
        inv.clear();
        ItemStack filler = button(Material.BLACK_STAINED_GLASS_PANE, "noop", " ", NamedTextColor.DARK_GRAY, List.of());
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, filler);
        }
        inv.setItem(
                INFO_SLOT,
                button(
                        Material.BOOK,
                        "noop",
                        "死亡座標履歴 (" + recent.size() + "/5)",
                        NamedTextColor.YELLOW,
                        List.of(
                                "各マップをクリックするとチャットへ",
                                "コピー可能な座標を送信します")));
        if (recent.isEmpty()) {
            inv.setItem(
                    13,
                    button(
                            Material.GRAY_DYE,
                            "noop",
                            "記録された死亡地点がありません",
                            NamedTextColor.GRAY,
                            List.of("死亡すると直近5件まで記録されます")));
        } else {
            long now = System.currentTimeMillis();
            for (int i = 0; i < Math.min(DeathLocationStore.MAX_RECENT, recent.size()); i++) {
                DeathLocationStore.Entry entry = recent.get(i);
                String distText = distanceLabel(player, entry);
                String ago = DeathCoordMessages.relativeAgo(now - entry.diedAtMs());
                String line = DeathCoordMessages.formatLine(entry.displayName(), entry.x(), entry.y(), entry.z());
                inv.setItem(
                        FIRST_ENTRY_SLOT + i,
                        button(
                                Material.FILLED_MAP,
                                "copy:" + i,
                                "#" + (i + 1) + " " + entry.displayName(),
                                NamedTextColor.AQUA,
                                List.of(
                                        "座標: " + line,
                                        "距離: " + distText,
                                        "時刻: " + ago,
                                        "クリックでチャットへコピーリンク送信")));
            }
        }
        inv.setItem(
                DEATHKEEP_SLOT,
                button(
                        Material.CHEST_MINECART,
                        "open_deathkeep",
                        "デスキープを開く",
                        NamedTextColor.GOLD,
                        List.of("死亡時アイテムの買い戻し・強化画面へ")));
        inv.setItem(
                CLOSE_SLOT,
                button(Material.BARRIER, "close", "閉じる", NamedTextColor.RED, List.of()));
    }

    static String distanceLabel(Player player, DeathLocationStore.Entry entry) {
        if (player == null || entry == null || player.getWorld() == null) {
            return "-";
        }
        if (!player.getWorld().getName().equals(entry.worldName())) {
            return "別ワールド";
        }
        double dx = player.getLocation().getX() - entry.x();
        double dy = player.getLocation().getY() - entry.y();
        double dz = player.getLocation().getZ() - entry.z();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return String.format(Locale.ROOT, "%.1fm", dist);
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
        if ("open_deathkeep".equals(action)) {
            if (deathKeepService != null && escrowStore != null && !escrowStore.paidFor(player.getUniqueId()).isEmpty()) {
                deathKeepService.resumePendingDeliveries(player);
            }
            if (escrowStore != null && deathKeepGui != null) {
                var escrow = escrowStore.openFor(player.getUniqueId());
                if (escrow.isPresent()) {
                    deathKeepGui.open(player, escrow.get());
                } else if (escrowStore.paidFor(player.getUniqueId()).isEmpty()) {
                    deathKeepGui.openEmpty(player);
                } else {
                    player.closeInventory();
                    player.sendMessage(Component.text(
                            "決済済みアイテムの受け取りが保留中です（インベントリに空きを作って再試行してください）",
                            NamedTextColor.YELLOW));
                }
            }
            return;
        }
        if (action.startsWith("copy:")) {
            try {
                int idx = Integer.parseInt(action.substring("copy:".length()));
                if (idx >= 0 && idx < holder.entries.size()) {
                    DeathLocationStore.Entry entry = holder.entries.get(idx);
                    player.closeInventory();
                    player.sendMessage(DeathCoordMessages.recentLine(idx + 1, entry, System.currentTimeMillis()));
                }
            } catch (NumberFormatException ignored) {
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
            Material material, String action, String title, NamedTextColor color, List<String> loreLines) {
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
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        stack.setItemMeta(meta);
        return stack;
    }

    static final class Holder implements InventoryHolder {
        private final UUID playerId;
        private final List<DeathLocationStore.Entry> entries;
        private Inventory inventory;

        Holder(UUID playerId, List<DeathLocationStore.Entry> entries) {
            this.playerId = playerId;
            this.entries = entries == null ? List.of() : List.copyOf(entries);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
