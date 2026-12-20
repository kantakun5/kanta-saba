package dev.fugu.qol.feature.b243ce2;

import dev.fugu.qol.feature.b243c3.B243c3DynamicEventAdapter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.logging.Level;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-243c-e2 external-plugin guard bundle: registers the SimpleCarryOn / ChestSorter /
 * EnderChest-progression / BigDoors / command-and-sign listeners and dynamically hooks
 * BigDoors' {@code DoorEventTogglePrepare} when that plugin is (or becomes) enabled.
 *
 * <p>Profile S isolation: this class (referenced directly from {@code FuguQolPlugin}) exposes
 * no {@code dev.fugu.api.*} type in any public signature or field; the life-skill lookup lives
 * in the package-private {@link B243ce2LifeBridgeHelper} behind the ender-chest guard and is
 * invoked under {@code try/catch (LinkageError | RuntimeException)} there.
 */
public final class B243ce2ExternalPluginGuards implements Listener {

    private static final String BIGDOORS_PLUGIN = "BigDoors";
    private static final String BIGDOORS_TOGGLE_EVENT =
            "nl.pim16aap2.bigDoors.events.DoorEventTogglePrepare";
    static final String INTERACTION_VISUALIZER_PLUGIN = "InteractionVisualizer";
    static final String OPENINV_PLUGIN = "OpenInv";
    static final String IV_MAIN_CLASS =
            "com.loohp.interactionvisualizer.InteractionVisualizer";
    static final String IV_OPENINV_UTILS_CLASS =
            "com.loohp.interactionvisualizer.utils.OpenInvUtils";

    /**
     * Fallback installed into InteractionVisualizer's {@code OpenInvUtils} when the enabled
     * OpenInv plugin lacks the lishid silent-chest methods. Must stay {@code public} with a
     * {@code public} method so reflective {@code Method#invoke} from InteractionVisualizer's
     * class loader can call it across class loaders.
     */
    public static final class SilentChestFallbackStub {
        public boolean getSilentContainerStatus(OfflinePlayer player) {
            return false;
        }
    }

    private final JavaPlugin owner;
    private final B243ce2FacilityProbe probe;
    private final B243ce2SimpleCarryOnGuard simpleCarryGuard;
    private final B243ce2ChestSorterGuard chestSorterGuard;
    private final B243ce2EnderchestProgressionGuard enderGuard;
    private final B243ce2BigDoorsGuard bigDoorsGuard;
    private final B243ce2CommandAndSignGuard commandSignGuard;

    B243ce2ExternalPluginGuards(JavaPlugin owner, B243ce2FacilityProbe probe) {
        this.owner = owner;
        this.probe = probe != null ? probe : new B243ce2FacilityProbe();
        this.simpleCarryGuard = new B243ce2SimpleCarryOnGuard(owner, this.probe);
        this.chestSorterGuard = new B243ce2ChestSorterGuard(owner, this.probe);
        this.enderGuard = new B243ce2EnderchestProgressionGuard(owner);
        this.bigDoorsGuard = new B243ce2BigDoorsGuard(owner, this.probe);
        this.commandSignGuard = new B243ce2CommandAndSignGuard(owner, this.probe);
    }

    /**
     * Creates the guard bundle, registers all listeners, syncs session grants for online
     * players, and hooks the BigDoors dynamic event when enabled. Never touches SPI types
     * directly.
     */
    public static B243ce2ExternalPluginGuards register(JavaPlugin owner) {
        if (owner == null) {
            throw new IllegalArgumentException("owner plugin is null");
        }
        B243ce2ExternalPluginGuards guards =
                new B243ce2ExternalPluginGuards(owner, new B243ce2FacilityProbe());
        var manager = owner.getServer().getPluginManager();
        manager.registerEvents(guards, owner);
        manager.registerEvents(guards.simpleCarryGuard, owner);
        manager.registerEvents(guards.chestSorterGuard, owner);
        manager.registerEvents(guards.enderGuard, owner);
        manager.registerEvents(guards.bigDoorsGuard, owner);
        manager.registerEvents(guards.commandSignGuard, owner);
        guards.hookDynamicEventsForEnabledPlugins();
        guards.enderGuard.syncAllOnline();
        guards.bigDoorsGuard.syncAllOnline();
        guards.commandSignGuard.syncAllOnline();
        return guards;
    }

    /** Unregisters every listener owned by this bundle and releases all session attachments. */
    public void cleanup() {
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(simpleCarryGuard);
        HandlerList.unregisterAll(chestSorterGuard);
        HandlerList.unregisterAll(enderGuard);
        HandlerList.unregisterAll(bigDoorsGuard);
        HandlerList.unregisterAll(commandSignGuard);
        B243c3DynamicEventAdapter.forgetListener(this);
        simpleCarryGuard.cleanup();
        chestSorterGuard.cleanup();
        enderGuard.cleanup();
        bigDoorsGuard.cleanup();
        commandSignGuard.cleanup();
    }

    /** Facility probe accessor (no SPI type is exposed). */
    public B243ce2FacilityProbe facilityProbe() {
        return probe;
    }

    // ---- dynamic registration lifecycle ----

    private void hookDynamicEventsForEnabledPlugins() {
        if (owner == null) {
            return;
        }
        try {
            var manager = owner.getServer().getPluginManager();
            if (manager != null) {
                hookPlugin(manager.getPlugin(BIGDOORS_PLUGIN));
            }
        } catch (RuntimeException ex) {
            owner.getLogger().log(Level.WARNING, "B-243c-e2 動的フックに失敗しました (BigDoors)", ex);
        }
        reconcileInteractionVisualizerOpenInvHook();
    }

    private void hookPlugin(Plugin target) {
        if (target == null || owner == null) {
            return;
        }
        String name;
        try {
            name = target.getName();
        } catch (RuntimeException ex) {
            return;
        }
        if (name == null || !BIGDOORS_PLUGIN.equalsIgnoreCase(name)) {
            return;
        }
        try {
            B243c3DynamicEventAdapter.tryRegister(
                    target, owner, BIGDOORS_TOGGLE_EVENT, this, EventPriority.HIGHEST,
                    (listener, event) -> bigDoorsGuard.handleDoorTogglePrepare(event));
        } catch (RuntimeException ex) {
            owner.getLogger().log(Level.WARNING, "B-243c-e2 動的フックに失敗しました (BigDoors)", ex);
        }
    }

    /**
     * Neutralizes the InteractionVisualizer/OpenInv silent-chest mismatch when OpenInv has
     * neither lishid method. Loads {@code InteractionVisualizer} without initialization,
     * sets {@code openinv = Boolean.FALSE} before {@code OpenInvUtils} is initialized (so its
     * {@code <clinit>} reads {@code openInvHook = false}), then delegates to
     * {@link #applyInteractionVisualizerOpenInvCompatibility} which re-sets {@code openinv}
     * and overwrites {@code openInvInstance} / {@code getSilentContainerStatusMethod} with
     * the fallback stub after {@code <clinit>} has run.
     */
    void reconcileInteractionVisualizerOpenInvHook() {
        if (owner == null) {
            return;
        }
        try {
            var manager = owner.getServer().getPluginManager();
            if (manager == null) {
                return;
            }
            Plugin ivPlugin = manager.getPlugin(INTERACTION_VISUALIZER_PLUGIN);
            Plugin openInvPlugin = manager.getPlugin(OPENINV_PLUGIN);
            if (ivPlugin == null || openInvPlugin == null) {
                return;
            }
            ClassLoader loader = ivPlugin.getClass().getClassLoader();
            if (loader == null) {
                return;
            }
            Class<?> ivMainClass = Class.forName(IV_MAIN_CLASS, false, loader);
            Class<?> openInvPluginClass = openInvPlugin.getClass();
            if (hasSilentChestMethod(openInvPluginClass)) {
                return;
            }
            setInteractionVisualizerOpenInvFalse(ivMainClass);
            Class<?> ivOpenInvUtilsClass = Class.forName(IV_OPENINV_UTILS_CLASS, true, loader);
            applyInteractionVisualizerOpenInvCompatibility(
                    ivMainClass, ivOpenInvUtilsClass, openInvPluginClass);
        } catch (Exception | LinkageError ex) {
            try {
                owner.getLogger().log(Level.WARNING,
                        "B-243c-e2 InteractionVisualizer/OpenInv 互換ガードに失敗しました", ex);
            } catch (RuntimeException ignored) {
                // Logging must never break plugin enable handling.
            }
        }
    }

    /**
     * Applies the InteractionVisualizer/OpenInv compatibility fix. Returns {@code false}
     * without changing anything when any class is {@code null} or when the OpenInv plugin
     * already provides a lishid silent-chest method. Otherwise sets {@code openinv} to
     * {@code Boolean.FALSE} first, then installs the fallback stub into
     * {@code OpenInvUtils.openInvInstance} / {@code getSilentContainerStatusMethod} and
     * returns {@code true}. Reflection failures are wrapped in {@link IllegalStateException}
     * for the caller to catch and log.
     */
    static boolean applyInteractionVisualizerOpenInvCompatibility(
            Class<?> ivMainClass, Class<?> ivOpenInvUtilsClass, Class<?> openInvPluginClass) {
        if (ivMainClass == null || ivOpenInvUtilsClass == null || openInvPluginClass == null) {
            return false;
        }
        if (hasSilentChestMethod(openInvPluginClass)) {
            return false;
        }
        try {
            setInteractionVisualizerOpenInvFalse(ivMainClass);
            Field instanceField = ivOpenInvUtilsClass.getDeclaredField("openInvInstance");
            instanceField.setAccessible(true);
            instanceField.set(null, new SilentChestFallbackStub());
            Field methodField =
                    ivOpenInvUtilsClass.getDeclaredField("getSilentContainerStatusMethod");
            methodField.setAccessible(true);
            Method stubMethod = SilentChestFallbackStub.class.getMethod(
                    "getSilentContainerStatus", OfflinePlayer.class);
            methodField.set(null, stubMethod);
            return true;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(
                    "B-243c-e2 InteractionVisualizer/OpenInv 互換ガードの適用に失敗しました", ex);
        }
    }

    private static boolean hasSilentChestMethod(Class<?> openInvPluginClass) {
        try {
            openInvPluginClass.getMethod("getSilentContainerStatus", OfflinePlayer.class);
            return true;
        } catch (NoSuchMethodException ignored) {
            // Fall through to the alternate lishid name.
        }
        try {
            openInvPluginClass.getMethod("getPlayerSilentChestStatus", OfflinePlayer.class);
            return true;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    private static void setInteractionVisualizerOpenInvFalse(Class<?> ivMainClass)
            throws ReflectiveOperationException {
        Field openinvField = ivMainClass.getDeclaredField("openinv");
        openinvField.setAccessible(true);
        openinvField.set(null, Boolean.FALSE);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event != null && event.getPlugin() != null) {
            hookPlugin(event.getPlugin());
            String name = safePluginName(event.getPlugin());
            if (BIGDOORS_PLUGIN.equalsIgnoreCase(name)) {
                bigDoorsGuard.syncAllOnline();
            }
            if (INTERACTION_VISUALIZER_PLUGIN.equalsIgnoreCase(name)
                    || OPENINV_PLUGIN.equalsIgnoreCase(name)) {
                reconcileInteractionVisualizerOpenInvHook();
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event != null && event.getPlugin() != null) {
            B243c3DynamicEventAdapter.forgetPlugin(safePluginName(event.getPlugin()));
            if (BIGDOORS_PLUGIN.equalsIgnoreCase(safePluginName(event.getPlugin()))) {
                bigDoorsGuard.revokeAllOnline();
            }
        }
    }

    private static String safePluginName(Plugin plugin) {
        try {
            return plugin == null ? null : plugin.getName();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
