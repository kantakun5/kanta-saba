package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabDataSource;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Caches the Bukkit Services {@link TabDataSource} list on the main thread.
 *
 * <p>PlaceholderAPI and the detail path read {@link #current()} only. Reading {@code
 * ServicesManager} there would touch Bukkit state from an async thread, and the list could change
 * while it is iterated.
 */
public final class TabProviderRegistry {
    private final Supplier<List<TabDataSource>> loader;
    private final AtomicReference<List<TabDataSource>> current = new AtomicReference<>(List.of());

    public TabProviderRegistry(Supplier<List<TabDataSource>> loader) {
        this.loader = Objects.requireNonNull(loader, "loader");
    }

    /** Main thread only. Failures keep the previous list instead of publishing a partial one. */
    public List<TabDataSource> refresh() {
        List<TabDataSource> loaded;
        try {
            loaded = loader.get();
        } catch (RuntimeException ex) {
            return current.get();
        }
        List<TabDataSource> next =
                loaded == null
                        ? List.of()
                        : List.copyOf(loaded.stream().filter(Objects::nonNull).toList());
        current.set(next);
        return next;
    }

    /** Immutable list; safe to iterate from any thread. */
    public List<TabDataSource> current() {
        return current.get();
    }

    public int size() {
        return current.get().size();
    }
}
