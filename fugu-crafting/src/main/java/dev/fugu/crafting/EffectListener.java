package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;

final class EffectListener implements Listener {
    private final AffixItems items;

    EffectListener(AffixItems items) {
        this.items = items;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        int percent = AffixEffects.percent(items.read(event.getItem()), AffixKind.DURABILITY);
        if (AffixEffects.cancelDurabilityLoss(percent, ThreadLocalRandom.current().nextDouble())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent event) {
        if (!(event.getProjectile() instanceof AbstractArrow arrow)) {
            return;
        }
        int percent = AffixEffects.percent(items.read(event.getBow()), AffixKind.ATTACK);
        if (percent <= 0) {
            return;
        }
        arrow.setDamage(AffixEffects.scaledProjectileDamage(arrow.getDamage(), percent));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFall(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.FALL) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        double damage = event.getDamage();
        if (damage <= 0.0) {
            return;
        }
        int percent = AffixEffects.percent(items.read(player.getInventory().getBoots()), AffixKind.FALL);
        double reduced = AffixEffects.reducedFallDamage(damage, percent);
        if (reduced < damage) {
            event.setDamage(reduced);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(BlockDropItemEvent event) {
        ItemStack tool = event.getPlayer().getInventory().getItemInMainHand();
        int percent = AffixEffects.percent(items.read(tool), AffixKind.LUCK);
        if (percent <= 0 || event.getItems().isEmpty()) {
            return;
        }
        BlockData blockData = event.getBlockState().getBlockData();
        if (blockData instanceof Ageable ageable
                && !OreCrops.isMatureAge(ageable.getAge(), ageable.getMaximumAge())) {
            return;
        }
        String block = event.getBlockState().getType().name();
        ArrayList<Item> drops = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        for (Item drop : event.getItems()) {
            if (drop == null || drop.getItemStack() == null || drop.getItemStack().getType().isAir()) {
                continue;
            }
            drops.add(drop);
            names.add(drop.getItemStack().getType().name());
        }
        List<Integer> candidates = AffixEffects.luckCandidates(block, names);
        if (candidates.isEmpty()) {
            return;
        }
        if (!AffixEffects.luckProcs(percent, ThreadLocalRandom.current().nextDouble())) {
            return;
        }
        Item chosen = drops.get(candidates.get(ThreadLocalRandom.current().nextInt(candidates.size())));
        ItemStack extra = chosen.getItemStack().clone();
        extra.setAmount(1);
        event.getBlock()
                .getWorld()
                .dropItemNaturally(event.getBlock().getLocation().add(0.5, 0.5, 0.5), extra);
    }
}
