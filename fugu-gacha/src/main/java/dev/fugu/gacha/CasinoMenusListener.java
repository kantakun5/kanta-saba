package dev.fugu.gacha;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;

/** Handles clicks and blocks item theft in {@link CasinoHubGui}, {@link CrashGui}, and {@link RouletteGui}. */
public final class CasinoMenusListener implements Listener {
    private final CasinoHubGui hubGui;
    private final CrashGui crashGui;
    private final RouletteGui rouletteGui;
    private final BlackjackGui blackjackGui;
    private final CoinflipGui coinflipGui;
    private final CrashService crashService;
    private final RouletteService rouletteService;
    private final SlotService slotService;
    private final CasinoCompanionBridge bridge;
    private final CasinoCommand casinoCommand;

    public CasinoMenusListener(
            CasinoHubGui hubGui,
            CrashGui crashGui,
            RouletteGui rouletteGui,
            BlackjackGui blackjackGui,
            CoinflipGui coinflipGui,
            CrashService crashService,
            RouletteService rouletteService,
            SlotService slotService,
            CasinoCompanionBridge bridge,
            CasinoCommand casinoCommand) {
        this.hubGui = hubGui;
        this.crashGui = crashGui;
        this.rouletteGui = rouletteGui;
        this.blackjackGui = blackjackGui;
        this.coinflipGui = coinflipGui;
        this.crashService = crashService;
        this.rouletteService = rouletteService;
        this.slotService = slotService;
        this.bridge = bridge;
        this.casinoCommand = casinoCommand;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof CasinoHubGui.Holder)
                && !(holder instanceof CrashGui.Holder)
                && !(holder instanceof RouletteGui.Holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (holder instanceof CasinoHubGui.Holder) {
            handleHub(player, hubGui.readAction(event.getCurrentItem()));
        } else if (holder instanceof CrashGui.Holder) {
            handleCrash(player, crashGui.readAction(event.getCurrentItem()));
        } else {
            handleRoulette(player, (RouletteGui.Holder) holder, rouletteGui.readAction(event.getCurrentItem()));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof CasinoHubGui.Holder
                || holder instanceof CrashGui.Holder
                || holder instanceof RouletteGui.Holder) {
            event.setCancelled(true);
        }
    }

    private void handleHub(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        if (CasinoHubGui.CLOSE.equals(action)) {
            player.closeInventory();
            return;
        }
        if (CasinoHubGui.BACK_MENU.equals(action)) {
            GachaGuiItems.closeToHub(hubGui.plugin(), player);
            return;
        }
        if (CasinoHubGui.STATS.equals(action)) {
            casinoCommand.sendStats(player);
            return;
        }
        if (action.startsWith(CasinoHubGui.BET_PREFIX)) {
            long bet = parseLong(action.substring(CasinoHubGui.BET_PREFIX.length()), 10_000L);
            bridge.setSelectedBetMinor(player.getUniqueId(), bet);
            hubGui.refresh(player);
            return;
        }
        switch (action) {
            case CasinoHubGui.GAME_CRASH -> openNextTick(player, () -> crashGui.open(player));
            case CasinoHubGui.GAME_ROULETTE -> openNextTick(player, () -> rouletteGui.open(player));
            case CasinoHubGui.GAME_BLACKJACK -> openNextTick(player, () -> blackjackGui.open(player));
            case CasinoHubGui.GAME_COINFLIP -> openNextTick(player, () -> coinflipGui.open(player));
            case CasinoHubGui.GAME_SLOT -> {
                long bet = bridge.selectedBetMinor(player.getUniqueId());
                String amt = BlackjackMath.formatMinor(bet, slotService.scale());
                player.closeInventory();
                openNextTick(player, () -> slotService.spin(player, amt));
            }
            default -> {}
        }
    }

    private void handleCrash(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        if (CrashGui.CLOSE.equals(action)) {
            player.closeInventory();
            return;
        }
        if (CrashGui.BACK.equals(action)) {
            openNextTick(player, () -> hubGui.open(player));
            return;
        }
        if (CrashGui.LAUNCH.equals(action)) {
            long bet = bridge.selectedBetMinor(player.getUniqueId());
            int auto = crashService.autoCashoutBps(player.getUniqueId());
            crashService.startRound(player, bet, auto);
            return;
        }
        if (CrashGui.CASHOUT.equals(action)) {
            crashService.cashout(player);
            return;
        }
        if (action.startsWith(CrashGui.BET_PREFIX)) {
            long bet = parseLong(action.substring(CrashGui.BET_PREFIX.length()), 10_000L);
            bridge.setSelectedBetMinor(player.getUniqueId(), bet);
            crashGui.refresh(player);
            return;
        }
        if (action.startsWith(CrashGui.AUTO_PREFIX)) {
            int bps = (int) parseLong(action.substring(CrashGui.AUTO_PREFIX.length()), 200L);
            crashService.setAutoCashoutBps(player, bps);
            crashGui.refresh(player);
        }
    }

    private void handleRoulette(Player player, RouletteGui.Holder holder, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        GachaGuiItems.click(player);
        if (RouletteGui.CLOSE.equals(action)) {
            player.closeInventory();
            return;
        }
        if (RouletteGui.BACK.equals(action)) {
            openNextTick(player, () -> hubGui.open(player));
            return;
        }
        if (RouletteGui.NUM_DEC.equals(action)) {
            holder.straightNumber = (holder.straightNumber + 36) % 37;
            rouletteGui.refresh(player);
            return;
        }
        if (RouletteGui.NUM_INC.equals(action)) {
            holder.straightNumber = (holder.straightNumber + 1) % 37;
            rouletteGui.refresh(player);
            return;
        }
        if (action.startsWith(RouletteGui.BET_PREFIX)) {
            long bet = parseLong(action.substring(RouletteGui.BET_PREFIX.length()), 10_000L);
            bridge.setSelectedBetMinor(player.getUniqueId(), bet);
            rouletteGui.refresh(player);
            return;
        }
        if (action.startsWith(RouletteGui.SPIN_PREFIX)) {
            String rawType = action.substring(RouletteGui.SPIN_PREFIX.length());
            RouletteMath.BetType type = RouletteMath.BetType.parse(rawType);
            long bet = bridge.selectedBetMinor(player.getUniqueId());
            rouletteService.spin(player, type, holder.straightNumber, bet);
        }
    }

    private void openNextTick(Player player, Runnable task) {
        Bukkit.getScheduler()
                .runTask(
                        hubGui.plugin(),
                        () -> {
                            if (player.isOnline()) {
                                task.run();
                            }
                        });
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException ex) {
            return fallback;
        }
    }
}
