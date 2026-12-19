package dev.fugu.hub;

import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;

public final class HubGuiListener implements Listener {
    private static final String STALE_SCREEN_DENIED = "世界を移動したため画面を閉じました";
    private final HubGui gui;

    public HubGuiListener(HubGui gui) {
        this.gui = gui;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof HubGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!player.hasPermission("fugu.hub.use")) {
            return;
        }
        String currentWorld = HubSecurity.worldNameOf(player);
        HubSecurity.BoundaryDecision boundary = HubSecurity.decideBoundary(currentWorld);
        if (boundary != HubSecurity.BoundaryDecision.ALLOW) {
            player.closeInventory();
            player.sendMessage(
                    Component.text(HubSecurity.denyMessage(boundary), NamedTextColor.RED));
            return;
        }
        if (holder.worldName() != null && !holder.worldName().equals(currentWorld)) {
            player.closeInventory();
            player.sendMessage(Component.text(STALE_SCREEN_DENIED, NamedTextColor.RED));
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        String action = gui.readAction(event.getCurrentItem());
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        GuiUtil.clickSound(player);
        if ("close".equals(action)) {
            player.closeInventory();
            return;
        }
        if (action.startsWith("tab:")) {
            String tab = action.substring("tab:".length());
            if (HubCatalog.HOME.equals(tab) || HubCatalog.category(tab).isPresent()) {
                if (HubCatalog.isOpCategory(tab) && !HubGui.hasVisibleOpEntries(player)) {
                    tab = HubCatalog.HOME;
                }
                holder.activeTab(tab);
                holder.page(0);
                gui.refresh(player);
            }
            return;
        }
        if ("page:prev".equals(action)) {
            holder.page(Math.max(0, holder.page() - 1));
            gui.refresh(player);
            return;
        }
        if ("page:next".equals(action)) {
            holder.page(holder.page() + 1);
            gui.refresh(player);
            return;
        }
        if (!action.startsWith("cmd:")) {
            return;
        }
        String entryId = action.substring("cmd:".length());
        Optional<HubCatalog.Entry> found = HubCatalog.byId(entryId);
        if (found.isEmpty()) {
            return;
        }
        HubCatalog.Entry entry = found.get();
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            player.sendMessage(
                    Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED));
            return;
        }
        if (!HubGui.visible(player, entry)) {
            return;
        }
        String commandToRun = effectiveCommand(entry);
        if (commandToRun.isBlank()) {
            return;
        }
        if (entry.keepOpen()) {
            player.performCommand(commandToRun);
            boolean claim = "fugu_claim".equals(entry.id());
            boolean mailbox = isMailboxEntry(entry);
            invalidateCache(player, mailbox, claim);
            gui.refresh(player);
            Bukkit.getScheduler()
                    .runTaskLater(
                            gui.plugin(),
                            () -> {
                                if (player.isOnline()) {
                                    invalidateCache(player, mailbox, claim);
                                    if (player.getOpenInventory().getTopInventory().getHolder()
                                            == holder) {
                                        gui.refresh(player);
                                    }
                                }
                            },
                            10L);
            if (mailbox) {
                // /fugu claim completes asynchronously; drop the cache once more after it settles
                // so the unread badge flips to CMD 11001 without waiting for the 5s TTL.
                Bukkit.getScheduler()
                        .runTaskLater(
                                gui.plugin(),
                                () -> {
                                    if (player.isOnline()) {
                                        invalidateCache(player, true, claim);
                                        if (player.getOpenInventory().getTopInventory().getHolder()
                                                == holder) {
                                            gui.refresh(player);
                                        }
                                    }
                                },
                                30L);
            }
        } else {
            GuiUtil.runCommand(gui.plugin(), player, commandToRun);
        }
    }

    static String effectiveCommand(HubCatalog.Entry entry) {
        if (entry == null || entry.command() == null) {
            return "";
        }
        return "minionsell".equals(entry.id()) ? "minionsell status" : entry.command();
    }

    private static boolean isMailboxEntry(HubCatalog.Entry entry) {
        return "fugu_claim".equals(entry.id()) || "fugu_mailbox".equals(entry.id());
    }

    private void invalidateCache(Player player, boolean mailbox, boolean claim) {
        HubDashboardService dashboard = gui.dashboard();
        if (dashboard == null) {
            return;
        }
        if (mailbox) {
            dashboard.invalidateMailbox(player.getUniqueId());
        }
        if (claim) {
            dashboard.invalidateBalance(player.getUniqueId());
        }
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        try {
            Object holder =
                    player.getOpenInventory().getTopInventory().getHolder();
            if (holder instanceof HubGui.Holder) {
                player.closeInventory();
            }
        } catch (RuntimeException ignored) {
            // No open inventory during the transition: nothing to close.
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof HubGui.Holder) {
            event.setCancelled(true);
        }
    }
}
