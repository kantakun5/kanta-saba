package dev.fugu.gacha;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;

public final class GachaMenusListener implements Listener {
    private final GachaMenuGui menu;
    private final BlackjackGui blackjack;
    private final CoinflipGui coinflip;

    public GachaMenusListener(GachaMenuGui menu, BlackjackGui blackjack, CoinflipGui coinflip) {
        this.menu = menu;
        this.blackjack = blackjack;
        this.coinflip = coinflip;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof GachaMenuGui.Holder)
                && !(holder instanceof BlackjackGui.Holder)
                && !(holder instanceof CoinflipGui.Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (holder instanceof GachaMenuGui.Holder menuHolder) {
            handleMenu(player, menuHolder, menu.readAction(event.getCurrentItem()));
        } else if (holder instanceof BlackjackGui.Holder) {
            handleBlackjack(player, blackjack.readAction(event.getCurrentItem()));
        } else {
            handleCoinflip(player, (CoinflipGui.Holder) holder, coinflip.readAction(event.getCurrentItem()));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof GachaMenuGui.Holder
                || holder instanceof BlackjackGui.Holder
                || holder instanceof CoinflipGui.Holder) {
            event.setCancelled(true);
        }
    }

    private void handleMenu(Player player, GachaMenuGui.Holder holder, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        switch (action) {
            case GachaMenuGui.CLOSE -> GachaGuiItems.closeToHub(menu.plugin(), player);
            case GachaMenuGui.BACK_MAIN -> {
                holder.page = GachaMenuGui.Page.MAIN;
                refillMenu(player, holder);
            }
            case GachaMenuGui.PULL -> {
                player.closeInventory();
                menu.pullService().pullCommon(player);
            }
            case GachaMenuGui.BUY1 -> menu.pullService().buyCommonTicket(player, 1, () -> refillMenu(player, holder));
            case GachaMenuGui.BUY2 -> menu.pullService().buyCommonTicket(player, 2, () -> refillMenu(player, holder));
            case GachaMenuGui.BUY5 -> menu.pullService().buyCommonTicket(player, 5, () -> refillMenu(player, holder));
            case GachaMenuGui.BUY10 -> menu.pullService().buyCommonTicket(player, 10, () -> refillMenu(player, holder));
            case GachaMenuGui.CLAIM -> {
                player.closeInventory();
                menu.pullService().claimPending(player);
            }
            case GachaMenuGui.RESUME -> {
                player.closeInventory();
                menu.pullService().resume(player);
            }
            case GachaMenuGui.ODDS -> {
                holder.page = GachaMenuGui.Page.ODDS;
                refillMenu(player, holder);
            }
            case GachaMenuGui.PITY -> {
                holder.page = GachaMenuGui.Page.PITY;
                refillMenu(player, holder);
            }
            case GachaMenuGui.SLOT -> {
                holder.page = GachaMenuGui.Page.SLOT_ODDS;
                refillMenu(player, holder);
            }
            case GachaMenuGui.PACK -> player.performCommand("gacha resourcepack resend");
            case GachaMenuGui.BJ -> blackjack.open(player);
            case GachaMenuGui.CF -> coinflip.open(player);
            default -> {}
        }
    }

    private void refillMenu(Player player, GachaMenuGui.Holder holder) {
        if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
            menu.fill(player, holder, player.getOpenInventory().getTopInventory());
        }
    }

    private void handleBlackjack(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        if (BlackjackGui.CLOSE.equals(action)) {
            GachaGuiItems.closeToHub(blackjack.plugin(), player);
            return;
        }
        if (action.startsWith("stake:")) {
            blackjack.service().deal(player, action.substring("stake:".length()));
            laterRefreshBj(player, 25L);
            return;
        }
        switch (action) {
            case BlackjackGui.HIT -> blackjack.service().hit(player);
            case BlackjackGui.STAND -> blackjack.service().stand(player);
            case BlackjackGui.DOUBLE -> blackjack.service().doubleDown(player);
            case BlackjackGui.INS -> blackjack.service().takeInsurance(player);
            case BlackjackGui.NO -> blackjack.service().declineInsurance(player);
            default -> {
                return;
            }
        }
        laterRefreshBj(player, 8L);
    }

    private void laterRefreshBj(Player player, long ticks) {
        blackjack
                .plugin()
                .getServer()
                .getScheduler()
                .runTaskLater(
                        blackjack.plugin(),
                        () -> {
                            if (player.isOnline()) {
                                blackjack.refresh(player);
                            }
                        },
                        ticks);
    }

    private void handleCoinflip(Player player, CoinflipGui.Holder holder, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        if (CoinflipGui.CLOSE.equals(action)) {
            GachaGuiItems.closeToHub(coinflip.plugin(), player);
            return;
        }
        if (action.startsWith("stake:")) {
            holder.stake = action.substring("stake:".length());
            coinflip.refresh(player, holder);
            return;
        }
        switch (action) {
            case CoinflipGui.PREV_PAGE -> {
                holder.page = Math.max(0, holder.page - 1);
                coinflip.refresh(player, holder);
            }
            case CoinflipGui.NEXT_PAGE -> {
                holder.page = holder.page + 1;
                coinflip.refresh(player, holder);
            }
            case CoinflipGui.ACCEPT -> {
                player.closeInventory();
                coinflip.service().accept(player);
            }
            case CoinflipGui.DENY -> {
                coinflip.service().deny(player);
                coinflip.refresh(player, holder);
            }
            case CoinflipGui.CANCEL_OUTGOING -> {
                coinflip.service().cancelChallenge(player);
                coinflip.refresh(player, holder);
            }
            default -> {
                if (action.startsWith(CoinflipGui.PLAYER_PREFIX)) {
                    String name = action.substring(CoinflipGui.PLAYER_PREFIX.length());
                    Player target = Bukkit.getPlayerExact(name);
                    if (target == null || !target.isOnline()) {
                        player.sendMessage("§c相手がオフラインです: " + name);
                        coinflip.refresh(player, holder);
                        return;
                    }
                    coinflip.service().challenge(player, target, holder.stake);
                    coinflip.refresh(player, holder);
                }
            }
        }
    }
}
