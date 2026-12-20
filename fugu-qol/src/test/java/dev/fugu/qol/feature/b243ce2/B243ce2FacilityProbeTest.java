package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

/** Facility probe: absolute block/entity rules, TV/AxMinions reflection fail-closed, vanilla pets. */
class B243ce2FacilityProbeTest {

    // ---------- fakes ----------

    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    static String coordKey(String worldName, int x, int y, int z) {
        return worldName + ":" + x + "," + y + "," + z;
    }

    static final class FakeClassifier implements B243ce2FacilityProbe.Classifier {
        final Map<String, Verdict> byCoord = new HashMap<>();
        Verdict defaultVerdict = Verdict.UNOWNED;
        final Set<UUID> restricted = new LinkedHashSet<>();
        boolean worldGuardDenied;

        FakeClassifier at(String worldName, int x, int y, int z, Verdict verdict) {
            byCoord.put(coordKey(worldName, x, y, z), verdict);
            return this;
        }

        @Override
        public Verdict classify(Location location, Player actor) {
            if (location == null || location.getWorld() == null) {
                return Verdict.UNKNOWN;
            }
            String worldName = location.getWorld().getName();
            if (B243ce2FacilityProbe.isArenaWorldName(worldName)) {
                return Verdict.PROTECTED_ARENA_WORLD;
            }
            return byCoord.getOrDefault(
                    coordKey(worldName, location.getBlockX(), location.getBlockY(), location.getBlockZ()),
                    defaultVerdict);
        }

        @Override
        public boolean isPlayerActionRestricted(Player player) {
            return player != null && restricted.contains(player.getUniqueId());
        }

        @Override
        public boolean isWorldGuardBuildDenied(Player player, Location location) {
            return worldGuardDenied;
        }
    }

    static World fakeWorld(String name, UUID id, Map<String, Block> blocks) {
        return (World) Proxy.newProxyInstance(
                B243ce2FacilityProbeTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    case "getBlockAt" -> {
                        int bx;
                        int by;
                        int bz;
                        if (args != null && args.length == 1 && args[0] instanceof Location loc) {
                            bx = loc.getBlockX();
                            by = loc.getBlockY();
                            bz = loc.getBlockZ();
                        } else {
                            bx = ((Number) args[0]).intValue();
                            by = ((Number) args[1]).intValue();
                            bz = ((Number) args[2]).intValue();
                        }
                        yield blocks == null ? null : blocks.get(coordKey(name, bx, by, bz));
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeWorld[" + name + "]";
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class FakeBlockState {
        final World world;
        final int x;
        final int y;
        final int z;
        final Material type;
        final Map<BlockFace, Block> relatives = new HashMap<>();
        Object blockData;
        Block proxy;

        FakeBlockState(World world, int x, int y, int z, Material type) {
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.type = type;
        }

        FakeBlockState link(BlockFace face, Block other) {
            relatives.put(face, other);
            return this;
        }

        Block asBlock() {
            if (proxy == null) {
                proxy = (Block) Proxy.newProxyInstance(
                        B243ce2FacilityProbeTest.class.getClassLoader(),
                        new Class<?>[] {Block.class},
                        (p, method, args) -> switch (method.getName()) {
                            case "getX" -> x;
                            case "getY" -> y;
                            case "getZ" -> z;
                            case "getType" -> type;
                            case "getWorld" -> world;
                            case "getLocation" -> new Location(world, x, y, z);
                            case "getRelative" -> relatives.get(args[0]);
                            case "getBlockData" -> blockData;
                            case "hashCode" -> System.identityHashCode(p);
                            case "equals" -> p == args[0];
                            case "toString" -> "FakeBlock[" + type + "@" + x + "," + y + "," + z + "]";
                            default -> defaultValue(method.getReturnType());
                        });
            }
            return proxy;
        }
    }

    static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        boolean op;
        boolean sneaking;
        Location location;
        final Set<String> permissions = new LinkedHashSet<>();
        final List<String> messages = new java.util.ArrayList<>();

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243ce2FacilityProbeTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "fugubot1";
                        case "isOp" -> op;
                        case "isSneaking" -> sneaking;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "isOnline" -> true;
                        case "hasPermission" -> args != null && args.length > 0
                                && permissions.contains(String.valueOf(args[0]));
                        case "sendMessage" -> {
                            if (args != null && args.length > 0 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "FakePlayer[fugubot1]";
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    static Plugin fakePlugin(String name, boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
                B243ce2FacilityProbeTest.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static PluginManager fakePluginManager(Map<String, Plugin> plugins) {
        return (PluginManager) Proxy.newProxyInstance(
                B243ce2FacilityProbeTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPlugin" -> plugins == null ? null : plugins.get(String.valueOf(args[0]));
                    default -> defaultValue(method.getReturnType());
                });
    }

    static WallSign fakeWallSign(BlockFace facing) {
        return (WallSign) Proxy.newProxyInstance(
                B243ce2FacilityProbeTest.class.getClassLoader(),
                new Class<?>[] {WallSign.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getFacing" -> facing;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    /** Standard scene: normal world with one stone block at 0,64,0. */
    static final class Scene {
        final UUID worldId = UUID.randomUUID();
        final Map<String, Block> blocks = new HashMap<>();
        final World world = fakeWorld("world", worldId, blocks);
        final FakeClassifier classifier = new FakeClassifier();
        final FakeBlockState stone = new FakeBlockState(world, 0, 64, 0, Material.STONE);

        Scene() {
            blocks.put(coordKey("world", 0, 64, 0), stone.asBlock());
        }

        FakeBlockState addBlock(int x, int y, int z, Material type) {
            FakeBlockState block = new FakeBlockState(world, x, y, z, type);
            blocks.put(coordKey("world", x, y, z), block.asBlock());
            return block;
        }

        B243ce2FacilityProbe probe() {
            return new B243ce2FacilityProbe(classifier, () -> null);
        }

        B243ce2FacilityProbe probeWith(PluginManager pm) {
            return new B243ce2FacilityProbe(classifier, () -> pm);
        }

        FakePlayerState player(boolean op) {
            FakePlayerState state = new FakePlayerState();
            state.op = op;
            state.location = new Location(world, 0, 64, 0);
            return state;
        }
    }

    // ---------- TV / Ax fakes ----------

    public static final class FakeTvIndex {
        public static final class CellKey {
            final UUID world;
            final int x;
            final int y;
            final int z;

            private CellKey(UUID world, int x, int y, int z) {
                this.world = world;
                this.x = x;
                this.y = y;
                this.z = z;
            }

            public static CellKey occupied(UUID world, int x, int y, int z) {
                return new CellKey(world, x, y, z);
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof CellKey key
                        && Objects.equals(world, key.world) && x == key.x && y == key.y && z == key.z;
            }

            @Override
            public int hashCode() {
                return Objects.hash(world, x, y, z);
            }
        }

        final Set<CellKey> cells = new LinkedHashSet<>();

        public boolean isProtected(CellKey key) {
            return cells.contains(key);
        }
    }

    public static final class FakeMinion {
        final Location location;
        final Object linkedChest;

        public FakeMinion(Location location, Object linkedChest) {
            this.location = location;
            this.linkedChest = linkedChest;
        }

        public Location getLocation() {
            return location;
        }

        public Object getLinkedChest() {
            return linkedChest;
        }
    }

    public static final class FakeAxApi {
        public static FakeAxApi INSTANCE = new FakeAxApi(List.of());
        final List<FakeMinion> minions;

        public FakeAxApi(List<FakeMinion> minions) {
            this.minions = minions;
        }

        public List<FakeMinion> getMinions() {
            return minions;
        }
    }

    // ---------- entity fakes ----------

    static final class FakeEntityOptions {
        EntityType type = EntityType.COW;
        Location location;
        final Map<String, String> pdcValues = new LinkedHashMap<>();
        final Set<String> tags = new LinkedHashSet<>();
        boolean invulnerable;
        boolean hasAi = true;
        boolean tameable;
        boolean tamed;
        UUID owner;
        boolean pdcThrows;
        Class<?>[] interfaces = new Class<?>[] {LivingEntity.class};
    }

    static Entity fakeEntity(FakeEntityOptions options) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                B243ce2FacilityProbeTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> {
                        if (options.pdcThrows) {
                            throw new IllegalStateException("pdc boom");
                        }
                        Set<NamespacedKey> keys = new LinkedHashSet<>();
                        for (String key : options.pdcValues.keySet()) {
                            keys.add(NamespacedKey.fromString(key));
                        }
                        yield keys;
                    }
                    case "get" -> args != null && args.length > 0 && args[0] instanceof NamespacedKey key
                            ? options.pdcValues.get(key.toString())
                            : null;
                    case "has" -> args != null && args.length > 0 && args[0] instanceof NamespacedKey key
                            && options.pdcValues.containsKey(key.toString());
                    default -> defaultValue(method.getReturnType());
                });
        return (Entity) Proxy.newProxyInstance(
                B243ce2FacilityProbeTest.class.getClassLoader(),
                options.interfaces,
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getType" -> options.type;
                    case "getLocation" -> options.location;
                    case "getWorld" -> options.location == null ? null : options.location.getWorld();
                    case "getPersistentDataContainer" -> {
                        if (options.pdcThrows) {
                            throw new IllegalStateException("pdc boom");
                        }
                        yield pdc;
                    }
                    case "getScoreboardTags" -> options.tags;
                    case "isInvulnerable" -> options.invulnerable;
                    case "hasAI" -> options.hasAi;
                    case "isTamed" -> options.tamed;
                    case "getOwnerUniqueId" -> options.owner;
                    case "isValid" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeEntity[" + options.type + "]";
                    default -> defaultValue(method.getReturnType());
                });
    }

    static FakeEntityOptions cowOptions(Location location) {
        FakeEntityOptions options = new FakeEntityOptions();
        options.type = EntityType.COW;
        options.location = location;
        return options;
    }

    // ---------- pure rules ----------

    @Test
    void arenaAndAbsoluteMaterialRules() {
        assertTrue(B243ce2FacilityProbe.isArenaWorldName("fugu_raid"));
        assertTrue(B243ce2FacilityProbe.isArenaWorldName("FUGU_HUNT_ARENA"));
        assertFalse(B243ce2FacilityProbe.isArenaWorldName("world"));
        assertFalse(B243ce2FacilityProbe.isArenaWorldName(null));

        for (Material material : List.of(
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
                Material.REINFORCED_DEEPSLATE)) {
            assertTrue(B243ce2FacilityProbe.isAbsoluteBlockedMaterial(material), material.name());
        }
        assertFalse(B243ce2FacilityProbe.isAbsoluteBlockedMaterial(Material.CHEST));
        assertFalse(B243ce2FacilityProbe.isAbsoluteBlockedMaterial(Material.STONE));
        assertFalse(B243ce2FacilityProbe.isAbsoluteBlockedMaterial(null));
    }

    @Test
    void pdcNamespaceKeyAndTagRules() {
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("fuguplayerux"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("FuguQol"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("mythicmobs"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("bettermodel"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("citizens"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("fancynpcs"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("znpcs"));
        assertTrue(B243ce2FacilityProbe.isProtectedPdcNamespace("axminions"));
        assertFalse(B243ce2FacilityProbe.isProtectedPdcNamespace("minecraft"));
        assertFalse(B243ce2FacilityProbe.isProtectedPdcNamespace("levelledmobs"));
        assertFalse(B243ce2FacilityProbe.isProtectedPdcNamespace(null));

        for (String key : List.of("trader_id", "npc_id", "shop_id", "minion_type", "pet_id", "pet_owner")) {
            assertTrue(B243ce2FacilityProbe.isProtectedPdcKey(key), key);
            assertTrue(B243ce2FacilityProbe.isProtectedPdcKey(" " + key.toUpperCase(java.util.Locale.ROOT) + " "));
        }
        assertFalse(B243ce2FacilityProbe.isProtectedPdcKey("level"));
        assertFalse(B243ce2FacilityProbe.isProtectedPdcKey(null));

        assertTrue(B243ce2FacilityProbe.isProtectedScoreboardTag("fugu_pet"));
        assertTrue(B243ce2FacilityProbe.isProtectedScoreboardTag("trader"));
        assertTrue(B243ce2FacilityProbe.isProtectedScoreboardTag("NPC"));
        assertTrue(B243ce2FacilityProbe.isProtectedScoreboardTag("minion"));
        assertFalse(B243ce2FacilityProbe.isProtectedScoreboardTag("cow"));
        assertFalse(B243ce2FacilityProbe.isProtectedScoreboardTag(null));

        assertTrue(B243ce2FacilityProbe.hasProtectedSignals(
                Set.of("minecraft"), Set.of("pet_id"), Set.of()));
        assertFalse(B243ce2FacilityProbe.hasProtectedSignals(
                Set.of("minecraft"), Set.of("level"), Set.of("cow")));
    }

    @Test
    void tvIndexReflectiveCoreMatchesOccupiedAndSupportCells() throws Exception {
        FakeTvIndex index = new FakeTvIndex();
        UUID worldId = UUID.randomUUID();
        index.cells.add(FakeTvIndex.CellKey.occupied(worldId, 3, 64, -2));
        assertTrue(B243ce2FacilityProbe.tvIndexProtects(index, worldId, 3, 64, -2));
        assertFalse(B243ce2FacilityProbe.tvIndexProtects(index, worldId, 4, 64, -2));
        assertFalse(B243ce2FacilityProbe.tvIndexProtects(index, UUID.randomUUID(), 3, 64, -2));
        assertThrows(Exception.class, () -> B243ce2FacilityProbe.tvIndexProtects(null, worldId, 0, 0, 0));
        assertThrows(Exception.class, () -> B243ce2FacilityProbe.tvIndexProtects(new Object(), worldId, 0, 0, 0));
    }

    // ---------- block rule ----------

    @Test
    void unownedStoneIsCarryableAndNullFailsClosed() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        assertFalse(probe.isCarryOrDoorBlockedBlock(scene.stone.asBlock(), scene.player(false).asPlayer()));
        assertTrue(probe.isCarryOrDoorBlockedBlock(null, scene.player(false).asPlayer()));
        assertFalse(probe.classify(new Location(scene.world, 0, 64, 0), null) != Verdict.UNOWNED);
    }

    @Test
    void arenaAndAbsoluteMaterialsBlockEvenOp() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        FakePlayerState op = scene.player(true);

        UUID arenaId = UUID.randomUUID();
        World arena = fakeWorld("fugu_raid", arenaId, null);
        FakeBlockState arenaStone = new FakeBlockState(arena, 0, 64, 0, Material.STONE);
        assertTrue(probe.isCarryOrDoorBlockedBlock(arenaStone.asBlock(), op.asPlayer()));

        for (Material material : List.of(Material.SPAWNER, Material.LODESTONE, Material.BEDROCK)) {
            FakeBlockState block = scene.addBlock(5, 64, 5, material);
            assertTrue(probe.isCarryOrDoorBlockedBlock(block.asBlock(), op.asPlayer()), material.name());
        }
    }

    @Test
    void everyNonUnownedVerdictBlocksIncludingOwnSignShopChest() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        FakePlayerState op = scene.player(true);
        for (Verdict verdict : List.of(
                Verdict.PROTECTED_ARENA_WORLD,
                Verdict.ACTION_RESTRICTED,
                Verdict.UNKNOWN,
                Verdict.OWNED_BY_OTHER,
                Verdict.OWNED_BY_SYSTEM,
                Verdict.OWNED_BY_SELF)) {
            scene.classifier.defaultVerdict = verdict;
            assertTrue(
                    probe.isCarryOrDoorBlockedBlock(scene.stone.asBlock(), op.asPlayer()),
                    verdict.name() + " must block OP too");
        }
        scene.classifier.defaultVerdict = Verdict.UNOWNED;
        assertFalse(probe.isCarryOrDoorBlockedBlock(scene.stone.asBlock(), op.asPlayer()));
    }

    @Test
    void doubleChestPartnerAndAttachedSignsBlockCarry() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        Player actor = scene.player(false).asPlayer();

        // Large chest: partner half protected -> blocked; partner unowned -> free.
        FakeBlockState chest = scene.addBlock(10, 64, 0, Material.CHEST);
        FakeBlockState partner = scene.addBlock(11, 64, 0, Material.CHEST);
        chest.link(BlockFace.EAST, partner.asBlock());
        assertFalse(probe.isCarryOrDoorBlockedBlock(chest.asBlock(), actor));
        scene.classifier.at("world", 11, 64, 0, Verdict.OWNED_BY_SELF);
        assertTrue(probe.isCarryOrDoorBlockedBlock(chest.asBlock(), actor));

        // Standing sign on top, protected -> blocked.
        Scene scene2 = new Scene();
        FakeBlockState base = scene2.addBlock(20, 64, 0, Material.STONE);
        FakeBlockState sign = scene2.addBlock(20, 65, 0, Material.OAK_SIGN);
        base.link(BlockFace.UP, sign.asBlock());
        scene2.classifier.at("world", 20, 65, 0, Verdict.OWNED_BY_OTHER);
        assertTrue(scene2.probe().isCarryOrDoorBlockedBlock(base.asBlock(), actor));

        // Wall sign attached to the north face, protected -> blocked.
        Scene scene3 = new Scene();
        FakeBlockState support = scene3.addBlock(30, 64, 0, Material.STONE);
        FakeBlockState wallSignBlock = scene3.addBlock(30, 64, -1, Material.OAK_WALL_SIGN);
        wallSignBlock.blockData = fakeWallSign(BlockFace.NORTH);
        support.link(BlockFace.NORTH, wallSignBlock.asBlock());
        scene3.classifier.at("world", 30, 64, -1, Verdict.OWNED_BY_SYSTEM);
        assertTrue(scene3.probe().isCarryOrDoorBlockedBlock(support.asBlock(), actor));
        assertTrue(B243ce2FacilityProbe.isWallSignAttached(wallSignBlock.asBlock(), BlockFace.NORTH));

        // Stray wall sign facing a different block -> not attached, no block.
        Scene scene4 = new Scene();
        FakeBlockState support4 = scene4.addBlock(40, 64, 0, Material.STONE);
        FakeBlockState stray = scene4.addBlock(40, 64, -1, Material.OAK_WALL_SIGN);
        stray.blockData = fakeWallSign(BlockFace.SOUTH);
        support4.link(BlockFace.NORTH, stray.asBlock());
        scene4.classifier.at("world", 40, 64, -1, Verdict.OWNED_BY_OTHER);
        assertFalse(scene4.probe().isCarryOrDoorBlockedBlock(support4.asBlock(), actor));
        assertFalse(B243ce2FacilityProbe.isWallSignAttached(stray.asBlock(), BlockFace.NORTH));
    }

    @Test
    void worldGuardDenialBlocksOnlyNonOp() {
        Scene scene = new Scene();
        scene.classifier.worldGuardDenied = true;
        B243ce2FacilityProbe probe = scene.probe();
        assertTrue(probe.isCarryOrDoorBlockedBlock(
                scene.stone.asBlock(), scene.player(false).asPlayer()));
        assertFalse(probe.isCarryOrDoorBlockedBlock(
                scene.stone.asBlock(), scene.player(true).asPlayer()));
    }

    @Test
    void fuguTvEnabledReflectionFailureFailsClosedAbsentSkips() {
        Scene scene = new Scene();
        assertFalse(scene.probe().isFuguTvProtected(scene.stone.asBlock()));

        B243ce2FacilityProbe disabled = scene.probeWith(
                fakePluginManager(Map.of("FuguTv", fakePlugin("FuguTv", false))));
        assertFalse(disabled.isFuguTvProtected(scene.stone.asBlock()));

        // Enabled proxy plugin has no spatialIndex field -> fail closed.
        B243ce2FacilityProbe enabledBroken = scene.probeWith(
                fakePluginManager(Map.of("FuguTv", fakePlugin("FuguTv", true))));
        assertTrue(enabledBroken.isFuguTvProtected(scene.stone.asBlock()));
        assertTrue(enabledBroken.isCarryOrDoorBlockedBlock(scene.stone.asBlock(), null));
    }

    @Test
    void axMinionsFailClosedWhenEnabledAndMinionMatchingWorks() throws Exception {
        Scene scene = new Scene();
        Block stone = scene.stone.asBlock();
        assertFalse(scene.probe().isAxMinionsProtected(stone, true));

        B243ce2FacilityProbe enabledBroken = scene.probeWith(
                fakePluginManager(Map.of("AxMinions", fakePlugin("AxMinions", true))));
        assertTrue(enabledBroken.isAxMinionsProtected(stone, true),
                "enabled AxMinions with unresolvable API must fail closed");

        FakeMinion body = new FakeMinion(new Location(scene.world, 0, 64, 0), null);
        assertTrue(B243ce2FacilityProbe.axMinionMatches(body, stone, false));
        FakeMinion elsewhere = new FakeMinion(new Location(scene.world, 9, 64, 9), null);
        assertFalse(B243ce2FacilityProbe.axMinionMatches(elsewhere, stone, true));

        FakeMinion linked = new FakeMinion(
                new Location(scene.world, 9, 64, 9), new Location(scene.world, 0, 64, 0));
        assertTrue(B243ce2FacilityProbe.axMinionMatches(linked, stone, true));
        assertFalse(B243ce2FacilityProbe.axMinionMatches(linked, stone, false));

        // Adjacent large-chest half of the linked chest.
        FakeBlockState chestHalf = scene.addBlock(1, 64, 0, Material.CHEST);
        FakeMinion linkedAdjacent = new FakeMinion(
                new Location(scene.world, 9, 64, 9), new Location(scene.world, 0, 64, 0));
        assertTrue(B243ce2FacilityProbe.axMinionMatches(linkedAdjacent, chestHalf.asBlock(), true));
        FakeBlockState stoneAdjacent = scene.addBlock(1, 64, 0, Material.STONE);
        assertFalse(B243ce2FacilityProbe.axMinionMatches(linkedAdjacent, stoneAdjacent.asBlock(), true),
                "adjacent half only counts for chest candidates");

        Object extracted = B243ce2FacilityProbe.extractAxMinions(FakeAxApi.class);
        assertEquals(0, B243ce2FacilityProbe.iterableOf(extracted).size());
        FakeAxApi.INSTANCE = new FakeAxApi(List.of(body, elsewhere));
        Object extractedLive = B243ce2FacilityProbe.extractAxMinions(FakeAxApi.class);
        assertEquals(2, B243ce2FacilityProbe.iterableOf(extractedLive).size());
    }

    // ---------- entity rule ----------

    @Test
    void villagerTypesDecorAndNonLivingAreAlwaysBlocked() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        Location loc = new Location(scene.world, 0, 64, 0);
        Player op = scene.player(true).asPlayer();

        assertTrue(probe.isCarryBlockedEntity(null, null));
        for (EntityType type : List.of(
                EntityType.VILLAGER, EntityType.WANDERING_TRADER, EntityType.ZOMBIE_VILLAGER)) {
            FakeEntityOptions options = cowOptions(loc);
            options.type = type;
            assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(options)), type.name());
        }
        assertTrue(B243ce2FacilityProbe.isAlwaysBlockedEntityType(EntityType.VILLAGER));
        assertFalse(B243ce2FacilityProbe.isAlwaysBlockedEntityType(EntityType.COW));

        FakeEntityOptions standOptions = cowOptions(loc);
        standOptions.type = EntityType.ARMOR_STAND;
        standOptions.interfaces = new Class<?>[] {ArmorStand.class};
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(standOptions)), "armor stand");

        FakeEntityOptions displayOptions = cowOptions(loc);
        displayOptions.type = EntityType.ITEM_DISPLAY;
        displayOptions.interfaces = new Class<?>[] {Display.class};
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(displayOptions)), "display");
    }

    @Test
    void traderPetPdcNamespaceKeyTagInvulnerableAndNoAiSignalsBlockOp() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        Location loc = new Location(scene.world, 0, 64, 0);
        FakePlayerState opState = scene.player(true);
        Player op = opState.asPlayer();

        FakeEntityOptions trader = cowOptions(loc);
        trader.pdcValues.put("fugutrader:trader_id", "42");
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(trader)), "trader_id PDC");

        FakeEntityOptions pet = cowOptions(loc);
        pet.pdcValues.put("fuguplayerux:pet_owner", opState.id.toString());
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(pet)),
                "Fugu companion pet blocks even its owner");

        FakeEntityOptions fuguNs = cowOptions(loc);
        fuguNs.pdcValues.put("fugurpg:level", "3");
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(fuguNs)), "fugu* namespace");

        FakeEntityOptions mythic = cowOptions(loc);
        mythic.pdcValues.put("mythicmobs:mob", "x");
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(mythic)));

        FakeEntityOptions minion = cowOptions(loc);
        minion.pdcValues.put("axminions:whatever", "x");
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(minion)));

        for (String key : List.of("npc_id", "shop_id", "minion_type", "pet_id", "pet_owner")) {
            FakeEntityOptions byKey = cowOptions(loc);
            byKey.pdcValues.put("minecraft:" + key, "x");
            assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(byKey)), key);
        }

        for (String tag : List.of("fugu_npc", "trader", "npc", "minion")) {
            FakeEntityOptions byTag = cowOptions(loc);
            byTag.tags.add(tag);
            assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(byTag)), tag);
        }

        FakeEntityOptions invulnerable = cowOptions(loc);
        invulnerable.invulnerable = true;
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(invulnerable)));

        FakeEntityOptions noAi = cowOptions(loc);
        noAi.hasAi = false;
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(noAi)));

        FakeEntityOptions unreadable = cowOptions(loc);
        unreadable.pdcThrows = true;
        assertTrue(probe.isCarryBlockedEntity(op, fakeEntity(unreadable)), "PDC failure fails closed");
    }

    @Test
    void vanillaTameableOwnerOnlyAndPlainAnimals() {
        Scene scene = new Scene();
        B243ce2FacilityProbe probe = scene.probe();
        Location loc = new Location(scene.world, 0, 64, 0);

        assertFalse(probe.isCarryBlockedEntity(scene.player(false).asPlayer(), fakeEntity(cowOptions(loc))));

        FakePlayerState owner = scene.player(false);
        FakePlayerState other = scene.player(false);
        FakePlayerState opOther = scene.player(true);
        opOther.permissions.add("simplecarryon.bypass");

        FakeEntityOptions petOptions = cowOptions(loc);
        petOptions.type = EntityType.WOLF;
        petOptions.interfaces = new Class<?>[] {LivingEntity.class, Tameable.class};
        petOptions.tameable = true;
        petOptions.tamed = true;
        petOptions.owner = owner.id;
        Entity wolf = fakeEntity(petOptions);

        assertFalse(probe.isCarryBlockedEntity(owner.asPlayer(), wolf),
                "owner may carry their own vanilla pet");
        assertTrue(probe.isCarryBlockedEntity(other.asPlayer(), wolf));
        assertTrue(probe.isCarryBlockedEntity(opOther.asPlayer(), wolf),
                "OP bypass must not steal another player's vanilla pet");
        assertTrue(probe.isCarryBlockedEntity(null, wolf));

        FakeEntityOptions untamed = cowOptions(loc);
        untamed.type = EntityType.WOLF;
        untamed.interfaces = new Class<?>[] {LivingEntity.class, Tameable.class};
        untamed.tamed = false;
        untamed.owner = null;
        assertFalse(probe.isCarryBlockedEntity(other.asPlayer(), fakeEntity(untamed)));

        FakeEntityOptions ownerlessTamed = cowOptions(loc);
        ownerlessTamed.type = EntityType.WOLF;
        ownerlessTamed.interfaces = new Class<?>[] {LivingEntity.class, Tameable.class};
        ownerlessTamed.tamed = true;
        ownerlessTamed.owner = null;
        assertTrue(probe.isCarryBlockedEntity(owner.asPlayer(), fakeEntity(ownerlessTamed)),
                "tamed without owner cannot be proven to belong to the actor");
    }

    @Test
    void arenaWorldEntityIsBlocked() {
        Scene scene = new Scene();
        UUID arenaId = UUID.randomUUID();
        World arena = fakeWorld("fugu_hunt_arena", arenaId, null);
        FakeEntityOptions options = cowOptions(new Location(arena, 0, 64, 0));
        assertTrue(scene.probe().isCarryBlockedEntity(null, fakeEntity(options)));
    }
}
