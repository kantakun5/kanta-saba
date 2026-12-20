package dev.fugu.qol.feature.b243c3;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * Reflective glue for third-party Bukkit events (VillagerInABukkit, SilkSpawners_v2, Hopplet,
 * Bookshelf). FuguQoL declares no compile-time dependency on those plugins: the event class is
 * loaded through the target plugin's own classloader and registered with
 * {@link PluginManager#registerEvent} at {@link EventPriority#HIGHEST} (or the caller's
 * priority). Registration is idempotent per (target plugin, event class, priority, listener);
 * a {@code PluginDisableEvent} forgets the keys so a later enable re-registers cleanly.
 */
public final class B243c3DynamicEventAdapter {

    /** One successful dynamic registration. */
    public record Registration(String pluginName, String eventClassName) {}

    private static final Set<String> REGISTERED_KEYS = ConcurrentHashMap.newKeySet();

    private B243c3DynamicEventAdapter() {}

    /**
     * Registers {@code executor} for {@code eventClassName} when the target plugin is enabled
     * and exposes the event class. Returns empty (never throws) when the plugin is absent or
     * disabled, the class is missing/not an {@link Event}, or registration was already done.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Optional<Registration> tryRegister(
            Plugin targetPlugin, Plugin ownerPlugin, String eventClassName, Listener listener,
            EventPriority priority, EventExecutor executor) {
        if (targetPlugin == null || ownerPlugin == null || eventClassName == null
                || eventClassName.isBlank() || listener == null || priority == null || executor == null) {
            return Optional.empty();
        }
        String pluginName;
        try {
            pluginName = targetPlugin.getName();
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (pluginName == null || pluginName.isBlank()) {
            return Optional.empty();
        }
        String key = pluginName + "|" + eventClassName + "|" + priority.name() + "|"
                + System.identityHashCode(listener);
        if (REGISTERED_KEYS.contains(key)) {
            return Optional.empty();
        }
        try {
            if (!targetPlugin.isEnabled()) {
                return Optional.empty();
            }
            ClassLoader loader = targetPlugin.getClass().getClassLoader();
            if (loader == null) {
                loader = B243c3DynamicEventAdapter.class.getClassLoader();
            }
            Class<?> eventClass = Class.forName(eventClassName, false, loader);
            if (!Event.class.isAssignableFrom(eventClass)) {
                return Optional.empty();
            }
            PluginManager manager = ownerPlugin.getServer() == null
                    ? null
                    : ownerPlugin.getServer().getPluginManager();
            if (manager == null) {
                return Optional.empty();
            }
            manager.registerEvent((Class) eventClass, listener, priority, executor, ownerPlugin, false);
            REGISTERED_KEYS.add(key);
            return Optional.of(new Registration(pluginName, eventClassName));
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    /** Forgets every registration key for one target plugin (called on PluginDisableEvent). */
    public static void forgetPlugin(String pluginName) {
        if (pluginName == null) {
            return;
        }
        String prefix = pluginName + "|";
        REGISTERED_KEYS.removeIf(key -> key.startsWith(prefix));
    }

    /** Forgets every registration key bound to one listener instance (cleanup). */
    public static void forgetListener(Listener listener) {
        if (listener == null) {
            return;
        }
        String suffix = "|" + System.identityHashCode(listener);
        REGISTERED_KEYS.removeIf(key -> key.endsWith(suffix));
    }

    /** Number of live registration keys (diagnostics/tests). */
    public static int registeredCount() {
        return REGISTERED_KEYS.size();
    }

    /** Invokes a public no-arg getter reflectively; {@code null} on any failure. */
    public static Object invokeGetter(Object target, String methodName) {
        if (target == null || methodName == null || methodName.isBlank()) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        } catch (Throwable ex) {
            return null;
        }
    }

    /** Typed getter variant: {@code null} when missing or of an unexpected type. */
    public static <T> T invokeGetter(Object target, String methodName, Class<T> type) {
        Object value = invokeGetter(target, methodName);
        return type != null && type.isInstance(value) ? type.cast(value) : null;
    }

    /** Entity-typed getter variant. */
    public static Entity invokeEntityGetter(Object target, String methodName) {
        return invokeGetter(target, methodName, Entity.class);
    }

    /** Player-typed getter variant (also accepts a plain {@link Player} value). */
    public static Player invokePlayerGetter(Object target, String methodName) {
        return invokeGetter(target, methodName, Player.class);
    }

    /** Location-typed getter variant. */
    public static Location invokeLocationGetter(Object target, String methodName) {
        return invokeGetter(target, methodName, Location.class);
    }

    /** Cancels a {@link Cancellable} event reflectively; false when cancellation failed. */
    public static boolean tryCancel(Object event) {
        if (event == null) {
            return false;
        }
        try {
            Method method = event.getClass().getMethod("setCancelled", boolean.class);
            method.invoke(event, true);
            return true;
        } catch (Throwable ex) {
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
    }

    /** Reads {@code isCancelled()} reflectively; false when unreadable. */
    public static boolean isCancelled(Object event) {
        if (event == null) {
            return false;
        }
        Object value = invokeGetter(event, "isCancelled");
        return value instanceof Boolean bool && bool;
    }

    /** Raw-length helper for Hopplet filter values (String / CharSequence / char[] / arrays). */
    public static int rawLength(Object raw) {
        if (raw == null) {
            return 0;
        }
        if (raw instanceof CharSequence text) {
            return text.length();
        }
        if (raw.getClass().isArray()) {
            return java.lang.reflect.Array.getLength(raw);
        }
        return String.valueOf(raw).length();
    }
}
