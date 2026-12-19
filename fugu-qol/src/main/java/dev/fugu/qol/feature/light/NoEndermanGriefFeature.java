package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.entity.Enderman;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityChangeBlockEvent;

/**
 * Q-21 NoEndermanGrief (B-243a §3.1): cancel every block pickup/placement by endermen in all
 * worlds at HIGH priority. Non-enderman block changes are never touched.
 */
public final class NoEndermanGriefFeature implements Listener {

    /** Pure predicate on the entity type name (unit-testable). */
    public static boolean isEnderman(String entityTypeName) {
        return "ENDERMAN".equals(entityTypeName);
    }

    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier intakeOpenSupplier;

    public NoEndermanGriefFeature(Supplier<QolConfig> configSupplier) {
        this(configSupplier, () -> true);
    }

    /** Intake-supplying variant: grief cancellation requires an open intake. */
    public NoEndermanGriefFeature(Supplier<QolConfig> configSupplier, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof Enderman)) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier,
                null,
                QolConfig.Feature.Q21_NO_ENDERMAN_GRIEF,
                null,
                event.getBlock().getWorld().getName(),
                intakeOpenSupplier)) {
            return;
        }
        event.setCancelled(true);
    }
}
