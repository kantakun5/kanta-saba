package dev.fugu.jukebox.service;

import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;

import java.util.Collection;
import java.util.Objects;

/**
 * B-260b chunk load/unload recovery for mobs frozen by {@link MobHeadbangService}:
 * on load (and, via the plugin enable scan, on enable) marked mobs get their AI restored
 * and marker removed; on unload the same recovery runs before the entities are saved so a
 * normal unload does not persist {@code NoAI}. Unmarked mobs (including player-set NoAI)
 * are never touched. Delegates all marker/AI handling to the service.
 */
public final class FrozenVillagerRecoveryListener implements Listener {

    private final MobHeadbangService service;

    public FrozenVillagerRecoveryListener(MobHeadbangService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (event != null) {
            handleLoad(event.getEntities());
        }
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        if (event != null) {
            handleUnload(event.getEntities());
        }
    }

    /** Testable delegation point for {@link #onEntitiesLoad(EntitiesLoadEvent)} (same package). */
    void handleLoad(Collection<? extends Entity> entities) {
        service.recoverLoadedEntities(entities);
    }

    /** Testable delegation point for {@link #onEntitiesUnload(EntitiesUnloadEvent)} (same package). */
    void handleUnload(Collection<? extends Entity> entities) {
        service.recoverUnloadingEntities(entities);
    }
}
