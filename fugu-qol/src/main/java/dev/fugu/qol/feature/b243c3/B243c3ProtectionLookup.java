package dev.fugu.qol.feature.b243c3;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * Common protected-area lookup for the B-243c-3 external-plugin guards.
 *
 * <p>Verdict priority: arena world ({@code fugu_raid} / {@code fugu_hunt_arena}, always blocked)
 * &gt; player action restriction ({@code PlayerActionGuardSpi}) &gt; protected-block SPI verdict.
 * The live SPI queries are delegated to the package-private {@link B243c3SpiBridgeHelper}; this
 * class exposes no {@code dev.fugu.api.qol.*} type in any public signature (Profile S isolation)
 * and catches {@link LinkageError} / {@link RuntimeException} from the helper fail-closed.
 * WorldGuard is queried reflectively only when the plugin is actually enabled.
 */
public final class B243c3ProtectionLookup {

    /** Protection verdict for one coordinate (or one player). */
    public enum Verdict {
        /** Inside {@code fugu_raid} / {@code fugu_hunt_arena}: always blocked, OP included. */
        PROTECTED_ARENA_WORLD,
        /** A {@code PlayerActionGuardSpi} restricts this player: always blocked. */
        ACTION_RESTRICTED,
        /** Fail-closed unknown (SPI missing, not ready, null/UNKNOWN answer, ...). */
        UNKNOWN,
        /** Owned by another player (FuguSignShop chest of someone else). */
        OWNED_BY_OTHER,
        /** Owned by a system plugin (any non-SignShop {@code OWNED} answer). */
        OWNED_BY_SYSTEM,
        /** The actor's own SignShop chest (owner match or SignShop admin permission). */
        OWNED_BY_SELF,
        /** Proven unowned by every registered provider. */
        UNOWNED
    }

    /** Plaza ownership resolution state for one world UID (UNKNOWN is fail-closed). */
    public enum PlazaOwnershipState {
        /** Ownership-verified adventure plaza world. */
        OWNED,
        /** Proven not an owned plaza world. */
        UNOWNED,
        /** Ownership could not be proven (SPI failure/conflict): fail closed. */
        UNKNOWN
    }

    /** SPI backend seam (live implementation delegates to {@link B243c3SpiBridgeHelper}). */
    interface SpiBackend {
        boolean actionRestricted(UUID playerId, UUID worldId);

        Verdict blockVerdict(
                UUID worldId, int x, int y, int z, Block block, UUID actorId, boolean signShopAdmin);

        default boolean isOwnedPlazaWorld(UUID worldId) {
            return false;
        }

        default PlazaOwnershipState queryPlazaWorld(UUID worldId) {
            if (worldId == null) {
                return PlazaOwnershipState.UNOWNED;
            }
            try {
                return isOwnedPlazaWorld(worldId)
                        ? PlazaOwnershipState.OWNED
                        : PlazaOwnershipState.UNOWNED;
            } catch (LinkageError | RuntimeException ex) {
                return PlazaOwnershipState.UNKNOWN;
            }
        }
    }

    private final SpiBackend backend;
    private final Supplier<PluginManager> pluginManagers;
    private final Set<UUID> knownOwnedPlazaWorlds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Live lookup backed by the Bukkit {@code ServicesManager} SPI registrations. */
    public B243c3ProtectionLookup() {
        this(liveBackend(), B243c3ProtectionLookup::currentPluginManager);
    }

    B243c3ProtectionLookup(SpiBackend backend, Supplier<PluginManager> pluginManagers) {
        this.backend = backend;
        this.pluginManagers = pluginManagers != null ? pluginManagers : () -> null;
    }

    private static SpiBackend liveBackend() {
        return new SpiBackend() {
            @Override
            public boolean actionRestricted(UUID playerId, UUID worldId) {
                return B243c3SpiBridgeHelper.liveActionRestricted(playerId, worldId);
            }

            @Override
            public Verdict blockVerdict(
                    UUID worldId, int x, int y, int z, Block block, UUID actorId, boolean signShopAdmin) {
                return B243c3SpiBridgeHelper.liveBlockVerdict(
                        currentPluginManager(), worldId, x, y, z, block, actorId, signShopAdmin);
            }

            @Override
            public PlazaOwnershipState queryPlazaWorld(UUID worldId) {
                try {
                    return B243c3SpiBridgeHelper.liveQueryPlazaWorld(worldId);
                } catch (LinkageError | RuntimeException ex) {
                    return PlazaOwnershipState.UNKNOWN;
                }
            }

            @Override
            public boolean isOwnedPlazaWorld(UUID worldId) {
                return queryPlazaWorld(worldId) == PlazaOwnershipState.OWNED;
            }
        };
    }

    private static PluginManager currentPluginManager() {
        try {
            var server = Bukkit.getServer();
            return server == null ? null : server.getPluginManager();
        } catch (Throwable ex) {
            return null;
        }
    }

    // ---- verdict classification ----

    /** True for the two unconditionally protected arena worlds (case-insensitive). */
    public static boolean isArenaWorldName(String worldName) {
        if (worldName == null) {
            return false;
        }
        String normalized = worldName.strip().toLowerCase(Locale.ROOT);
        return normalized.equals("fugu_raid") || normalized.equals("fugu_hunt_arena");
    }

    /**
     * Resolves plaza ownership for one world UID. A UID once proven OWNED is latched for this
     * lookup generation: it stays protected even if the SPI later stops, unregisters or throws
     * while the world remains loaded. A backend failure/null answer is UNKNOWN (fail-closed),
     * never silently UNOWNED.
     */
    public PlazaOwnershipState resolvePlazaOwnership(UUID worldId) {
        if (worldId == null) {
            return PlazaOwnershipState.UNOWNED;
        }
        PlazaOwnershipState state;
        try {
            state = backend.queryPlazaWorld(worldId);
        } catch (LinkageError | RuntimeException ex) {
            state = null;
        }
        if (state == null) {
            state = PlazaOwnershipState.UNKNOWN;
        }
        if (state == PlazaOwnershipState.OWNED) {
            knownOwnedPlazaWorlds.add(worldId);
            return PlazaOwnershipState.OWNED;
        }
        if (knownOwnedPlazaWorlds.contains(worldId)) {
            return PlazaOwnershipState.OWNED;
        }
        return state;
    }

    /**
     * True for an unconditionally protected dedicated world: a named arena world, or a world
     * whose UID is ownership-verified as the adventure plaza. A merely name-matched
     * {@code fugu_hub} without ownership proof is never protected by name alone.
     */
    public boolean isProtectedDedicatedWorld(String worldName, UUID worldId) {
        return isArenaWorldName(worldName) || resolvePlazaOwnership(worldId) == PlazaOwnershipState.OWNED;
    }

    /** World-object form of {@link #isProtectedDedicatedWorld(String, UUID)}. */
    public boolean isProtectedDedicatedWorld(World world) {
        if (world == null) {
            return false;
        }
        String worldName = null;
        UUID worldId = null;
        try {
            worldName = world.getName();
        } catch (RuntimeException | LinkageError ignored) {
            worldName = null;
        }
        try {
            worldId = world.getUID();
        } catch (RuntimeException | LinkageError ignored) {
            worldId = null;
        }
        return isProtectedDedicatedWorld(worldName, worldId);
    }

    /** Arena and action-restriction verdicts block every actor, OP included. */
    public static boolean isHardBlocking(Verdict verdict) {
        return verdict == Verdict.PROTECTED_ARENA_WORLD || verdict == Verdict.ACTION_RESTRICTED;
    }

    /** UNKNOWN / owned-by-other / owned-by-system verdicts (soft blocks, see {@link #blocks}). */
    public static boolean isSoftBlocking(Verdict verdict) {
        return verdict == Verdict.UNKNOWN
                || verdict == Verdict.OWNED_BY_OTHER
                || verdict == Verdict.OWNED_BY_SYSTEM;
    }

    /**
     * Blocking rule: hard verdicts always block; soft verdicts block unless the actor is OP and
     * {@code softBlocksOp} is false. A {@code null} verdict is fail-closed (blocking).
     */
    public static boolean blocks(Verdict verdict, boolean actorIsOp, boolean softBlocksOp) {
        if (verdict == null) {
            return true;
        }
        if (isHardBlocking(verdict)) {
            return true;
        }
        if (isSoftBlocking(verdict)) {
            return softBlocksOp || !actorIsOp;
        }
        return false;
    }

    /**
     * Classifies one block coordinate: arena world first, then the player-action guard, then the
     * protected-block SPI aggregation. Any backend failure collapses to {@link Verdict#UNKNOWN}.
     */
    public Verdict classifyBlock(String worldName, UUID worldId, int x, int y, int z, Block block, Player actor) {
        if (isArenaWorldName(worldName)) {
            return Verdict.PROTECTED_ARENA_WORLD;
        }
        PlazaOwnershipState plazaState = resolvePlazaOwnership(worldId);
        if (plazaState == PlazaOwnershipState.OWNED) {
            return Verdict.PROTECTED_ARENA_WORLD;
        }
        UUID actorId = actor == null ? null : safeUniqueId(actor);
        if (actorId != null && isActionRestrictedSafe(actorId, worldId)) {
            return Verdict.ACTION_RESTRICTED;
        }
        if (plazaState == PlazaOwnershipState.UNKNOWN) {
            return Verdict.UNKNOWN;
        }
        if (worldId == null) {
            return Verdict.UNKNOWN;
        }
        boolean signShopAdmin = actor != null && safeHasPermission(actor, "fugu.signshop.admin");
        try {
            Verdict verdict = backend.blockVerdict(worldId, x, y, z, block, actorId, signShopAdmin);
            return verdict == null ? Verdict.UNKNOWN : verdict;
        } catch (LinkageError | RuntimeException ex) {
            return Verdict.UNKNOWN;
        }
    }

    /** Classifies a location (block coordinates taken from the location itself). */
    public Verdict classifyLocation(Location location, Player actor) {
        if (location == null) {
            return Verdict.UNKNOWN;
        }
        World world;
        try {
            world = location.getWorld();
        } catch (RuntimeException ex) {
            return Verdict.UNKNOWN;
        }
        String worldName = null;
        UUID worldId = null;
        if (world != null) {
            try {
                worldName = world.getName();
            } catch (RuntimeException ignored) {
                worldName = null;
            }
            try {
                worldId = world.getUID();
            } catch (RuntimeException ignored) {
                worldId = null;
            }
        }
        Block block = null;
        try {
            block = location.getBlock();
        } catch (RuntimeException ignored) {
            block = null;
        }
        int bx;
        int by;
        int bz;
        try {
            bx = location.getBlockX();
            by = location.getBlockY();
            bz = location.getBlockZ();
        } catch (RuntimeException ex) {
            return Verdict.UNKNOWN;
        }
        return classifyBlock(worldName, worldId, bx, by, bz, block, actor);
    }

    /** Classifies the player's own position (arena world of the player included). */
    public Verdict classifyPlayer(Player player) {
        if (player == null) {
            return Verdict.UNKNOWN;
        }
        Location location = safeLocation(player);
        if (location == null) {
            return Verdict.UNKNOWN;
        }
        return classifyLocation(location, player);
    }

    /** True when any registered {@code PlayerActionGuardSpi} restricts this player. */
    public boolean isPlayerActionRestricted(Player player) {
        if (player == null) {
            return false;
        }
        UUID playerId = safeUniqueId(player);
        if (playerId == null) {
            return true;
        }
        UUID worldId = null;
        World world = safeWorld(player);
        if (world != null) {
            try {
                worldId = world.getUID();
            } catch (RuntimeException ignored) {
                worldId = null;
            }
        }
        return isActionRestrictedSafe(playerId, worldId);
    }

    private boolean isActionRestrictedSafe(UUID playerId, UUID worldId) {
        try {
            return backend.actionRestricted(playerId, worldId);
        } catch (LinkageError | RuntimeException ex) {
            // SPI classes unavailable (Profile S) or backend failure: fail closed.
            return true;
        }
    }

    /**
     * Combined area check used by most guards: verdict blocking (hard always; soft unless OP
     * bypass is enabled) plus the WorldGuard build check for non-OP actors.
     *
     * @param opBypassesSoftBlocks true for SilkSpawners/Bookshelf/Hopplet-filter/MinecartTrains
     *     (OP bypasses UNKNOWN/owned soft verdicts); false for VillagerInABukkit (soft verdicts
     *     block OP as well)
     */
    public boolean isAreaBlocked(Location location, Player actor, boolean opBypassesSoftBlocks) {
        boolean actorIsOp = actor != null && safeIsOp(actor);
        Verdict verdict;
        if (location != null) {
            verdict = classifyLocation(location, actor);
        } else if (actor != null) {
            verdict = classifyPlayer(actor);
        } else {
            return true;
        }
        if (blocks(verdict, actorIsOp, !opBypassesSoftBlocks)) {
            return true;
        }
        return !actorIsOp && isWorldGuardBuildDenied(actor, location);
    }

    // ---- WorldGuard reflective check (skipped entirely when WorldGuard is absent/disabled) ----

    /**
     * WorldGuard build check via reflection
     * ({@code WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery()} +
     * {@code WorldGuardPlugin.inst().wrapPlayer(player)} + {@code testBuild}). Returns
     * {@code true} (deny) for non-OP actors when WorldGuard is enabled but the reflection chain
     * fails or {@code testBuild} is not {@code true}. Returns {@code false} (skip) when
     * WorldGuard is not installed, not enabled, the actor is OP, or no player/location is given.
     */
    public boolean isWorldGuardBuildDenied(Player player, Location location) {
        if (player == null || location == null || safeIsOp(player)) {
            return false;
        }
        PluginManager pm;
        try {
            pm = pluginManagers.get();
        } catch (RuntimeException ex) {
            pm = null;
        }
        if (pm == null) {
            return false;
        }
        Plugin plugin;
        try {
            plugin = pm.getPlugin("WorldGuard");
        } catch (RuntimeException ex) {
            return false;
        }
        if (plugin == null) {
            return false;
        }
        boolean enabled;
        try {
            enabled = plugin.isEnabled();
        } catch (RuntimeException ex) {
            return false;
        }
        if (!enabled) {
            return false;
        }
        // WorldGuard is enabled: any failure to prove build permission denies (fail-closed).
        try {
            ClassLoader loader = plugin.getClass().getClassLoader();
            if (loader == null) {
                loader = B243c3ProtectionLookup.class.getClassLoader();
            }
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard", false, loader);
            Object instance = invokeStaticNoArg(wgClass, "getInstance");
            if (instance == null) {
                return true;
            }
            Object platform = invokeNoArg(instance, "getPlatform");
            Object container = platform == null ? null : invokeNoArg(platform, "getRegionContainer");
            Object query = container == null ? null : invokeNoArg(container, "createQuery");
            if (query == null) {
                return true;
            }
            Class<?> wgPluginClass =
                    Class.forName("com.sk89q.worldguard.bukkit.WorldGuardPlugin", false, loader);
            Object wgPlugin = invokeStaticNoArg(wgPluginClass, "inst");
            if (wgPlugin == null) {
                wgPlugin = invokeStaticNoArg(wgPluginClass, "getInstance");
            }
            if (wgPlugin == null) {
                return true;
            }
            Object wrapped = invokeOneArg(wgPlugin, "wrapPlayer", player);
            if (wrapped == null) {
                wrapped = invokeOneArg(wgPlugin, "createPlayer", player);
            }
            if (wrapped == null) {
                return true;
            }
            Object weLocation = adaptWorldEditLocation(location, pm, loader);
            Boolean allowed = invokeTestBuild(query, location, weLocation, wrapped, player);
            return allowed == null || !allowed;
        } catch (Throwable ex) {
            return true;
        }
    }

    /**
     * Resolves the WorldEdit {@code Location} for one Bukkit location via
     * {@code com.sk89q.worldedit.bukkit.BukkitAdapter.adapt(Location)}. Tries the WorldGuard
     * plugin classloader first, then the {@code WorldEdit} / {@code FastAsyncWorldEdit} plugin
     * classloaders (when present), then this class's own classloader. Returns {@code null} when
     * no adapter can be resolved (callers then fall back / fail closed).
     */
    static Object adaptWorldEditLocation(Location location, PluginManager pm, ClassLoader wgLoader) {
        if (location == null) {
            return null;
        }
        for (ClassLoader candidate : worldEditClassLoaderCandidates(pm, wgLoader)) {
            if (candidate == null) {
                continue;
            }
            Object adapted = adaptViaBukkitAdapter(candidate, location);
            if (adapted != null) {
                return adapted;
            }
        }
        return null;
    }

    static List<ClassLoader> worldEditClassLoaderCandidates(PluginManager pm, ClassLoader wgLoader) {
        Set<ClassLoader> loaders = new LinkedHashSet<>();
        if (wgLoader != null) {
            loaders.add(wgLoader);
        }
        if (pm != null) {
            for (String pluginName : new String[] {"WorldEdit", "FastAsyncWorldEdit"}) {
                try {
                    Plugin plugin = pm.getPlugin(pluginName);
                    if (plugin != null && plugin.getClass() != null) {
                        ClassLoader pluginLoader = plugin.getClass().getClassLoader();
                        if (pluginLoader != null) {
                            loaders.add(pluginLoader);
                        }
                    }
                } catch (Throwable ignored) {
                    // Plugin lookup is best-effort; other candidates may still resolve.
                }
            }
        }
        ClassLoader own = B243c3ProtectionLookup.class.getClassLoader();
        if (own != null) {
            loaders.add(own);
        }
        return new ArrayList<>(loaders);
    }

    static Object adaptViaBukkitAdapter(ClassLoader loader, Location location) {
        if (loader == null || location == null) {
            return null;
        }
        Class<?> adapterClass;
        try {
            adapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", false, loader);
        } catch (Throwable ex) {
            return null;
        }
        return adaptViaBukkitAdapterClass(adapterClass, location);
    }

    /** Invokes a static {@code adapt} accepting one Bukkit {@link Location} on the given class. */
    static Object adaptViaBukkitAdapterClass(Class<?> adapterClass, Location location) {
        if (adapterClass == null || location == null) {
            return null;
        }
        for (Method method : adapterClass.getMethods()) {
            if (!"adapt".equals(method.getName())
                    || !Modifier.isStatic(method.getModifiers())
                    || method.getParameterCount() != 1) {
                continue;
            }
            if (!method.getParameterTypes()[0].isAssignableFrom(Location.class)) {
                continue;
            }
            try {
                return method.invoke(null, location);
            } catch (Throwable ex) {
                return null;
            }
        }
        return null;
    }

    /**
     * WorldGuard {@code testBuild} invocation. Real WorldGuard 7 exposes
     * {@code testBuild(com.sk89q.worldedit.util.Location, LocalPlayer, StateFlag...)} (3 params,
     * varargs): when {@code weLocation} is non-null that overload is matched first
     * ({@code params[0].isInstance(weLocation)}, {@code params[1]} accepts the wrapped player
     * or the raw player, {@code params[2].isArray()}) and invoked with an empty flags array.
     * The legacy 2-arg fake overload {@code testBuild(org.bukkit.Location, wrapped/player)} is
     * kept as a fallback. Returns {@code null} (fail-closed upstream) when nothing resolves.
     */
    static Boolean invokeTestBuild(
            Object query, Location location, Object weLocation, Object wrapped, Player player) {
        if (query == null) {
            return null;
        }
        // Real WorldGuard 7 path: 3-arg varargs with a WorldEdit Location.
        if (weLocation != null) {
            for (Method method : query.getClass().getMethods()) {
                if (!"testBuild".equals(method.getName()) || method.getParameterCount() != 3) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (!params[0].isInstance(weLocation) || !params[2].isArray()) {
                    continue;
                }
                Object second = null;
                if (wrapped != null && params[1].isInstance(wrapped)) {
                    second = wrapped;
                } else if (player != null && params[1].isInstance(player)) {
                    second = player;
                } else {
                    continue;
                }
                try {
                    Object emptyFlags = Array.newInstance(params[2].getComponentType(), 0);
                    Object result = method.invoke(query, weLocation, second, emptyFlags);
                    if (result instanceof Boolean bool) {
                        return bool;
                    }
                    return null;
                } catch (Throwable ex) {
                    return null;
                }
            }
        }
        // Legacy fallback: 2-arg testBuild(org.bukkit.Location, wrapped/player) (unit-test fakes).
        for (Method method : query.getClass().getMethods()) {
            if (!"testBuild".equals(method.getName()) || method.getParameterCount() != 2) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (!params[0].isAssignableFrom(Location.class)) {
                continue;
            }
            Object second = null;
            if (params[1].isInstance(wrapped)) {
                second = wrapped;
            } else if (params[1].isInstance(player)) {
                second = player;
            } else {
                continue;
            }
            try {
                Object result = method.invoke(query, location, second);
                if (result instanceof Boolean bool) {
                    return bool;
                }
                return null;
            } catch (Throwable ex) {
                return null;
            }
        }
        return null;
    }

    private static Object invokeStaticNoArg(Class<?> clazz, String methodName) {
        try {
            Method method = clazz.getMethod(methodName);
            return method.invoke(null);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Object invokeOneArg(Object target, String methodName, Object arg) {
        if (target == null || arg == null) {
            return null;
        }
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(methodName) && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isAssignableFrom(arg.getClass())) {
                try {
                    return method.invoke(target, arg);
                } catch (Throwable ex) {
                    return null;
                }
            }
        }
        // Fall back to an interface-typed parameter (e.g. Player) via getMethod on the class.
        try {
            Method method = target.getClass().getMethod(methodName, arg.getClass());
            return method.invoke(target, arg);
        } catch (Throwable ex) {
            return null;
        }
    }

    // ---- safe Bukkit accessors ----

    static UUID safeUniqueId(Player player) {
        try {
            return player == null ? null : player.getUniqueId();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static boolean safeIsOp(Player player) {
        try {
            return player != null && player.isOp();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static boolean safeHasPermission(Player player, String permission) {
        try {
            return player != null && permission != null && player.hasPermission(permission);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static Location safeLocation(Player player) {
        try {
            return player == null ? null : player.getLocation();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static World safeWorld(Player player) {
        try {
            return player == null ? null : player.getWorld();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
