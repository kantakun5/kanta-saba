package dev.fugu.mob;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 0.0001% natural spawn tier with RGB visuals and かんたもりもり ticket drops. */
public final class RainbowMobListener implements Listener {
    private final MobBridgeConfig config;
    private final RainbowMobHandler rainbow;
    private final RainbowMobDrop drop;

    public RainbowMobListener(MobBridgeConfig config, RainbowMobHandler rainbow, JavaPlugin plugin) {
        this.config = config;
        this.rainbow = rainbow;
        this.drop = new RainbowMobDrop(config, rainbow, plugin);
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
        if (killer == null || !isDropEligibleGameMode(killer.getGameMode())) {
            return;
        }
        drop.deliverTickets(killer);
    }

    static boolean isDropEligibleGameMode(GameMode mode) {
        return mode != null && mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
    }

    void shutdown() {
        rainbow.shutdown();
    }
}
