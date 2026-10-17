package dev.fugu.potions;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.projectiles.ProjectileSource;

final class PotionListener implements Listener {
    private final PotionService service;

    PotionListener(PotionService service) {
        this.service = service;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        ItemStack item = event.getItem();
        if (item == null) {
            return;
        }
        if (item.getType() == Material.MILK_BUCKET) {
            service.clearFromMilk(event.getPlayer());
            return;
        }
        PotionKind kind = service.kindOf(item);
        if (kind == null) {
            return;
        }
        Player player = event.getPlayer();
        if (kind == PotionKind.AMPLIFY
                && !PotionLogic.amplifyDrinkAllowed(service.active(player, PotionKind.AMPLIFY), service.canAmplify(player))) {
            event.setCancelled(true);
            player.sendMessage(PotionFeedback.chat(PotionTexts.unusable(PotionKind.AMPLIFY)));
            return;
        }
        if (kind == PotionKind.GROW && !service.canGrow(player)) {
            event.setCancelled(true);
            player.sendMessage(PotionFeedback.chat(PotionTexts.unusable(PotionKind.GROW)));
            return;
        }
        service.drink(event.getPlayer(), kind);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = playerAttacker(event.getDamager());
        boolean dealt = attacker != null && service.active(attacker, PotionKind.DEALT_UP);
        boolean taken = event.getEntity() instanceof Player victim && service.active(victim, PotionKind.TAKEN_UP);
        if (!dealt && !taken) {
            return;
        }
        boolean boss = BossSignals.isHuntBoss(event.getEntity());
        event.setDamage(service.scaleDamage(event.getDamage(), dealt, boss, taken));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFall(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.FALL) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (!service.active(player, PotionKind.HIGH_GRAVITY)) {
            return;
        }
        event.setDamage(service.scaleFall(event.getDamage()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onHurt(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.SUFFOCATION) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (service.rescueGrow(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent event) {
        service.onFood(event);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        service.discard(event.getEntity());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        service.discard(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        service.discard(event.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        service.discard(event.getPlayer());
    }

    @EventHandler
    public void onTickEnd(ServerTickEndEvent event) {
        service.slipTick();
    }

    private static Player playerAttacker(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile) {
            ProjectileSource source = projectile.getShooter();
            if (source instanceof Player player) {
                return player;
            }
        }
        return null;
    }
}
