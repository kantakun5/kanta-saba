package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

final class EffectListener implements Listener {
    private final AffixItems items;
    private final CraftTables tables;
    private final CraftKeys keys;

    EffectListener(AffixItems items) {
        this(items, CraftTables.defaults(), null);
    }

    EffectListener(AffixItems items, CraftTables tables, CraftKeys keys) {
        this.items = items;
        this.tables = tables == null ? CraftTables.defaults() : tables;
        this.keys = keys;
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
        AffixRecord record = items.read(event.getBow());
        int attackPercent = AffixEffects.percent(record, AffixKind.ATTACK);
        if (attackPercent > 0) {
            arrow.setDamage(AffixEffects.scaledProjectileDamage(arrow.getDamage(), attackPercent));
        }
        if (keys != null) {
            int critPercent = AffixEffects.percent(record, AffixKind.CRIT);
            if (critPercent > 0) {
                arrow.getPersistentDataContainer().set(keys.arrowCrit, PersistentDataType.INTEGER, critPercent);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDefense(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        double damage = event.getDamage();
        if (damage <= 0.0) {
            return;
        }
        if (AffixEffects.isDefenseExcludedCause(event.getCause().name())) {
            return;
        }
        ItemStack[] armor = player.getInventory().getArmorContents();
        if (armor == null || armor.length == 0) {
            return;
        }
        ArrayList<AffixRecord> records = new ArrayList<>(armor.length);
        for (ItemStack piece : armor) {
            AffixRecord record = items.read(piece);
            if (record != null) {
                records.add(record);
            }
        }
        int totalPercent = AffixEffects.totalDefensePercent(records, tables.defenseMaxPercent());
        double reduced = AffixEffects.reducedDefenseDamage(damage, totalPercent);
        if (reduced < damage) {
            event.setDamage(reduced);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrit(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        double damage = event.getDamage();
        if (damage <= 0.0) {
            return;
        }
        Player attacker = null;
        int critPercent = 0;
        if (event.getDamager() instanceof Player player) {
            if (!AffixEffects.isMeleeCritCause(event.getCause().name())) {
                return;
            }
            ItemStack weapon = player.getInventory().getItemInMainHand();
            GearKind gear =
                    weapon == null || weapon.getType().isAir()
                            ? GearKind.OTHER
                            : GearKind.fromMaterialName(weapon.getType().name());
            if (!AffixEffects.isMeleeCritGear(gear)) {
                return;
            }
            attacker = player;
            critPercent = AffixEffects.percent(items.read(weapon), AffixKind.CRIT);
        } else if (event.getDamager() instanceof AbstractArrow arrow
                && arrow.getShooter() instanceof Player shooter) {
            attacker = shooter;
            if (keys != null) {
                PersistentDataContainer pdc = arrow.getPersistentDataContainer();
                if (pdc.has(keys.arrowCrit, PersistentDataType.INTEGER)) {
                    Integer stored = pdc.get(keys.arrowCrit, PersistentDataType.INTEGER);
                    critPercent = stored == null ? 0 : stored;
                }
            }
        }
        if (attacker == null || critPercent <= 0 || victim.equals(attacker)) {
            return;
        }
        if (!AffixEffects.critProcs(critPercent, ThreadLocalRandom.current().nextDouble())) {
            return;
        }
        double scaled = AffixEffects.scaledCritDamage(damage, tables.critDamageMultiplier());
        if (scaled > damage) {
            event.setDamage(scaled);
        }
        if (tables.feedbackEnabled()) {
            try {
                Location hitLoc = victim.getLocation().add(0.0, 1.0, 0.0);
                victim.getWorld().spawnParticle(Particle.CRIT, hitLoc, 8, 0.25, 0.25, 0.25, 0.1);
                if (attacker.getWorld().equals(victim.getWorld())) {
                    attacker.playSound(hitLoc, Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.7f, 1.2f);
                }
            } catch (Throwable ex) {
                // crit feedback must not break damage handling
            }
        }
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
