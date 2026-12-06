package dev.fugu.playerux;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Handles clicks, durable upgrade transactions, and refund recovery for {@link DeathKeepUpgradeGui}. */
public final class DeathKeepUpgradeListener implements Listener {
    private final FuguPlayerUxPlugin plugin;
    private final DeathKeepUpgradeStore upgradeStore;
    private final DeathKeepUpgradeGui upgradeGui;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui deathKeepGui;
    private final EconomyClient economy;
    private final UpgradeTransactionStore txStore;
    private final PetUpgradeStore petUpgradeStore;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    public DeathKeepUpgradeListener(
            FuguPlayerUxPlugin plugin,
            DeathKeepUpgradeStore upgradeStore,
            DeathKeepUpgradeGui upgradeGui,
            DeathEscrowStore escrowStore,
            DeathKeepGui deathKeepGui,
            EconomyClient economy,
            UpgradeTransactionStore txStore) {
        this(plugin, upgradeStore, upgradeGui, escrowStore, deathKeepGui, economy, txStore, null);
    }

    public DeathKeepUpgradeListener(
            FuguPlayerUxPlugin plugin,
            DeathKeepUpgradeStore upgradeStore,
            DeathKeepUpgradeGui upgradeGui,
            DeathEscrowStore escrowStore,
            DeathKeepGui deathKeepGui,
            EconomyClient economy,
            UpgradeTransactionStore txStore,
            PetUpgradeStore petUpgradeStore) {
        this.plugin = plugin;
        this.upgradeStore = upgradeStore;
        this.upgradeGui = upgradeGui;
        this.escrowStore = escrowStore;
        this.deathKeepGui = deathKeepGui;
        this.economy = economy;
        this.txStore = txStore;
        this.petUpgradeStore = petUpgradeStore;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (txStore != null && event.getPlayer() != null) {
            UUID playerId = event.getPlayer().getUniqueId();
            txStore.reconcileAppliedChargesFor(playerId, upgradeStore, petUpgradeStore);
            txStore.sweepPendingRefundsFor(playerId, economy, plugin.treasuryUuid(), plugin);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof DeathKeepUpgradeGui.Holder)) {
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
        if (!(top.getHolder() instanceof DeathKeepUpgradeGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) {
            return;
        }
        String action = upgradeGui.readAction(clicked);
        if ("back".equals(action)) {
            if (holder.fromDeathKeepGui() && escrowStore != null && deathKeepGui != null) {
                var open = escrowStore.openFor(player.getUniqueId());
                if (open.isPresent()) {
                    deathKeepGui.open(player, open.get());
                    return;
                }
            }
            player.closeInventory();
            return;
        }
        if (!"upgrade".equals(action)) {
            return;
        }
        DeathKeepUpgradeType type = upgradeGui.readType(clicked);
        if (type == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!inFlight.add(playerId)) {
            player.sendMessage(Component.text("強化処理中です。少々お待ちください", NamedTextColor.YELLOW));
            return;
        }
        UUID treasuryUuid = plugin.treasuryUuid();
        if (txStore.hasPendingRefund(playerId)) {
            inFlight.remove(playerId);
            player.sendMessage(Component.text(
                    "返金保留中の取引があるため新規強化を実行できません。返金を再試行します",
                    NamedTextColor.YELLOW));
            txStore.sweepPendingRefundsFor(playerId, economy, treasuryUuid, plugin);
            return;
        }
        DeathKeepUpgradeConfig config = upgradeStore.config();
        int currentLv = upgradeStore.get(playerId).level(type);
        long cost = config.costForNextLevel(type, currentLv);
        Optional<UpgradeTransactionStore.UpgradeTx> existing = txStore.pendingChargeFor(playerId);
        final UpgradeTransactionStore.UpgradeTx tx;
        if (existing.isPresent()) {
            UpgradeTransactionStore.UpgradeTx pending = existing.get();
            if (txStore.isChargeAlreadyApplied(pending, upgradeStore, petUpgradeStore)) {
                boolean healed = txStore.completeCharge(pending.txId());
                inFlight.remove(playerId);
                if (healed) {
                    player.sendMessage(Component.text(
                            "前回の強化完了記録を整理しました。続けて強化できます", NamedTextColor.GREEN));
                    refreshIfOpen(player, holder, top);
                } else {
                    player.sendMessage(Component.text(
                            "取引記録の整理に失敗しました。しばらくしてから再度お試しください",
                            NamedTextColor.YELLOW));
                }
                return;
            }
            if (!pending.matchesTarget(
                    UpgradeTransactionStore.Kind.DEATHKEEP,
                    null,
                    type.name(),
                    currentLv,
                    currentLv + 1,
                    cost)) {
                inFlight.remove(playerId);
                player.sendMessage(Component.text(
                        "未確定の強化決済が残っています。同じ強化をもう一度押して確認してください",
                        NamedTextColor.YELLOW));
                return;
            }
            tx = pending;
        } else {
            if (currentLv >= config.maxLevel(type)) {
                inFlight.remove(playerId);
                player.sendMessage(Component.text(
                        type.displayName() + " はすでに最大レベルです", NamedTextColor.GREEN));
                refreshIfOpen(player, holder, top);
                return;
            }
            if (cost <= 0L) {
                inFlight.remove(playerId);
                return;
            }
            tx = txStore.recordPendingCharge(
                    UpgradeTransactionStore.Kind.DEATHKEEP,
                    playerId,
                    null,
                    type.name(),
                    currentLv,
                    currentLv + 1,
                    cost);
            if (tx == null) {
                inFlight.remove(playerId);
                player.sendMessage(Component.text(
                        "強化トランザクションの保存に失敗したため決済を開始しませんでした",
                        NamedTextColor.RED));
                return;
            }
        }
        economy.chargeWithOutcomeAsync(
                playerId,
                treasuryUuid,
                tx.costMinor(),
                tx.reason(),
                tx.idem(),
                outcome -> {
                    inFlight.remove(playerId);
                    if (outcome == EconomyClient.ChargeOutcome.DEFINITELY_REJECTED) {
                        txStore.completeCharge(tx.txId());
                        FuguPlayerUxPlugin.syncMessage(
                                plugin, playerId, "§cふぐコインが足りないか、決済に失敗しました");
                        return;
                    }
                    if (outcome != EconomyClient.ChargeOutcome.CHARGED) {
                        FuguPlayerUxPlugin.syncMessage(
                                plugin,
                                playerId,
                                "§e決済結果が未確定です。同じ強化をもう一度クリックすると二重課金なしで安全に再確認します");
                        return;
                    }
                    int latestLv = upgradeStore.get(playerId).level(type);
                    if (latestLv >= config.maxLevel(type)) {
                        UpgradeTransactionStore.UpgradeTx refundTx =
                                txStore.transitionToPendingRefund(tx.txId());
                        txStore.attemptRefund(
                                refundTx, economy, treasuryUuid, plugin, "すでに最大レベルだったため");
                        return;
                    }
                    int newLv = latestLv + 1;
                    if (!upgradeStore.setLevel(playerId, type, newLv)) {
                        UpgradeTransactionStore.UpgradeTx refundTx =
                                txStore.transitionToPendingRefund(tx.txId());
                        txStore.attemptRefund(
                                refundTx, economy, treasuryUuid, plugin, "強化データの保存に失敗したため");
                        return;
                    }
                    boolean completed = txStore.completeCharge(tx.txId());
                    Player online = Bukkit.getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        if (completed) {
                            if (online.getLocation() != null) {
                                online.playSound(
                                        online.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.3f);
                            }
                            online.sendMessage(
                                    "§aデスキープ強化「" + type.displayName() + "」を Lv." + newLv + " に強化しました！");
                        } else {
                            online.sendMessage(
                                    "§e強化は反映済みですが、取引記録の完了保存に失敗しました。再試行または再ログインで自動整理されます");
                        }
                        refreshIfOpen(online, holder, holder.getInventory());
                    }
                });
    }

    private void refreshIfOpen(Player player, DeathKeepUpgradeGui.Holder holder, Inventory inventory) {
        if (upgradeGui == null || player == null || holder == null || inventory == null) {
            return;
        }
        var open = player.getOpenInventory();
        if (open != null && open.getTopInventory() != null && open.getTopInventory().getHolder() == holder) {
            upgradeGui.refresh(player, holder, inventory);
        }
    }
}
