package dev.fugu.servershop;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.reflect.Proxy;
import org.bukkit.Keyed;
import org.bukkit.Registry;

public final class TestRegistryAccess implements RegistryAccess {
    @Override
    @Deprecated
    @SuppressWarnings("removal")
    public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
        return emptyRegistry();
    }

    @Override
    public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
        return emptyRegistry();
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Registry<T> emptyRegistry() {
        return (Registry<T>)
                Proxy.newProxyInstance(
                        TestRegistryAccess.class.getClassLoader(),
                        new Class<?>[] {Registry.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("iterator")) {
                                return java.util.Collections.emptyIterator();
                            }
                            if (method.getName().equals("stream")) {
                                return java.util.stream.Stream.empty();
                            }
                            return null;
                        });
    }
}
