package dev.fugu.rpg.hunt;

import java.lang.reflect.Method;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/**
 * Optional BetterModel appearance. Loaded via BetterModel's classloader so FuguRpg can stay a
 * Bukkit plugin.yml while BetterModel is a Paper plugin.
 */
public final class HuntBetterModel {
    public static final String MODEL_ID = "nikillum";

    private HuntBetterModel() {}

    public static boolean available() {
        return Bukkit.getPluginManager().isPluginEnabled("BetterModel");
    }

    public static boolean attach(Plugin plugin, LivingEntity boss) {
        return attach(plugin, boss, modelId(plugin));
    }

    public static boolean attach(Plugin plugin, LivingEntity boss, String modelId) {
        if (plugin == null || boss == null || !available()) {
            return false;
        }
        boss.setSilent(true);
        boss.setInvisible(false);
        if (modelId == null || modelId.isBlank()) {
            modelId = modelId(plugin);
        }
        float extra = (float) plugin.getConfig().getDouble("hunt.model-scale", 1.0d);
        try {
            ClassLoader cl = loader();
            Class<?> betterModel = Class.forName("kr.toxicity.model.api.BetterModel", true, cl);
            Object renderer = betterModel.getMethod("modelOrNull", String.class).invoke(null, modelId);
            if (renderer == null) {
                plugin.getLogger()
                        .warning("BetterModel has no model '" + modelId + "' for boss=" + boss.getUniqueId());
                return false;
            }
            Class<?> adapter = Class.forName("kr.toxicity.model.api.bukkit.platform.BukkitAdapter", true, cl);
            Object adapted = adapter.getMethod("adapt", Entity.class).invoke(null, boss);
            Object modifier = huntModifier(cl);
            Object tracker = invokeGetOrCreate(renderer, adapted, modifier);
            if (tracker == null) {
                plugin.getLogger()
                        .warning("BetterModel failed to attach '" + modelId + "' for boss=" + boss.getUniqueId());
                return false;
            }
            Class<?> scalerType = Class.forName("kr.toxicity.model.api.tracker.ModelScaler", true, cl);
            Object scaler = scalerType.getMethod("entity").invoke(null);
            scaler = scalerType.getMethod("multiply", float.class).invoke(scaler, extra);
            tracker.getClass().getMethod("scaler", scalerType).invoke(tracker, scaler);
            applyHideOption(cl, tracker);
            snapTracker(tracker);
            forceUpdateTracker(tracker);
            return true;
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            plugin.getLogger()
                    .warning(
                            "BetterModel attach failed for model='"
                                    + modelId
                                    + "' boss="
                                    + boss.getUniqueId()
                                    + ": "
                                    + cause);
            return false;
        }
    }

    /** Re-applies EntityHideOption.DEFAULT on an attached tracker so the base mob remains hidden. */
    public static void reapplyHide(Plugin plugin, LivingEntity boss) {
        if (boss == null || !available()) {
            return;
        }
        try {
            ClassLoader cl = loader();
            Object tracker = firstTracker(boss.getUniqueId());
            if (tracker == null) {
                return;
            }
            applyHideOption(cl, tracker);
            forceUpdateTracker(tracker);
        } catch (ReflectiveOperationException e) {
            if (plugin != null) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                plugin.getLogger()
                        .warning("BetterModel reapplyHide failed for boss=" + boss.getUniqueId() + ": " + cause);
            }
        }
    }

    private static void applyHideOption(ClassLoader cl, Object tracker) throws ReflectiveOperationException {
        Class<?> hideType = Class.forName("kr.toxicity.model.api.tracker.EntityHideOption", true, cl);
        Object hide = hideType.getField("DEFAULT").get(null);
        tracker.getClass().getMethod("hideOption", hideType).invoke(tracker, hide);
    }

    private static void forceUpdateTracker(Object tracker) {
        try {
            tracker.getClass().getMethod("forceUpdate", boolean.class).invoke(tracker, true);
        } catch (ReflectiveOperationException ignored) {
            // older BetterModel builds may not expose forceUpdate(boolean)
        }
    }

    public static void play(Plugin plugin, LivingEntity boss, HuntCues cue) {
        if (plugin == null || boss == null || cue == null || !available()) {
            return;
        }
        String clip = cue.clip();
        if (clip == null) {
            return;
        }
        try {
            Object tracker = firstTracker(boss.getUniqueId());
            if (tracker == null) {
                plugin.getLogger().warning("BetterModel tracker missing for clip " + clip);
                return;
            }
            Object played =
                    tracker.getClass()
                            .getMethod("animate", String.class, playOnceType(loader()))
                            .invoke(tracker, clip, animationModifier(loader(), cue.holdLast()));
            if (played instanceof Boolean ok && !ok) {
                plugin.getLogger().warning("BetterModel has no clip '" + clip + "'");
            }
        } catch (ReflectiveOperationException e) {
            plugin.getLogger().warning("BetterModel play failed: " + e);
        }
    }

    public static void stop(LivingEntity boss, String clip) {
        if (boss == null || clip == null || clip.isBlank() || !available()) {
            return;
        }
        try {
            Object tracker = firstTracker(boss.getUniqueId());
            if (tracker == null) {
                return;
            }
            tracker.getClass().getMethod("stopAnimation", String.class).invoke(tracker, clip);
        } catch (ReflectiveOperationException ignored) {
            // clip may already be absent
        }
    }

    /** Zero display interpolation so a teleport does not stretch bones apart. */
    public static void snap(LivingEntity boss) {
        if (boss == null || !available()) {
            return;
        }
        try {
            Object tracker = firstTracker(boss.getUniqueId());
            if (tracker != null) {
                snapTracker(tracker);
            }
        } catch (ReflectiveOperationException ignored) {
            // blink still proceeds
        }
    }

    /** Re-read the base entity after an instant teleport. */
    public static void resync(LivingEntity boss) {
        if (boss == null || !available()) {
            return;
        }
        try {
            Object tracker = firstTracker(boss.getUniqueId());
            if (tracker == null) {
                return;
            }
            snapTracker(tracker);
            tracker.getClass().getMethod("updateBaseEntity").invoke(tracker);
            tracker.getClass().getMethod("forceUpdate", boolean.class).invoke(tracker, true);
        } catch (ReflectiveOperationException ignored) {
            // blink still proceeds
        }
    }

    public static void detach(UUID bossId) {
        if (bossId == null || !available()) {
            return;
        }
        try {
            ClassLoader cl = loader();
            Class<?> betterModel = Class.forName("kr.toxicity.model.api.BetterModel", true, cl);
            Object registry = betterModel.getMethod("registryOrNull", UUID.class).invoke(null, bossId);
            if (registry != null) {
                registry.getClass().getMethod("close").invoke(registry);
            }
        } catch (ReflectiveOperationException ignored) {
            // despawn still removes the entity
        }
    }

    private static String modelId(Plugin plugin) {
        String id = plugin.getConfig().getString("hunt.model-id", MODEL_ID);
        if (id == null || id.isBlank()) {
            return MODEL_ID;
        }
        return id.trim();
    }

    private static ClassLoader loader() {
        Plugin betterModel = Bukkit.getPluginManager().getPlugin("BetterModel");
        if (betterModel == null) {
            throw new IllegalStateException("BetterModel missing");
        }
        return betterModel.getClass().getClassLoader();
    }

    private static Object firstTracker(UUID bossId) throws ReflectiveOperationException {
        ClassLoader cl = loader();
        Class<?> betterModel = Class.forName("kr.toxicity.model.api.BetterModel", true, cl);
        Object registry = betterModel.getMethod("registryOrNull", UUID.class).invoke(null, bossId);
        if (registry == null) {
            return null;
        }
        return registry.getClass().getMethod("first").invoke(registry);
    }

    private static Object huntModifier(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> modifierType = Class.forName("kr.toxicity.model.api.tracker.TrackerModifier", true, cl);
        Object builder = modifierType.getMethod("builder").invoke(null);
        builder.getClass().getMethod("sightTrace", boolean.class).invoke(builder, false);
        return builder.getClass().getMethod("build").invoke(builder);
    }

    private static Class<?> playOnceType(ClassLoader cl) throws ReflectiveOperationException {
        return Class.forName("kr.toxicity.model.api.animation.AnimationModifier", true, cl);
    }

    private static Object animationModifier(ClassLoader cl, boolean holdLast) throws ReflectiveOperationException {
        Class<?> modifierType = playOnceType(cl);
        Class<?> typeEnum = Class.forName("kr.toxicity.model.api.animation.AnimationIterator$Type", true, cl);
        String typeName = holdLast ? "HOLD_ON_LAST" : "PLAY_ONCE";
        @SuppressWarnings({"unchecked", "rawtypes"})
        Object type = Enum.valueOf((Class) typeEnum, typeName);
        Object builder = modifierType.getMethod("builder").invoke(null);
        builder.getClass().getMethod("type", typeEnum).invoke(builder, type);
        builder.getClass().getMethod("override", Boolean.class).invoke(builder, Boolean.TRUE);
        builder.getClass().getMethod("start", int.class).invoke(builder, 0);
        builder.getClass().getMethod("end", int.class).invoke(builder, 0);
        try {
            builder.getClass().getMethod("priority", int.class).invoke(builder, 1000);
        } catch (NoSuchMethodException ignored) {
            // 3.4.1 has priority; older jars skip
        }
        return builder.getClass().getMethod("build").invoke(builder);
    }

    private static Object invokeGetOrCreate(Object renderer, Object adapted, Object modifier)
            throws ReflectiveOperationException {
        Method found = null;
        for (Method method : renderer.getClass().getMethods()) {
            if (!"getOrCreate".equals(method.getName()) || method.getParameterCount() != 2) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            if (!types[1].getName().contains("TrackerModifier")) {
                continue;
            }
            if (types[0].isInstance(adapted)) {
                found = method;
                break;
            }
            if (found == null) {
                found = method;
            }
        }
        return found == null ? null : found.invoke(renderer, adapted, modifier);
    }

    private static void snapTracker(Object tracker) throws ReflectiveOperationException {
        Object stream = tracker.getClass().getMethod("displays").invoke(tracker);
        if (stream instanceof java.util.stream.Stream<?> s) {
            s.forEach(
                    display -> {
                        try {
                            zeroMove(display);
                        } catch (ReflectiveOperationException e) {
                            throw new IllegalStateException(e);
                        }
                    });
            return;
        }
        if (stream instanceof Iterable<?> iterable) {
            for (Object display : iterable) {
                zeroMove(display);
            }
        }
    }

    private static void zeroMove(Object display) throws ReflectiveOperationException {
        if (display != null) {
            display.getClass().getMethod("moveDuration", int.class).invoke(display, 0);
        }
    }
}
