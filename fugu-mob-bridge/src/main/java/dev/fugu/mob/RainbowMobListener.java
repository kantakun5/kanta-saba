package dev.fugu.mob;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.world.ChunkLoadEvent;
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

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!config.enabled() || !config.rainbowEnabled()) {
            return;
        }
        rainbow.reattachEntities(Arrays.asList(event.getChunk().getEntities()));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (!config.enabled() || !config.rainbowEnabled()) {
            return;
        }
        LivingEntity mob = event.getEntity();
        if (!rainbow.isRainbowMob(mob)) {
            return;
        }
        rainbow.onDeath(mob);
        Player killer = drop.resolveKiller(mob);
        if (killer == null) {
            return;
        }
        drop.deliverTickets(killer);
    }

    void shutdown() {
        rainbow.shutdown();
    }
}
