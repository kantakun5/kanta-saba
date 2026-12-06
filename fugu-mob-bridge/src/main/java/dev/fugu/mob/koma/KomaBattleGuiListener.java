package dev.fugu.mob.koma;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Protects Koma GUIs from theft/drag, routes clicks, and reminds returning players of pending loot. */
public final class KomaBattleGuiListener implements Listener {
    private final JavaPlugin plugin;
    private final KomaBattleManager manager;
    private final KomaPendingStore pendingStore;

    public KomaBattleGuiListener(
            JavaPlugin plugin, KomaBattleManager manager, KomaPendingStore pendingStore) {
        this.plugin = plugin;
        this.manager = manager;
        this.pendingStore = pendingStore;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof KomaGuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        manager.handleClick(player, holder.encounterId(), event.getRawSlot());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof KomaGuiHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        int pending = pendingStore.pendingCount(player.getUniqueId());
        boolean active = manager.hasActiveSession(player.getUniqueId());
        if (pending <= 0 && !active) {
            return;
        }
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (manager.hasActiveSession(player.getUniqueId())) {
                                player.sendMessage(
                                        Component.text("✦ 参加中のコマバトルがあります！ ", NamedTextColor.GOLD)
                                                .append(
                                                        Component.text(
                                                                        "[/loot で開く]",
                                                                        NamedTextColor.GREEN,
                                                                        TextDecoration.BOLD)
                                                                .clickEvent(
                                                                        ClickEvent.runCommand("/loot"))));
                            }
                            int count = pendingStore.pendingCount(player.getUniqueId());
                            if (count > 0) {
                                player.sendMessage(
                                        Component.text(
                                                        "✦ 未受取のコマバトル報酬が " + count + " 件あります！ ",
                                                        NamedTextColor.YELLOW)
                                                .append(
                                                        Component.text(
                                                                        "[/loot claim で受け取る]",
                                                                        NamedTextColor.GREEN,
                                                                        TextDecoration.BOLD)
                                                                .clickEvent(
                                                                        ClickEvent.runCommand("/loot claim"))));
                            }
                        },
                        40L);
    }
}
