package dev.fugu.paper.pay;

import dev.fugu.paper.menu.MenuItems;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/** Click/drag/quit handler for {@link PayGui}. */
public final class PayGuiListener implements Listener {
    private final PayGui gui;
    private final Consumer<UUID> extraQuitCleanup;

    public PayGuiListener(PayGui gui, Consumer<UUID> extraQuitCleanup) {
        this.gui = Objects.requireNonNull(gui, "gui");
        this.extraQuitCleanup = extraQuitCleanup;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof PayGui.Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        String action = gui.readAction(clicked);
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        MenuItems.click(player);
        if (PayGui.ACTION_CLOSE.equals(action)) {
            gui.clearSession(player.getUniqueId());
            MenuItems.closeToHub(gui.plugin(), player);
            return;
        }
        if (!player.hasPermission("fugu.pay.use")) {
            player.closeInventory();
            player.sendMessage(Component.text("権限がありません (fugu.pay.use)", NamedTextColor.RED));
            return;
        }

        PayService service = gui.payService();
        PayGui.Session session = gui.session(player.getUniqueId());

        if (PayGui.ACTION_PREV_PAGE.equals(action)) {
            session.page = Math.max(0, session.page - 1);
            gui.refreshOpen(player);
            return;
        }
        if (PayGui.ACTION_NEXT_PAGE.equals(action)) {
            session.page = session.page + 1;
            gui.refreshOpen(player);
            return;
        }
        if (action.startsWith(PayGui.PREFIX_PICK)) {
            int idx;
            try {
                idx = Integer.parseInt(action.substring(PayGui.PREFIX_PICK.length()));
            } catch (NumberFormatException ex) {
                return;
            }
            if (idx < 0 || idx >= session.displayedTargets.size()) {
                gui.refreshOpen(player);
                return;
            }
            PayService.TargetInfo target = session.displayedTargets.get(idx);
            session.targetId = target.playerId();
            session.targetName = target.name();
            session.amountMinor = 0L;
            session.confirmPending = false;
            session.screen = PayGui.Screen.AMOUNT_CONFIRM;
            gui.renderAndOpen(player, session);
            return;
        }
        if (PayGui.ACTION_BACK_TARGETS.equals(action)) {
            session.screen = PayGui.Screen.SELECT_TARGET;
            session.confirmPending = false;
            gui.renderAndOpen(player, session);
            return;
        }
        if (PayGui.ACTION_RESET.equals(action)) {
            session.amountMinor = 0L;
            session.confirmPending = false;
            gui.refreshOpen(player);
            return;
        }
        if (action.startsWith(PayGui.PREFIX_ADJ)) {
            long majorDelta;
            try {
                majorDelta = Long.parseLong(action.substring(PayGui.PREFIX_ADJ.length()));
            } catch (NumberFormatException ex) {
                return;
            }
            long minorDelta =
                    majorDelta >= 0L
                            ? service.majorToMinor(majorDelta)
                            : -service.majorToMinor(-majorDelta);
            long next = saturatingAdd(session.amountMinor, minorDelta);
            next = Math.max(0L, Math.min(service.maxMinor(), next));
            session.amountMinor = next;
            session.confirmPending = false;
            gui.refreshOpen(player);
            return;
        }
        if (PayGui.ACTION_REQ_CONFIRM.equals(action)) {
            if (session.targetId == null || session.amountMinor < service.minMinor()) {
                player.sendMessage(Component.text("相手と正の送金額を指定してください。", NamedTextColor.RED));
                return;
            }
            if (session.amountMinor > service.maxMinor()) {
                player.sendMessage(Component.text("1回あたりの送金上限を超えています。", NamedTextColor.RED));
                return;
            }
            if (session.cachedBalanceMinor >= 0L && session.cachedBalanceMinor < session.amountMinor) {
                player.sendMessage(Component.text("残高が不足しています。", NamedTextColor.RED));
                return;
            }
            session.confirmPending = true;
            gui.refreshOpen(player);
            return;
        }
        if (PayGui.ACTION_CANCEL_CONFIRM.equals(action)) {
            session.confirmPending = false;
            gui.refreshOpen(player);
            return;
        }
        if (PayGui.ACTION_CONFIRM_SEND.equals(action)) {
            if (!session.confirmPending || session.targetId == null || session.amountMinor <= 0L) {
                session.confirmPending = false;
                gui.refreshOpen(player);
                return;
            }
            UUID targetId = session.targetId;
            String targetName = session.targetName;
            long amountMinor = session.amountMinor;
            UUID senderId = player.getUniqueId();
            String senderName = player.getName();
            gui.clearSession(senderId);
            player.closeInventory();
            service.transferAsync(senderId, senderName, targetId, targetName, amountMinor)
                    .whenComplete(
                            (outcome, err) -> {
                                if (!gui.plugin().isEnabled()) {
                                    return;
                                }
                                try {
                                    gui.plugin()
                                            .getServer()
                                            .getScheduler()
                                            .runTask(
                                                    gui.plugin(),
                                                    () -> {
                                                        Player online = Bukkit.getPlayer(senderId);
                                                        if (online == null || !online.isOnline()) {
                                                            return;
                                                        }
                                                        if (err != null) {
                                                            online.sendMessage(
                                                                    Component.text(
                                                                            "送金に失敗しました: "
                                                                                    + err.getMessage(),
                                                                            NamedTextColor.RED));
                                                            return;
                                                        }
                                                        if (outcome != null && outcome.ok()) {
                                                            online.sendMessage(
                                                                    Component.text(
                                                                            outcome.message(),
                                                                            NamedTextColor.GREEN));
                                                        } else {
                                                            online.sendMessage(
                                                                    Component.text(
                                                                            outcome == null
                                                                                    ? "送金に失敗しました。"
                                                                                    : outcome.message(),
                                                                            NamedTextColor.RED));
                                                        }
                                                    });
                                } catch (RuntimeException ignored) {
                                    // Plugin disabling.
                                }
                            });
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof PayGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        gui.clearSession(id);
        if (extraQuitCleanup != null) {
            extraQuitCleanup.accept(id);
        }
    }

    private static long saturatingAdd(long a, long b) {
        if (b > 0 && Long.MAX_VALUE - a < b) {
            return Long.MAX_VALUE;
        }
        if (b < 0 && Long.MIN_VALUE - a > b) {
            return Long.MIN_VALUE;
        }
        return a + b;
    }
}
