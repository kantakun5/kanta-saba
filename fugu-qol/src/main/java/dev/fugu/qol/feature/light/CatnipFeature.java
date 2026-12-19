package dev.fugu.qol.feature.light;

import com.destroystokyo.paper.entity.ai.VanillaGoal;
import dev.fugu.qol.QolConfig;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Cat;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.world.EntitiesLoadEvent;

/**
 * Q-13 Catnip (B-243a §3.1): suppress only the player-avoidance goal of stray cats
 * ({@code !cat.isTamed()}), at spawn ({@code CreatureSpawnEvent} MONITOR) and at chunk entity
 * load ({@code EntitiesLoadEvent} MONITOR), via Paper 26.2
 * {@code Bukkit.getMobGoals().removeGoal(cat, VanillaGoal.CAT_AVOID_ENTITY)}.
 * No constant world scanning; tamed cats and creeper-avoidance are never touched.
 */
public final class CatnipFeature implements Listener {

    /** Pure predicate: only untamed cats lose the avoid-players goal. */
    public static boolean shouldSuppress(boolean tamed) {
        return !tamed;
    }

    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier intakeOpenSupplier;

    public CatnipFeature(Supplier<QolConfig> configSupplier) {
        this(configSupplier, () -> true);
    }

    /** Intake-supplying variant: suppression requires an open intake. */
    public CatnipFeature(Supplier<QolConfig> configSupplier, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (event.getEntity() instanceof Cat cat) {
            suppress(cat);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (var entity : event.getEntities()) {
            if (entity instanceof Cat cat) {
                suppress(cat);
            }
        }
    }

    private void suppress(Cat cat) {
        try {
            if (!shouldSuppress(cat.isTamed())) {
                return;
            }
            if (!LightFeatureSupport.isActive(
                    configSupplier, null, QolConfig.Feature.Q13_CATNIP, null, cat.getWorld().getName(), intakeOpenSupplier)) {
                return;
            }
            Bukkit.getMobGoals().removeGoal(cat, VanillaGoal.CAT_AVOID_ENTITY);
        } catch (RuntimeException | LinkageError ignored) {
            // Goal API unavailable in this runtime (incl. missing Paper goal classes):
            // leave the cat alone (never scan/retry).
        }
    }
}
