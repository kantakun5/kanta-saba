package dev.fugu.playerux;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Handles clicks, durable upgrade transactions, and refund recovery inside {@link PetUpgradeGui}. */
public final class PetUpgradeListener implements Listener {
    private final FuguPlayerUxPlugin plugin;
    private final PetUpgradeStore upgradeStore;
    private final PetUpgradeGui upgradeGui;
    private final PetGearGui gearGui;
    private final EconomyClient economy;
    private final UpgradeTransactionStore txStore;
    private final PetPickupService pickupService;
    private final DeathKeepUpgradeStore dkUpgradeStore;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    public PetUpgradeListener(
            FuguPlayerUxPlugin plugin,
            PetUpgradeStore upgradeStore,
            PetUpgradeGui upgradeGui,
            PetGearGui gearGui,
            EconomyClient economy,
            UpgradeTransactionStore txStore,
            PetPickupService pickupService) {
        this(plugin, upgradeStore, upgradeGui, gearGui, economy, txStore, pickupService, null);
    }

    public PetUpgradeListener(
            FuguPlayerUxPlugin plugin,
            PetUpgradeStore upgradeStore,
            PetUpgradeGui upgradeGui,
            PetGearGui gearGui,
            EconomyClient economy,
            UpgradeTransactionStore txStore,
            PetPickupService pickupService,
            DeathKeepUpgradeStore dkUpgradeStore) {
        this.plugin = plugin;
        this.upgradeStore = upgradeStore;
        this.upgradeGui = upgradeGui;
        this.gearGui = gearGui;
        this.economy = economy;
        this.txStore = txStore;
        this.pickupService = pickupService;
        this.dkUpgradeStore = dkUpgradeStore;
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof PetUpgradeGui.Holder)) {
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
        if (!(top.getHolder() instanceof PetUpgradeGui.Holder holder)) {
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
        if (action == null || "noop".equals(action) || "info".equals(action)) {
            return;
        }
        Entity rawPet = Bukkit.getEntity(holder.petId());
        if (!(rawPet instanceof LivingEntity pet) || pet.isDead() || !pet.isValid()) {
            player.closeInventory();
            player.sendMessage(Component.text("そのペットはもういません", NamedTextColor.RED));
            return;
        }
        if (!PetInteractListener.isOwner(pet, player.getUniqueId())) {
            player.closeInventory();
            player.sendMessage(Component.text(PetGearTexts.NOT_OWNER, NamedTextColor.RED));
            return;
        }
        if ("back".equals(action)) {
            if (gearGui != null) {
                gearGui.open(player, pet);
            } else {
                player.closeInventory();
            }
            return;
        }
        if (!"upgrade".equals(action)) {
            return;
        }
        PetUpgradeType type = upgradeGui.readType(clicked);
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
        UUID petId = pet.getUniqueId();
        PetUpgradeConfig config = upgradeStore.config();
        int currentLv = upgradeStore.level(pet, type);
        long cost = config.costForNextLevel(type, currentLv);
        Optional<UpgradeTransactionStore.UpgradeTx> existing = txStore.pendingChargeFor(playerId);
        final UpgradeTransactionStore.UpgradeTx tx;
        if (existing.isPresent()) {
            UpgradeTransactionStore.UpgradeTx pending = existing.get();
            if (txStore.isChargeAlreadyApplied(pending, dkUpgradeStore, upgradeStore)) {
                boolean healed = txStore.completeCharge(pending.txId());
                inFlight.remove(playerId);
                if (healed) {
                    player.sendMessage(Component.text(
                            "前回の強化完了記録を整理しました。続けて強化できます", NamedTextColor.GREEN));
                    refreshIfOpen(player, holder, pet, top);
                } else {
                    player.sendMessage(Component.text(
                            "取引記録の整理に失敗しました。しばらくしてから再度お試しください",
                            NamedTextColor.YELLOW));
                }
                return;
            }
            if (!pending.matchesTarget(
                    UpgradeTransactionStore.Kind.PET,
                    petId,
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
                refreshIfOpen(player, holder, pet, top);
                return;
            }
            if (cost <= 0L) {
                inFlight.remove(playerId);
                return;
            }
            tx = txStore.recordPendingCharge(
                    UpgradeTransactionStore.Kind.PET,
                    playerId,
                    petId,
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
                    Entity live = Bukkit.getEntity(petId);
                    if (!(live instanceof LivingEntity livingPet)
                            || livingPet.isDead()
                            || !livingPet.isValid()
                            || !PetInteractListener.isOwner(livingPet, playerId)) {
                        UpgradeTransactionStore.UpgradeTx refundTx =
                                txStore.transitionToPendingRefund(tx.txId());
                        txStore.attemptRefund(
                                refundTx, economy, treasuryUuid, plugin, "ペットが見つからなくなったため");
                        return;
                    }
                    int latestLv = upgradeStore.level(livingPet, type);
                    if (latestLv >= config.maxLevel(type)) {
                        UpgradeTransactionStore.UpgradeTx refundTx =
                                txStore.transitionToPendingRefund(tx.txId());
                        txStore.attemptRefund(
                                refundTx, economy, treasuryUuid, plugin, "すでに最大レベルだったため");
                        return;
                    }
                    int newLv = latestLv + 1;
                    if (!upgradeStore.setLevel(livingPet, type, newLv)) {
                        UpgradeTransactionStore.UpgradeTx refundTx =
                                txStore.transitionToPendingRefund(tx.txId());
                        txStore.attemptRefund(
                                refundTx, economy, treasuryUuid, plugin, "強化データの保存に失敗したため");
                        return;
                    }
                    upgradeStore.applyAttributes(livingPet, type == PetUpgradeType.HEALTH);
                    if (pickupService != null) {
                        pickupService.trackPet(livingPet);
                    }
                    World petWorld = livingPet.getWorld();
                    if (petWorld != null && livingPet.getLocation() != null) {
                        petWorld.spawnParticle(
                                Particle.HAPPY_VILLAGER,
                                livingPet.getLocation().clone().add(0.0d, 0.7d, 0.0d),
                                8,
                                0.35d,
                                0.35d,
                                0.35d,
                                0.0d);
                    }
                    boolean completed = txStore.completeCharge(tx.txId());
                    Player online = Bukkit.getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        if (completed) {
                            if (online.getLocation() != null) {
                                online.playSound(
                                        online.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.35f);
                            }
                            online.sendMessage(
                                    "§aペットの「" + type.displayName() + "」を Lv." + newLv + " に強化しました！");
                        } else {
                            online.sendMessage(
                                    "§e強化は反映済みですが、取引記録の完了保存に失敗しました。再試行または再ログインで自動整理されます");
                        }
                        refreshIfOpen(online, holder, livingPet, holder.getInventory());
                    }
                });
    }

    private void refreshIfOpen(
            Player player, PetUpgradeGui.Holder holder, LivingEntity pet, Inventory inventory) {
        if (upgradeGui == null || player == null || holder == null || inventory == null) {
            return;
        }
        var open = player.getOpenInventory();
        if (open != null && open.getTopInventory() != null && open.getTopInventory().getHolder() == holder) {
            upgradeGui.refresh(player, pet, inventory);
        }
    }
}
