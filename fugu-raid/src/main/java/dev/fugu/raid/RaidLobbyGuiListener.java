package dev.fugu.raid;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;

/** Handles clicks and prevents item removal/drags inside {@link RaidLobbyGui}. */
public final class RaidLobbyGuiListener implements Listener {
    private final RaidLobbyService lobbyService;
    private final RaidLobbyGui lobbyGui;
    private final RaidRunService runService;
    private volatile RaidStatsGui statsGui;
    private volatile RaidArtifactExchangeService exchangeService;

    public RaidLobbyGuiListener(
            RaidLobbyService lobbyService, RaidLobbyGui lobbyGui, RaidRunService runService) {
        this.lobbyService = Objects.requireNonNull(lobbyService, "lobbyService");
        this.lobbyGui = Objects.requireNonNull(lobbyGui, "lobbyGui");
        this.runService = Objects.requireNonNull(runService, "runService");
    }

    public void bindWave4Services(
            RaidStatsGui statsGui, RaidArtifactExchangeService exchangeService) {
        this.statsGui = statsGui;
        this.exchangeService = exchangeService;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        boolean isLobby = top.getHolder() instanceof RaidLobbyHolder;
        boolean isStats = top.getHolder() instanceof RaidStatsHolder;
        boolean isShowcase = top.getHolder() instanceof RaidItemShowcaseHolder;
        if (!isLobby && !isStats && !isShowcase) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getRawSlot() < 0 || event.getRawSlot() >= top.getSize()) {
            return;
        }
        String action = RaidLobbyGui.readAction(event.getCurrentItem());
        if (action == null || action.isBlank()) {
            return;
        }
        RaidLobbyGui.clickSound(player);
        dispatchAction(player, action);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof RaidLobbyHolder
                || top.getHolder() instanceof RaidStatsHolder
                || top.getHolder() instanceof RaidItemShowcaseHolder) {
            event.setCancelled(true);
        }
    }

    void dispatchAction(Player player, String action) {
        UUID uuid = player.getUniqueId();
        if ("close".equals(action)) {
            player.closeInventory();
            return;
        }
        if ("stats:open".equals(action)) {
            if (statsGui != null) {
                statsGui.open(player);
            }
            return;
        }
        if ("lobby:open".equals(action)) {
            lobbyGui.open(player);
            return;
        }
        if ("raid:sell_artifacts".equals(action)) {
            player.closeInventory();
            if (exchangeService != null) {
                exchangeService.exchangeAllExtracted(player);
            } else {
                player.sendMessage("§c換金サービスが利用できません。");
            }
            return;
        }
        if (action.startsWith("tier:")) {
            String tierName = action.substring("tier:".length());
            RaidTier tier;
            try {
                tier = RaidTier.valueOf(tierName);
            } catch (IllegalArgumentException ex) {
                return;
            }
            RaidLobbyService.ActionOutcome outcome = lobbyService.selectTier(uuid, tier);
            if (outcome == RaidLobbyService.ActionOutcome.NOT_LEADER) {
                player.sendMessage("§cパーティリーダーのみ難易度を変更できます。");
            } else if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                lobbyGui.refreshIfViewing(uuid);
            }
            return;
        }
        if ("party:create".equals(action)) {
            RaidLobbyService.ActionOutcome outcome = lobbyService.createParty(uuid);
            if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                player.sendMessage("§aレイドパーティを作成しました！");
            } else {
                player.sendMessage("§e既にパーティに参加しています。");
            }
            lobbyGui.refreshIfViewing(uuid);
            return;
        }
        if ("party:leave".equals(action)) {
            RaidLobbyService.ActionOutcome outcome = lobbyService.leaveParty(uuid);
            if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                player.sendMessage("§eパーティから離脱しました。");
            }
            lobbyGui.refreshIfViewing(uuid);
            return;
        }
        if ("party:ready".equals(action)) {
            RaidLobbyService.ActionOutcome outcome = lobbyService.toggleReady(uuid);
            if (outcome == RaidLobbyService.ActionOutcome.NOT_IN_PARTY) {
                player.sendMessage("§aソロモードは常に準備完了です。");
            }
            lobbyGui.refreshIfViewing(uuid);
            return;
        }
        if ("raid:start".equals(action)) {
            if (runService.isBusy()) {
                player.sendMessage("§c現在別のレイドランが稼働中です。参加は同一パーティメンバーのみ /raid join 可（ソロ開始ランは不可）、または終了をお待ちください。");
                lobbyGui.refreshIfViewing(uuid);
                return;
            }
            RaidParty party = lobbyService.partyOf(uuid);
            if (party == null) {
                RaidTier tier = lobbyService.preferredTier(uuid);
                player.closeInventory();
                runService.startRun(player, null, tier);
                return;
            }
            if (!party.isLeader(uuid)) {
                player.sendMessage("§cパーティリーダーのみレイドを開始できます。");
                return;
            }
            if (!party.isAllReady()) {
                player.sendMessage("§c全員が準備完了（Ready）になるまで開始できません。");
                lobbyGui.refreshIfViewing(uuid);
                return;
            }
            RaidTier tier = party.selectedTier();
            player.closeInventory();
            runService.startPartyRun(party, tier, null);
        }
    }
}
