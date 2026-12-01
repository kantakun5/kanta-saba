package dev.fugu.raid;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.BiFunction;
import org.bukkit.Bukkit;
import org.bukkit.Server;

/**
 * Test-only Bukkit server stub.
 *
 * <p>{@code Bukkit.setServer} is one-shot and calls server build-info services, so these tests
 * install a {@link Proxy} directly into the private {@code Bukkit.server} field and restore the
 * previous value in {@code finally}. No production code is touched.
 */
final class BukkitServerTestSupport {
    private static final Field SERVER_FIELD = resolveServerField();

    private BukkitServerTestSupport() {}

    static Server install(Server server) {
        try {
            Server previous = (Server) SERVER_FIELD.get(null);
            SERVER_FIELD.set(null, server);
            return previous;
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Cannot install test Bukkit server", ex);
        }
    }

    static void restore(Server previous) {
        try {
            SERVER_FIELD.set(null, previous);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Cannot restore Bukkit server", ex);
        }
    }

    static Server server(BiFunction<Method, Object[], Object> handler) {
        return proxy(Server.class, handler);
    }

    static <T> T proxy(Class<T> type, BiFunction<Method, Object[], Object> handler) {
        InvocationHandler invocation =
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "Test" + type.getSimpleName();
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> null;
                        };
                    }
                    Object result = handler.apply(method, args == null ? new Object[0] : args);
                    return result != null ? result : defaultValue(method.getReturnType());
                };
        return type.cast(
                Proxy.newProxyInstance(
                        BukkitServerTestSupport.class.getClassLoader(),
                        new Class<?>[] {type},
                        invocation));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static Field resolveServerField() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot access Bukkit.server", ex);
        }
    }
}
