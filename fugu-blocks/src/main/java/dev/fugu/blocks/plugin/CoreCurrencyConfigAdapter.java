package dev.fugu.blocks.plugin;

import dev.fugu.blocks.compat.CoreCurrencyConfigGate;
import dev.fugu.paper.FuguCorePlugin;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * Dedicated adapter for the currency-configuration reference (B-233b design
 * 1.1, APR-15): the only class in the {@code plugin} lane allowed to touch
 * {@code FuguCorePlugin} types (compileOnly {@code :fugu-core-plugin}). It
 * proves the runtime-supplied class is exactly the expected one and reads
 * {@code currencyId()}/{@code currencyScale()}; the actual decision stays in
 * the pure {@link CoreCurrencyConfigGate} classifier.
 */
public final class CoreCurrencyConfigAdapter {

    /** Raw supplied facts (sameClassSupplied=false closes every economy path). */
    public record Snapshot(boolean sameClassSupplied, String currencyId, int currencyScale) {}

    private final java.util.function.Supplier<Plugin> corePluginSupplier;

    public CoreCurrencyConfigAdapter() {
        this(() -> Bukkit.getPluginManager().getPlugin("FuguCore"));
    }

    CoreCurrencyConfigAdapter(java.util.function.Supplier<Plugin> corePluginSupplier) {
        this.corePluginSupplier = Objects.requireNonNull(corePluginSupplier, "corePluginSupplier");
    }

    public Snapshot snapshot() {
        Plugin plugin = corePluginSupplier.get();
        if (plugin == null || plugin.getClass() != FuguCorePlugin.class) {
            return new Snapshot(false, null, -1);
        }
        FuguCorePlugin core = (FuguCorePlugin) plugin;
        var currencyId = core.currencyId();
        return new Snapshot(true, currencyId == null ? null : currencyId.value(), core.currencyScale());
    }

    public CoreCurrencyConfigGate.Decision decision() {
        Snapshot snapshot = snapshot();
        return CoreCurrencyConfigGate.classify(
                snapshot.sameClassSupplied(), snapshot.currencyId(), snapshot.currencyScale());
    }

    public boolean isEconomyOpen() {
        return CoreCurrencyConfigGate.isEconomyOpen(decision());
    }
}
