package dev.fugu.api.actionbar;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Verifies that the registered {@link ActionBarService} is the canonical FuguCore service (B-272).
 *
 * <p>Verification never trusts {@code ServicePriority} alone. It requires exactly one
 * registration, registered by the live {@code FuguCore} plugin instance itself (identity
 * comparison against the plugin manager's current instance), with the plugin enabled, the
 * provider instance loaded by the same class loader as that plugin, and the provider also
 * implementing {@link ActionBarSessionResolver} while accepting leases. Duplicate, foreign or
 * missing registrations, a mismatched class loader, or an invalidated service all fail closed.
 *
 * <p>The Bukkit lookup sits behind a small seam so unit tests can inject fake registrations
 * without a running server; production uses {@link BukkitLookup}, which fails closed (no
 * registrations / no canonical plugin) whenever the server is unavailable.
 */
public final class ActionBarProviderVerifier {
    private static final Logger LOG =
            Logger.getLogger(ActionBarProviderVerifier.class.getName());

    private ActionBarProviderVerifier() {}

    /** A verified canonical service plus its session-resolution bridge and enable generation. */
    public record VerifiedService(
            ActionBarService service, ActionBarSessionResolver resolver, long enableGeneration) {}

    /** Supplies the raw Bukkit registration snapshot and the canonical plugin instance. */
    interface Lookup {
        List<RegisteredServiceProvider<ActionBarService>> registrations();

        Plugin canonicalPlugin();
    }

    private static volatile Lookup lookup = BukkitLookup.INSTANCE;

    /** Production verification against the live Bukkit services manager. */
    public static Optional<VerifiedService> verifiedService() {
        try {
            Lookup current = lookup;
            return verify(current.registrations(), current.canonicalPlugin());
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "actionbar provider verification failed", ex);
            return Optional.empty();
        }
    }

    /** Pure verification core over an explicit snapshot; unit-testable without a server. */
    static Optional<VerifiedService> verify(
            List<RegisteredServiceProvider<ActionBarService>> registrations,
            Plugin canonicalPlugin) {
        if (registrations == null || registrations.size() != 1) {
            return Optional.empty();
        }
        RegisteredServiceProvider<ActionBarService> registration = registrations.get(0);
        if (registration == null || canonicalPlugin == null) {
            return Optional.empty();
        }
        Plugin registrant;
        ActionBarService provider;
        try {
            registrant = registration.getPlugin();
            provider = registration.getProvider();
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (registrant == null || provider == null || registrant != canonicalPlugin) {
            return Optional.empty();
        }
        if (!canonicalPlugin.isEnabled()) {
            return Optional.empty();
        }
        if (!(provider instanceof ActionBarSessionResolver resolver)) {
            return Optional.empty();
        }
        if (provider.getClass().getClassLoader() != canonicalPlugin.getClass().getClassLoader()) {
            return Optional.empty();
        }
        try {
            if (!resolver.isAccepting()) {
                return Optional.empty();
            }
            return Optional.of(
                    new VerifiedService(provider, resolver, resolver.enableGeneration()));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** Test seam: replaces the Bukkit lookup. Tests must call {@link #resetLookupForTests()}. */
    static void setLookupForTests(Lookup newLookup) {
        lookup = Objects.requireNonNull(newLookup, "newLookup");
    }

    static void resetLookupForTests() {
        lookup = BukkitLookup.INSTANCE;
    }

    private enum BukkitLookup implements Lookup {
        INSTANCE;

        @Override
        public List<RegisteredServiceProvider<ActionBarService>> registrations() {
            try {
                var servicesManager = Bukkit.getServicesManager();
                if (servicesManager == null) {
                    return List.of();
                }
                var registrations = servicesManager.getRegistrations(ActionBarService.class);
                if (registrations == null) {
                    return List.of();
                }
                return List.copyOf(registrations);
            } catch (RuntimeException ex) {
                return List.of();
            }
        }

        @Override
        public Plugin canonicalPlugin() {
            try {
                var pluginManager = Bukkit.getPluginManager();
                return pluginManager == null ? null : pluginManager.getPlugin("FuguCore");
            } catch (RuntimeException ex) {
                return null;
            }
        }
    }
}
