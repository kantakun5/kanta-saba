package dev.fugu.life.plugin;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.api.combat.LifeRuneXpSpi;

/**
 * Late-binding {@link LifeRuneXpSpi} forwarder (B-245b Slice 1; main-thread hop
 * added in Slice 2A): every grant re-resolves the registered provider through
 * the ServicesManager at execution time, so the plugin works regardless of
 * whether FuguLife or FuguCombat enables first. Grants arriving off the server
 * main thread (the DB executor is the usual caller) are hopped onto the main
 * thread through the scheduler before delegating; if that hop itself fails
 * (plugin disabled / scheduler unavailable) the grant delegates directly
 * instead of being dropped. A missing provider grants nothing; provider
 * failures are logged at FINE and swallowed so quest claims never fail because
 * rune XP delivery did.
 */
public final class DynamicLifeRuneXpSpi implements LifeRuneXpSpi {

    private final Supplier<LifeRuneXpSpi> providerSupplier;
    private final BooleanSupplier primaryThread;
    private final Consumer<Runnable> mainThreadExecutor;
    private final Logger logger;

    /**
     * Production forwarder resolving the provider from Bukkit per call.
     * Off-main-thread grants are scheduled back onto the main thread with
     * {@code Bukkit.getScheduler().runTask(plugin, task)}.
     */
    public DynamicLifeRuneXpSpi(JavaPlugin plugin) {
        this(() -> {
                try {
                    RegisteredServiceProvider<LifeRuneXpSpi> rsp =
                            Bukkit.getServicesManager().getRegistration(LifeRuneXpSpi.class);
                    return rsp == null ? null : rsp.getProvider();
                } catch (RuntimeException ex) {
                    return null;
                }
            },
            () -> {
                try {
                    return Bukkit.isPrimaryThread();
                } catch (RuntimeException ex) {
                    return true;
                }
            },
            task -> Bukkit.getScheduler().runTask(plugin, task),
            plugin != null ? plugin.getLogger()
                    : Logger.getLogger(DynamicLifeRuneXpSpi.class.getName()));
    }

    /**
     * Test seam: {@code providerSupplier} is consulted on every grant and
     * grants delegate immediately (primary-thread behaviour).
     */
    public DynamicLifeRuneXpSpi(Supplier<LifeRuneXpSpi> providerSupplier) {
        this(providerSupplier, () -> true, Runnable::run,
                Logger.getLogger(DynamicLifeRuneXpSpi.class.getName()));
    }

    /**
     * Full test seam: injects the primary-thread probe and the main-thread
     * executor used for off-thread grants. Any {@code null} argument falls
     * back to immediate delegation behaviour (primary thread, run inline,
     * default logger, no provider).
     */
    public DynamicLifeRuneXpSpi(Supplier<LifeRuneXpSpi> providerSupplier,
                                BooleanSupplier primaryThread,
                                Consumer<Runnable> mainThreadExecutor,
                                Logger logger) {
        this.providerSupplier = providerSupplier == null ? () -> null : providerSupplier;
        this.primaryThread = primaryThread == null ? () -> true : primaryThread;
        this.mainThreadExecutor =
                mainThreadExecutor == null ? Runnable::run : mainThreadExecutor;
        this.logger = logger == null
                ? Logger.getLogger(DynamicLifeRuneXpSpi.class.getName()) : logger;
    }

    @Override
    public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                String operationId) {
        boolean primary;
        try {
            primary = primaryThread.getAsBoolean();
        } catch (RuntimeException ex) {
            // Thread-state probe failed (server not up yet): delegate directly
            // rather than dropping the grant.
            primary = true;
        }
        if (primary) {
            delegateSafely(playerId, baseXp, sourceKey, operationId);
            return;
        }
        try {
            mainThreadExecutor.accept(
                    () -> delegateSafely(playerId, baseXp, sourceKey, operationId));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE,
                    "life rune xp main-thread hop failed; delegating directly", ex);
            delegateSafely(playerId, baseXp, sourceKey, operationId);
        }
    }

    private void delegateSafely(UUID playerId, long baseXp, String sourceKey,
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
