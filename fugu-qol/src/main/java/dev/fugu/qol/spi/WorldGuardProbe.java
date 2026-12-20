package dev.fugu.qol.spi;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * Testable seam for the WorldGuard 7.0.19 reflective cell query (B-243c-1 Q4-3).
 *
 * <p>The production implementation ({@link #reflective()}) talks to WorldGuard/WorldEdit
 * purely by reflection through the WorldGuard plugin classloader and captures every
 * {@link Throwable} (including {@link LinkageError}) as {@code UNKNOWN} (fail-closed). Worlds
 * whose WorldGuard configuration has {@code useRegions == false} (the {@code fugu_raid} /
 * {@code fugu_hunt_arena} boss worlds) answer {@code UNOWNED} so the Fugu SPI providers stay
 * authoritative there.
 */
public interface WorldGuardProbe {

    /** Cell ownership verdict from a {@link WorldGuardProbe}. */
    enum Kind {
        UNOWNED,
        OWNED,
        UNKNOWN
    }

    /**
     * One probe verdict: {@code OWNED} carries the WorldGuard region id (or {@code "__global__"}),
     * {@code UNKNOWN} carries a diagnostic reason, {@code UNOWNED} carries neither.
     */
    record CellResult(Kind kind, String regionId, String reason) {
        public CellResult {
            kind = kind == null ? Kind.UNKNOWN : kind;
            regionId = regionId == null ? "" : regionId;
            reason = reason == null ? "" : reason;
            if (kind == Kind.UNKNOWN && regionId.isBlank() && reason.isBlank()) {
                reason = "worldguard query unknown";
            }
        }

        public static CellResult unowned() {
            return new CellResult(Kind.UNOWNED, "", "");
        }

        public static CellResult owned(String regionId) {
            return new CellResult(Kind.OWNED, regionId == null ? "" : regionId, "");
        }

        public static CellResult unknown(String reason) {
            return new CellResult(Kind.UNKNOWN, "", reason);
        }

        public boolean isOwned() {
            return kind == Kind.OWNED;
        }

        public boolean isUnknown() {
            return kind == Kind.UNKNOWN;
        }
    }

    /** {@code true} only when the plugin is enabled and the WG platform is reachable. */
    boolean isHealthy(Plugin wg);

    /** Reflective protection query for one block cell; never throws (fail-closed UNKNOWN). */
    CellResult queryCell(Plugin wg, UUID worldId, int x, int y, int z);

    /** Production reflective probe (all WorldGuard access via reflection). */
    static WorldGuardProbe reflective() {
        return ReflectiveWorldGuardProbe.INSTANCE;
    }

    /** Reflective WorldGuard 7 / WorldEdit 7 probe; every failure collapses to UNKNOWN/false. */
    final class ReflectiveWorldGuardProbe implements WorldGuardProbe {

        static final ReflectiveWorldGuardProbe INSTANCE = new ReflectiveWorldGuardProbe();

        private ReflectiveWorldGuardProbe() {}

        @Override
        public boolean isHealthy(Plugin wg) {
            try {
                if (wg == null || !wg.isEnabled()) {
                    return false;
                }
                ClassLoader cl = wg.getClass().getClassLoader();
                Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard", true, cl);
                Object wgInst = invoke(wgClass.getMethod("getInstance"), null);
                if (wgInst == null) {
                    return false;
                }
                Object platform = invoke(wgClass.getMethod("getPlatform"), wgInst);
                if (platform == null) {
                    return false;
                }
                Object globalStateManager =
                        invoke(platform.getClass().getMethod("getGlobalStateManager"), platform);
                if (globalStateManager == null) {
                    return false;
                }
                Object regionContainer =
                        invoke(platform.getClass().getMethod("getRegionContainer"), platform);
                return regionContainer != null;
            } catch (Throwable ex) {
                return false;
            }
        }

        @Override
        public CellResult queryCell(Plugin wg, UUID worldId, int x, int y, int z) {
            try {
                if (worldId == null || wg == null || !wg.isEnabled()) {
                    return CellResult.unknown("worldguard unavailable");
                }
                org.bukkit.World bukkitWorld = Bukkit.getWorld(worldId);
                if (bukkitWorld == null) {
                    return CellResult.unknown("worldguard world not loaded");
                }
                ClassLoader cl = wg.getClass().getClassLoader();
                Class<?> adapter =
                        Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", true, cl);
                Object weWorld =
                        invoke(adapter.getMethod("adapt", org.bukkit.World.class), null, bukkitWorld);
                if (weWorld == null) {
                    return CellResult.unknown("worldguard world adapt failed");
                }
                Class<?> weWorldType = Class.forName("com.sk89q.worldedit.world.World", true, cl);
                Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard", true, cl);
                Object wgInst = invoke(wgClass.getMethod("getInstance"), null);
                if (wgInst == null) {
                    return CellResult.unknown("worldguard instance unavailable");
                }
                Object platform = invoke(wgClass.getMethod("getPlatform"), wgInst);
                if (platform == null) {
                    return CellResult.unknown("worldguard platform unavailable");
                }
                Object cfgMgr = invoke(platform.getClass().getMethod("getGlobalStateManager"), platform);
                if (cfgMgr == null) {
                    return CellResult.unknown("worldguard global state manager unavailable");
                }
                Object worldCfg = invoke(cfgMgr.getClass().getMethod("get", weWorldType), cfgMgr, weWorld);
                if (worldCfg == null) {
                    return CellResult.unknown("worldguard world config unavailable");
                }
                boolean useRegions = readBooleanField(worldCfg, "useRegions");
                if (!useRegions) {
                    return CellResult.unowned();
                }
                Object container = invoke(platform.getClass().getMethod("getRegionContainer"), platform);
                if (container == null) {
                    return CellResult.unknown("worldguard region container unavailable");
                }
                Object regionManager =
                        invoke(container.getClass().getMethod("get", weWorldType), container, weWorld);
                if (regionManager == null) {
                    return CellResult.unknown("worldguard region manager unavailable");
                }
                Class<?> flagsClass =
                        Class.forName("com.sk89q.worldguard.protection.flags.Flags", true, cl);
                Object passthroughFlag = staticField(flagsClass, "PASSTHROUGH");
                Object buildFlag = staticField(flagsClass, "BUILD");
                Object blockBreakFlag = staticField(flagsClass, "BLOCK_BREAK");
                Object blockPlaceFlag = staticField(flagsClass, "BLOCK_PLACE");
                Class<?> flagClass =
                        Class.forName("com.sk89q.worldguard.protection.flags.Flag", true, cl);
                Class<?> stateClass = Class.forName(
                        "com.sk89q.worldguard.protection.flags.StateFlag$State", true, cl);
                Object allow = staticField(stateClass, "ALLOW");
                Object deny = staticField(stateClass, "DENY");

                Object globalRegion =
                        invoke(regionManager.getClass().getMethod("getRegion", String.class),
                                regionManager, "__global__");
                if (globalRegion != null
                        && (isDeny(getFlag(globalRegion, flagClass, buildFlag), deny)
                                || isDeny(getFlag(globalRegion, flagClass, blockBreakFlag), deny)
                                || isDeny(getFlag(globalRegion, flagClass, blockPlaceFlag), deny))) {
                    return CellResult.owned("__global__");
                }

                Class<?> bv3Class = Class.forName("com.sk89q.worldedit.math.BlockVector3", true, cl);
                Object point = invoke(bv3Class.getMethod("at", int.class, int.class, int.class), null, x, y, z);
                Object applicable =
                        invoke(regionManager.getClass().getMethod("getApplicableRegions", bv3Class),
                                regionManager, point);
                if (!(applicable instanceof Iterable<?> regions)) {
                    return CellResult.unknown("worldguard applicable regions unavailable");
                }
                for (Object region : regions) {
                    if (region == null) {
                        return CellResult.unknown("worldguard applicable region null");
                    }
                    Object idValue = invoke(region.getClass().getMethod("getId"), region);
                    if (!(idValue instanceof String id)) {
                        return CellResult.unknown("worldguard region id unavailable");
                    }
                    if ("__global__".equalsIgnoreCase(id)) {
                        continue;
                    }
                    if (isDeny(getFlag(region, flagClass, buildFlag), deny)
                            || isDeny(getFlag(region, flagClass, blockBreakFlag), deny)
                            || isDeny(getFlag(region, flagClass, blockPlaceFlag), deny)) {
                        return CellResult.owned(id);
                    }
                    if (isState(getFlag(region, flagClass, passthroughFlag), allow)) {
                        continue;
                    }
                    return CellResult.owned(id);
                }
                return CellResult.unowned();
            } catch (Throwable ex) {
                return CellResult.unknown("worldguard query failed: " + ex.getClass().getSimpleName());
            }
        }

        private static Object getFlag(Object region, Class<?> flagClass, Object flag) throws Exception {
            return invoke(region.getClass().getMethod("getFlag", flagClass), region, flag);
        }

        private static boolean isDeny(Object value, Object deny) {
            return deny != null && deny.equals(value);
        }

        private static boolean isState(Object value, Object expected) {
            return expected != null && expected.equals(value);
        }

        private static Object staticField(Class<?> type, String name) throws Exception {
            Field field = type.getField(name);
            try {
                return field.get(null);
            } catch (IllegalAccessException ex) {
                field.setAccessible(true);
                return field.get(null);
            }
        }

        private static boolean readBooleanField(Object target, String name) throws Exception {
            Field field = target.getClass().getField(name);
            try {
                return field.getBoolean(target);
            } catch (IllegalAccessException ex) {
                field.setAccessible(true);
                return field.getBoolean(target);
            }
        }

        private static Object invoke(Method method, Object target, Object... args) throws Exception {
            try {
                return method.invoke(target, args);
            } catch (IllegalAccessException ex) {
                method.setAccessible(true);
                return method.invoke(target, args);
            }
        }
    }
}
