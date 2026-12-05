package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.BlastFurnace;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Campfire;
import org.bukkit.block.Chest;
import org.bukkit.block.ChiseledBookshelf;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Jukebox;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ChiseledBookshelfInventory;
import org.bukkit.inventory.DecoratedPotInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.JukeboxInventory;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.Lootable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P5 Patrol Round 2 runtime contract tests for {@link PaperRaidBlockApplier} (P0-03, P0-04,
 * P1-01, P1-02, and deterministic custom treasure chest placement).
 */
final class PaperRaidBlockApplierP5Test {
    private static final int X = 12;
    private static final int Y = 64;
    private static final int Z = 18;
    private static final long CHEST_SEED = 20261130L;

    private static final Set<String> VALID_FACING = Set.of("north", "south", "east", "west");
    private static final Set<String> VALID_HALF = Set.of("top", "bottom");
    private static final Set<String> VALID_SLAB_TYPE = Set.of("top", "bottom", "double");
    private static final Set<String> VALID_BOOL = Set.of("true", "false");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private record BlockDataServer(Server server, AtomicInteger createCalls, LootTable simpleDungeon) {}

    private static BlockDataServer blockDataServer() {
        AtomicInteger createCalls = new AtomicInteger();
        LootTable simpleDungeon =
                BukkitServerTestSupport.proxy(LootTable.class, (method, args) -> null);
        Server server =
                RaidLootTagVanillaTest.PaperRuntime.serverWith(
                        (method, args) ->
                                switch (method.getName()) {
                                    case "createBlockData" -> {
                                        createCalls.incrementAndGet();
                                        if (args.length == 1 && args[0] instanceof Material m) {
                                            yield createDefaultBlockData(m);
                                        }
                                        if (args.length == 1 && args[0] instanceof String spec) {
                                            yield parseBlockDataSpec(spec);
                                        }
                                        throw new IllegalArgumentException(
                                                "Unsupported createBlockData overload");
                                    }
                                    case "getLootTable" -> simpleDungeon;
                                    default -> null;
                                });
        return new BlockDataServer(server, createCalls, simpleDungeon);
    }

    private static Map<String, String> defaultPropertiesFor(Material material) {
        TreeMap<String, String> props = new TreeMap<>();
        String name = material.name();
        if (name.endsWith("_STAIRS")) {
            props.put("facing", "north");
            props.put("half", "bottom");
            props.put("shape", "straight");
            props.put("waterlogged", "false");
        } else if (name.endsWith("_SLAB")) {
            props.put("type", "bottom");
            props.put("waterlogged", "false");
        } else if (material == Material.LANTERN || material == Material.SOUL_LANTERN) {
            props.put("hanging", "false");
            props.put("waterlogged", "false");
        } else if (material == Material.FURNACE
                || material == Material.BLAST_FURNACE
                || material == Material.SMOKER) {
            props.put("facing", "north");
            props.put("lit", "false");
        } else if (material == Material.BARREL) {
            props.put("facing", "north");
            props.put("open", "false");
        } else if (material == Material.CAMPFIRE || material == Material.SOUL_CAMPFIRE) {
            props.put("facing", "north");
            props.put("lit", "true");
            props.put("signal_fire", "false");
            props.put("waterlogged", "false");
        }
        return props;
    }

    private static BlockData createDefaultBlockData(Material material) {
        if (material == null || !material.isBlock()) {
            throw new IllegalArgumentException("Not a block material: " + material);
        }
        return fakeBlockData(material, defaultPropertiesFor(material));
    }

    private static BlockData parseBlockDataSpec(String spec) {
        if (spec == null || spec.isBlank() || !spec.startsWith("minecraft:")) {
            throw new IllegalArgumentException("Invalid BlockData spec: " + spec);
        }
        int open = spec.indexOf('[');
        String idPart;
        String propPart = null;
        if (open >= 0) {
            if (!spec.endsWith("]") || open >= spec.length() - 1) {
                throw new IllegalArgumentException("Malformed brackets in BlockData spec: " + spec);
            }
            idPart = spec.substring("minecraft:".length(), open);
            propPart = spec.substring(open + 1, spec.length() - 1);
        } else {
            idPart = spec.substring("minecraft:".length());
        }
        Material material;
        try {
            material = Material.valueOf(idPart.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unknown block material in spec: " + spec, ex);
        }
        if (!material.isBlock()) {
            throw new IllegalArgumentException("Non-block material in spec: " + spec);
        }
        TreeMap<String, String> props = new TreeMap<>(defaultPropertiesFor(material));
        if (propPart != null && !propPart.isEmpty()) {
            for (String token : propPart.split(",")) {
                String[] kv = token.split("=", -1);
                if (kv.length != 2 || kv[0].isBlank() || kv[1].isBlank()) {
                    throw new IllegalArgumentException("Malformed property in spec: " + spec);
                }
                String key = kv[0].trim();
                String value = kv[1].trim();
                if (!props.containsKey(key)) {
                    throw new IllegalArgumentException(
                            "Unsupported property '" + key + "' for " + material);
                }
                validatePropertyValue(key, value, spec);
                props.put(key, value);
            }
        }
        return fakeBlockData(material, props);
    }

    private static void validatePropertyValue(String key, String value, String spec) {
        boolean ok =
                switch (key) {
                    case "facing" -> VALID_FACING.contains(value);
                    case "half" -> VALID_HALF.contains(value);
                    case "type" -> VALID_SLAB_TYPE.contains(value);
                    case "hanging", "lit", "open", "waterlogged", "signal_fire" ->
                            VALID_BOOL.contains(value);
                    case "shape" ->
                            Set.of(
                                            "straight",
                                            "inner_left",
                                            "inner_right",
                                            "outer_left",
                                            "outer_right")
                                    .contains(value);
                    default -> false;
                };
        if (!ok) {
            throw new IllegalArgumentException(
                    "Invalid value '" + value + "' for property '" + key + "' in " + spec);
        }
    }

    private static BlockData fakeBlockData(Material material, Map<String, String> properties) {
        TreeMap<String, String> normalized = new TreeMap<>(properties);
        String asString = formatBlockData(material, normalized);
        return (BlockData)
                Proxy.newProxyInstance(
                        PaperRaidBlockApplierP5Test.class.getClassLoader(),
                        new Class<?>[] {BlockData.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getMaterial" -> material;
                                    case "getAsString" -> asString;
                                    case "clone" -> fakeBlockData(material, normalized);
                                    case "toString" -> "FakeBlockData[" + asString + "]";
                                    case "hashCode" -> Objects.hash(material, normalized);
                                    case "equals" ->
                                            args[0] == proxy
                                                    || (args[0] instanceof BlockData other
                                                            && material == other.getMaterial()
                                                            && asString.equals(other.getAsString()));
                                    default -> null;
                                });
    }

    private static String formatBlockData(Material material, TreeMap<String, String> props) {
        String base = "minecraft:" + material.name().toLowerCase(Locale.ROOT);
        if (props.isEmpty()) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base).append('[');
        boolean first = true;
        for (Map.Entry<String, String> entry : props.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
            first = false;
        }
        return sb.append(']').toString();
    }

    private static RaidBuildPlan singlePlan(List<RaidBlockEdit> edits, List<RaidChestSpec> chests) {
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 17L);
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        return new RaidBuildPlan(layout, bounds, bounds, edits, chests, 1, 0L, 0L);
    }

    // ------------------------------------------------------------ P0-04 preflight fail-closed

    @Test
    void preflightBlockDataFailsClosedOnInvalidBlankMismatchAndNonBlockBeforeAnyWrite() {
        BlockDataServer env = blockDataServer();
        Server previous = BukkitServerTestSupport.install(env.server());
        try {
            AtomicInteger worldWrites = new AtomicInteger();
            Block block =
                    BukkitServerTestSupport.proxy(
                            Block.class,
                            (method, args) -> {
                                if ("setBlockData".equals(method.getName())
                                        || "setType".equals(method.getName())) {
                                    worldWrites.incrementAndGet();
                                }
                                if ("getType".equals(method.getName())) {
                                    return Material.AIR;
                                }
                                if ("getBlockData".equals(method.getName())) {
                                    return createDefaultBlockData(Material.AIR);
                                }
                                return null;
                            });
            World world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (method, args) ->
                                    "getBlockAt".equals(method.getName()) ? block : null);

            List<RaidBlockEdit> badCases =
                    List.of(
                            new RaidBlockEdit(
                                    X + 1, Y, Z, Material.OAK_STAIRS, "minecraft:oak_stairs[facing=bogus]"),
                            new RaidBlockEdit(X + 1, Y, Z, Material.OAK_STAIRS, ""),
                            new RaidBlockEdit(X + 1, Y, Z, Material.OAK_STAIRS, "   "),
                            new RaidBlockEdit(
                                    X + 1, Y, Z, Material.STONE_BRICKS, "minecraft:oak_stairs[facing=north]"),
                            new RaidBlockEdit(X + 1, Y, Z, Material.DIAMOND, null));

            for (RaidBlockEdit bad : badCases) {
                PaperRaidBlockApplier applier = new PaperRaidBlockApplier(world);
                List<RaidBlockEdit> edits =
                        List.of(
                                new RaidBlockEdit(X, Y, Z, Material.STONE_BRICKS, null),
                                new RaidBlockEdit(
                                        X, Y + 1, Z, Material.LANTERN, "minecraft:lantern[hanging=true]"),
                                bad);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> applier.preflightBlockData(edits),
                        "preflight must fail-closed for " + bad);

                RaidBlockBatcher batcher =
                        new RaidBlockBatcher(
                                singlePlan(edits, List.of()),
                                new PaperRaidBlockApplier(world),
                                Long.MAX_VALUE / 2L,
                                4096,
                                () -> 0L);
                assertThrows(
                        IllegalArgumentException.class,
                        batcher::stepTick,
                        "stepTick must abort during preflight before touching world for " + bad);
                assertEquals(0, worldWrites.get(), "zero blocks may be written on preflight failure");
                assertEquals(0, batcher.blocksChanged());
                assertEquals(0, batcher.blocksSkipped());
                assertEquals(0, batcher.ticks());
                assertFalse(batcher.isComplete());
            }
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    // ------------------------------------------------------------ P1-02 BlockData cache hit

    @Test
    void blockDataCacheParsesEachUniqueKeyOnceAndReusesOnSubsequentApplies() {
        BlockDataServer env = blockDataServer();
        Server previous = BukkitServerTestSupport.install(env.server());
        try {
            Block block =
                    BukkitServerTestSupport.proxy(
                            Block.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getType" -> Material.AIR;
                                        case "getBlockData" -> createDefaultBlockData(Material.AIR);
                                        default -> null;
                                    });
            World world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (method, args) ->
                                    "getBlockAt".equals(method.getName()) ? block : null);
            PaperRaidBlockApplier applier = new PaperRaidBlockApplier(world);

            List<RaidBlockEdit> edits =
                    List.of(
                            new RaidBlockEdit(1, Y, 1, Material.OAK_STAIRS, "minecraft:oak_stairs[facing=east,half=top]"),
                            new RaidBlockEdit(2, Y, 1, Material.OAK_STAIRS, "minecraft:oak_stairs[facing=east,half=top]"),
                            new RaidBlockEdit(3, Y, 1, Material.OAK_STAIRS, "minecraft:oak_stairs[facing=east,half=top]"),
                            new RaidBlockEdit(4, Y, 1, Material.STONE_BRICKS, null),
                            new RaidBlockEdit(5, Y, 1, Material.STONE_BRICKS, null));

            applier.preflightBlockData(edits);
            assertEquals(
                    2,
                    env.createCalls().get(),
                    "only 2 unique (Material, spec) keys should invoke Bukkit.createBlockData");
            assertEquals(2, applier.cachedBlockDataCount());

            // Re-running preflight and executing full batcher apply must perform 0 additional parses.
            applier.preflightBlockData(edits);
            RaidBlockBatcher batcher =
                    new RaidBlockBatcher(
                            singlePlan(edits, List.of()),
                            applier,
                            Long.MAX_VALUE / 2L,
                            4096,
                            () -> 0L);
            assertTrue(batcher.stepTick());
            assertEquals(5, batcher.blocksChanged());
            assertEquals(
                    2,
                    env.createCalls().get(),
                    "2nd+ occurrences and batcher apply must incur 0 Bukkit.createBlockData re-parses");
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    // ------------------------------------------------------------ P1-01 strict BlockData.equals

    @Test
    void strictBlockDataEqualsRewritesOrientationHalfHangingLitAndDefaultResetButSkipsExactMatch() {
        BlockDataServer env = blockDataServer();
        Server previous = BukkitServerTestSupport.install(env.server());
        try {
            AtomicReference<Material> currentType = new AtomicReference<>();
            AtomicReference<BlockData> currentData = new AtomicReference<>();
            AtomicInteger setBlockDataCalls = new AtomicInteger();
            AtomicReference<Boolean> lastApplyPhysics = new AtomicReference<>();
            AtomicInteger getStateCalls = new AtomicInteger();

            Block block =
                    BukkitServerTestSupport.proxy(
                            Block.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getType" -> currentType.get();
                                        case "getBlockData" -> currentData.get();
                                        case "getState" -> {
                                            getStateCalls.incrementAndGet();
                                            yield null;
                                        }
                                        case "setBlockData" -> {
                                            setBlockDataCalls.incrementAndGet();
                                            BlockData next = (BlockData) args[0];
                                            currentData.set(next);
                                            currentType.set(next.getMaterial());
                                            lastApplyPhysics.set((Boolean) args[1]);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            World world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (method, args) ->
                                    "getBlockAt".equals(method.getName()) ? block : null);
            PaperRaidBlockApplier applier = new PaperRaidBlockApplier(world);

            // 1. Same stairs material, different facing -> MUST apply (false physics)
            currentType.set(Material.OAK_STAIRS);
            currentData.set(parseBlockDataSpec("minecraft:oak_stairs[facing=north,half=bottom]"));
            assertTrue(
                    applier.applyBlock(
                            X, Y, Z, Material.OAK_STAIRS, "minecraft:oak_stairs[facing=east,half=bottom]"));
            assertEquals(1, setBlockDataCalls.get());
            assertEquals(false, lastApplyPhysics.get());
            // Exact match -> MUST skip
            assertFalse(
                    applier.applyBlock(
                            X, Y, Z, Material.OAK_STAIRS, "minecraft:oak_stairs[facing=east,half=bottom]"));
            assertEquals(1, setBlockDataCalls.get());

            // 2. Same slab material, bottom -> top -> MUST apply
            currentType.set(Material.STONE_BRICK_SLAB);
            currentData.set(parseBlockDataSpec("minecraft:stone_brick_slab[type=bottom]"));
            assertTrue(
                    applier.applyBlock(
                            X, Y, Z, Material.STONE_BRICK_SLAB, "minecraft:stone_brick_slab[type=top]"));
            assertEquals(2, setBlockDataCalls.get());
            assertEquals(false, lastApplyPhysics.get());
            assertFalse(
                    applier.applyBlock(
                            X, Y, Z, Material.STONE_BRICK_SLAB, "minecraft:stone_brick_slab[type=top]"));
            assertEquals(2, setBlockDataCalls.get());

            // 3. Lantern hanging=false -> hanging=true -> MUST apply
            currentType.set(Material.LANTERN);
            currentData.set(parseBlockDataSpec("minecraft:lantern[hanging=false]"));
            assertTrue(
                    applier.applyBlock(X, Y, Z, Material.LANTERN, "minecraft:lantern[hanging=true]"));
            assertEquals(3, setBlockDataCalls.get());
            assertEquals(false, lastApplyPhysics.get());

            // 4. spec=null resetting non-default lantern(hanging=true) back to default(hanging=false) -> MUST apply
            assertTrue(applier.applyBlock(X, Y, Z, Material.LANTERN, null));
            assertEquals(4, setBlockDataCalls.get());
            assertEquals(false, lastApplyPhysics.get());
            assertEquals(
                    parseBlockDataSpec("minecraft:lantern[hanging=false]"), currentData.get());
            // Now default matches default -> MUST skip
            assertFalse(applier.applyBlock(X, Y, Z, Material.LANTERN, null));
            assertEquals(4, setBlockDataCalls.get());
            assertEquals(0, getStateCalls.get(), "non-container strict skips must not query state");

            // 5. Furnace lit=false -> lit=true -> MUST apply (and back to default via spec=null)
            currentType.set(Material.FURNACE);
            currentData.set(parseBlockDataSpec("minecraft:furnace[facing=north,lit=false]"));
            assertTrue(
                    applier.applyBlock(
                            X, Y, Z, Material.FURNACE, "minecraft:furnace[facing=north,lit=true]"));
            assertEquals(5, setBlockDataCalls.get());
            assertEquals(false, lastApplyPhysics.get());
            assertFalse(
                    applier.applyBlock(
                            X, Y, Z, Material.FURNACE, "minecraft:furnace[facing=north,lit=true]"));
            assertEquals(5, setBlockDataCalls.get());
            assertTrue(applier.applyBlock(X, Y, Z, Material.FURNACE, null));
            assertEquals(6, setBlockDataCalls.get());
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    // ------------------------------------------------------------ P0-03 stateful TileEntity clear

    @Test
    void applyBlockClearsAllStatefulTileEntitiesAndFailsClosedWhenUpdateReturnsFalse() {
        BlockDataServer env = blockDataServer();
        Server previous = BukkitServerTestSupport.install(env.server());
        try {
            // 1. Barrel (Container + Lootable)
            verifyTileEntityClear(
                    Material.BARREL,
                    (events, updateResult) -> {
                        Inventory inv =
                                BukkitServerTestSupport.proxy(
                                        Inventory.class,
                                        (m, a) -> {
                                            if ("clear".equals(m.getName())) {
                                                events.add("inv.clear");
                                            }
                                            return null;
                                        });
                        return BukkitServerTestSupport.proxy(
                                Barrel.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "setLootTable" -> {
                                                assertNull(a[0]);
                                                events.add("setLootTable(null)");
                                                yield null;
                                            }
                                            case "getInventory" -> inv;
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of("getState", "setLootTable(null)", "inv.clear", "update", "setBlockData"));

            // 2. BlastFurnace (Container + Furnace)
            verifyTileEntityClear(
                    Material.BLAST_FURNACE,
                    (events, updateResult) -> {
                        Inventory inv =
                                BukkitServerTestSupport.proxy(
                                        Inventory.class,
                                        (m, a) -> {
                                            if ("clear".equals(m.getName())) {
                                                events.add("inv.clear");
                                            }
                                            return null;
                                        });
                        return BukkitServerTestSupport.proxy(
                                BlastFurnace.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "getInventory" -> inv;
                                            case "setBurnTime" -> {
                                                assertEquals((short) 0, a[0]);
                                                events.add("setBurnTime(0)");
                                                yield null;
                                            }
                                            case "setCookTime" -> {
                                                assertEquals((short) 0, a[0]);
                                                events.add("setCookTime(0)");
                                                yield null;
                                            }
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of(
                            "getState",
                            "inv.clear",
                            "setBurnTime(0)",
                            "setCookTime(0)",
                            "update",
                            "setBlockData"));

            // 3. Chest (Chest + Lootable)
            verifyTileEntityClear(
                    Material.CHEST,
                    (events, updateResult) -> {
                        Inventory inv =
                                BukkitServerTestSupport.proxy(
                                        Inventory.class,
                                        (m, a) -> {
                                            if ("clear".equals(m.getName())) {
                                                events.add("blockInv.clear");
                                            }
                                            return null;
                                        });
                        return BukkitServerTestSupport.proxy(
                                Chest.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "setLootTable" -> {
                                                assertNull(a[0]);
                                                events.add("setLootTable(null)");
                                                yield null;
                                            }
                                            case "getBlockInventory" -> inv;
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of(
                            "getState",
                            "setLootTable(null)",
                            "blockInv.clear",
                            "update",
                            "setBlockData"));

            // 4. ChiseledBookshelf
            verifyTileEntityClear(
                    Material.CHISELED_BOOKSHELF,
                    (events, updateResult) -> {
                        ChiseledBookshelfInventory inv =
                                BukkitServerTestSupport.proxy(
                                        ChiseledBookshelfInventory.class,
                                        (m, a) -> {
                                            if ("clear".equals(m.getName())) {
                                                events.add("shelfInv.clear");
                                            }
                                            return null;
                                        });
                        return BukkitServerTestSupport.proxy(
                                ChiseledBookshelf.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "getInventory" -> inv;
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of("getState", "shelfInv.clear", "update", "setBlockData"));

            // 5. DecoratedPot (DecoratedPot + Lootable)
            verifyTileEntityClear(
                    Material.DECORATED_POT,
                    (events, updateResult) -> {
                        DecoratedPotInventory inv =
                                BukkitServerTestSupport.proxy(
                                        DecoratedPotInventory.class,
                                        (m, a) ->
                                                switch (m.getName()) {
                                                    case "setItem" -> {
                                                        assertNull(a[0]);
                                                        events.add("potInv.setItem(null)");
                                                        yield null;
                                                    }
                                                    case "clear" -> {
                                                        events.add("potInv.clear");
                                                        yield null;
                                                    }
                                                    default -> null;
                                                });
                        return BukkitServerTestSupport.proxy(
                                DecoratedPot.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "setLootTable" -> {
                                                assertNull(a[0]);
                                                events.add("setLootTable(null)");
                                                yield null;
                                            }
                                            case "getInventory" -> inv;
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of(
                            "getState",
                            "setLootTable(null)",
                            "potInv.setItem(null)",
                            "potInv.clear",
                            "update",
                            "setBlockData"));

            // 6. Lectern
            verifyTileEntityClear(
                    Material.LECTERN,
                    (events, updateResult) -> {
                        Inventory inv =
                                BukkitServerTestSupport.proxy(
                                        Inventory.class,
                                        (m, a) -> {
                                            if ("clear".equals(m.getName())) {
                                                events.add("lecternInv.clear");
                                            }
                                            return null;
                                        });
                        return BukkitServerTestSupport.proxy(
                                Lectern.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "getInventory" -> inv;
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of("getState", "lecternInv.clear", "update", "setBlockData"));

            // 7. Jukebox
            verifyTileEntityClear(
                    Material.JUKEBOX,
                    (events, updateResult) -> {
                        JukeboxInventory inv =
                                BukkitServerTestSupport.proxy(
                                        JukeboxInventory.class,
                                        (m, a) -> {
                                            if ("clear".equals(m.getName())) {
                                                events.add("jukeboxInv.clear");
                                            }
                                            return null;
                                        });
                        return BukkitServerTestSupport.proxy(
                                Jukebox.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "stopPlaying" -> {
                                                events.add("stopPlaying");
                                                yield null;
                                            }
                                            case "setRecord" -> {
                                                assertNull(a[0]);
                                                events.add("setRecord(null)");
                                                yield null;
                                            }
                                            case "getInventory" -> inv;
                                            case "update" -> {
                                                assertEquals(true, a[0]);
                                                assertEquals(false, a[1]);
                                                events.add("update");
                                                yield updateResult.get();
                                            }
                                            default -> null;
                                        });
                    },
                    List.of(
                            "getState",
                            "stopPlaying",
                            "setRecord(null)",
                            "jukeboxInv.clear",
                            "update",
                            "setBlockData"));

            // 8. Campfire
            verifyTileEntityClear(
                    Material.CAMPFIRE,
                    (events, updateResult) ->
                            BukkitServerTestSupport.proxy(
                                    Campfire.class,
                                    (m, a) ->
                                            switch (m.getName()) {
                                                case "getSize" -> 4;
                                                case "setItem" -> {
                                                    assertNull(a[1]);
                                                    events.add("campfire.setItem(" + a[0] + ",null)");
                                                    yield null;
                                                }
                                                case "setCookTime" -> {
                                                    assertEquals(0, a[1]);
                                                    events.add("campfire.setCookTime(" + a[0] + ",0)");
                                                    yield null;
                                                }
                                                case "update" -> {
                                                    assertEquals(true, a[0]);
                                                    assertEquals(false, a[1]);
                                                    events.add("update");
                                                    yield updateResult.get();
                                                }
                                                default -> null;
                                            }),
                    List.of(
                            "getState",
                            "campfire.setItem(0,null)",
                            "campfire.setCookTime(0,0)",
                            "campfire.setItem(1,null)",
                            "campfire.setCookTime(1,0)",
                            "campfire.setItem(2,null)",
                            "campfire.setCookTime(2,0)",
                            "campfire.setItem(3,null)",
                            "campfire.setCookTime(3,0)",
                            "update",
                            "setBlockData"));

            // 9. Standalone Lootable BlockState
            verifyTileEntityClear(
                    Material.BARREL,
                    (events, updateResult) ->
                            (BlockState)
                                    Proxy.newProxyInstance(
                                            PaperRaidBlockApplierP5Test.class.getClassLoader(),
                                            new Class<?>[] {BlockState.class, Lootable.class},
                                            (proxy, m, raw) -> {
                                                Object[] a = raw == null ? new Object[0] : raw;
                                                return switch (m.getName()) {
                                                    case "setLootTable" -> {
                                                        assertNull(a[0]);
                                                        events.add("lootable.setLootTable(null)");
                                                        yield null;
                                                    }
                                                    case "update" -> {
                                                        assertEquals(true, a[0]);
                                                        assertEquals(false, a[1]);
                                                        events.add("update");
                                                        yield updateResult.get();
                                                    }
                                                    default -> null;
                                                };
                                            }),
                    List.of("getState", "lootable.setLootTable(null)", "update", "setBlockData"));
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @FunctionalInterface
    private interface StateFactory {
        BlockState create(List<String> events, AtomicBoolean updateResult);
    }

    private static void verifyTileEntityClear(
            Material existingMaterial, StateFactory stateFactory, List<String> expectedEvents) {
        AtomicBoolean updateResult = new AtomicBoolean(true);
        List<String> combined = new ArrayList<>();
        AtomicInteger setCalls = new AtomicInteger();
        AtomicReference<Boolean> snapshotArg = new AtomicReference<>();
        BlockState liveState = stateFactory.create(combined, updateResult);
        BlockData existingData = createDefaultBlockData(existingMaterial);
        Block block =
                BukkitServerTestSupport.proxy(
                        Block.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getX" -> X;
                                    case "getY" -> Y;
                                    case "getZ" -> Z;
                                    case "getType" -> existingMaterial;
                                    case "getBlockData" -> existingData;
                                    case "getState" -> {
                                        combined.add("getState");
                                        snapshotArg.set((Boolean) args[0]);
                                        yield liveState;
                                    }
                                    case "setBlockData" -> {
                                        combined.add("setBlockData");
                                        setCalls.incrementAndGet();
                                        yield null;
                                    }
                                    default -> null;
                                });
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (method, args) -> "getBlockAt".equals(method.getName()) ? block : null);
        PaperRaidBlockApplier applier = new PaperRaidBlockApplier(world);

        assertTrue(applier.applyBlock(X, Y, Z, Material.AIR, null));
        assertEquals(false, snapshotArg.get(), existingMaterial + " must use live getState(false)");
        assertEquals(expectedEvents, combined, existingMaterial + " clear order mismatch");
        assertEquals(1, setCalls.get());

        // Now force update(true, false) == false -> fail-closed IllegalStateException before setBlockData.
        combined.clear();
        setCalls.set(0);
        updateResult.set(false);
        IllegalStateException err =
                assertThrows(
                        IllegalStateException.class,
                        () -> applier.applyBlock(X, Y, Z, Material.AIR, null),
                        existingMaterial + " must fail-closed when update returns false");
        assertTrue(err.getMessage().contains("Failed to clear live tile state"));
        assertEquals(
                0,
                setCalls.get(),
                existingMaterial + " must NOT call setBlockData when tile clear update failed");
    }

    // ------------------------------------------------------------ Custom treasure chest placement

    private record ChestFixture(
            World world,
            List<String> events,
            Map<Integer, ItemStack> slotItems,
            AtomicReference<LootTable> lootTable,
            AtomicReference<Long> lootSeed,
            AtomicBoolean updateResult) {}

    private static ChestFixture chestFixture() {
        List<String> events = new ArrayList<>();
        Map<Integer, ItemStack> slotItems = new LinkedHashMap<>();
        AtomicReference<LootTable> lootTable = new AtomicReference<>();
        AtomicReference<Long> lootSeed = new AtomicReference<>();
        AtomicBoolean updateResult = new AtomicBoolean(true);
        AtomicReference<Material> type = new AtomicReference<>(Material.AIR);

        Inventory inventory =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getSize" -> PaperRaidBlockApplier.CHEST_SLOTS;
                                    case "clear" -> {
                                        events.add("clear");
                                        slotItems.clear();
                                        yield null;
                                    }
                                    case "setItem" -> {
                                        int slot = ((Number) args[0]).intValue();
                                        ItemStack item = (ItemStack) args[1];
                                        slotItems.put(slot, item);
                                        yield null;
                                    }
                                    default -> null;
                                });
        Chest chest =
                BukkitServerTestSupport.proxy(
                        Chest.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getBlockInventory", "getInventory" -> inventory;
                                    case "setLootTable" -> {
                                        LootTable table = (LootTable) args[0];
                                        lootTable.set(table);
                                        if (args.length == 2) {
                                            lootSeed.set(((Number) args[1]).longValue());
                                            events.add("setLootTable(table,seed)");
                                        } else {
                                            events.add("setLootTable(" + table + ")");
                                        }
                                        yield null;
                                    }
                                    case "update" -> {
                                        assertEquals(true, args[0]);
                                        assertEquals(false, args[1]);
                                        events.add("update");
                                        yield updateResult.get();
                                    }
                                    default -> null;
                                });
        Block block =
                BukkitServerTestSupport.proxy(
                        Block.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getType" -> type.get();
                                    case "setType" -> {
                                        events.add("setType");
                                        type.set((Material) args[0]);
                                        yield null;
                                    }
                                    case "getState" -> chest;
                                    default -> null;
                                });
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (method, args) -> "getBlockAt".equals(method.getName()) ? block : null);
        return new ChestFixture(world, events, slotItems, lootTable, lootSeed, updateResult);
    }

    @Test
    void applyChestPopulatesDeterministicCustomTreasureWhenEnabledAndTierNotNone() {
        BlockDataServer env = blockDataServer();
        Server previous = BukkitServerTestSupport.install(env.server());
        try {
            RaidChestSpec spec =
                    new RaidChestSpec(
                            X,
                            Y,
                            Z,
                            CHEST_SEED,
                            new RaidCell(2, 1, 1),
                            0,
                            RaidLootTier.TIER_4_ELITE_VAULT);

            ChestFixture first = chestFixture();
            PaperRaidBlockApplier applier1 = new PaperRaidBlockApplier(first.world(), true, 1.0);
            assertTrue(applier1.applyChest(spec));

            assertEquals(
                    List.of("setType", "setLootTable(null)", "clear", "update"), first.events());
            assertNull(first.lootTable().get(), "custom treasure chest must clear lootTable to null");
            assertFalse(first.slotItems().isEmpty(), "custom treasure chest must populate items");

            List<RaidTreasureGenerator.LootStack> expectedRolled =
                    RaidTreasureGenerator.rollChest(
                            RaidLootTier.TIER_4_ELITE_VAULT, CHEST_SEED, 1.0);
            List<PaperRaidBlockApplier.ChestSlotItem> expectedLayout =
                    PaperRaidBlockApplier.planChestSlotLayout(
                            expectedRolled, CHEST_SEED, PaperRaidBlockApplier.CHEST_SLOTS);
            assertEquals(expectedLayout.size(), first.slotItems().size());
            for (PaperRaidBlockApplier.ChestSlotItem entry : expectedLayout) {
                ItemStack placed = first.slotItems().get(entry.slot());
                assertNotNull(placed, "missing expected slot " + entry.slot());
                assertEquals(entry.material(), placed.getType());
                assertEquals(entry.amount(), placed.getAmount());
                assertFalse(placed.hasItemMeta(), "fresh chest treasure starts pure vanilla");
            }

            // Second run with the same seed produces identical slot placement (deterministic).
            ChestFixture second = chestFixture();
            PaperRaidBlockApplier applier2 = new PaperRaidBlockApplier(second.world(), true, 1.0);
            assertTrue(applier2.applyChest(spec));
            assertEquals(first.slotItems(), second.slotItems());

            // Failing update(true, false) throws IllegalStateException.
            ChestFixture failing = chestFixture();
            failing.updateResult().set(false);
            PaperRaidBlockApplier applierFail =
                    new PaperRaidBlockApplier(failing.world(), true, 1.0);
            assertThrows(IllegalStateException.class, () -> applierFail.applyChest(spec));
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void applyChestKeepsLegacySimpleDungeonWhenTierIsNoneOrCustomTreasureDisabled() {
        BlockDataServer env = blockDataServer();
        Server previous = BukkitServerTestSupport.install(env.server());
        try {
            // Case 1: tier == NONE even when customTreasure=true -> legacy SIMPLE_DUNGEON
            RaidChestSpec noneTierSpec =
                    new RaidChestSpec(
                            X, Y, Z, CHEST_SEED, new RaidCell(0, 0, 1), 0, RaidLootTier.NONE);
            ChestFixture noneFixture = chestFixture();
            PaperRaidBlockApplier customApplier =
                    new PaperRaidBlockApplier(noneFixture.world(), true, 1.0);
            assertTrue(customApplier.applyChest(noneTierSpec));
            assertEquals(
                    List.of("setType", "clear", "setLootTable(table,seed)", "update"),
                    noneFixture.events());
            assertSame(env.simpleDungeon(), noneFixture.lootTable().get());
            assertEquals(CHEST_SEED, noneFixture.lootSeed().get());
            assertTrue(noneFixture.slotItems().isEmpty());

            // Case 2: customTreasure=false even when tier != NONE -> legacy SIMPLE_DUNGEON
            RaidChestSpec vaultTierSpec =
                    new RaidChestSpec(
                            X,
                            Y,
                            Z,
                            CHEST_SEED,
                            new RaidCell(2, 1, 1),
                            0,
                            RaidLootTier.TIER_3_VAULT);
            ChestFixture disabledFixture = chestFixture();
            PaperRaidBlockApplier legacyApplier =
                    new PaperRaidBlockApplier(disabledFixture.world(), false, 1.0);
            assertTrue(legacyApplier.applyChest(vaultTierSpec));
            assertEquals(
                    List.of("setType", "clear", "setLootTable(table,seed)", "update"),
                    disabledFixture.events());
            assertSame(env.simpleDungeon(), disabledFixture.lootTable().get());
            assertEquals(CHEST_SEED, disabledFixture.lootSeed().get());
            assertTrue(disabledFixture.slotItems().isEmpty());
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }
}
