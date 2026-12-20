package dev.fugu.mob.b243ce3;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * Reflective glue for StackMob and ClearLaggEnhanced. No compile-time dependency on either
 * plugin: classes are loaded through the target plugin's classloader at runtime. StackMob
 * spawn/merge events are registered at {@link EventPriority#HIGHEST} (ignoreCancelled) and
 * cancelled fail-closed; ClearLaggEnhanced receives one {@code EntityProtection} proxy whose
 * {@code countsTowardsMobLimits()} is always {@code false}.
 */
public final class B243ce3ExternalPluginGuards implements Listener {

    static final String STACKMOB_PLUGIN_NAME = "StackMob";
    static final String CLEARLAGG_PLUGIN_NAME = "ClearLaggEnhanced";
    private static final String STACK_SPAWN_EVENT =
            "uk.antiperson.stackmob.events.StackSpawnEvent";
    private static final String STACK_MERGE_EVENT =
            "uk.antiperson.stackmob.events.StackMergeEvent";
    private static final String CLEARLAGG_API =
            "net.busybee.clearlaggenhanced.api.ClearLaggEnhancedAPI";
    private static final String CLEARLAGG_ENTITY_PROTECTION =
            "net.busybee.clearlaggenhanced.api.EntityProtection";

    private final Plugin ownerPlugin;
    private final Set<String> registeredEventKeys = ConcurrentHashMap.newKeySet();
    private boolean started;
    private boolean clearLaggRegistered;
    private Object clearLaggApi;
    private Method clearLaggUnregisterMethod;

    public B243ce3ExternalPluginGuards(Plugin ownerPlugin) {
        this.ownerPlugin = ownerPlugin;
    }

    public synchronized void start() {
        if (started || ownerPlugin == null) {
            return;
        }
        started = true;
        try {
            PluginManager manager = pluginManager();
            if (manager != null) {
                manager.registerEvents(this, ownerPlugin);
            }
        } catch (Throwable ex) {
            logWarning("B243ce3: failed to register plugin-enable listener: " + ex);
        }
        hookStackMob(pluginByName(STACKMOB_PLUGIN_NAME));
        hookClearLagg(pluginByName(CLEARLAGG_PLUGIN_NAME));
    }

    public synchronized void shutdown() {
        try {
            unregisterClearLaggProtection();
        } catch (Throwable ignored) {
            // Safe-stop path: state is reset below regardless.
        }
        try {
            HandlerList.unregisterAll(this);
        } catch (Throwable ignored) {
            // Safe-stop path.
        }
        registeredEventKeys.clear();
        started = false;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event == null) {
            return;
        }
        Plugin plugin;
        try {
            plugin = event.getPlugin();
        } catch (Throwable ex) {
            return;
        }
        handlePluginEnable(plugin);
    }

    void handlePluginEnable(Plugin plugin) {
        if (plugin == null) {
            return;
        }
        String name = safePluginName(plugin);
        if (STACKMOB_PLUGIN_NAME.equals(name)) {
            hookStackMob(plugin);
        } else if (CLEARLAGG_PLUGIN_NAME.equals(name)) {
            hookClearLagg(plugin);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event == null) {
            return;
        }
        Plugin plugin;
        try {
            plugin = event.getPlugin();
        } catch (Throwable ex) {
            return;
        }
        handlePluginDisable(plugin);
    }

    void handlePluginDisable(Plugin plugin) {
        if (plugin == null) {
            return;
        }
        String name = safePluginName(plugin);
        if (STACKMOB_PLUGIN_NAME.equals(name)) {
            String prefix = STACKMOB_PLUGIN_NAME + "|";
            registeredEventKeys.removeIf(key -> key.startsWith(prefix));
        } else if (CLEARLAGG_PLUGIN_NAME.equals(name)) {
            unregisterClearLaggProtection();
        }
    }

    void handleStackSpawnEvent(Object event) {
        if (event == null) {
            return;
        }
        Entity entity = invokeEntityGetter(event, "getLivingEntity");
        if (entity == null) {
            tryCancel(event);
            return;
        }
        if (B243ce3EntityProtectionRules.isProtectedFromStacking(entity)) {
            tryCancel(event);
        }
    }

    void handleStackMergeEvent(Object event) {
        if (event == null) {
            return;
        }
        Object first = invokeGetter(event, "getStackEntity");
        Object nearby = invokeGetter(event, "getNearbyStackEntity");
        Entity firstEntity = invokeEntityGetter(first, "getEntity");
        Entity nearbyEntity = invokeEntityGetter(nearby, "getEntity");
        if (firstEntity == null || nearbyEntity == null) {
            tryCancel(event);
            return;
        }
        if (B243ce3EntityProtectionRules.isProtectedFromStacking(firstEntity)
                || B243ce3EntityProtectionRules.isProtectedFromStacking(nearbyEntity)
                || !B243ce3EntityProtectionRules.hasCompatibleLevelledMobsLevel(
                        firstEntity, nearbyEntity)) {
            tryCancel(event);
        }
    }

    InvocationHandler createEntityProtectionHandler() {
        return (proxy, method, args) -> {
            String name = method.getName();
            switch (name) {
                case "isProtected":
                    {
                        Entity entity =
                                args != null && args.length > 0 && args[0] instanceof Entity e
                                        ? e
                                        : null;
                        return B243ce3EntityProtectionRules.isProtectedFromClearing(entity);
                    }
                case "countsTowardsMobLimits":
                    return false;
                case "equals":
                    return args != null && args.length == 1 && proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "B243ce3ClearLaggEntityProtection";
                default:
                    return defaultReturnValue(method.getReturnType());
            }
        };
    }

    Object createEntityProtectionProxy(Class<?> entityProtectionInterface) {
        if (entityProtectionInterface == null || !entityProtectionInterface.isInterface()) {
            throw new IllegalArgumentException("EntityProtection type must be an interface");
        }
        ClassLoader loader = entityProtectionInterface.getClassLoader();
        if (loader == null) {
            loader = B243ce3ExternalPluginGuards.class.getClassLoader();
        }
        return Proxy.newProxyInstance(
                loader,
                new Class<?>[] {entityProtectionInterface},
                createEntityProtectionHandler());
    }

    private synchronized void hookStackMob(Plugin targetPlugin) {
        if (targetPlugin == null || ownerPlugin == null) {
            return;
        }
        try {
            if (!targetPlugin.isEnabled()) {
                return;
            }
        } catch (Throwable ex) {
            return;
        }
        registerStackEvent(
                targetPlugin,
                STACK_SPAWN_EVENT,
                (listener, event) -> handleStackSpawnEvent(event));
        registerStackEvent(
                targetPlugin,
                STACK_MERGE_EVENT,
                (listener, event) -> handleStackMergeEvent(event));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void registerStackEvent(
            Plugin targetPlugin, String eventClassName, EventExecutor executor) {
        String key =
                STACKMOB_PLUGIN_NAME
                        + "|"
                        + eventClassName
                        + "|"
                        + EventPriority.HIGHEST.name()
                        + "|"
                        + System.identityHashCode(this);
        if (registeredEventKeys.contains(key)) {
            return;
        }
        try {
            ClassLoader loader = targetPlugin.getClass().getClassLoader();
            if (loader == null) {
                loader = B243ce3ExternalPluginGuards.class.getClassLoader();
            }
            Class<?> eventClass = Class.forName(eventClassName, false, loader);
            if (!Event.class.isAssignableFrom(eventClass)) {
                return;
            }
            PluginManager manager = pluginManager();
            if (manager == null) {
                return;
            }
            manager.registerEvent(
                    (Class) eventClass,
                    this,
                    EventPriority.HIGHEST,
                    executor,
                    ownerPlugin,
                    true);
            registeredEventKeys.add(key);
            logInfo("B243ce3: registered StackMob HIGHEST guard for " + eventClassName);
        } catch (Throwable ex) {
            logWarning("B243ce3: StackMob hook failed for " + eventClassName + ": " + ex);
        }
    }

    private synchronized void hookClearLagg(Plugin targetPlugin) {
        if (targetPlugin == null || ownerPlugin == null || clearLaggRegistered) {
            return;
        }
        try {
            if (!targetPlugin.isEnabled()) {
                return;
            }
        } catch (Throwable ex) {
            return;
        }
        try {
            ClassLoader loader = targetPlugin.getClass().getClassLoader();
            if (loader == null) {
                loader = B243ce3ExternalPluginGuards.class.getClassLoader();
            }
            Class<?> apiClass = Class.forName(CLEARLAGG_API, false, loader);
            Class<?> protectionClass = Class.forName(CLEARLAGG_ENTITY_PROTECTION, false, loader);
            if (!protectionClass.isInterface()) {
                return;
            }
            Method getMethod = apiClass.getMethod("get");
            Method registerMethod =
                    apiClass.getMethod("registerProtection", Plugin.class, protectionClass);
            Method unregisterMethod =
                    apiClass.getMethod("unregisterProtections", Plugin.class);
            Object api = getMethod.invoke(null);
            if (api == null) {
                return;
            }
            Object protection = createEntityProtectionProxy(protectionClass);
            registerMethod.invoke(api, ownerPlugin, protection);
            clearLaggApi = api;
            clearLaggUnregisterMethod = unregisterMethod;
            clearLaggRegistered = true;
            logInfo(
                    "B243ce3: registered ClearLaggEnhanced EntityProtection proxy"
                            + " (countsTowardsMobLimits=false)");
        } catch (Throwable ex) {
            clearLaggApi = null;
            clearLaggUnregisterMethod = null;
            clearLaggRegistered = false;
            logWarning("B243ce3: ClearLaggEnhanced hook failed: " + ex);
        }
    }

    private synchronized void unregisterClearLaggProtection() {
        Method unregisterMethod = clearLaggUnregisterMethod;
        Object api = clearLaggApi;
        boolean wasRegistered = clearLaggRegistered;
        clearLaggRegistered = false;
        clearLaggApi = null;
        clearLaggUnregisterMethod = null;
        if (!wasRegistered || ownerPlugin == null) {
            return;
        }
        if (unregisterMethod != null && api != null) {
            try {
                unregisterMethod.invoke(api, ownerPlugin);
            } catch (Throwable ex) {
                if (!isAlreadyShutdownFailure(ex)) {
                    logWarning("B243ce3: ClearLaggEnhanced unregister failed: " + ex);
                }
            }
            return;
        }
        Plugin targetPlugin = pluginByName(CLEARLAGG_PLUGIN_NAME);
        if (targetPlugin == null || !isPluginEnabled(targetPlugin)) {
            return;
        }
        try {
            ClassLoader loader = targetPlugin.getClass().getClassLoader();
            if (loader == null) {
                loader = B243ce3ExternalPluginGuards.class.getClassLoader();
            }
            Class<?> apiClass = Class.forName(CLEARLAGG_API, false, loader);
            Object currentApi = apiClass.getMethod("get").invoke(null);
            if (currentApi == null) {
                return;
            }
            apiClass.getMethod("unregisterProtections", Plugin.class)
                    .invoke(currentApi, ownerPlugin);
        } catch (Throwable ex) {
            if (!isAlreadyShutdownFailure(ex)) {
                logWarning("B243ce3: ClearLaggEnhanced unregister (lookup) failed: " + ex);
            }
        }
    }

    private static boolean isPluginEnabled(Plugin plugin) {
        try {
            return plugin.isEnabled();
        } catch (Throwable ex) {
            return false;
        }
    }

    private static boolean isAlreadyShutdownFailure(Throwable ex) {
        Throwable current = ex;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof IllegalStateException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private PluginManager pluginManager() {
        try {
            if (ownerPlugin == null || ownerPlugin.getServer() == null) {
                return null;
            }
            return ownerPlugin.getServer().getPluginManager();
        } catch (Throwable ex) {
            return null;
        }
    }

    private Plugin pluginByName(String name) {
        try {
            PluginManager manager = pluginManager();
            return manager == null ? null : manager.getPlugin(name);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static String safePluginName(Plugin plugin) {
        try {
            return plugin.getName();
        } catch (Throwable ex) {
            return null;
        }
    }

    private void logInfo(String message) {
        try {
            if (ownerPlugin != null && ownerPlugin.getLogger() != null) {
                ownerPlugin.getLogger().info(message);
            }
        } catch (Throwable ignored) {
            // Logging must never break a guard hook.
        }
    }

    private void logWarning(String message) {
        try {
            if (ownerPlugin != null && ownerPlugin.getLogger() != null) {
                ownerPlugin.getLogger().warning(message);
            }
        } catch (Throwable ignored) {
            // Logging must never break a guard hook.
        }
    }

    private static Object invokeGetter(Object target, String methodName) {
        if (target == null || methodName == null || methodName.isBlank()) {
            return null;
        }
        try {
            Method method = findMethod(target.getClass(), methodName);
            if (method == null) {
                return null;
            }
            try {
                method.setAccessible(true);
            } catch (Throwable ignored) {
                // Public methods remain invocable without forced access.
            }
            return method.invoke(target);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Entity invokeEntityGetter(Object target, String methodName) {
        Object value = invokeGetter(target, methodName);
        return value instanceof Entity entity ? entity : null;
    }

    private static boolean tryCancel(Object event) {
        if (event == null) {
            return false;
        }
        try {
            Method method = findMethod(event.getClass(), "setCancelled", boolean.class);
            if (method != null) {
                try {
                    method.setAccessible(true);
                } catch (Throwable ignored) {
                    // Public methods remain invocable without forced access.
                }
                method.invoke(event, true);
                return true;
            }
        } catch (Throwable ignored) {
            // Fall through to the Bukkit Cancellable view.
        }
        if (event instanceof Cancellable cancellable) {
            try {
                cancellable.setCancelled(true);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        try {
            return type.getMethod(name, parameterTypes);
        } catch (Throwable ignored) {
            // Search declared methods up the hierarchy below.
        }
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, parameterTypes);
            } catch (Throwable ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static Object defaultReturnValue(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == float.class) {
            return 0f;
        }
        if (returnType == double.class) {
            return 0d;
        }
        if (returnType == char.class) {
            return '\0';
        }
        if (returnType == Optional.class) {
            return Optional.empty();
        }
        return null;
    }
}
