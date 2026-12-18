package dev.fugu.villager;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Resets fixed-trader stock at 02:00 JST, on chunk load, and via admin restock. */
public final class TraderRestockService implements Listener {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final long CHECK_TICKS = 20L * 60L * 5L;

    private final JavaPlugin plugin;
    private final TraderKeys keys;
    private final TraderSpawnService spawn;
    private final TraderCatalog catalog;
    private BukkitTask task;

    public TraderRestockService(JavaPlugin plugin, TraderKeys keys, TraderSpawnService spawn) {
        this(plugin, keys, spawn, null);
    }

    public TraderRestockService(
            JavaPlugin plugin, TraderKeys keys, TraderSpawnService spawn, TraderCatalog catalog) {
        this.plugin = plugin;
        this.keys = keys;
        this.spawn = spawn;
        this.catalog = catalog;
    }

    public void start() {
        stop();
        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> restockAll(), 20L * 10L, CHECK_TICKS);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    public int restockAll() {
        return restockAll(false);
    }

    public int restockAll(boolean force) {
        String today = dayKey(Instant.now());
        if (force && catalog != null) {
            catalog.resetGlobalStock(null, today);
        }
        int changed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Villager villager : world.getEntitiesByClass(Villager.class)) {
                if (restock(villager, force)) {
                    changed++;
                }
            }
        }
        return changed;
    }

    public boolean restock(Villager villager, boolean force) {
        String id = keys.traderId(villager);
        if (id == null) {
            return false;
        }
        String today = dayKey(Instant.now());
        String stored = keys.restockDay(villager);
        if (!force && today.equals(stored)) {
            return false;
        }
        List<MerchantRecipe> recipes = new ArrayList<>(villager.getRecipes());
        for (MerchantRecipe recipe : recipes) {
            recipe.setUses(0);
        }
        villager.setRecipes(recipes);
        keys.restockDay(villager, today);
        return true;
    }

    // B-238 §5.1: applyLoaded updates the guidance location cache only for registry-matched
    // NPCs (see TraderSpawnService.recordLocation); restock itself is ordinary trade upkeep.
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        for (var entity : event.getChunk().getEntities()) {
            if (entity instanceof Villager villager) {
                spawn.applyLoaded(villager);
                restock(villager, false);
            }
        }
    }

    /** Tokyo date with the 02:00 boundary. */
    public static String dayKey(Instant instant) {
        ZonedDateTime tokyo = instant.atZone(TOKYO);
        if (tokyo.getHour() < 2) {
            tokyo = tokyo.minusDays(1);
        }
        return tokyo.toLocalDate().toString();
    }
}
