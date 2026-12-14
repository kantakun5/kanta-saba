package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.plugin.Plugin;

/** Shared gates/helpers for the light QoL features (package-private on purpose). */
final class LightFeatureSupport {

    /** Intake gate supplied explicitly by the plugin wiring (fail-closed when absent/throwing). */
    private final BooleanSupplier intakeOpenSupplier;

    private LightFeatureSupport() {
        this.intakeOpenSupplier = () -> true;
    }

    /**
     * Explicit-supply constructor: {@code null} becomes a fail-closed {@code () -> false}
     * supplier (same convention as MultiBedRespawnFeature's intake handling).
     */
    public LightFeatureSupport(BooleanSupplier intakeOpenSupplier) {
        this.intakeOpenSupplier = intakeOpenSupplier == null ? () -> false : intakeOpenSupplier;
    }

    BooleanSupplier intakeOpenSupplier() {
        return intakeOpenSupplier;
    }

    /** Instance intake check (fail-closed on {@code null} supplier or supplier exception). */
    boolean intakeOpen() {
        return isIntakeOpen(intakeOpenSupplier);
    }

    /**
     * Fail-closed intake probe: a {@code null} supplier or a throwing supplier means the intake
     * is treated as closed. Callers that predate intake wiring use the overload that defaults
     * the supplier to {@code () -> true} for backwards compatibility.
     */
    static boolean isIntakeOpen(BooleanSupplier supplier) {
        if (supplier == null) {
            return false;
        }
        try {
            return supplier.getAsBoolean();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    static QolConfig config(Supplier<QolConfig> supplier) {
        if (supplier == null) {
            return QolConfig.allDisabled();
        }
        QolConfig cfg = supplier.get();
        return cfg == null ? QolConfig.allDisabled() : cfg;
    }

    /**
     * Master gate (legacy overload): config feature ON, world not excluded, and (for personal
     * features) the player's persisted preference ON. Keeps the historical default intake of
     * {@code () -> true} so existing constructors/wiring keep working unchanged.
     */
    static boolean isActive(
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            QolConfig.Feature feature,
            UUID playerId,
            String worldName) {
        return isActive(configSupplier, prefs, feature, playerId, worldName, () -> true);
    }

    /**
     * Master gate with an explicit intake supplier: additionally requires the intake to be open
     * (plugin enabled, DB healthy, not shutting down). A {@code null} prefs store or player
     * means "global only" for the preference leg, as in the legacy overload.
     */
    static boolean isActive(
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            QolConfig.Feature feature,
            UUID playerId,
            String worldName,
            BooleanSupplier intakeOpenSupplier) {
        if (!isIntakeOpen(intakeOpenSupplier)) {
            return false;
        }
        QolConfig cfg = config(configSupplier);
        if (!cfg.featureEnabled(feature)) {
            return false;
        }
        if (cfg.isWorldExcluded(worldName)) {
            return false;
        }
        return playerId == null || prefs == null || prefs.isEnabled(playerId, feature);
    }

    /** Schedules a runnable one tick later; scheduling failure (plugin gone) is a silent no-op. */
    static void runNextTick(Plugin plugin, Runnable task) {
        if (plugin == null || task == null) {
            return;
        }
        try {
            plugin.getServer().getScheduler().runTaskLater(plugin, task, 1L);
        } catch (RuntimeException ignored) {
            // Plugin disabled / scheduler unavailable: the pending action is dropped (fail-closed).
        }
    }

    static int chunkCoord(int blockCoord) {
        return blockCoord >> 4;
    }

    static Supplier<QolConfig> requireSupplier(Supplier<QolConfig> supplier) {
        return Objects.requireNonNull(supplier, "configSupplier");
    }

    /** Normalizes an explicitly supplied intake supplier: {@code null} fails closed. */
    static BooleanSupplier intakeOrFailClosed(BooleanSupplier supplier) {
        return supplier == null ? () -> false : supplier;
    }

    /** Normalizes a legacy (unsupplied) intake supplier to the compatible {@code () -> true}. */
    static BooleanSupplier intakeOrDefaultTrue(BooleanSupplier supplier) {
        return supplier == null ? () -> true : supplier;
    }
}
