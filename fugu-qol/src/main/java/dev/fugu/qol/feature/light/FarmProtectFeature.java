package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * Q-06 FarmProtect (B-243a §3.1): cancel trampling of {@code Material.FARMLAND} by players
 * ({@code PlayerInteractEvent} PHYSICAL) and by entities ({@code EntityInteractEvent}), both at
 * HIGH priority. Only farmland is touched; nothing else about the interaction changes.
 */
public final class FarmProtectFeature implements Listener {

    /** Pure predicate (material name form, unit-testable without a server). */
    public static boolean isFarmland(String materialName) {
        return Material.FARMLAND.name().equals(materialName);
    }

    static boolean isFarmland(Material material) {
        return material == Material.FARMLAND;
    }

    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier intakeOpenSupplier;

    public FarmProtectFeature(Supplier<QolConfig> configSupplier) {
        this(configSupplier, () -> true);
    }

    /** Intake-supplying variant: trampling cancellation requires an open intake. */
    public FarmProtectFeature(Supplier<QolConfig> configSupplier, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.PHYSICAL || !event.hasBlock()) {
            return;
        }
        if (!isFarmland(event.getClickedBlock().getType())) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier,
                null,
                QolConfig.Feature.Q06_FARM_PROTECT,
                null,
                event.getClickedBlock().getWorld().getName(),
                intakeOpenSupplier)) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityInteract(EntityInteractEvent event) {
        if (event.getBlock() == null || !isFarmland(event.getBlock().getType())) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier,
                null,
                QolConfig.Feature.Q06_FARM_PROTECT,
                null,
                event.getBlock().getWorld().getName(),
                intakeOpenSupplier)) {
            return;
        }
        event.setCancelled(true);
    }
}
