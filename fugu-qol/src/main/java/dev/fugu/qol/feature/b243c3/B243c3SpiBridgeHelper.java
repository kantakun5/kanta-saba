package dev.fugu.qol.feature.b243c3;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.QolKnownProtectedPlugins;
import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;

/**
 * Package-private live SPI bridge for B-243c-3 (Profile S class-load isolation contract).
 *
 * <p>This is the only B-243c-3 class that references {@code dev.fugu.api.qol.*} types. Callers
 * must invoke it inside {@code try/catch (LinkageError | RuntimeException)} so a JVM without
 * {@code FuguCore} (and therefore without the QoL SPI classes) degrades fail-closed instead of
 * throwing {@code NoClassDefFoundError} at the {@code FuguQolPlugin} call site.
 *
 * <p>Note: the real {@link ActionKind} enum has no {@code INTERACT} / {@code BLOCK_MUTATION}
 * constants at this revision, so the generic player-action restriction check uses
 * {@link ActionKind#GENERIC_QOL} with the world id.
 */
final class B243c3SpiBridgeHelper {

    /** Resolves SignShop ownership for an OWNED-by-FuguSignShop verdict (live: reflection). */
    interface SignShopOwnerResolver {
        B243c3ProtectionLookup.Verdict resolve(Block block, UUID actorId, boolean signShopAdmin);
    }

    private B243c3SpiBridgeHelper() {}

    // ---- live entry points (called from B243c3ProtectionLookup's default backend) ----

    static boolean liveActionRestricted(UUID playerId, UUID worldId) {
        if (playerId == null) {
            return false;
        }
        List<PlayerActionGuardSpi> guards = new ArrayList<>();
        for (RegisteredServiceProvider<?> reg : liveRegistrations(PlayerActionGuardSpi.class)) {
            if (reg != null && reg.getProvider() instanceof PlayerActionGuardSpi spi) {
                guards.add(spi);
            }
        }
        return anyActionRestricted(guards, playerId, worldId);
    }

    static B243c3ProtectionLookup.Verdict liveBlockVerdict(
            PluginManager pluginManager, UUID worldId, int x, int y, int z, Block block, UUID actorId,
            boolean signShopAdmin) {
        if (worldId == null || pluginManager == null) {
            return B243c3ProtectionLookup.Verdict.UNKNOWN;
        }
        List<RegisteredServiceProvider<?>> registrations = liveRegistrations(ProtectedBlockQuerySpi.class);
        if (hasMissingEnabledProvider(pluginManager, registrations)) {
            return B243c3ProtectionLookup.Verdict.UNKNOWN;
        }
        List<ProtectedBlockQuerySpi> providers = new ArrayList<>();
        for (RegisteredServiceProvider<?> reg : registrations) {
            if (reg != null && reg.getProvider() instanceof ProtectedBlockQuerySpi spi) {
                providers.add(spi);
            }
        }
        SignShopOwnerResolver resolver =
                (targetBlock, actor, admin) -> resolveSignShopOwner(pluginManager, targetBlock, actor, admin);
        return aggregateBlockVerdict(providers, worldId, x, y, z, block, resolver, actorId, signShopAdmin);
    }

    static boolean liveIsOwnedPlazaWorld(UUID worldId) {
        return liveQueryPlazaWorld(worldId) == B243c3ProtectionLookup.PlazaOwnershipState.OWNED;
    }

    /**
     * Pure plaza-provider evaluation (unit-test seam, no Bukkit server required). No provider
     * (or a null world id) is the normal UNOWNED state (SPI absent / {@code plaza.enabled: false});
     * competing registrations and a throwing provider are UNKNOWN (fail-closed), never a guess.
     */
    static B243c3ProtectionLookup.PlazaOwnershipState evaluatePlazaProviders(
            List<PlazaAvailabilitySpi> providers, UUID worldId) {
        if (worldId == null || providers == null || providers.isEmpty()) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNOWNED;
        }
        if (providers.size() > 1) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
        }
        PlazaAvailabilitySpi provider = providers.get(0);
        if (provider == null) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
        }
        try {
            return provider.isOwnedPlazaWorld(worldId)
                    ? B243c3ProtectionLookup.PlazaOwnershipState.OWNED
                    : B243c3ProtectionLookup.PlazaOwnershipState.UNOWNED;
        } catch (Throwable ex) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
        }
    }

    /** Live plaza query: absent SPI/manager is UNOWNED; any lookup failure is UNKNOWN. */
    static B243c3ProtectionLookup.PlazaOwnershipState liveQueryPlazaWorld(UUID worldId) {
        if (worldId == null) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNOWNED;
        }
        try {
            if (Bukkit.getServer() == null) {
                // Headless environment: no SPI can be registered, same as SPI absent.
                return B243c3ProtectionLookup.PlazaOwnershipState.UNOWNED;
            }
        } catch (Throwable ex) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
        }
        ServicesManager manager;
        Collection<?> raw;
        try {
            manager = Bukkit.getServicesManager();
            if (manager == null) {
                return B243c3ProtectionLookup.PlazaOwnershipState.UNOWNED;
            }
            raw = manager.getRegistrations((Class) PlazaAvailabilitySpi.class);
        } catch (Throwable ex) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
        }
        if (raw == null || raw.isEmpty()) {
            return B243c3ProtectionLookup.PlazaOwnershipState.UNOWNED;
        }
        List<PlazaAvailabilitySpi> providers = new ArrayList<>();
        for (Object entry : raw) {
            if (!(entry instanceof RegisteredServiceProvider<?> reg)) {
                return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
            }
            Object provider;
            try {
                provider = reg.getProvider();
            } catch (Throwable ex) {
                return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
            }
            if (!(provider instanceof PlazaAvailabilitySpi spi)) {
                // Null/non-SPI provider element: abnormal registration, fail closed.
                return B243c3ProtectionLookup.PlazaOwnershipState.UNKNOWN;
            }
            providers.add(spi);
        }
        return evaluatePlazaProviders(providers, worldId);
    }

    static List<RegisteredServiceProvider<?>> liveRegistrations(Class<?> contract) {
        try {
            ServicesManager manager = Bukkit.getServicesManager();
            if (manager == null || contract == null) {
                return List.of();
            }
            Collection<?> raw = manager.getRegistrations((Class) contract);
            List<RegisteredServiceProvider<?>> out = new ArrayList<>();
            if (raw != null) {
                for (Object entry : raw) {
                    if (entry instanceof RegisteredServiceProvider<?> reg) {
                        out.add(reg);
                    }
                }
            }
            return List.copyOf(out);
        } catch (Throwable ex) {
            return List.of();
        }
    }

    // ---- pure aggregation (unit-test seams; no Bukkit server required) ----

    /** True when any registered guard is not ready or does not return ALLOWED. */
    static boolean anyActionRestricted(List<PlayerActionGuardSpi> guards, UUID playerId, UUID worldId) {
        if (guards == null || guards.isEmpty() || playerId == null) {
            return false;
        }
        for (PlayerActionGuardSpi spi : guards) {
            if (spi == null) {
                continue;
            }
            try {
                if (spi.isExplicitlyDisabled()) {
                    continue;
                }
            } catch (Throwable ex) {
                return true;
            }
            try {
                if (!spi.isReady()) {
                    return true;
                }
            } catch (Throwable ex) {
                return true;
            }
            try {
                ActionGuardDecision decision =
                        spi.evaluateAction(playerId, ActionKind.GENERIC_QOL, worldId);
                if (decision != ActionGuardDecision.ALLOWED) {
                    return true;
                }
            } catch (Throwable ex) {
                return true;
            }
        }
        return false;
    }

    /**
     * Fail-closed missing-provider check: an EXISTING_PROVIDERS plugin that is loaded
     * ({@code getPlugin(name) != null}) but disabled, or enabled without a
     * {@link ProtectedBlockQuerySpi} registration, makes the whole lookup UNKNOWN. Plugins that
     * are not installed at all ({@code getPlugin == null}) are skipped.
     */
    static boolean hasMissingEnabledProvider(
            PluginManager pluginManager, List<RegisteredServiceProvider<?>> registrations) {
        if (pluginManager == null) {
            return true;
        }
        for (String normalizedName : QolKnownProtectedPlugins.EXISTING_PROVIDERS) {
            Plugin plugin;
            try {
                plugin = pluginManager.getPlugin(normalizedName);
            } catch (Throwable ex) {
                return true;
            }
            if (plugin == null) {
                continue;
            }
            boolean enabled;
            try {
                enabled = plugin.isEnabled();
            } catch (Throwable ex) {
                return true;
            }
            if (!enabled) {
                return true;
            }
            if (!hasRegistrationFor(registrations, plugin)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRegistrationFor(
            List<RegisteredServiceProvider<?>> registrations, Plugin plugin) {
        if (registrations == null) {
            return false;
        }
        for (RegisteredServiceProvider<?> reg : registrations) {
            if (reg == null) {
                continue;
            }
            try {
                if (!(reg.getProvider() instanceof ProtectedBlockQuerySpi)) {
                    continue;
                }
                Plugin owner = reg.getPlugin();
                if (owner == plugin) {
                    return true;
                }
                if (owner != null && plugin.getName() != null
                        && plugin.getName().equalsIgnoreCase(owner.getName())) {
                    return true;
                }
                // Provider identity fallback: a registration whose plugin instance differs but
                // whose pluginName() matches the loaded plugin still counts as registered.
                if (reg.getProvider() instanceof ProtectedBlockQuerySpi spi) {
                    String spiPluginName = spi.pluginName();
                    if (spiPluginName != null && plugin.getName() != null
                            && spiPluginName.equalsIgnoreCase(plugin.getName())) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                // Keep scanning; an unreadable registration simply does not count.
            }
        }
        return false;
    }

    /**
     * Aggregates every {@link ProtectedBlockQuerySpi} verdict fail-closed. Priority:
     * UNKNOWN &gt; OWNED_BY_SYSTEM &gt; OWNED_BY_OTHER &gt; OWNED_BY_SELF &gt; UNOWNED.
     */
    static B243c3ProtectionLookup.Verdict aggregateBlockVerdict(
            List<ProtectedBlockQuerySpi> providers, UUID worldId, int x, int y, int z, Block block,
            SignShopOwnerResolver signShopResolver, UUID actorId, boolean signShopAdmin) {
        if (worldId == null) {
            return B243c3ProtectionLookup.Verdict.UNKNOWN;
        }
        boolean anyUnknown = false;
        boolean anySystem = false;
        boolean anyOther = false;
        boolean anySelf = false;
        if (providers != null) {
            for (ProtectedBlockQuerySpi spi : providers) {
                if (spi == null) {
                    continue;
                }
                try {
                    if (spi.isExplicitlyDisabled()) {
                        continue;
                    }
                } catch (Throwable ex) {
                    anyUnknown = true;
                    continue;
                }
                boolean ready;
                try {
                    ready = spi.isReady();
                } catch (Throwable ex) {
                    anyUnknown = true;
                    continue;
                }
                if (!ready) {
                    anyUnknown = true;
                    continue;
                }
                BlockOwnershipQueryResult result;
                try {
                    result = spi.queryBlock(worldId, x, y, z);
                } catch (Throwable ex) {
                    anyUnknown = true;
                    continue;
                }
                if (result == null || result.kind() == null || result.kind() == OwnershipKind.UNKNOWN) {
                    anyUnknown = true;
                    continue;
                }
                if (result.kind() == OwnershipKind.PROVEN_UNOWNED) {
                    continue;
                }
                // OWNED
                String owner = result.ownerPlugin() == null ? "" : result.ownerPlugin().trim();
                if (owner.isBlank()) {
                    anyUnknown = true;
                } else if ("FuguSignShop".equalsIgnoreCase(owner)) {
                    B243c3ProtectionLookup.Verdict resolved = resolveSignShopVerdict(
                            signShopResolver, block, actorId, signShopAdmin);
                    if (resolved == B243c3ProtectionLookup.Verdict.OWNED_BY_SELF) {
                        anySelf = true;
                    } else if (resolved == B243c3ProtectionLookup.Verdict.UNKNOWN) {
                        anyUnknown = true;
                    } else {
                        anyOther = true;
                    }
                } else {
                    anySystem = true;
                }
            }
        }
        if (anyUnknown) {
            return B243c3ProtectionLookup.Verdict.UNKNOWN;
        }
        if (anySystem) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_SYSTEM;
        }
        if (anyOther) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        }
        if (anySelf) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_SELF;
        }
        return B243c3ProtectionLookup.Verdict.UNOWNED;
    }

    private static B243c3ProtectionLookup.Verdict resolveSignShopVerdict(
            SignShopOwnerResolver resolver, Block block, UUID actorId, boolean signShopAdmin) {
        if (resolver == null) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        }
        try {
            B243c3ProtectionLookup.Verdict verdict = resolver.resolve(block, actorId, signShopAdmin);
            // UNKNOWN from a resolver stays UNKNOWN; SELF passes through; anything else is OTHER.
            if (verdict == B243c3ProtectionLookup.Verdict.OWNED_BY_SELF
                    || verdict == B243c3ProtectionLookup.Verdict.UNKNOWN) {
                return verdict;
            }
            return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        } catch (Throwable ex) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        }
    }

    // ---- FuguSignShop reflective owner resolution (store().byBlock(Block).ownerId()) ----

    static B243c3ProtectionLookup.Verdict resolveSignShopOwner(
            PluginManager pluginManager, Block block, UUID actorId, boolean signShopAdmin) {
        try {
            if (pluginManager == null || block == null) {
                return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
            }
            Plugin plugin = pluginManager.getPlugin("FuguSignShop");
            if (plugin == null || !plugin.isEnabled()) {
                return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
            }
            Object store = invokeNoArg(plugin, "store");
            if (store == null) {
                return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
            }
            return resolveSignShopOwnerFromStore(store, block, actorId, signShopAdmin);
        } catch (Throwable ex) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        }
    }

    /**
     * Owner resolution against an already-resolved SignShop store ({@code byBlock}). The target
     * block itself is decided first ({@code byBlock} already resolves single chests, large-chest
     * halves and the sign itself). When it yields nothing, the block is a wall-sign support
     * block: every horizontal neighbour that is a wall sign actually attached to this block is
     * inspected, and a single foreign (or owner-less) shop among them makes the whole verdict
     * {@code OWNED_BY_OTHER} so one neighbour's shop can never mask another's.
     */
    static B243c3ProtectionLookup.Verdict resolveSignShopOwnerFromStore(
            Object store, Block block, UUID actorId, boolean signShopAdmin) {
        try {
            if (store == null || block == null) {
                return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
            }
            Object direct = invokeByBlock(store, block);
            if (direct != null) {
                UUID ownerId = extractOwnerId(direct);
                if (ownerId == null) {
                    return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
                }
                boolean self = (actorId != null && actorId.equals(ownerId)) || signShopAdmin;
                return self
                        ? B243c3ProtectionLookup.Verdict.OWNED_BY_SELF
                        : B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
            }
            boolean anyFound = false;
            for (BlockFace face : new BlockFace[] {
                BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
            }) {
                Block relative;
                try {
                    relative = block.getRelative(face);
                } catch (Throwable ignored) {
                    continue;
                }
                if (relative == null || !isWallSignAttachedTo(relative, face)) {
                    continue;
                }
                Object found = invokeByBlock(store, relative);
                if (found == null) {
                    continue;
                }
                anyFound = true;
                UUID ownerId = extractOwnerId(found);
                if (ownerId == null) {
                    return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
                }
                boolean self = (actorId != null && actorId.equals(ownerId)) || signShopAdmin;
                if (!self) {
                    return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
                }
            }
            return anyFound
                    ? B243c3ProtectionLookup.Verdict.OWNED_BY_SELF
                    : B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        } catch (Throwable ex) {
            return B243c3ProtectionLookup.Verdict.OWNED_BY_OTHER;
        }
    }

    /**
     * True when {@code relative} (reached from the support block via {@code blockToRelative})
     * may be a wall sign attached to that support block. A real {@link WallSign} whose facing
     * does not point back at the support block belongs to a different block and is excluded;
     * unreadable / non-WallSign block data (e.g. test mocks) falls back to inclusion.
     */
    private static boolean isWallSignAttachedTo(Block relative, BlockFace blockToRelative) {
        Object data;
        try {
            data = relative.getBlockData();
        } catch (Throwable ex) {
            return true;
        }
        if (!(data instanceof WallSign wallSign)) {
            return true;
        }
        BlockFace facing;
        try {
            facing = wallSign.getFacing();
        } catch (Throwable ex) {
            return true;
        }
        if (facing == null) {
            return true;
        }
        try {
            return facing.getOppositeFace() == blockToRelative.getOppositeFace();
        } catch (Throwable ex) {
            return true;
        }
    }

    private static Object invokeByBlock(Object store, Block block) {
        try {
            Method method = store.getClass().getMethod("byBlock", Block.class);
            Object result = method.invoke(store, block);
            if (result instanceof Optional<?> optional) {
                return optional.orElse(null);
            }
            return result;
        } catch (Throwable ex) {
            return null;
        }
    }

    private static UUID extractOwnerId(Object shopRecord) {
        Object raw = invokeNoArg(shopRecord, "ownerId");
        if (raw instanceof UUID uuid) {
            return uuid;
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return UUID.fromString(text.trim());
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return null;
    }

    static Object invokeNoArg(Object target, String methodName) {
        if (target == null || methodName == null) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        } catch (Throwable ex) {
            return null;
        }
    }

    /** Lower-cased plugin-name normalization matching {@link QolKnownProtectedPlugins#normalize}. */
    static String normalizePluginName(String name) {
        return name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
    }
}
