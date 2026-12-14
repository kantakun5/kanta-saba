package dev.fugu.qol.spi;

import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.plugin.Plugin;

/**
 * Lazy Stage B installer bridging {@code FuguQolPlugin} and {@link CoreSpiBridge} (B-243a
 * section 1.6, Profile S isolation contract).
 *
 * <p>{@code FuguQolPlugin} references only this class (whose public signatures carry no
 * {@code dev.fugu.api.qol.*} / {@code dev.fugu.core.*} type) and calls it inside
 * {@code try/catch (LinkageError)}: when {@code FuguCore} (and with it the QoL SPI classes) is
 * absent, loading this installer fails with {@code LinkageError} at the call site and the
 * plugin stays on the {@code QolStandaloneGuard} Profile S retreat. When {@code FuguCore} is
 * enabled, the installer creates (or reuses) the bridge, syncs the deployed inventory,
 * (re)registers the own {@code ProtectedBlockQuerySpi} (previous registration unregistered
 * first), subscribes to directory events once, and installs the port bundle into the
 * {@link SpiPortHolder} the features already delegate to.
 */
public final class QolSpiInstaller {

    private QolSpiInstaller() {}

    /**
     * Installs (or re-syncs) the SPI bridge when {@code FuguCore} is enabled.
     *
     * @return true when a bridge bundle is installed in {@code holder}
     */
    public static boolean tryInstall(
            SpiPortHolder holder,
            Plugin ownerPlugin,
            Supplier<List<FuelChunkLoaderService.LoaderRow>> loaderRows,
            Path fallbackCoreDbPath) {
        if (holder == null || ownerPlugin == null) {
            return false;
        }
        Plugin core;
        try {
            core = ownerPlugin.getServer() == null
                    ? null
                    : ownerPlugin.getServer().getPluginManager().getPlugin("FuguCore");
        } catch (Throwable ex) {
            return false;
        }
        if (core == null || !core.isEnabled()) {
            return false;
        }
        CoreSpiBridge bridge;
        Object existing = holder.bridgeRef();
        if (existing instanceof CoreSpiBridge reusable) {
            bridge = reusable;
        } else {
            bridge = CoreSpiBridge.createDefault(loaderRows);
        }
        bridge.sync();
        // Install first: the holder unregisters any previously installed own SPI before the
        // new registration below, so re-installs never leave a stale own registration (and
        // never double-unregister the just-registered provider of a reused bridge).
        holder.install(bridge.portBundle(), bridge, bridge::unregisterOwnSpi);
        bridge.registerOwnSpi();
        if (holder.isOwnSpiPrimed()) {
            // Stage B priming already completed in this JVM: propagate readiness to the
            // (possibly freshly created) own provider instead of waiting for a new priming.
            bridge.markOwnSpiReady();
        }
        bridge.registerEventListenerOnce(ownerPlugin);
        Path coreDb = CoreSpiBridge.resolveCoreDbPath(ownerPlugin, fallbackCoreDbPath);
        try {
            ownerPlugin
                    .getLogger()
                    .info("FuguQoL SPI 結線完了: spiDirectoryVersion="
                            + bridge.spiDirectoryVersion()
                            + " core_db="
                            + (coreDb == null ? "unknown" : coreDb)
                            + " own_registered="
                            + bridge.ownSpiRegistered());
        } catch (Throwable ignored) {
            // Logging must never break the wiring.
        }
        return true;
    }

    /** Unregisters the own SPI and clears the holder bundle (fail-closed ports afterwards). */
    public static void tryUninstall(SpiPortHolder holder, Plugin ownerPlugin) {
        if (holder == null) {
            return;
        }
        try {
            Object ref = holder.bridgeRef();
            if (ref instanceof CoreSpiBridge bridge) {
                bridge.unregisterOwnSpi();
            }
        } catch (Throwable ignored) {
            // Uninstall continues fail-closed below.
        } finally {
            holder.clearInstalled();
        }
    }

    /**
     * Marks the own provider ready when the Stage B loader-index priming future completes.
     * The primed state is always recorded on the holder first, so a bridge (re)installed later
     * in this JVM inherits readiness via {@link #tryInstall} even when no bridge exists yet.
     */
    public static void markOwnSpiPrimed(SpiPortHolder holder, CompletableFuture<?> priming) {
        if (holder == null) {
            return;
        }
        if (priming == null) {
            holder.markOwnSpiPrimed();
            markBridgeReadyQuietly(holder);
            return;
        }
        priming.whenComplete(
                (ignored, ex) -> {
                    if (ex == null) {
                        holder.markOwnSpiPrimed();
                        markBridgeReadyQuietly(holder);
                    }
                });
    }

    private static void markBridgeReadyQuietly(SpiPortHolder holder) {
        try {
            Object ref = holder.bridgeRef();
            if (ref instanceof CoreSpiBridge bridge) {
                bridge.markOwnSpiReady();
            }
        } catch (Throwable ignored) {
            // Holder primed state still propagates on the next install.
        }
    }
}
