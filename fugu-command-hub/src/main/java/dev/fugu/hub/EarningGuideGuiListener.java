package dev.fugu.hub;

import dev.fugu.hub.EarningGuideCatalog.Tab;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;

/** Handles clicks and prevents item theft inside {@link EarningGuideGui}. */
public final class EarningGuideGuiListener implements Listener {
    private static final String STALE_SCREEN_DENIED = "世界を移動したため画面を閉じました";

    private final EarningGuideGui gui;
    private final HubGui hubGui;
    private final HubChannelHandler hubChannel;

    public EarningGuideGuiListener(EarningGuideGui gui, HubGui hubGui) {
        this(gui, hubGui, null);
    }

    public EarningGuideGuiListener(EarningGuideGui gui, HubGui hubGui, HubChannelHandler hubChannel) {
        this.gui = gui;
        this.hubGui = hubGui;
        this.hubChannel = hubChannel;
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
        String currentWorld = HubSecurity.worldNameOf(player);
        HubSecurity.BoundaryDecision boundary = HubSecurity.decideBoundary(currentWorld);
        if (boundary != HubSecurity.BoundaryDecision.ALLOW) {
            player.closeInventory();
            player.sendMessage(
                    Component.text(
                            boundary == HubSecurity.BoundaryDecision.DENY_RAID
                                    ? HubSecurity.GUIDE_RAID_DENIED
                                    : HubSecurity.UNKNOWN_WORLD_DENIED,
                            NamedTextColor.RED));
            return;
        }
        if (!player.hasPermission("fugu.guide.use")) {
            player.closeInventory();
            player.sendMessage(
                    Component.text("権限がありません (fugu.guide.use)", NamedTextColor.RED));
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
                                    if (!player.isOnline()
                                            || !player.hasPermission("fugu.hub.use")
                                            || HubSecurity.decideBoundary(
                                                            HubSecurity.worldNameOf(player))
                                                    != HubSecurity.BoundaryDecision.ALLOW) {
                                        return;
                                    }
                                    if (hubChannel != null
                                            && hubChannel.isHubClient(player.getUniqueId())) {
                                        hubChannel.sendOpenMenu(player, HubCatalog.HOME);
                                    } else {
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
                GuiUtil.runCommand(gui.plugin(), player, cmd);
            }
        }
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        try {
            Object holder = player.getOpenInventory().getTopInventory().getHolder();
            if (holder instanceof EarningGuideGui.Holder) {
                player.closeInventory();
            }
        } catch (RuntimeException ignored) {
            // No open inventory during the transition: nothing to close.
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof EarningGuideGui.Holder) {
            event.setCancelled(true);
        }
    }
}
