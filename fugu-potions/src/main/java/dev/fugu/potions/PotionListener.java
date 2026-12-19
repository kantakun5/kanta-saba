package dev.fugu.potions;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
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
        if (kind.isBossPrep() && !service.isBossPotionsEnabled()) {
            event.setCancelled(true);
            player.sendMessage(PotionFeedback.chat("王殺しの霊薬は現在無効化されています"));
            return;
        }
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
        boolean concentrated = service.items().isConcentrated(item);
        service.drink(event.getPlayer(), kind, concentrated);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = playerAttacker(event.getDamager());
        boolean dealt = attacker != null && service.active(attacker, PotionKind.DEALT_UP);
        boolean taken = event.getEntity() instanceof Player victim && service.active(victim, PotionKind.TAKEN_UP);
        if (!dealt && !taken) {
            return;
        }
        boolean boss = isBossVictim(event.getEntity());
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

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        service.onInteract(event);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExpChange(PlayerExpChangeEvent event) {
        service.onExpChange(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onTempIceBreak(BlockBreakEvent event) {
        service.onTempIceBreak(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onTempIceFade(BlockFadeEvent event) {
        service.onTempIceFade(event);
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent event) {
        service.onChunkUnload(event);
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        service.onEntitiesLoad(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTempIcePistonExtend(BlockPistonExtendEvent event) {
        service.onTempIcePistonExtend(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTempIcePistonRetract(BlockPistonRetractEvent event) {
        service.onTempIcePistonRetract(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTempIceBlockExplode(BlockExplodeEvent event) {
        service.onTempIceBlockExplode(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onTempIceEntityExplode(EntityExplodeEvent event) {
        service.onTempIceEntityExplode(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (service.isOwnedDecoy(event.getRightClicked())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onDecoyDamage(EntityDamageEvent event) {
        if (service.isOwnedDecoy(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onDecoyPortal(EntityPortalEvent event) {
        if (service.isOwnedDecoy(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDecoyDeath(EntityDeathEvent event) {
        if (service.isOwnedDecoy(event.getEntity())) {
            event.getDrops().clear();
            event.setDroppedExp(0);
        }
    }

    @EventHandler
    public void onTickEnd(ServerTickEndEvent event) {
        service.slipTick();
    }

    /**
     * B-257 (G5-M34-05/B222-D163): 与ダメ増のボス上限（1.2）の対象はハントのみでなく
     * 同一モジュールのボス契約 {@link BossSignals#isAnyBoss}（レイドボス/ミニボス/柱・
     * バニラ4大ボス含む）に合わせる。王殺し霊薬の厳格判定（BossPrepTarget）は別契約。
     */
    static boolean isBossVictim(Entity entity) {
        return BossSignals.isAnyBoss(entity);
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
