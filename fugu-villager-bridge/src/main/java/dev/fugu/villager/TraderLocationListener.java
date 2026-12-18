package dev.fugu.villager;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.world.EntitiesLoadEvent;

/**
 * Keeps {@link TraderLocationStore} synchronized when fixed traders load or teleport. The
 * location store is a guidance-coordinate cache only (B-238 design §5.1): when an authority
 * store is wired, coordinates are recorded solely for NPCs matching the authoritative registry
 * row — observed villagers are never auto-promoted into authority.
 */
public final class TraderLocationListener implements Listener {
    private final TraderKeys keys;
    private final TraderLocationStore store;
    private volatile TraderAuthorityStore authorityStore;

    public TraderLocationListener(TraderKeys keys, TraderLocationStore store) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.store = Objects.requireNonNull(store, "store");
    }

    public void setAuthorityStore(TraderAuthorityStore authorityStore) {
        this.authorityStore = authorityStore;
    }

    private boolean isAuthorityMatch(String traderId, Entity entity) {
        TraderAuthorityStore authority = authorityStore;
        return authority != null && authority.isActiveMatch(traderId, entity.getUniqueId());
    }

    /**
     * Fail-closed authority gate (design §5.1): without a wired authority store no coordinate is
     * ever cached, and with one only an active registry match qualifies. Pure for unit tests.
     */
    static boolean isAuthorityMatch(TraderAuthorityStore authority, String traderId, java.util.UUID entityUuid) {
        return authority != null && authority.isActiveMatch(traderId, entityUuid);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        long nowMs = System.currentTimeMillis();
        for (Entity entity : event.getEntities()) {
            if (!(entity instanceof Villager villager)) {
                continue;
            }
            String traderId = keys.traderId(villager);
            if (traderId == null || traderId.isBlank() || !isAuthorityMatch(traderId, villager)) {
                continue;
            }
            Location loc = villager.getLocation();
            World world = loc.getWorld();
            if (world == null) {
                continue;
            }
            store.upsert(
                    traderId,
                    world.getName(),
                    loc.getX(),
                    loc.getY(),
                    loc.getZ(),
                    villager.getUniqueId(),
                    nowMs);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityTeleport(EntityTeleportEvent event) {
        if (!(event.getEntity() instanceof Villager villager)) {
            return;
        }
        String traderId = keys.traderId(villager);
        if (traderId == null || traderId.isBlank() || !isAuthorityMatch(traderId, villager)) {
            return;
        }
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        World world = to.getWorld();
        if (world == null) {
            return;
        }
        store.upsert(
                traderId,
                world.getName(),
                to.getX(),
                to.getY(),
                to.getZ(),
                villager.getUniqueId(),
                System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveEvent event) {
        if (event == null || event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        if (!(event.getEntity() instanceof Villager villager)) {
            return;
        }
        String traderId = keys.traderId(villager);
        if (traderId == null || traderId.isBlank()) {
            return;
        }
        store.removeByEntityUuid(villager.getUniqueId());
    }
}
