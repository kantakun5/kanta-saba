package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

/**
 * B-248 FISHING_CAST_NET (design 5.2, Gate 2): the closed-form {@code isOpenWaterAt} surface
 * predicate (open-water positives incl. boat/shore {@code aim()} landings; indoor/roofed pool,
 * 1-deep water and surface-height jump negatives) and the per-fish
 * {@code fish-net:<castBatchUuid>:<fishIndex>:<itemUuid>} hand-off to FuguGacha's extended
 * {@code rollFishingCatchTickets} signature.
 */
class JobSkillCastNetPityTest {

    // ---------------------------------------------------------------------------------------------
    // isOpenWaterAt: positives
    // ---------------------------------------------------------------------------------------------

    @Test
    void openWaterAtSurfaceIsOpen() {
        FakeWorld world = new FakeWorld(openWaterColumn());
        assertTrue(JobSkillCastNet.isOpenWaterAt(world.location(20, 62, 20)));
    }

    @Test
    void boatOrShoreAimLandingOnSeabedStillResolvesOpenWater() {
        // aim() from a boat / from shore can land on the seabed block under 2-deep water
        // (base Y = surface-2); dy=+1 still sees water, the anchor is the landing column
        // itself, and the WORLD_SURFACE 5x5 around it is all open water.
        FakeWorld world = new FakeWorld(openWaterColumn());
        assertTrue(JobSkillCastNet.isOpenWaterAt(world.location(20, 60, 20)));
        // Mid-water landing (surface-1) resolves the same way.
        assertTrue(JobSkillCastNet.isOpenWaterAt(world.location(20, 61, 20)));
    }

    @Test
    void surfaceHeightDifferenceOfOneIsStillOpen() {
        FakeWorld world = new FakeWorld(openWaterColumn());
        world.setColumn(22, 20, new FakeWorld.Column(63, Material.WATER, Material.WATER));
        assertTrue(JobSkillCastNet.isOpenWaterAt(world.location(20, 62, 20)));
    }

    // ---------------------------------------------------------------------------------------------
    // isOpenWaterAt: negatives
    // ---------------------------------------------------------------------------------------------

    @Test
    void roofedIndoorPoolIsClosedWater() {
        // Water at Y61-62, but a solid roof at Y66 is the WORLD_SURFACE highest block,
        // so step 2 (anchorTop must be WATER) closes the predicate.
        FakeWorld world = new FakeWorld(openWaterColumn());
        Map<Integer, Material> pool = new HashMap<>();
        pool.put(60, Material.STONE);
        pool.put(61, Material.WATER);
        pool.put(62, Material.WATER);
        pool.put(65, Material.AIR);
        for (int x = 16; x <= 24; x++) {
            for (int z = 16; z <= 24; z++) {
                world.setColumn(x, z, new FakeWorld.Column(66, Material.STONE, Material.AIR, pool));
            }
        }
        assertFalse(JobSkillCastNet.isOpenWaterAt(world.location(20, 62, 20)));
    }

    @Test
    void oneBlockDeepWaterIsClosedWater() {
        FakeWorld world = new FakeWorld(new FakeWorld.Column(62, Material.WATER, Material.STONE));
        assertFalse(JobSkillCastNet.isOpenWaterAt(world.location(20, 62, 20)));
    }

    @Test
    void surfaceHeightJumpBeyondOneIsClosedWater() {
        FakeWorld world = new FakeWorld(openWaterColumn());
        world.setColumn(22, 20, new FakeWorld.Column(64, Material.WATER, Material.WATER));
        assertFalse(JobSkillCastNet.isOpenWaterAt(world.location(20, 62, 20)));
    }

    @Test
    void landColumnInsideAnchorSquareIsClosedWater() {
        // Anchor at the water edge: its 5x5 square reaches the shore columns (highest = land).
        FakeWorld world = new FakeWorld(openWaterColumn());
        for (int x = 0; x <= 10; x++) {
            for (int z = 16; z <= 24; z++) {
                world.setColumn(x, z, new FakeWorld.Column(63, Material.STONE, Material.STONE));
            }
        }
        assertFalse(JobSkillCastNet.isOpenWaterAt(world.location(11, 62, 20)));
    }

    @Test
    void noWaterWithinRadiusIsClosedWater() {
        FakeWorld world =
                new FakeWorld(new FakeWorld.Column(63, Material.STONE, Material.STONE));
        assertFalse(JobSkillCastNet.isOpenWaterAt(world.location(20, 63, 20)));
        assertNull(JobSkillCastNet.findOpenWaterAnchorColumn(world.blockAt(20, 63, 20)));
        assertFalse(JobSkillCastNet.isOpenWaterAt(null));
    }

    // ---------------------------------------------------------------------------------------------
    // Anchor selection: distSq minimum, (dx,dz) ascending first on ties (strict <)
    // ---------------------------------------------------------------------------------------------

    @Test
    void anchorTieKeepsDxThenDzAscendingFirstColumn() {
        FakeWorld world =
                new FakeWorld(new FakeWorld.Column(63, Material.STONE, Material.STONE));
        // Two equidistant (distSq=1) water columns: (-1,0) and (0,-1) relative to base (0,62,0).
        // dx is the outer ascending loop, so (-1,0) is seen first and must be kept.
        world.setColumn(-1, 0, new FakeWorld.Column(62, Material.WATER, Material.WATER));
        world.setColumn(0, -1, new FakeWorld.Column(62, Material.WATER, Material.WATER));

        assertArrayEquals(
                new int[] {-1, 0},
                JobSkillCastNet.findOpenWaterAnchorColumn(world.blockAt(0, 62, 0)));
    }

    @Test
    void anchorIsNearestWaterColumnByDistSq() {
        FakeWorld world =
                new FakeWorld(new FakeWorld.Column(63, Material.STONE, Material.STONE));
        world.setColumn(3, 0, new FakeWorld.Column(62, Material.WATER, Material.WATER));
        world.setColumn(0, 2, new FakeWorld.Column(62, Material.WATER, Material.WATER));
        world.setColumn(-2, -2, new FakeWorld.Column(62, Material.WATER, Material.WATER));

        // distSq: (0,2)=4 beats (3,0)=9 and (-2,-2)=8.
        assertArrayEquals(
                new int[] {0, 2},
                JobSkillCastNet.findOpenWaterAnchorColumn(world.blockAt(0, 62, 0)));
    }

    // ---------------------------------------------------------------------------------------------
    // Cast-net hand-off: one batch UUID, sequential fishIndex, per-fish itemUuid
    // ---------------------------------------------------------------------------------------------

    @Test
    void rollCastNetTicketsHandsBatchIndexAndItemUuidPerFish() {
        Player player = playerWithServer(null);
        UUID batch = UUID.fromString("00000000-0000-4000-8000-00000000b248");
        UUID item1 = UUID.randomUUID();
        UUID item2 = UUID.randomUUID();
        UUID item3 = UUID.randomUUID();
        List<String> calls = new ArrayList<>();

        JobSkillCastNet.rollCastNetTickets(
                player,
                true,
                batch,
                List.of(item1, item2, item3),
                (p, openWater, castBatchUuid, fishIndex, itemUuid) ->
                        calls.add(
                                castBatchUuid + ":" + fishIndex + ":" + itemUuid + ":" + openWater));

        assertEquals(
                List.of(
                        batch + ":0:" + item1 + ":true",
                        batch + ":1:" + item2 + ":true",
                        batch + ":2:" + item3 + ":true"),
                calls);
    }

    @Test
    void rollCastNetTicketsPassesClosedWaterAndSkipsEmptyCasts() {
        Player player = playerWithServer(null);
        UUID batch = UUID.randomUUID();
        List<Integer> indexes = new ArrayList<>();
        List<Boolean> openWaters = new ArrayList<>();

        JobSkillCastNet.rollCastNetTickets(
                player,
                false,
                batch,
                List.of(),
                (p, openWater, castBatchUuid, fishIndex, itemUuid) -> indexes.add(fishIndex));
        assertTrue(indexes.isEmpty(), "no fish -> no ticket rolls");

        JobSkillCastNet.rollCastNetTickets(
                null,
                true,
                batch,
                List.of(UUID.randomUUID()),
                (p, openWater, castBatchUuid, fishIndex, itemUuid) -> indexes.add(fishIndex));
        assertTrue(indexes.isEmpty(), "null player -> no ticket rolls");

        JobSkillCastNet.rollCastNetTickets(
                player,
                false,
                batch,
                List.of(UUID.randomUUID(), UUID.randomUUID()),
                (p, openWater, castBatchUuid, fishIndex, itemUuid) -> {
                    indexes.add(fishIndex);
                    openWaters.add(openWater);
                });
        assertEquals(List.of(0, 1), indexes);
        assertEquals(List.of(false, false), openWaters, "closed-water snapshot is passed through");
    }

    // ---------------------------------------------------------------------------------------------
    // Production roller: exact extended signature via reflection (+ legacy fallback)
    // ---------------------------------------------------------------------------------------------

    /** Extended-signature surface of a current FuguGacha build (as an interface for the proxy). */
    public interface ExtendedGachaApi {
        void rollFishingCatchTickets(Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid);
    }

    /** Legacy 2-arg surface of an older FuguGacha build. */
    public interface LegacyGachaApi {
        void rollFishingCatchTickets(Player player, boolean openWater);
    }

    @Test
    void rollFishingTicketInvokesExtendedCastNetSignature() {
        List<String> calls = new ArrayList<>();
        Plugin gacha =
                fakeGachaPlugin(
                        new Class<?>[] {Plugin.class, ExtendedGachaApi.class},
                        (method, args) -> {
                            if ("rollFishingCatchTickets".equals(method.getName())) {
                                calls.add(
                                        args[1]
                                                + ":"
                                                + args[2]
                                                + ":"
                                                + args[3]
                                                + ":"
                                                + args[4]);
                            }
                            return null;
                        });
        Player player = playerWithServer(gacha);
        UUID batch = UUID.fromString("00000000-0000-4000-8000-00000000b248");
        UUID item = UUID.fromString("00000000-0000-4000-8000-00000000b249");

        JobSkillCastNet.rollFishingTicket(player, true, batch, 2, item);

        assertEquals(List.of("true:" + batch + ":2:" + item), calls);
    }

    @Test
    void rollFishingTicketFallsBackToLegacySignatureOnOldBuild() {
        List<String> calls = new ArrayList<>();
        Plugin gacha =
                fakeGachaPlugin(
                        new Class<?>[] {Plugin.class, LegacyGachaApi.class},
                        (method, args) -> {
                            if ("rollFishingCatchTickets".equals(method.getName())) {
                                calls.add("legacy:" + args[1]);
                            }
                            return null;
                        });
        Player player = playerWithServer(gacha);

        JobSkillCastNet.rollFishingTicket(player, false, UUID.randomUUID(), 0, UUID.randomUUID());

        assertEquals(List.of("legacy:false"), calls);
    }

    @Test
    void rollFishingTicketIsSilentWhenGachaAbsent() {
        Player player = playerWithServer(null);
        // Must not throw.
        JobSkillCastNet.rollFishingTicket(player, true, UUID.randomUUID(), 0, UUID.randomUUID());
    }

    private interface GachaCallHandler {
        Object onCall(java.lang.reflect.Method method, Object[] args);
    }

    private static Plugin fakeGachaPlugin(Class<?>[] interfaces, GachaCallHandler handler) {
        return (Plugin)
                Proxy.newProxyInstance(
                        JobSkillCastNetPityTest.class.getClassLoader(),
                        interfaces,
                        (proxy, method, args) -> {
                            if ("isEnabled".equals(method.getName())) {
                                return true;
                            }
                            if ("rollFishingCatchTickets".equals(method.getName())) {
                                return handler.onCall(method, args);
                            }
                            if ("toString".equals(method.getName())) {
                                return "FakeFuguGacha";
                            }
                            if ("hashCode".equals(method.getName())) {
                                return System.identityHashCode(proxy);
                            }
                            if ("equals".equals(method.getName())) {
                                return proxy == args[0];
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static Player playerWithServer(Plugin gacha) {
        PluginManager manager =
                (PluginManager)
                        Proxy.newProxyInstance(
                                JobSkillCastNetPityTest.class.getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (proxy, method, args) -> {
                                    if ("getPlugin".equals(method.getName())) {
                                        return "FuguGacha".equals(args[0]) ? gacha : null;
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                JobSkillCastNetPityTest.class.getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) -> {
                                    if ("getPluginManager".equals(method.getName())) {
                                        return manager;
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        return (Player)
                Proxy.newProxyInstance(
                        JobSkillCastNetPityTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("getServer".equals(method.getName())) {
                                return server;
                            }
                            if ("toString".equals(method.getName())) {
                                return "FakeCaster";
                            }
                            if ("hashCode".equals(method.getName())) {
                                return System.identityHashCode(proxy);
                            }
                            if ("equals".equals(method.getName())) {
                                return proxy == args[0];
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    // ---------------------------------------------------------------------------------------------
    // Fake world: per-column surface model with optional explicit block overrides.
    // A column's highest block (WORLD_SURFACE) is (surfaceY, surfaceType); the block below it is
    // belowSurfaceType; deeper blocks are STONE and blocks above the surface are AIR, unless an
    // explicit override for that exact Y exists (used for the roofed-pool water layers).
    // ---------------------------------------------------------------------------------------------

    private static FakeWorld.Column openWaterColumn() {
        return new FakeWorld.Column(62, Material.WATER, Material.WATER);
    }

    private static final class FakeWorld {
        record Column(
                int surfaceY,
                Material surfaceType,
                Material belowSurfaceType,
                Map<Integer, Material> explicitByY) {
            Column(int surfaceY, Material surfaceType, Material belowSurfaceType) {
                this(surfaceY, surfaceType, belowSurfaceType, Map.of());
            }
        }

        private final Column defaultColumn;
        private final Map<Long, Column> columns = new HashMap<>();
        // Strong reference: Paper Location only weakly references its world, so a fresh
        // proxy per call could be GC-unloaded ("World unloaded") before getWorld() resolves.
        private World world;

        FakeWorld(Column defaultColumn) {
            this.defaultColumn = defaultColumn;
        }

        void setColumn(int x, int z, Column column) {
            columns.put(key(x, z), column);
        }

        Location location(int x, int y, int z) {
            return new Location(world(), x, y, z);
        }

        Block blockAt(int x, int y, int z) {
            return block(x, y, z);
        }

        World world() {
            if (world != null) {
                return world;
            }
            world =
                    (World)
                            Proxy.newProxyInstance(
                            JobSkillCastNetPityTest.class.getClassLoader(),
                            new Class<?>[] {World.class},
                            (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "getBlockAt" -> {
                                        if (args != null
                                                && args.length == 3
                                                && args[0] instanceof Integer bx
                                                && args[1] instanceof Integer by
                                                && args[2] instanceof Integer bz) {
                                            return block(bx, by, bz);
                                        }
                                        // Location#getBlock() goes through this overload.
                                        if (args != null
                                                && args.length == 1
                                                && args[0] instanceof Location loc) {
                                            return block(
                                                    loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
                                        }
                                        if (args != null
                                                && args.length == 1
                                                && args[0] instanceof org.bukkit.util.Vector vec) {
                                            return block(vec.getBlockX(), vec.getBlockY(), vec.getBlockZ());
                                        }
                                        return defaultValue(method.getReturnType());
                                    }
                                    case "getHighestBlockAt" -> {
                                        if (args != null
                                                && args.length >= 2
                                                && args[0] instanceof Integer bx
                                                && args[1] instanceof Integer bz) {
                                            Column column = columnAt(bx, bz);
                                            return block(bx, column.surfaceY(), bz);
                                        }
                                        return defaultValue(method.getReturnType());
                                    }
                                    case "toString" -> {
                                        return "FakeWorld";
                                    }
                                    case "hashCode" -> {
                                        return System.identityHashCode(proxy);
                                    }
                                    case "equals" -> {
                                        return proxy == args[0];
                                    }
                                    default -> {
                                        return defaultValue(method.getReturnType());
                                    }
                                }
                            });
            return world;
        }

        private Column columnAt(int x, int z) {
            return columns.getOrDefault(key(x, z), defaultColumn);
        }

        private Material typeAt(int x, int y, int z) {
            Column column = columnAt(x, z);
            Material explicit = column.explicitByY().get(y);
            if (explicit != null) {
                return explicit;
            }
            if (y == column.surfaceY()) {
                return column.surfaceType();
            }
            if (y == column.surfaceY() - 1) {
                return column.belowSurfaceType();
            }
            return y > column.surfaceY() ? Material.AIR : Material.STONE;
        }

        private Block block(int x, int y, int z) {
            return (Block)
                    Proxy.newProxyInstance(
                            JobSkillCastNetPityTest.class.getClassLoader(),
                            new Class<?>[] {Block.class},
                            (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "getType" -> {
                                        return typeAt(x, y, z);
                                    }
                                    case "getX" -> {
                                        return x;
                                    }
                                    case "getY" -> {
                                        return y;
                                    }
                                    case "getZ" -> {
                                        return z;
                                    }
                                    case "getRelative" -> {
                                        int dx = (Integer) args[0];
                                        int dy = (Integer) args[1];
                                        int dz = (Integer) args[2];
                                        return block(x + dx, y + dy, z + dz);
                                    }
                                    case "isLiquid" -> {
                                        Material type = typeAt(x, y, z);
                                        return type == Material.WATER || type == Material.LAVA;
                                    }
                                    case "toString" -> {
                                        return "FakeBlock(" + x + "," + y + "," + z + ")";
                                    }
                                    case "hashCode" -> {
                                        return System.identityHashCode(proxy);
                                    }
                                    case "equals" -> {
                                        return proxy == args[0];
                                    }
                                    default -> {
                                        return defaultValue(method.getReturnType());
                                    }
                                }
                            });
        }

        private static long key(int x, int z) {
            return (((long) x) << 32) ^ (z & 0xffffffffL);
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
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
        return null;
    }
}
