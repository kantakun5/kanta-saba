package dev.fugu.enchant.forge;

import dev.fugu.enchant.EnchantInputClaimAdapter;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * Opens Enchant Forge when sneaking + right-clicking a real world Anvil, locks all player item
 * mutations at {@link EventPriority#LOWEST} during charging/forging (eliminating air-click, armor
 * equip, bucket, totem, and command reroll exploits), blocks vanilla anvil interaction on actively
 * forging anvils, and commits active runs cleanly on death/teleport/quit.
 */
public final class ForgeAnvilListener implements Listener {
    private final ForgeSessionService service;
    private final ForgeCompanionBridge companionBridge;

    public ForgeAnvilListener(ForgeSessionService service, ForgeCompanionBridge companionBridge) {
        this.service = Objects.requireNonNull(service, "service");
        this.companionBridge = Objects.requireNonNull(companionBridge, "companionBridge");
    }

    /**
     * Runs at LOWEST with ignoreCancelled=false so RIGHT_CLICK_AIR / LEFT_CLICK_AIR (which Bukkit
     * marks cancelled by default via useInteractedBlock=DENY) cannot equip armor/elytra or trigger
     * air-click plugin items during the 3.8s forge window.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBusyInteract(PlayerInteractEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAnvilInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || !ForgeEligibility.isAnvilBlock(clicked.getType())) {
            return;
        }
        // Block vanilla anvil usage (and DAMAGED_ANVIL shattering) while any forge stage is active here
        if (service.isAnvilActivelyForging(clicked)) {
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) {
                player.sendMessage(Component.text("この金床は現在鍛造中です", NamedTextColor.RED));
            }
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND || !player.isSneaking()) {
            return;
        }
        claimRightClickBlock(event, clicked);
        event.setCancelled(true);
        boolean useClassic =
                service.prefersClassic(player.getUniqueId()) || !companionBridge.supportsCompanion(player);
        service.openAtAnvil(player, clicked, useClassic);
    }

    /** Records this consumed right-click in the shared input history (LinkageError-isolated). */
    private void claimRightClickBlock(PlayerInteractEvent event, Block clicked) {
        try {
            EnchantInputClaimAdapter.claimRightClickBlock(
                    event.getPlayer().getUniqueId(),
                    org.bukkit.Bukkit.getCurrentTick(),
                    clicked.getWorld().getUID(),
                    clicked.getX(),
                    clicked.getY(),
                    clicked.getZ(),
                    "FuguEnchantBridge");
        } catch (LinkageError ignored) {
            // core-api unavailable: history recording is best-effort
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        Player player = event.getPlayer();
        if (service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
            player.sendMessage(Component.text("鍛造中はアイテムをドロップできません", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onItemConsume(PlayerItemConsumeEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onItemMend(PlayerItemMendEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickupItem(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        if (event.getEntity().getShooter() instanceof Player player
                && service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onResurrect(EntityResurrectEvent event) {
        if (event.getEntity() instanceof Player player && service.isForgeBusy(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        if (service.isForgeBusy(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("鍛造中はコマンドを実行できません", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        service.onPlayerMoveAwayOrWorldChange(event.getPlayer(), event.getTo());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        service.onPlayerMoveAwayOrWorldChange(event.getPlayer(), event.getPlayer().getLocation());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        service.onPlayerDeath(event);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onQuit(PlayerQuitEvent event) {
        service.onPlayerQuit(event.getPlayer());
    }
}
