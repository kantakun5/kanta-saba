package dev.fugu.life.plugin;

import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.api.combat.LifeRuneXpSpi;

/**
 * Late-binding {@link LifeRuneXpSpi} forwarder (B-245b Slice 1): every grant
 * re-resolves the registered provider through the ServicesManager, so the
 * plugin works regardless of whether FuguLife or FuguCombat enables first.
 * A missing provider grants nothing; provider failures are logged at FINE
 * and swallowed so quest claims never fail because rune XP delivery did.
 */
public final class DynamicLifeRuneXpSpi implements LifeRuneXpSpi {

    private final Supplier<LifeRuneXpSpi> providerSupplier;
    private final Logger logger;

    /** Production forwarder resolving the provider from Bukkit per call. */
    public DynamicLifeRuneXpSpi(JavaPlugin plugin) {
        this.logger = plugin != null ? plugin.getLogger()
                : Logger.getLogger(DynamicLifeRuneXpSpi.class.getName());
        this.providerSupplier = () -> {
            try {
                RegisteredServiceProvider<LifeRuneXpSpi> rsp =
                        Bukkit.getServicesManager().getRegistration(LifeRuneXpSpi.class);
                return rsp == null ? null : rsp.getProvider();
            } catch (RuntimeException ex) {
                return null;
            }
        };
    }

    /** Test seam: {@code providerSupplier} is consulted on every grant. */
    public DynamicLifeRuneXpSpi(Supplier<LifeRuneXpSpi> providerSupplier) {
        this.logger = Logger.getLogger(DynamicLifeRuneXpSpi.class.getName());
        this.providerSupplier = providerSupplier == null ? () -> null : providerSupplier;
    }

    @Override
    public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                String operationId) {
        try {
            LifeRuneXpSpi provider = providerSupplier.get();
            if (provider != null && provider != this) {
                provider.grantLifeRuneXp(playerId, baseXp, sourceKey, operationId);
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life rune xp forward skipped", ex);
        }
    }
}
