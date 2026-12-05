package dev.fugu.rpg;

import java.util.function.BooleanSupplier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;

/** Triggers ATK06/07 directional melee assists on swing. */
public final class AttackDirectionalReachListener implements Listener {
    private final AttackDirectionalReach directional;
    private final BooleanSupplier delegatedSupplier;

    public AttackDirectionalReachListener(AttackDirectionalReach directional) {
        this(directional, () -> false);
    }

    public AttackDirectionalReachListener(
            AttackDirectionalReach directional, BooleanSupplier delegatedSupplier) {
        this.directional = directional;
        this.delegatedSupplier = delegatedSupplier == null ? () -> false : delegatedSupplier;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action a = event.getAction();
        if (a != Action.LEFT_CLICK_AIR && a != Action.LEFT_CLICK_BLOCK) {
            return;
        }
        directional.trySwing(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAnimate(PlayerAnimationEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        if (event.getAnimationType() != PlayerAnimationType.ARM_SWING) {
            return;
        }
        Player player = event.getPlayer();
        // Interact already covers most cases; animation helps when looking at entities
        // slightly out of vanilla range (no interact target).
        directional.trySwing(player);
    }
}
