package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.LightningStrike;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.weather.LightningStrikeEvent;

/**
 * Q-19 LightningBoost (B-243a §3.1): for natural weather lightning ({@code cause == WEATHER}),
 * draw an extra strike with probability {@code (multiplier - 1) / multiplier} so the expected
 * total reaches the configured multiplier (default 2.0x). Boosted strikes carry our scoreboard
 * tag and are never chained (they also arrive with a non-WEATHER cause). Indoor hits,
 * lightning-rod columns, and SPI-protected/unknown locations never boost. Biome-wide weather
 * and skeleton-horse summoning are untouched.
 */
public final class LightningBoostFeature implements Listener {

    public static final String BOOSTED_TAG = "fuguqol_boosted";

    /** Extra-strike probability for a target total multiplier (pure). */
    public static double boostProbability(double multiplier) {
        if (!Double.isFinite(multiplier) || multiplier <= 1.0) {
            return 0.0;
        }
        return Math.min(1.0, (multiplier - 1.0) / multiplier);
    }

    /** Pure draw predicate over a uniform {@code [0,1)} sample. */
    public static boolean shouldBoost(double uniformSample, double multiplier) {
        if (!Double.isFinite(uniformSample) || uniformSample < 0.0 || uniformSample >= 1.0) {
            return false;
        }
        return uniformSample < boostProbability(multiplier);
    }

    private final Supplier<QolConfig> configSupplier;
    private final LightQolPorts.Ports ports;
    private final Random random;
    private final BooleanSupplier intakeOpenSupplier;

    public LightningBoostFeature(Supplier<QolConfig> configSupplier, LightQolPorts.Ports ports) {
        this(configSupplier, ports, new Random(), () -> true);
    }

    public LightningBoostFeature(Supplier<QolConfig> configSupplier, LightQolPorts.Ports ports, Random random) {
        this(configSupplier, ports, random, () -> true);
    }

    /** Intake-supplying variant: boosting requires an open intake. */
    public LightningBoostFeature(
            Supplier<QolConfig> configSupplier,
            LightQolPorts.Ports ports,
            Random random,
            BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.random = random == null ? new Random() : random;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLightning(LightningStrikeEvent event) {
        if (event.getCause() != LightningStrikeEvent.Cause.WEATHER) {
            return;
        }
        LightningStrike lightning = event.getLightning();
        if (lightning == null || lightning.getScoreboardTags().contains(BOOSTED_TAG)) {
            return; // our own boosted strike: never chain
        }
        World world = event.getWorld();
        if (!LightFeatureSupport.isActive(
                configSupplier, null, QolConfig.Feature.Q19_LIGHTNING_BOOST, null, world.getName(), intakeOpenSupplier)) {
            return;
        }
        Location loc = lightning.getLocation();
        if (loc == null) {
            return;
        }
        int x = loc.getBlockX();
        int y = loc.getBlockY();
        int z = loc.getBlockZ();
        if (!ports.protection().queryBlock(world.getUID(), x, y, z).isProvenUnowned()) {
            return;
        }
        if (hasRodPriority(world, x, y, z) || isCovered(world, x, y, z)) {
            return;
        }
        double multiplier = LightFeatureSupport.config(configSupplier).lightningBoostMultiplier();
        double sample;
        synchronized (random) {
            sample = random.nextDouble();
        }
        if (!shouldBoost(sample, multiplier)) {
            return;
        }
        try {
            LightningStrike extra = world.strikeLightning(loc.clone());
            if (extra != null) {
                extra.addScoreboardTag(BOOSTED_TAG);
            }
        } catch (RuntimeException ignored) {
            // Failed extra strike is dropped; never retried.
        }
    }

    private static boolean hasRodPriority(World world, int x, int y, int z) {
        try {
            if (world.getBlockAt(x, y, z).getType() == Material.LIGHTNING_ROD) {
                return true;
            }
            for (int dy = 1; dy <= 3; dy++) {
                if (world.getBlockAt(x, y + dy, z).getType() == Material.LIGHTNING_ROD) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            return true; // unreadable column: assume a rod has priority (fail-closed)
        }
        return false;
    }

    private static boolean isCovered(World world, int x, int y, int z) {
        try {
            for (int dy = 1; dy <= 2; dy++) {
                Block above = world.getBlockAt(x, y + dy, z);
                if (above.isSolid() && !above.isPassable()) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            return true;
        }
        return false;
    }
}
