package dev.fugu.qol.feature.b243ce2;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup;
import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import dev.fugu.qol.feature.light.DirectEntityProtection;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * Facility probe for B-243c-e2: absolute (OP included) carry/door blocking for Fugu facilities
 * (3D traders, pets, minions, TV, sign shops, fuel chunk loaders, arenas).
 *
 * <p>Block rule: arena world, absolute materials (spawners, lodestone loaders, portals,
 * command/structure blocks, barrier/light/bedrock, reinforced deepslate), any verdict other
 * than {@link Verdict#UNOWNED} (including {@code OWNED_BY_SELF}: a SignShop chest must never be
 * carried even by its owner), large-chest partners, attached signs, FuguTv cells, AxMinions
 * cells, and (non-OP only) WorldGuard build denial. Entity rule: arena, villager types,
 * non-living/decor entities, custom-NPC signals (PDC namespaces/keys, tags, invulnerable,
 * no-AI, unreadable = fail-closed). A plain vanilla {@code Tameable} is the single exception:
 * its owner may carry it, everyone else (OP {@code simplecarryon.bypass} included) may not.
 *
 * <p>Profile S: this class exposes no {@code dev.fugu.api.*} type; verdicts come from the public
 * {@link B243c3ProtectionLookup} surface behind the {@link Classifier} seam.
 */
public final class B243ce2FacilityProbe {

    /** Verdict/worldguard seam (live impl delegates to {@link B243c3ProtectionLookup}). */
    public interface Classifier {
        Verdict classify(Location location, Player actor);

        boolean isPlayerActionRestricted(Player player);

        boolean isWorldGuardBuildDenied(Player player, Location location);

        default boolean isProtectedDedicatedWorld(World world) {
            return world != null && B243c3ProtectionLookup.isArenaWorldName(safeWorldName(world));
        }
    }

    private static final Set<Material> ABSOLUTE_BLOCKED_MATERIALS = Set.of(
            Material.SPAWNER,
            Material.TRIAL_SPAWNER,
            Material.LODESTONE,
            Material.BARRIER,
            Material.LIGHT,
            Material.BEDROCK,
            Material.END_PORTAL,
            Material.END_PORTAL_FRAME,
            Material.NETHER_PORTAL,
            Material.COMMAND_BLOCK,
            Material.CHAIN_COMMAND_BLOCK,
            Material.REPEATING_COMMAND_BLOCK,
            Material.STRUCTURE_BLOCK,
            Material.JIGSAW,
            Material.REINFORCED_DEEPSLATE);

    private static final Set<String> PROTECTED_PDC_NAMESPACES =
            Set.of("mythicmobs", "bettermodel", "citizens", "fancynpcs", "znpcs", "axminions");

    private static final Set<String> PROTECTED_PDC_KEYS =
            Set.of("trader_id", "npc_id", "shop_id", "minion_type", "pet_id", "pet_owner");

    private static final BlockFace[] HORIZONTAL_FACES = {
        BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    private final Classifier classifier;
    private final Supplier<PluginManager> pluginManagers;

    /** Live probe backed by a fresh {@link B243c3ProtectionLookup}. */
    public B243ce2FacilityProbe() {
        this(new B243c3ProtectionLookup());
    }

    /** Live probe backed by the given lookup (public B-243c-3 surface only). */
    public B243ce2FacilityProbe(B243c3ProtectionLookup lookup) {
        this(liveClassifier(lookup), B243ce2FacilityProbe::currentPluginManager);
    }

    /** Live probe with an explicit plugin-manager supplier (package-private test seam). */
    public B243ce2FacilityProbe(B243c3ProtectionLookup lookup, Supplier<PluginManager> pluginManagers) {
        this(liveClassifier(lookup), pluginManagers);
    }

    /** Seam constructor for unit tests (fake classifier + fake plugin manager). */
    B243ce2FacilityProbe(Classifier classifier, Supplier<PluginManager> pluginManagers) {
        this.classifier = classifier != null ? classifier : liveClassifier(new B243c3ProtectionLookup());
        this.pluginManagers = pluginManagers != null ? pluginManagers : () -> null;
    }

    private static Classifier liveClassifier(B243c3ProtectionLookup lookup) {
        B243c3ProtectionLookup effective = lookup != null ? lookup : new B243c3ProtectionLookup();
        return new Classifier() {
            @Override
            public Verdict classify(Location location, Player actor) {
                return effective.classifyLocation(location, actor);
            }

            @Override
            public boolean isPlayerActionRestricted(Player player) {
                return effective.isPlayerActionRestricted(player);
            }

            @Override
            public boolean isWorldGuardBuildDenied(Player player, Location location) {
                return effective.isWorldGuardBuildDenied(player, location);
            }

            @Override
            public boolean isProtectedDedicatedWorld(World world) {
                return effective.isProtectedDedicatedWorld(world);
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

    // ---- delegated verdicts ----

    /** Classifies one location through the (possibly fake) classifier; failures fail closed. */
    public Verdict classify(Location location, Player actor) {
        try {
            Verdict verdict = classifier.classify(location, actor);
            return verdict == null ? Verdict.UNKNOWN : verdict;
        } catch (Throwable ex) {
            return Verdict.UNKNOWN;
        }
    }

    private boolean safeClassifierDedicatedWorld(World world) {
        if (world == null) {
            return false;
        }
        try {
            return classifier.isProtectedDedicatedWorld(world);
        } catch (LinkageError | RuntimeException ex) {
            // Fail-closed: an unreadable dedicated-world check blocks carrying/dooring.
            return true;
        }
    }

    /**
     * True inside a protected dedicated world: a named arena world, or a world the classifier
     * proves protected via ownership (e.g. the verified adventure plaza UID).
     */
    public boolean isArenaWorld(World world) {
        if (world == null) {
            return false;
        }
        return isArenaWorldName(safeWorldName(world)) || safeClassifierDedicatedWorld(world);
    }

    /** True inside {@code fugu_raid} / {@code fugu_hunt_arena} (case-insensitive). */
    public boolean isArenaWorld(Location location) {
        if (location == null) {
            return false;
        }
        World world;
        try {
            world = location.getWorld();
        } catch (Throwable ex) {
            return false;
        }
        return world != null && isArenaWorld(world);
    }

    /** Arena check by world name (delegates to the B-243c-3 public rule). */
    public static boolean isArenaWorldName(String worldName) {
        return B243c3ProtectionLookup.isArenaWorldName(worldName);
    }

    /** True when any registered guard restricts this player (fail-closed on backend failure). */
    public boolean isPlayerActionRestricted(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return classifier.isPlayerActionRestricted(player);
        } catch (Throwable ex) {
            return true;
        }
    }

    /** WorldGuard build denial for non-OP actors (never true for OP: skipped upstream). */
    public boolean isWorldGuardBuildDenied(Player player, Location location) {
        if (player == null || location == null || safeIsOp(player)) {
            return false;
        }
        try {
            return classifier.isWorldGuardBuildDenied(player, location);
        } catch (Throwable ex) {
            return true;
        }
    }

    // ---- block rule ----

    /** True for the absolute materials that must never be carried or turned into a moving door. */
    public static boolean isAbsoluteBlockedMaterial(Material material) {
        return material != null && ABSOLUTE_BLOCKED_MATERIALS.contains(material);
    }

    /** Convenience overload without an actor (actor-specific checks are skipped/null-safe). */
    public boolean isCarryOrDoorBlockedBlock(Block block) {
        return isCarryOrDoorBlockedBlock(block, null);
    }

    /**
     * Absolute block-carry / moving-door verdict (OP included, 100% refusal). Null or unreadable
     * blocks fail closed.
     */
    public boolean isCarryOrDoorBlockedBlock(Block block, Player actor) {
        if (block == null) {
            return true;
        }
        Location location;
        Material material;
        try {
            location = block.getLocation();
            material = block.getType();
        } catch (Throwable ex) {
            return true;
        }
        if (location == null) {
            return true;
        }
        return isCarryOrDoorBlockedBlock(location, material, actor, block);
    }

    /** Location/material form of the block rule (used for door-volume scans). */
    public boolean isCarryOrDoorBlockedBlock(Location location, Material material, Player actor) {
        return isCarryOrDoorBlockedBlock(location, material, actor, null);
    }

    private boolean isCarryOrDoorBlockedBlock(Location location, Material material, Player actor, Block block) {
        if (location == null) {
            return true;
        }
        if (isArenaWorld(location)) {
            return true;
        }
        if (isAbsoluteBlockedMaterial(material)) {
            return true;
        }
        // Any verdict other than UNOWNED blocks everyone, OWNED_BY_SELF included: carrying a
        // SignShop chest/sign (even your own) would desync the shop ledger.
        if (classify(location, actor) != Verdict.UNOWNED) {
            return true;
        }
        if (block != null) {
            if (isChestMaterial(material) && hasProtectedChestPartner(block, actor)) {
                return true;
            }
            if (hasProtectedAttachedSign(block, actor)) {
                return true;
            }
            if (isFuguTvProtected(block)) {
                return true;
            }
            if (isAxMinionsProtected(block, true)) {
                return true;
            }
        }
        if (actor != null && !safeIsOp(actor) && isWorldGuardBuildDenied(actor, location)) {
            return true;
        }
        return false;
    }

    private boolean hasProtectedChestPartner(Block block, Player actor) {
        for (BlockFace face : HORIZONTAL_FACES) {
            Block neighbour = safeRelative(block, face);
            if (neighbour == null) {
                continue;
            }
            Material neighbourType = safeType(neighbour);
            if (!isChestMaterial(neighbourType)) {
                continue;
            }
            Location neighbourLocation = safeLocationOf(neighbour);
            if (neighbourLocation != null && classify(neighbourLocation, actor) != Verdict.UNOWNED) {
                return true;
            }
        }
        return false;
    }

    private boolean hasProtectedAttachedSign(Block block, Player actor) {
        // Standing sign directly on top of the candidate block.
        Block above = safeRelative(block, BlockFace.UP);
        if (above != null && isSignMaterial(safeType(above))) {
            Location aboveLocation = safeLocationOf(above);
            if (aboveLocation != null && classify(aboveLocation, actor) != Verdict.UNOWNED) {
                return true;
            }
        }
        // Wall signs attached to a horizontal face of the candidate block.
        for (BlockFace face : HORIZONTAL_FACES) {
            Block relative = safeRelative(block, face);
            if (relative == null || !isWallSignAttached(relative, face)) {
                continue;
            }
            Location relativeLocation = safeLocationOf(relative);
            if (relativeLocation != null && classify(relativeLocation, actor) != Verdict.UNOWNED) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when {@code relative} (reached from the support block via {@code supportToRelative})
     * is a wall sign attached to that support block. A real {@link WallSign} whose facing does
     * not point back at the support belongs to a different block; unreadable block data falls
     * back to the material check (unit-test fakes).
     */
    static boolean isWallSignAttached(Block relative, BlockFace supportToRelative) {
        if (relative == null || supportToRelative == null) {
            return false;
        }
        BlockData data = null;
        try {
            data = relative.getBlockData();
        } catch (Throwable ignored) {
            data = null;
        }
        if (data instanceof WallSign wallSign) {
            BlockFace facing = null;
            try {
                facing = wallSign.getFacing();
            } catch (Throwable ignored) {
                facing = null;
            }
            if (facing == null) {
                return true;
            }
            try {
                return facing.getOppositeFace() == supportToRelative.getOppositeFace();
            } catch (Throwable ex) {
                return true;
            }
        }
        Material material = safeType(relative);
        return material != null && material.name().contains("WALL_SIGN");
    }

    static boolean isSignMaterial(Material material) {
        return material != null && material.name().contains("SIGN");
    }

    static boolean isChestMaterial(Material material) {
        return material == Material.CHEST || material == Material.TRAPPED_CHEST;
    }

    // ---- FuguTv reflective cell check ----

    /**
     * FuguTv protection: when the plugin is enabled, any reflection failure (missing field,
     * null index, unwritable cell key, ...) fails closed to {@code true}. Absent/disabled TV
     * skips the check entirely.
     */
    public boolean isFuguTvProtected(Block block) {
        if (block == null) {
            return true;
        }
        Plugin tv = enabledPlugin("FuguTv");
        if (tv == null) {
            return false;
        }
        try {
            Object spatialIndex = readField(tv, "spatialIndex");
            if (spatialIndex == null) {
                throw new IllegalStateException("FuguTv spatialIndex is null");
            }
            World world = block.getWorld();
            UUID worldUuid = world == null ? null : world.getUID();
            if (worldUuid == null) {
                throw new IllegalStateException("block world uuid is null");
            }
            return tvIndexProtects(spatialIndex, worldUuid, block.getX(), block.getY(), block.getZ());
        } catch (Throwable ex) {
            return true;
        }
    }

    /**
     * Reflective {@code spatialIndex.isProtected(CellKey.occupied(world, x, y, z))} core
     * (unit-test seam over any index object exposing that shape). Throws on any mismatch.
     */
    static boolean tvIndexProtects(Object spatialIndex, UUID worldUuid, int x, int y, int z) throws Exception {
        if (spatialIndex == null || worldUuid == null) {
            throw new IllegalStateException("spatialIndex/worldUuid is null");
        }
        Class<?> indexClass = spatialIndex.getClass();
        Class<?> cellKeyClass;
        try {
            // Live FuguTv shape: dev.fugu.tv.furniture.TvSpatialLockIndex$CellKey
            cellKeyClass = Class.forName(
                    "dev.fugu.tv.furniture.TvSpatialLockIndex$CellKey",
                    false,
                    indexClass.getClassLoader());
        } catch (ClassNotFoundException | LinkageError ex) {
            cellKeyClass = Class.forName(
                    indexClass.getName() + "$CellKey", false, indexClass.getClassLoader());
        }
        Method occupied = findMethod(cellKeyClass, "occupied", 4, true);
        if (occupied == null) {
            throw new NoSuchMethodException("CellKey.occupied");
        }
        Object cellKey = occupied.invoke(null, worldUuid, x, y, z);
        if (cellKey == null) {
            throw new IllegalStateException("CellKey.occupied returned null");
        }
        Method isProtected = findMethod(indexClass, "isProtected", 1, false);
        if (isProtected == null) {
            throw new NoSuchMethodException("spatialIndex.isProtected");
        }
        Object result = isProtected.invoke(spatialIndex, cellKey);
        if (result instanceof Boolean bool) {
            return bool;
        }
        throw new IllegalStateException("isProtected did not return boolean");
    }

    // ---- AxMinions reflective check ----

    /**
     * AxMinions protection: when the plugin is enabled, a failed reflective minion scan fails
     * closed to {@code true}. {@code includeLinkedChest} additionally matches the minion's
     * linked chest (including the adjacent half of a large chest).
     */
    public boolean isAxMinionsProtected(Block block, boolean includeLinkedChest) {
        if (block == null) {
            return true;
        }
        Plugin ax = enabledPlugin("AxMinions");
        if (ax == null) {
            return false;
        }
        try {
            ClassLoader loader = ax.getClass().getClassLoader();
            if (loader == null) {
                loader = B243ce2FacilityProbe.class.getClassLoader();
            }
            Class<?> apiClass =
                    Class.forName("com.artillexstudios.axminions.api.AxMinionsAPI", false, loader);
            Object minionsRaw = extractAxMinions(apiClass);
            for (Object minion : iterableOf(minionsRaw)) {
                if (minion != null && axMinionMatches(minion, block, includeLinkedChest)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ex) {
            return true;
        }
    }

    /** Extracts the live minion collection from AxMinionsAPI (INSTANCE / getMinions shapes). */
    static Object extractAxMinions(Class<?> apiClass) throws Exception {
        if (apiClass == null) {
            throw new IllegalStateException("AxMinionsAPI class is null");
        }
        Object instance = null;
        Field instanceField = findField(apiClass, "INSTANCE");
        if (instanceField != null) {
            instanceField.setAccessible(true);
            instance = instanceField.get(null);
        }
        if (instance != null) {
            Method getter = findMethod(instance.getClass(), "getMinions", 0, false);
            if (getter != null) {
                Object minions = getter.invoke(instance);
                if (minions != null) {
                    return minions;
                }
                throw new IllegalStateException("AxMinions getMinions() returned null");
            }
            if (instance instanceof Collection || instance instanceof Iterable || instance.getClass().isArray()) {
                return instance;
            }
        }
        Method staticGetter = findMethod(apiClass, "getMinions", 0, true);
        if (staticGetter != null) {
            Object minions = staticGetter.invoke(null);
            if (minions != null) {
                return minions;
            }
            throw new IllegalStateException("AxMinionsAPI.getMinions() returned null");
        }
        throw new NoSuchMethodException("AxMinionsAPI minion source not found");
    }

    /** One minion vs one block: location match always, linked-chest match when requested. */
    static boolean axMinionMatches(Object minion, Block block, boolean includeLinkedChest) throws Exception {
        if (minion == null || block == null) {
            throw new IllegalArgumentException("minion/block is null");
        }
        Object locationObj = invokeNoArg(minion, "getLocation");
        if (locationObj != null && objectMatchesBlock(locationObj, block)) {
            return true;
        }
        if (includeLinkedChest) {
            Object linked = invokeNoArg(minion, "getLinkedChest");
            if (linked != null) {
                if (objectMatchesBlock(linked, block)) {
                    return true;
                }
                Location linkedLocation = toLocation(linked);
                if (linkedLocation != null
                        && isAdjacentHalf(linkedLocation, block)
                        && isChestMaterial(safeType(block))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True when {@code location} and {@code block} are the same block (world + coordinates). */
    static boolean objectMatchesBlock(Object obj, Block block) {
        Location location = toLocation(obj);
        if (location == null || block == null) {
            throw new IllegalStateException("object is not a location/block");
        }
        return sameWorld(location.getWorld(), safeWorldOf(block))
                && location.getBlockX() == block.getX()
                && location.getBlockY() == block.getY()
                && location.getBlockZ() == block.getZ();
    }

    /** True for horizontal neighbours on the same Y in the same world (large-chest halves). */
    static boolean isAdjacentHalf(Location location, Block block) {
        if (location == null || block == null) {
            return false;
        }
        int dx = Math.abs(location.getBlockX() - block.getX());
        int dz = Math.abs(location.getBlockZ() - block.getZ());
        return sameWorld(location.getWorld(), safeWorldOf(block))
                && location.getBlockY() == block.getY()
                && dx + dz == 1;
    }

    static Location toLocation(Object obj) {
        if (obj == null) {
            return null;
        }
        if (obj instanceof Location location) {
            return location;
        }
        if (obj instanceof Block block) {
            return safeLocationOf(block);
        }
        if (obj instanceof BlockState state) {
            try {
                return state.getLocation();
            } catch (Throwable ex) {
                return null;
            }
        }
        if (obj instanceof Entity entity) {
            try {
                return entity.getLocation();
            } catch (Throwable ex) {
                return null;
            }
        }
        try {
            Object raw = invokeNoArg(obj, "getLocation");
            return raw instanceof Location location ? location : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    static boolean sameWorld(World a, World b) {
        if (a == b) {
            return a != null;
        }
        if (a == null || b == null) {
            return false;
        }
        try {
            UUID aId = a.getUID();
            UUID bId = b.getUID();
            if (aId != null && bId != null) {
                return aId.equals(bId);
            }
        } catch (Throwable ignored) {
            // Fall through to name comparison.
        }
        String aName = safeWorldName(a);
        String bName = safeWorldName(b);
        return aName != null && aName.equals(bName);
    }

    /** TV/Ax combined cell check used by the sorter guard (linked chest counts for non-OP). */
    public boolean isExternalCellProtected(Block block, Player actor) {
        if (block == null) {
            return true;
        }
        if (isFuguTvProtected(block)) {
            return true;
        }
        boolean includeLinked = actor == null || !safeIsOp(actor);
        return isAxMinionsProtected(block, includeLinked);
    }

    // ---- entity rule ----

    /** Villager types are always blocked (VillagerInABukkit one-plugin unification, G0-1). */
    public static boolean isAlwaysBlockedEntityType(EntityType type) {
        return type == EntityType.VILLAGER
                || type == EntityType.WANDERING_TRADER
                || type == EntityType.ZOMBIE_VILLAGER;
    }

    /** Namespace rule: {@code fugu*} prefixes and the known custom-plugin namespaces. */
    public static boolean isProtectedPdcNamespace(String namespace) {
        if (namespace == null) {
            return false;
        }
        String normalized = namespace.strip().toLowerCase(Locale.ROOT);
        return normalized.startsWith("fugu") || PROTECTED_PDC_NAMESPACES.contains(normalized);
    }

    /** Key rule: trader/npc/shop/minion/pet identity keys in any namespace. */
    public static boolean isProtectedPdcKey(String key) {
        if (key == null) {
            return false;
        }
        return PROTECTED_PDC_KEYS.contains(key.strip().toLowerCase(Locale.ROOT));
    }

    /** Tag rule: {@code fugu*} prefix or exactly {@code trader} / {@code npc} / {@code minion}. */
    public static boolean isProtectedScoreboardTag(String tag) {
        if (tag == null) {
            return false;
        }
        String normalized = tag.strip().toLowerCase(Locale.ROOT);
        return normalized.startsWith("fugu")
                || normalized.equals("trader")
                || normalized.equals("npc")
                || normalized.equals("minion");
    }

    /** Pure signal arm: any protected namespace/key/tag marks a custom NPC. */
    public static boolean hasProtectedSignals(
            Collection<String> pdcNamespaces, Collection<String> pdcKeys, Collection<String> tags) {
        if (pdcNamespaces != null) {
            for (String namespace : pdcNamespaces) {
                if (isProtectedPdcNamespace(namespace)) {
                    return true;
                }
            }
        }
        if (pdcKeys != null) {
            for (String key : pdcKeys) {
                if (isProtectedPdcKey(key)) {
                    return true;
                }
            }
        }
        if (tags != null) {
            for (String tag : tags) {
                if (isProtectedScoreboardTag(tag)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Convenience overload without an actor (a tamed pet then belongs to "someone else"). */
    public boolean isCarryBlockedEntity(Entity entity) {
        return isCarryBlockedEntity(null, entity);
    }

    /**
     * Absolute entity-carry verdict (OP included, 100% refusal) except for the owner's own
     * plain vanilla tamed animal. Unreadable PDC/AI/invulnerable state fails closed.
     */
    public boolean isCarryBlockedEntity(Player actor, Entity entity) {
        if (entity == null) {
            return true;
        }
        World world = null;
        try {
            world = entity.getWorld();
        } catch (Throwable ex) {
            return true;
        }
        if (world != null && isArenaWorld(world)) {
            return true;
        }
        EntityType type = null;
        try {
            type = entity.getType();
        } catch (Throwable ex) {
            return true;
        }
        if (isAlwaysBlockedEntityType(type)) {
            return true;
        }
        if (!(entity instanceof LivingEntity living)) {
            return true;
        }
        if (entity instanceof ArmorStand || entity instanceof Display
                || entity instanceof Interaction || entity instanceof Hanging) {
            return true;
        }
        if (entity instanceof Player) {
            // Player carrying is governed by the arena/action-restricted mask in the guard;
            // a bare probe call only hard-blocks arena players here.
            return false;
        }
        // Direct Fugu protections (trader_id presence, pet_owner PDC, unreadable snapshot).
        DirectEntityProtection.ProtectionSnapshot snapshot;
        try {
            snapshot = DirectEntityProtection.snapshotOf(entity);
        } catch (Throwable ex) {
            return true;
        }
        if (snapshot == null || snapshot.unknown()) {
            return true;
        }
        if (DirectEntityProtection.hasPetOwnerPdc(snapshot.pdcValues())
                || DirectEntityProtection.hasTraderPdc(snapshot.pdcValues())) {
            return true;
        }
        // Full PDC namespace/key + scoreboard tag scan.
        Set<String> namespaces = new LinkedHashSet<>();
        Set<String> keys = new LinkedHashSet<>();
        try {
            var pdc = entity.getPersistentDataContainer();
            if (pdc == null) {
                return true;
            }
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null) {
                    namespaces.add(key.getNamespace().toLowerCase(Locale.ROOT));
                    keys.add(key.getKey().toLowerCase(Locale.ROOT));
                }
            }
        } catch (Throwable ex) {
            return true;
        }
        Set<String> tags = new LinkedHashSet<>();
        try {
            for (String tag : entity.getScoreboardTags()) {
                if (tag != null) {
                    tags.add(tag);
                }
            }
        } catch (Throwable ex) {
            return true;
        }
        boolean invulnerable;
        try {
            invulnerable = entity.isInvulnerable();
        } catch (Throwable ex) {
            return true;
        }
        if (invulnerable) {
            return true;
        }
        boolean hasAi;
        try {
            hasAi = living.hasAI();
        } catch (Throwable ex) {
            return true;
        }
        if (!hasAi) {
            return true;
        }
        if (hasProtectedSignals(namespaces, keys, tags)) {
            return true;
        }
        // Vanilla tameable exception: the owner (and only the owner) may carry their own pet.
        // Fugu companion pets never reach here: pet_owner PDC / fugu* keys blocked them above.
        if (entity instanceof Tameable tameable) {
            boolean tamed;
            UUID ownerId;
            try {
                tamed = tameable.isTamed();
                ownerId = tameable.getOwnerUniqueId();
            } catch (Throwable ex) {
                return true;
            }
            if (tamed || ownerId != null) {
                UUID actorId = safeUuid(actor);
                return actorId == null || !actorId.equals(ownerId);
            }
        }
        return false;
    }

    // ---- reflection / safe-access helpers ----

    private Plugin enabledPlugin(String name) {
        PluginManager pm;
        try {
            pm = pluginManagers.get();
        } catch (Throwable ex) {
            return null;
        }
        if (pm == null) {
            return null;
        }
        Plugin plugin;
        try {
            plugin = pm.getPlugin(name);
        } catch (Throwable ex) {
            return null;
        }
        if (plugin == null) {
            return null;
        }
        boolean enabled;
        try {
            enabled = plugin.isEnabled();
        } catch (Throwable ex) {
            return null;
        }
        return enabled ? plugin : null;
    }

    private static Object readField(Object target, String fieldName) throws Exception {
        Field field = findField(target.getClass(), fieldName);
        if (field == null) {
            throw new NoSuchFieldException(fieldName);
        }
        field.setAccessible(true);
        return field.get(target);
    }

    static Field findField(Class<?> clazz, String name) {
        for (Class<?> cursor = clazz; cursor != null; cursor = cursor.getSuperclass()) {
            try {
                return cursor.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Keep walking superclasses.
            }
        }
        return null;
    }

    static Method findMethod(Class<?> clazz, String name, int paramCount, boolean wantStatic) {
        if (clazz == null) {
            return null;
        }
        for (Method method : clazz.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != paramCount) {
                continue;
            }
            if (Modifier.isStatic(method.getModifiers()) != wantStatic) {
                continue;
            }
            try {
                method.setAccessible(true);
            } catch (Throwable ignored) {
                // Public methods remain invocable without the override.
            }
            return method;
        }
        return null;
    }

    static Object invokeNoArg(Object target, String methodName) throws Exception {
        Method method = findMethod(target.getClass(), methodName, 0, false);
        if (method == null) {
            throw new NoSuchMethodException(methodName);
        }
        return method.invoke(target);
    }

    static List<Object> iterableOf(Object raw) {
        if (raw == null) {
            throw new IllegalStateException("minion collection is null");
        }
        if (raw instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (raw.getClass().isArray()) {
            int length = Array.getLength(raw);
            List<Object> out = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                out.add(Array.get(raw, i));
            }
            return out;
        }
        if (raw instanceof Iterable<?> iterable) {
            List<Object> out = new ArrayList<>();
            for (Object item : iterable) {
                out.add(item);
            }
            return out;
        }
        if (raw instanceof java.util.stream.Stream<?> stream) {
            return new ArrayList<>(stream.toList());
        }
        throw new IllegalStateException("unsupported minion collection: " + raw.getClass().getName());
    }

    private static Block safeRelative(Block block, BlockFace face) {
        try {
            return block.getRelative(face);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Material safeType(Block block) {
        try {
            return block == null ? null : block.getType();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Location safeLocationOf(Block block) {
        try {
            return block == null ? null : block.getLocation();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static World safeWorldOf(Block block) {
        try {
            return block == null ? null : block.getWorld();
        } catch (Throwable ex) {
            return null;
        }
    }

    static String safeWorldName(World world) {
        try {
            return world == null ? null : world.getName();
        } catch (Throwable ex) {
            return null;
        }
    }

    static UUID safeUuid(Player player) {
        try {
            return player == null ? null : player.getUniqueId();
        } catch (Throwable ex) {
            return null;
        }
    }

    static boolean safeIsOp(Player player) {
        try {
            return player != null && player.isOp();
        } catch (Throwable ex) {
            return false;
        }
    }

    static boolean safeHasPermission(Player player, String permission) {
        try {
            return player != null && permission != null && player.hasPermission(permission);
        } catch (Throwable ex) {
            return false;
        }
    }

    static void sendSafely(Player player, String message) {
        if (player == null || message == null) {
            return;
        }
        try {
            player.sendMessage(message);
        } catch (Throwable ignored) {
            // Messaging must never break a guard decision.
        }
    }
}
