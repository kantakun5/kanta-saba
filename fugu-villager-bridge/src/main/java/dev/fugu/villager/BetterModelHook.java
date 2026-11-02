package dev.fugu.villager;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Optional BetterModel bridge. BetterModel is a Paper plugin with its own class loader, so this
 * uses reflection instead of a hard compile-time dependency.
 *
 * <p>Attach path: {@code BetterModel.modelOrNull(id)} → {@code BukkitWrappers.wrap(entity)} →
 * {@code ModelRenderer.getOrCreate(platformEntity)}.
 */
public final class BetterModelHook {
    private final JavaPlugin plugin;
    private final boolean available;
    private final Method modelOrNull;
    private final Method modelKeys;
    private final Method wrap;
    private final Method getOrCreate;
    private final Map<UUID, Object> trackers = new HashMap<>();

    public BetterModelHook(JavaPlugin plugin) {
        this.plugin = plugin;
        Plugin better = Bukkit.getPluginManager().getPlugin("BetterModel");
        Method model = null;
        Method keys = null;
        Method wrapper = null;
        Method create = null;
        boolean ok = false;
        if (better != null) {
            try {
                ClassLoader loader = better.getClass().getClassLoader();
                Class<?> api = Class.forName("kr.toxicity.model.api.BetterModel", true, loader);
                model = api.getMethod("modelOrNull", String.class);
                keys = api.getMethod("modelKeys");
                Class<?> wrappers =
                        Class.forName("kr.toxicity.model.bukkit.util.BukkitWrappersKt", true, loader);
                wrapper = wrappers.getMethod("wrap", Entity.class);
                Class<?> platformEntity =
                        Class.forName(
                                "kr.toxicity.model.api.platform.PlatformEntity", true, loader);
                Class<?> renderer =
                        Class.forName(
                                "kr.toxicity.model.api.data.renderer.ModelRenderer", true, loader);
                create = renderer.getMethod("getOrCreate", platformEntity);
                ok = true;
            } catch (ReflectiveOperationException | LinkageError ex) {
                plugin.getLogger()
                        .warning("BetterModel found but its API is unavailable: " + ex.getMessage());
            }
        }
        this.available = ok;
        this.modelOrNull = model;
        this.modelKeys = keys;
        this.wrap = wrapper;
        this.getOrCreate = create;
    }

    public boolean available() {
        return available;
    }

    @SuppressWarnings("unchecked")
    public Set<String> keys() {
        if (!available) {
            return Set.of();
        }
        try {
            return Set.copyOf((Set<String>) modelKeys.invoke(null));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Set.of();
        }
    }

    @SuppressWarnings("unchecked")
    public void logModelKeys(Collection<String> wanted) {
        if (!available) {
            plugin.getLogger().info("BetterModel not installed; fixed traders use vanilla skins");
            return;
        }
        try {
            Set<String> keys = (Set<String>) modelKeys.invoke(null);
            if (keys.isEmpty()) {
                plugin.getLogger()
                        .info(
                                "BetterModel models are not loaded yet; traders attach their model on spawn");
                return;
            }
            plugin.getLogger().info("BetterModel model keys=" + keys);
            for (String id : wanted) {
                if (id != null && !id.isBlank() && !keys.contains(id)) {
                    plugin.getLogger()
                            .warning(
                                    "BetterModel model '"
                                            + id
                                            + "' is not loaded; that trader uses vanilla skins");
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            plugin.getLogger().warning("BetterModel model list failed: " + ex.getMessage());
        }
    }

    /** Attaches a model to the entity. Returns false when BetterModel is absent or the model fails. */
    public boolean apply(Entity entity, String model) {
        if (!available || entity == null || model == null || model.isBlank() || has(entity)) {
            return false;
        }
        try {
            Object renderer = modelOrNull.invoke(null, model);
            if (renderer == null) {
                plugin.getLogger()
                        .warning("BetterModel model '" + model + "' is not loaded; using vanilla");
                return false;
            }
            Object platformEntity = wrap.invoke(null, entity);
            Object tracker = getOrCreate.invoke(renderer, platformEntity);
            if (tracker == null) {
                return false;
            }
            trackers.put(entity.getUniqueId(), tracker);
            plugin.getLogger()
                    .info(
                            "BetterModel attached model="
                                    + model
                                    + " entity="
                                    + entity.getUniqueId());
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            plugin.getLogger()
                    .warning(
                            "BetterModel attach failed model="
                                    + model
                                    + " entity="
                                    + entity.getUniqueId()
                                    + ": "
                                    + ex.getMessage());
            return false;
        }
    }

    public boolean has(Entity entity) {
        Object tracker = trackers.get(entity.getUniqueId());
        if (tracker == null) {
            return false;
        }
        try {
            Object closed = tracker.getClass().getMethod("isClosed").invoke(tracker);
            if (Boolean.TRUE.equals(closed)) {
                trackers.remove(entity.getUniqueId());
                return false;
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return true;
        }
    }

    public void remove(Entity entity) {
        Object tracker = trackers.remove(entity.getUniqueId());
        if (tracker == null) {
            return;
        }
        try {
            tracker.getClass().getMethod("close").invoke(tracker);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            plugin.getLogger()
                    .fine("BetterModel close failed entity=" + entity.getUniqueId() + ": " + ex.getMessage());
        }
    }
}
