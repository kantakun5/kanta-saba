package dev.fugu.playerux;

import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Handles Sneak + right-click pet interactions (contract taming, treat feeding, 27-slot gear UI)
 * and Sneak + F dismount for carried/backpack pets.
 */
public final class PetInteractListener implements Listener {
    private final PetGearGui gui;
    private final PetGearTexts texts;
    private final PetRpgService rpgService;
    private final PetGearKeys keys;
    private final PetCompanionBridge bridge;

    public PetInteractListener(PetGearGui gui, PetGearTexts texts) {
        this(gui, texts, null, null, null);
    }

    public PetInteractListener(
            PetGearGui gui,
            PetGearTexts texts,
            PetRpgService rpgService,
            PetGearKeys keys,
            PetCompanionBridge bridge) {
        this.gui = gui;
        this.texts = texts;
        this.rpgService = rpgService;
        this.keys = keys;
        this.bridge = bridge;
    }

    private boolean isLedgerBlocked() {
        return rpgService != null && !rpgService.isLedgerWritable();
    }

    private void sendLedgerBlocked(Player player) {
        player.sendMessage(
                PetGearTexts.plain(PetRpgService.LEDGER_BLOCKED_MESSAGE, NamedTextColor.RED));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        Entity clicked = event.getRightClicked();
        NamespacedKey ownerKey = keys != null ? keys.petOwner : null;
        if (clicked instanceof AbstractHorse || PetSpecies.isHorseFamily(clicked.getType())) {
            if (PetOwnership.isOwnedBy(clicked, player.getUniqueId(), ownerKey)) {
                player.sendMessage(texts.horseExcluded());
            }
            return;
        }
        if (!PetSpecies.canHaveGear(clicked.getType(), clicked instanceof Tameable)) {
            return;
        }

        ItemStack hand = player.getInventory().getItemInMainHand();
        // Contract taming fallback for Allay, Axolotl, and Tropical Fish
        if (rpgService != null
                && PetSpecies.isContractPet(clicked.getType())
                && !PetOwnership.isOwnedByAnyone(clicked, ownerKey)
                && PetSpecies.isContractTameMaterial(clicked.getType(), hand.getType())) {
            if (isLedgerBlocked()) {
                event.setCancelled(true);
                sendLedgerBlocked(player);
                return;
            }
            if (rpgService.tryContractTame(player, clicked, hand)) {
                event.setCancelled(true);
                if (bridge != null) {
                    bridge.notifyOwnerUpdated(player.getUniqueId());
                }
            }
            return;
        }

        if (!PetOwnership.isOwnedBy(clicked, player.getUniqueId(), ownerKey)) {
            if (PetOwnership.isOwnedByAnyone(clicked, ownerKey)) {
                event.setCancelled(true);
                player.sendMessage(texts.notOwner());
            }
            return;
        }

        if (emptyHand(hand)) {
            if (!player.hasPermission("fugu.pet.use")) {
                event.setCancelled(true);
                player.sendMessage(texts.noPermission());
                return;
            }
            event.setCancelled(true);
            if (rpgService != null && clicked instanceof LivingEntity living) {
                PetRecord rec = rpgService.ensureRegistered(living, player.getUniqueId());
                if (rec != null && rec.archived()) {
                    var unarch = rpgService.unarchivePet(player, rec.petId());
                    if (unarch.success()) {
                        player.sendMessage(PetGearTexts.plain(
                                rec.name() + " を非表示から一覧に再表示しました",
                                NamedTextColor.AQUA));
                        if (bridge != null) {
                            bridge.notifyOwnerUpdated(player.getUniqueId());
                            bridge.pushHudNow(player);
                        }
                    } else if (!unarch.message().isBlank()) {
                        player.sendMessage(PetGearTexts.plain(unarch.message(), NamedTextColor.YELLOW));
                    }
                }
            }
            gui.open(player, clicked);
            return;
        }

        if (rpgService != null && PetSpecies.isTreatMaterial(clicked.getType(), hand.getType())) {
            if (!player.hasPermission("fugu.pet.use")) {
                event.setCancelled(true);
                player.sendMessage(texts.noPermission());
                return;
            }
            event.setCancelled(true);
            if (isLedgerBlocked()) {
                sendLedgerBlocked(player);
                return;
            }
            if (clicked instanceof LivingEntity living) {
                rpgService.ensureRegistered(living, player.getUniqueId());
            }
            var res = rpgService.feedTreat(player, clicked.getUniqueId());
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
            if (bridge != null) {
                bridge.notifyOwnerUpdated(player.getUniqueId());
                bridge.pushHudNow(player);
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (!player.isSneaking()) {
            return;
        }
        NamespacedKey ownerKey = keys != null ? keys.petOwner : null;
        boolean hasPetPassenger = false;
        for (Entity passenger : player.getPassengers()) {
            if (isPetPassenger(passenger, player.getUniqueId(), ownerKey)) {
                hasPetPassenger = true;
                break;
            }
        }
        boolean hasBackpack = rpgService != null && rpgService.visuals().backpackPetOf(player.getUniqueId()) != null;
        if (!hasPetPassenger && !hasBackpack) {
            return;
        }
        event.setCancelled(true);
        if (isLedgerBlocked()) {
            sendLedgerBlocked(player);
            return;
        }
        if (rpgService != null) {
            var res = rpgService.dismountAll(player);
            player.sendMessage(PetGearTexts.plain(res.message(), NamedTextColor.WHITE));
            if (bridge != null) {
                bridge.notifyOwnerUpdated(player.getUniqueId());
                bridge.pushHudNow(player);
            }
        } else {
            for (Entity passenger : List.copyOf(player.getPassengers())) {
                if (isPetPassenger(passenger, player.getUniqueId(), ownerKey)) {
                    player.removePassenger(passenger);
                }
            }
            player.sendMessage(texts.dismounted());
        }
        gui.refreshOpenCarry(player);
    }

    private static boolean emptyHand(ItemStack item) {
        return item == null || item.isEmpty();
    }

    private static boolean isPetPassenger(Entity entity, UUID ownerId, NamespacedKey ownerKey) {
        if (entity == null) {
            return false;
        }
        if (PetOwnership.isOwnedBy(entity, ownerId, ownerKey)) {
            return true;
        }
        return entity instanceof Tameable || entity instanceof Fox || PetSpecies.isSupportedPet(entity.getType());
    }
}
