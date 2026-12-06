package dev.fugu.soundboard;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Bridges to FuguCore's {@code dev.fugu.api.pack.ResourcePackCoordinator} (B-134).
 *
 * <p>FuguSoundboard is loaded by Paper's modern plugin loader and does not declare FuguCore as a
 * classpath dependency, so the coordinator is reached through the service manager by name instead
 * of a compile-time reference. When FuguCore is absent (or older), every method is a no-op and the
 * host falls back to its own LAN-safe delivery.
 */
final class PackCoordinatorLink {
    static final String SERVICE_CLASS = "dev.fugu.api.pack.ResourcePackCoordinator";

    static final String ENTRY_CLASS = "dev.fugu.api.pack.PackEntry";

    private PackCoordinatorLink() {}

    static boolean available() {
        return coordinator() != null;
    }

    /** @return true when FuguCore accepted the pack */
    static boolean register(
            UUID id,
            String key,
            String label,
            String purpose,
            String publicUrl,
            String lanUrl,
            byte[] sha1,
            boolean required) {
        try {
            Object coordinator = coordinator();
            if (coordinator == null) {
                return false;
            }
            Class<?> entryClass =
                    Class.forName(ENTRY_CLASS, true, coordinator.getClass().getClassLoader());
            Constructor<?> constructor =
                    entryClass.getConstructor(
                            UUID.class,
                            String.class,
                            String.class,
                            String.class,
                            String.class,
                            String.class,
                            byte[].class,
                            boolean.class);
            Object entry =
                    constructor.newInstance(id, key, label, purpose, publicUrl, lanUrl, sha1, required);
            Method register = coordinator.getClass().getMethod("register", entryClass);
            register.invoke(coordinator, entry);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return false;
        }
    }

    static void unregister(String key) {
        try {
            Object coordinator = coordinator();
            if (coordinator == null) {
                return;
            }
            Method unregister = coordinator.getClass().getMethod("unregister", String.class);
            unregister.invoke(coordinator, key);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // The coordinator may already be gone during shutdown.
        }
    }

    private static Object coordinator() {
        try {
            for (Class<?> service : Bukkit.getServicesManager().getKnownServices()) {
                if (!SERVICE_CLASS.equals(service.getName())) {
                    continue;
                }
                RegisteredServiceProvider<?> registration =
                        Bukkit.getServicesManager().getRegistration(service);
                return registration == null ? null : registration.getProvider();
            }
        } catch (LinkageError | RuntimeException ignored) {
            // No FuguCore on this server.
        }
        return null;
    }
}
