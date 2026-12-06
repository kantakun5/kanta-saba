package dev.fugu.mob;

import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaPendingStore;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 0.0001% natural spawn tier with RGB visuals, かんたもりもり drops, and RGB Koma Battles. */
public final class RainbowMobListener implements Listener {
    private final MobBridgeConfig config;
    private final RainbowMobHandler rainbow;
    private final RainbowMobDrop drop;

    public RainbowMobListener(
            MobBridgeConfig config,
            RainbowMobHandler rainbow,
            JavaPlugin plugin,
            KomaBattleService komaService,
            KomaRewardDeliverer deliverer,
            KomaPendingStore pendingStore) {
        this.config = config;
        this.rainbow = rainbow;
        this.drop =
                new RainbowMobDrop(
                        config, rainbow, plugin, komaService, deliverer, pendingStore);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (!config.enabled() || !config.rainbowEnabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Monster monster)) {
            return;
        }
        if (!MobSpawnFilters.eligibleMonster(
                event,
                monster,
                rainbow.rainbowKey(),
                RainbowMobHandler.TAG,
                config.skipScoreboardTags())) {
            return;
        }
        if (ThreadLocalRandom.current().nextDouble() >= config.rainbowChance()) {
            return;
        }
        rainbow.apply(monster);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!config.enabled() || !config.rainbowEnabled()) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity mob)
                || !mob.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return;
        }
        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile proj
                && proj.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker == null || !isDropEligibleGameMode(attacker.getGameMode())) {
            return;
        }
        drop.recordDamage(
                mob.getUniqueId(), attacker.getUniqueId(), attacker.getName(), event.getFinalDamage());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (!config.enabled() || !config.rainbowEnabled()) {
            return;
        }
        LivingEntity mob = event.getEntity();
        if (!mob.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return;
        }
        rainbow.onDeath(mob);
        Player killer = drop.resolveKiller(mob);
        AttributeInstance maxHpAttr = mob.getAttribute(Attribute.MAX_HEALTH);
        double maxHp = maxHpAttr != null ? maxHpAttr.getValue() : 20.0;
        drop.handleDeath(mob, maxHp, killer);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD
                || event.getCause() == EntityRemoveEvent.Cause.DEATH) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity mob)
                || !mob.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return;
        }
        drop.removeMob(mob.getUniqueId());
    }

    static boolean isDropEligibleGameMode(GameMode mode) {
        return mode != null && mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
    }

    void shutdown() {
        drop.clearLedger();
        rainbow.shutdown();
    }
}
