package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Chunk;
import org.bukkit.entity.Axolotl;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;

/**
 * Q-14 NoMoreAxolotlDespawns (B-243a §3.1): newly spawned / bucket-released axolotls are made
 * persistent ({@code setRemoveWhenFarAway(false)}) unless the target chunk already holds the
 * configured maximum (default 16, including the moment the 16th is reached). Existing, named,
 * or bucketed individuals are never un-persisted or removed by this feature.
 */
public final class NoMoreAxolotlDespawnsFeature implements Listener {

    /**
     * Persist iff the chunk's current axolotl count (candidate included) is still below the max.
     * Pure predicate so the boundary (15 persists, 16 does not) is unit-testable.
     */
    public static boolean shouldPersist(int axolotlCountInChunk, int maxPersistentPerChunk) {
        return maxPersistentPerChunk > 0 && axolotlCountInChunk < maxPersistentPerChunk;
    }

    /** Applies the predicate to a live axolotl; returns whether persistence was applied. */
    public static boolean applyIfUnderLimit(Axolotl axolotl, int axolotlCountInChunk, int maxPersistentPerChunk) {
        if (axolotl == null || !shouldPersist(axolotlCountInChunk, maxPersistentPerChunk)) {
            return false;
        }
        axolotl.setRemoveWhenFarAway(false);
        return true;
    }

    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier intakeOpenSupplier;

    public NoMoreAxolotlDespawnsFeature(Supplier<QolConfig> configSupplier) {
        this(configSupplier, () -> true);
    }

    /** Intake-supplying variant: persistence marking requires an open intake. */
    public NoMoreAxolotlDespawnsFeature(Supplier<QolConfig> configSupplier, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (event.getEntity() instanceof Axolotl axolotl) {
            maybePersist(axolotl);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEntity(PlayerBucketEntityEvent event) {
        if (event.getEntity() instanceof Axolotl axolotl) {
            maybePersist(axolotl);
        }
    }

    private void maybePersist(Axolotl axolotl) {
        try {
            if (!LightFeatureSupport.isActive(
                    configSupplier,
                    null,
                    QolConfig.Feature.Q14_NO_MORE_AXOLOTL_DESPAWNS,
                    null,
                    axolotl.getWorld().getName(),
                    intakeOpenSupplier)) {
                return;
            }
            int max = LightFeatureSupport.config(configSupplier).axolotlMaxPersistentPerChunk();
            Chunk chunk = axolotl.getLocation().getChunk();
            int count = 0;
            for (var entity : chunk.getEntities()) {
                if (entity instanceof Axolotl) {
                    count++;
                }
            }
            applyIfUnderLimit(axolotl, count, max);
        } catch (RuntimeException ignored) {
            // Chunk/entity state unreadable: leave the axolotl to vanilla despawn rules.
        }
    }
}
