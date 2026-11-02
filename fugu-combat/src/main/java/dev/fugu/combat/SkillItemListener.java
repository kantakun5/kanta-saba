package dev.fugu.combat;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Right-click skill item casting. */
public final class SkillItemListener implements Listener {
    private final SkillService skills;
    private final SkillItemFactory itemFactory;

    public SkillItemListener(SkillService skills, SkillItemFactory itemFactory) {
        this.skills = skills;
        this.itemFactory = itemFactory;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_AIR
                && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || !itemFactory.isSkillItem(item)) {
            return;
        }
        event.setCancelled(true);
        skills.castFromItem(event.getPlayer(), item);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        ItemStack item = event.getPlayer().getInventory().getItemInMainHand();
        if (item == null || !itemFactory.isSkillItem(item)) {
            return;
        }
        event.setCancelled(true);
        skills.castFromItem(event.getPlayer(), item);
    }
}
