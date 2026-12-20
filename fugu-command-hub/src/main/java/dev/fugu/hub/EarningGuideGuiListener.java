package dev.fugu.hub;

import dev.fugu.hub.EarningGuideCatalog.Tab;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Handles clicks and prevents item theft inside {@link EarningGuideGui}. */
public final class EarningGuideGuiListener implements Listener {
    private final EarningGuideGui gui;
    private final HubGui hubGui;

    public EarningGuideGuiListener(EarningGuideGui gui, HubGui hubGui) {
        this.gui = gui;
        this.hubGui = hubGui;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof EarningGuideGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        String action = gui.readAction(event.getCurrentItem());
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        GuiUtil.clickSound(player);
        if (EarningGuideGui.ACTION_CLOSE.equals(action)) {
            player.closeInventory();
            return;
        }
        if (EarningGuideGui.ACTION_MENU.equals(action)) {
            player.closeInventory();
            if (player.hasPermission("fugu.hub.use")) {
                org.bukkit.Bukkit.getScheduler()
                        .runTask(
                                gui.plugin(),
                                () -> {
                                    if (player.isOnline()) {
                                        hubGui.open(player);
                                    }
                                });
            }
            return;
        }
        if (action.startsWith(EarningGuideGui.ACTION_TAB_PREFIX)) {
            Tab target = Tab.parse(action.substring(EarningGuideGui.ACTION_TAB_PREFIX.length()));
            gui.switchTab(player, holder, target);
            return;
        }
        if (action.startsWith(EarningGuideGui.ACTION_CMD_PREFIX)) {
            String cmd = action.substring(EarningGuideGui.ACTION_CMD_PREFIX.length()).trim();
            if (!cmd.isBlank()) {
                if ("hub".equals(cmd) && !EarningGuideGui.isHubCommandAvailable(player)) {
                    player.sendMessage(
                            net.kyori.adventure.text.Component.text(
                                    "現在、冒険者広場は利用できません（停止中）。",
                                    net.kyori.adventure.text.format.NamedTextColor.GRAY));
                    gui.switchTab(player, holder, holder.activeTab());
                    return;
                }
                GuiUtil.runCommand(gui.plugin(), player, cmd);
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof EarningGuideGui.Holder) {
            event.setCancelled(true);
        }
    }
}
