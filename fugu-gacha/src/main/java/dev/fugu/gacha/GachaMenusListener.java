package dev.fugu.gacha;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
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

    // B-279 A-2 (GUX01): ignore already-cancelled clicks; only plain LEFT/RIGHT clicks on the
    // top inventory act. Shift/number-key/DROP/SWAP etc. are cancelled without handling.
    @EventHandler(ignoreCancelled = true)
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
        ClickType click = event.getClick();
        if (click != ClickType.LEFT && click != ClickType.RIGHT) {
            return;
        }
        if (holder instanceof GachaMenuGui.Holder) {
            handleMenu(player, menu.readAction(event.getCurrentItem()));
        } else if (holder instanceof BlackjackGui.Holder) {
            handleBlackjack(player, blackjack.readAction(event.getCurrentItem()));
        } else {
            handleCoinflip(player, (CoinflipGui.Holder) holder, coinflip.readAction(event.getCurrentItem()));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof GachaMenuGui.Holder
                || holder instanceof BlackjackGui.Holder
                || holder instanceof CoinflipGui.Holder) {
            event.setCancelled(true);
        }
    }

    private void handleMenu(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        switch (action) {
            case GachaMenuGui.CLOSE -> GachaGuiItems.closeToHub(menu.plugin(), player);
            case GachaMenuGui.PULL -> GachaGuiItems.run(menu.plugin(), player, "gacha pull");
            case GachaMenuGui.BUY1 -> menu.pullService().buyCommonTicket(player, 1, () -> refillMenu(player));
            case GachaMenuGui.BUY5 -> menu.pullService().buyCommonTicket(player, 5, () -> refillMenu(player));
            case GachaMenuGui.CLAIM -> GachaGuiItems.run(menu.plugin(), player, "gacha claim");
            case GachaMenuGui.RESUME -> GachaGuiItems.run(menu.plugin(), player, "gacha resume");
            case GachaMenuGui.ODDS -> {
                for (String line : menu.pullService().oddsLines()) {
                    player.sendMessage(line);
                }
            }
            case GachaMenuGui.PITY -> player.performCommand("gacha pity");
            case GachaMenuGui.PACK -> player.performCommand("gacha resourcepack resend");
            case GachaMenuGui.OPEN10 -> GachaGuiItems.run(menu.plugin(), player, "gacha open10");
            case GachaMenuGui.CASINO -> GachaGuiItems.run(menu.plugin(), player, "casino");
            case GachaMenuGui.BJ -> GachaGuiItems.run(menu.plugin(), player, "blackjack");
            case GachaMenuGui.CF -> GachaGuiItems.run(menu.plugin(), player, "coinflip");
            case GachaMenuGui.SLOT -> {
                for (String line : SlotMath.oddsLines()) {
                    player.sendMessage(line);
                }
            }
            default -> {}
        }
    }

    private void refillMenu(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof GachaMenuGui.Holder) {
            menu.fill(player, player.getOpenInventory().getTopInventory());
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
        if (BlackjackGui.BACK.equals(action)) {
            GachaGuiItems.run(blackjack.plugin(), player, "casino");
            return;
        }
        if (BlackjackGui.REBET.equals(action)) {
            long last = blackjack.service().lastStakeMinor(player.getUniqueId());
            if (last > 0L) {
                blackjack.service().deal(player, BlackjackMath.formatMinor(last, blackjack.service().scale()));
                laterRefreshBj(player, 25L);
            }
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
            case BlackjackGui.SURRENDER -> blackjack.service().surrender(player);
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
        switch (action) {
            case CoinflipGui.CLOSE -> GachaGuiItems.closeToHub(coinflip.plugin(), player);
            case CoinflipGui.BACK -> GachaGuiItems.run(coinflip.plugin(), player, "casino");
            case CoinflipGui.SOLO_HEADS -> {
                long minor = BlackjackMath.majorToMinor(holder.stake, coinflip.service().scale());
                coinflip.service().playSolo(player, true, minor);
            }
            case CoinflipGui.SOLO_TAILS -> {
                long minor = BlackjackMath.majorToMinor(holder.stake, coinflip.service().scale());
                coinflip.service().playSolo(player, false, minor);
            }
            case CoinflipGui.ACCEPT -> GachaGuiItems.run(coinflip.plugin(), player, "coinflip accept");
            case CoinflipGui.DENY -> GachaGuiItems.run(coinflip.plugin(), player, "coinflip deny");
            default -> {
                if (action.startsWith(CoinflipGui.STAKE_PREFIX)) {
                    holder.stake = action.substring(CoinflipGui.STAKE_PREFIX.length());
                    coinflip.refresh(player, holder);
                } else if (action.startsWith(CoinflipGui.PLAYER_PREFIX)) {
                    String name = action.substring(CoinflipGui.PLAYER_PREFIX.length());
                    GachaGuiItems.run(coinflip.plugin(), player, "coinflip " + name + " " + holder.stake);
                }
            }
        }
    }
}
