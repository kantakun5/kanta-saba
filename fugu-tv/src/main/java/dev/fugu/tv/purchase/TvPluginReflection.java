package dev.fugu.tv.purchase;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Constant-pool-isolated reflection helper. External plugin implementation types
 * (FuguCorePlugin, FuguVillagerBridgePlugin) are never referenced directly;
 * callers pass the plugin object as {@link Object} and method names as strings.
 */
final class TvPluginReflection {

    private TvPluginReflection() {}

    static Optional<Object> invokeNoArg(Object target, String methodName) {
        if (target == null || methodName == null) {
            return Optional.empty();
        }
        try {
            Method m = target.getClass().getMethod(methodName);
            m.setAccessible(true);
            return Optional.ofNullable(m.invoke(target));
        } catch (Throwable e) {
            return Optional.empty();
        }
    }

    static Optional<Object> invokeWithStringArg(Object target, String methodName, String arg) {
        if (target == null || methodName == null || arg == null) {
            return Optional.empty();
        }
        try {
            Method m = target.getClass().getMethod(methodName, String.class);
            m.setAccessible(true);
            return Optional.ofNullable(m.invoke(target, arg));
        } catch (Throwable e) {
            return Optional.empty();
        }
    }

    static boolean invokeBooleanNoArg(Object target, String methodName) {
        Optional<Object> v = invokeNoArg(target, methodName);
        return v.isPresent() && v.get() instanceof Boolean b && b;
    }
}
