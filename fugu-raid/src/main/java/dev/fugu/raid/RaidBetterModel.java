package dev.fugu.raid;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * Optional BetterModel 3.4.1 integration for Fugu Raid bosses. Uses BetterModel's own classloader
 * via reflection so FuguRaid stays a Bukkit plugin with safe no-op fallback when BetterModel is not
 * installed.
 */
public final class RaidBetterModel {
    /** Testable seam for BetterModel dispatch without requiring BetterModel on test classpath. */
    public interface Bridge {
        boolean available();

        void attach(Plugin plugin, LivingEntity boss, String modelId, float scale);

        void play(Plugin plugin, LivingEntity boss, String modelId, String clip, boolean holdLast);

        void stop(LivingEntity boss, String clip);

        void snap(LivingEntity boss);

        void resync(LivingEntity boss);

        void detach(UUID bossId);
    }

    public static final Bridge REFLECTION_BRIDGE = new ReflectionBridge();
    private static volatile Bridge activeBridge = REFLECTION_BRIDGE;

    private RaidBetterModel() {}

    static Bridge bridge() {
        return activeBridge;
    }

    static void setBridge(Bridge bridge) {
        activeBridge = bridge != null ? bridge : REFLECTION_BRIDGE;
    }

    static void resetBridge() {
        activeBridge = REFLECTION_BRIDGE;
    }

    public static boolean available() {
        return activeBridge.available();
    }

    public static void attach(Plugin plugin, LivingEntity boss, RaidBossArchetype archetype) {
        if (plugin == null || boss == null || archetype == null) {
            return;
        }
        activeBridge.attach(plugin, boss, archetype.modelId(), archetype.modelScale());
    }

    public static void attach(Plugin plugin, LivingEntity boss, String modelId, float scale) {
        if (plugin == null || boss == null || modelId == null || modelId.isBlank()) {
            return;
        }
        activeBridge.attach(plugin, boss, modelId, scale);
    }

    public static void play(
            Plugin plugin,
            LivingEntity boss,
            RaidBossArchetype archetype,
            String clip,
            boolean holdLast) {
        if (plugin == null || boss == null || clip == null || clip.isBlank()) {
            return;
        }
        String modelId = archetype != null ? archetype.modelId() : null;
        activeBridge.play(plugin, boss, modelId, clip, holdLast);
    }

    public static void play(
            Plugin plugin, LivingEntity boss, String modelId, String clip, boolean holdLast) {
        if (plugin == null || boss == null || clip == null || clip.isBlank()) {
            return;
        }
        activeBridge.play(plugin, boss, modelId, clip, holdLast);
    }

    public static void stop(LivingEntity boss, String clip) {
        if (boss == null || clip == null || clip.isBlank()) {
            return;
        }
        activeBridge.stop(boss, clip);
    }

    /** Zero display interpolation so a teleport does not stretch bones apart. */
    public static void snap(LivingEntity boss) {
        if (boss == null) {
            return;
        }
        activeBridge.snap(boss);
    }

    /** Re-read the base entity after an instant teleport. */
    public static void resync(LivingEntity boss) {
        if (boss == null) {
            return;
        }
        activeBridge.resync(boss);
    }

    public static void detach(UUID bossId) {
        if (bossId == null) {
            return;
        }
        activeBridge.detach(bossId);
    }

    private static final class ReflectionBridge implements Bridge {
        @Override
        public boolean available() {
            if (Bukkit.getServer() == null) {
                return false;
            }
            try {
                PluginManager pm = Bukkit.getPluginManager();
                return pm != null && pm.isPluginEnabled("BetterModel");
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public void attach(Plugin plugin, LivingEntity boss, String modelId, float scale) {
            if (plugin == null
                    || boss == null
                    || !boss.isValid()
                    || boss.isDead()
                    || modelId == null
                    || modelId.isBlank()
                    || !available()) {
                return;
            }
            float effectiveScale = (Float.isFinite(scale) && scale > 0.0f) ? scale : 1.0f;
            try {
                ClassLoader cl = loader();
                Class<?> betterModel = Class.forName("kr.toxicity.model.api.BetterModel", true, cl);
                Object renderer = betterModel.getMethod("modelOrNull", String.class).invoke(null, modelId);
                if (renderer == null) {
                    plugin.getLogger().warning("BetterModel has no raid model '" + modelId + "'");
                    return;
                }
                Class<?> adapter = Class.forName("kr.toxicity.model.api.bukkit.platform.BukkitAdapter", true, cl);
                Object adapted = adapter.getMethod("adapt", Entity.class).invoke(null, boss);
                Object modifier = raidModifier(cl);
                Object tracker = invokeGetOrCreate(renderer, adapted, modifier);
                if (tracker == null) {
                    plugin.getLogger().warning("BetterModel failed to attach raid model " + modelId);
                    return;
                }
                Class<?> scalerType = Class.forName("kr.toxicity.model.api.tracker.ModelScaler", true, cl);
                Object scaler = scalerType.getMethod("entity").invoke(null);
                scaler = scalerType.getMethod("multiply", float.class).invoke(scaler, effectiveScale);
                tracker.getClass().getMethod("scaler", scalerType).invoke(tracker, scaler);
                Class<?> hideType = Class.forName("kr.toxicity.model.api.tracker.EntityHideOption", true, cl);
                Object hide = hideType.getField("DEFAULT").get(null);
                tracker.getClass().getMethod("hideOption", hideType).invoke(tracker, hide);
                snapTracker(tracker);
                boss.setSilent(true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLogger().warning("BetterModel raid attach failed for " + modelId + ": " + e);
            }
        }

        @Override
        public void play(
                Plugin plugin, LivingEntity boss, String modelId, String clip, boolean holdLast) {
            if (plugin == null
                    || boss == null
                    || !boss.isValid()
                    || (boss.isDead() && !RaidBossArchetype.CLIP_DEATH.equals(clip))
                    || clip == null
                    || clip.isBlank()
                    || !available()) {
                return;
            }
            try {
                Object tracker = firstTracker(boss.getUniqueId());
                if (tracker == null) {
                    return;
                }
                ClassLoader cl = loader();
                Object played =
                        tracker.getClass()
                                .getMethod("animate", String.class, animationModifierType(cl))
                                .invoke(tracker, clip, animationModifier(cl, holdLast));
                if (played instanceof Boolean ok && !ok) {
                    plugin.getLogger().fine("BetterModel has no clip '" + clip + "' for " + modelId);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLogger().warning("BetterModel raid play failed for " + clip + ": " + e);
            }
        }

        @Override
        public void stop(LivingEntity boss, String clip) {
            if (boss == null || clip == null || clip.isBlank() || !available()) {
                return;
            }
            try {
                Object tracker = firstTracker(boss.getUniqueId());
                if (tracker != null) {
                    tracker.getClass().getMethod("stopAnimation", String.class).invoke(tracker, clip);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // clip may already be absent
            }
        }

        @Override
        public void snap(LivingEntity boss) {
            if (boss == null || !boss.isValid() || boss.isDead() || !available()) {
                return;
            }
            try {
                Object tracker = firstTracker(boss.getUniqueId());
                if (tracker != null) {
                    snapTracker(tracker);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // teleport still proceeds
            }
        }

        @Override
        public void resync(LivingEntity boss) {
            if (boss == null || !boss.isValid() || boss.isDead() || !available()) {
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
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // teleport still proceeds
            }
        }

        @Override
        public void detach(UUID bossId) {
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
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // despawn still removes the entity
            }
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

        private static Object raidModifier(ClassLoader cl) throws ReflectiveOperationException {
            Class<?> modifierType = Class.forName("kr.toxicity.model.api.tracker.TrackerModifier", true, cl);
            Object builder = modifierType.getMethod("builder").invoke(null);
            builder.getClass().getMethod("sightTrace", boolean.class).invoke(builder, false);
            return builder.getClass().getMethod("build").invoke(builder);
        }

        private static Class<?> animationModifierType(ClassLoader cl) throws ReflectiveOperationException {
            return Class.forName("kr.toxicity.model.api.animation.AnimationModifier", true, cl);
        }

        private static Object animationModifier(ClassLoader cl, boolean holdLast)
                throws ReflectiveOperationException {
            Class<?> modifierType = animationModifierType(cl);
            Class<?> typeEnum =
                    Class.forName("kr.toxicity.model.api.animation.AnimationIterator$Type", true, cl);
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
            if (stream instanceof Stream<?> s) {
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
}
