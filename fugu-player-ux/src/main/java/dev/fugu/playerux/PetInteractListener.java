package dev.fugu.playerux;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Sneak + empty-hand right-click opens pet gear. Sneak + offhand swap puts a carried pet down. */
public final class PetInteractListener implements Listener {
    private final PetGearGui gui;
    private final PetGearTexts texts;

    public PetInteractListener(PetGearGui gui, PetGearTexts texts) {
        this.gui = gui;
        this.texts = texts;
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        Entity clicked = event.getRightClicked();
        if (clicked instanceof AbstractHorse || PetSpecies.isHorseFamily(clicked.getType())) {
            if (isOwner(clicked, player.getUniqueId())) {
                player.sendMessage(texts.horseExcluded());
            }
            return;
        }
        if (!PetSpecies.canHaveGear(clicked.getType(), clicked instanceof Tameable)) {
            return;
        }
        if (!emptyHand(player)) {
            return;
        }
        if (!isOwner(clicked, player.getUniqueId())) {
            if (ownedBySomeone(clicked)) {
                event.setCancelled(true);
                player.sendMessage(texts.notOwner());
            }
            return;
        }
        if (!player.hasPermission("fugu.pet.use")) {
            event.setCancelled(true);
            player.sendMessage(texts.noPermission());
            return;
        }
        event.setCancelled(true);
        gui.open(player, clicked);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (!player.isSneaking() || player.getPassengers().isEmpty()) {
            return;
        }
        event.setCancelled(true);
        for (Entity passenger : List.copyOf(player.getPassengers())) {
            player.removePassenger(passenger);
        }
        player.sendMessage(texts.dismounted());
        gui.refreshOpenCarry(player);
    }

    private static boolean emptyHand(Player player) {
        ItemStack item = player.getInventory().getItemInMainHand();
        return item == null || item.isEmpty();
    }

    private static boolean isOwner(Entity entity, UUID actor) {
        if (entity instanceof Tameable tameable) {
            return PetOwnership.isTamedOwner(tameable.isTamed(), tameable.getOwnerUniqueId(), actor);
        }
        if (entity instanceof Fox fox) {
            return PetOwnership.isFoxOwner(idOf(fox.getFirstTrustedPlayer()), idOf(fox.getSecondTrustedPlayer()), actor);
        }
        return false;
    }

    private static boolean ownedBySomeone(Entity entity) {
        if (entity instanceof Tameable tameable) {
            return tameable.isTamed() && tameable.getOwnerUniqueId() != null;
        }
        if (entity instanceof Fox fox) {
            return fox.getFirstTrustedPlayer() != null || fox.getSecondTrustedPlayer() != null;
        }
        return false;
    }

    private static UUID idOf(org.bukkit.entity.AnimalTamer tamer) {
        return tamer == null ? null : tamer.getUniqueId();
    }
}
