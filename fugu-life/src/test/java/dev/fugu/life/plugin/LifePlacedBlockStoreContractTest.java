package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.life.placed.LifeBlockBucketRules;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.event.EventHandler;
import org.junit.jupiter.api.Test;

/**
 * Source/class contract for the Slice 2A placed-block anti-farm wiring
 * (spec 3.10): the store persists the two bucket arrays plus the two
 * persistent unknown markers (never the Slice 1 key), the listener covers the
 * full {@code PlacedBlockTracker} event set without any reward/game-mode
 * coupling, and the mining listener rewards only NATURAL breaks.
 * Bukkit-server-free: sources, class bytes and reflection only.
 *
 * <p>Namespace note: store/listener keys are built with
 * {@code new NamespacedKey(plugin, ...)}, so their namespace derives from the
 * plugin name ({@code FuguLife} → {@code fugulife}) exactly as spec 3.10
 * requires; no literal-namespace key is needed or wanted.
 */
class LifePlacedBlockStoreContractTest {

    private static String source(String moduleRelativePath) throws Exception {
        // Gradle tests run from the module dir; also accept the repository root.
        Path path = Path.of(moduleRelativePath);
        if (!Files.exists(path)) {
            path = Path.of("fugu-life").resolve(moduleRelativePath);
        }
        assertTrue(Files.exists(path), "source must exist: " + path.toAbsolutePath());
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static String storeSource() throws Exception {
        return source("src/main/java/dev/fugu/life/plugin/LifePlacedBlockStore.java");
    }

    private static String listenerSource() throws Exception {
        return source("src/main/java/dev/fugu/life/plugin/LifePlacedBlockListener.java");
    }

    private static String miningSource() throws Exception {
        return source("src/main/java/dev/fugu/life/plugin/LifeMiningListener.java");
    }

    private static String classPool(String resourcePath) throws Exception {
        try (InputStream in = LifePlacedBlockStoreContractTest.class.getResourceAsStream(resourcePath)) {
            assertTrue(in != null, "class bytes missing: " + resourcePath);
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    void storeUsesNewBucketAndUnknownKeysOnly() throws Exception {
        String store = storeSource();
        for (String key : List.of(
                "placed_high_value_blocks",
                "placed_general_blocks",
                "placed_high_value_unknown",
                "placed_general_unknown")) {
            assertTrue(store.contains(key), "store missing PDC key: " + key);
        }
        assertFalse(store.contains("placed_mining_blocks"),
                "store must not reference the superseded Slice 1 key");
        assertTrue(store.contains("PersistentDataType.LONG_ARRAY"));
        assertTrue(store.contains("PersistentDataType.BYTE"));
        assertTrue(store.contains("public static final int MAX_PER_CHUNK = 2048;"));
        assertTrue(store.contains("LifeBlockBucketRules.Bucket"));
    }

    @Test
    void storeExposesOriginTrackResultAndPublicApi() throws Exception {
        String store = storeSource();
        for (String required : List.of(
                "enum Origin",
                "NATURAL",
                "PLAYER_PLACED",
                "ORIGIN_UNKNOWN",
                "enum TrackResult",
                "TRACKED",
                "ALREADY_TRACKED",
                "ORIGIN_UNKNOWN_OVERFLOW",
                "TrackResult mark(Block",
                "boolean consume(Block",
                "Origin originOf(Block",
                "void markChunkUnknown(Block",
                "void markChunkUnknown(Block block, LifeBlockBucketRules.Bucket",
                "boolean isChunkOriginUnknown(Block",
                "void rememberBrokenForTick(Block",
                "recentBrokenPlaced",
                "void stop()")) {
            assertTrue(store.contains(required), "store missing API: " + required);
        }
        // API shape by reflection (no Bukkit server needed to load the classes).
        assertEquals(2048, LifePlacedBlockStore.MAX_PER_CHUNK);
        assertEquals(
                List.of("NATURAL", "PLAYER_PLACED", "ORIGIN_UNKNOWN"),
                Arrays.stream(LifePlacedBlockStore.Origin.values()).map(Enum::name).toList());
        assertEquals(
                List.of("TRACKED", "ALREADY_TRACKED", "ORIGIN_UNKNOWN_OVERFLOW"),
                Arrays.stream(LifePlacedBlockStore.TrackResult.values()).map(Enum::name).toList());
        assertEquals(
                List.of("HIGH_VALUE", "GENERAL"),
                Arrays.stream(LifeBlockBucketRules.Bucket.values()).map(Enum::name).toList());
        assertNotNull(LifePlacedBlockStore.class.getMethod("mark", org.bukkit.block.Block.class));
        assertNotNull(LifePlacedBlockStore.class.getMethod("consume", org.bukkit.block.Block.class));
        assertNotNull(LifePlacedBlockStore.class.getMethod("originOf", org.bukkit.block.Block.class));
        assertNotNull(
                LifePlacedBlockStore.class.getMethod(
                        "markChunkUnknown", org.bukkit.block.Block.class, LifeBlockBucketRules.Bucket.class));
    }

    @Test
    void storeClassBytesCarryNewKeysWithoutOldKey() throws Exception {
        String pool = classPool("/dev/fugu/life/plugin/LifePlacedBlockStore.class");
        for (String key : List.of(
                "placed_high_value_blocks",
                "placed_general_blocks",
                "placed_high_value_unknown",
                "placed_general_unknown")) {
            assertTrue(pool.contains(key), "LifePlacedBlockStore.class missing key: " + key);
        }
        assertFalse(pool.contains("placed_mining_blocks"),
                "LifePlacedBlockStore.class must not reference the superseded key");
    }

    @Test
    void listenerCoversFullPlacedBlockEventSet() throws Exception {
        String listener = listenerSource();
        for (String event : List.of(
                "BlockPlaceEvent",
                "BlockBreakEvent",
                "BlockPistonExtendEvent",
                "BlockPistonRetractEvent",
                "BlockFormEvent",
                "EntityBlockFormEvent",
                "BlockFadeEvent",
                "EntitySpawnEvent",
                "EntityChangeBlockEvent",
                "BlockExplodeEvent",
                "EntityExplodeEvent",
                "BlockBurnEvent",
                "LeavesDecayEvent",
                "FallingBlock",
                "Bisected",
                "Bed",
                "Stairs",
                "TrapDoor",
                "Ageable",
                "isTrackablePlacement",
                "isFormedGeneratorBlock",
                "pairedHalf",
                "placed_falling_block",
                "CORAL")) {
            assertTrue(listener.contains(event), "listener missing coverage: " + event);
        }
        assertFalse(listener.contains("GameMode"), "listener must not branch on game mode");
        assertFalse(listener.contains("recordMiningActivity"),
                "listener must not call reward recording");
    }

    @Test
    void listenerClassDeclaresAllEventHandlers() {
        Set<Class<?>> handled = new HashSet<>();
        int count = 0;
        for (Method method : LifePlacedBlockListener.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(EventHandler.class)) {
                count++;
                assertEquals(1, method.getParameterCount(), method.getName());
                handled.add(method.getParameterTypes()[0]);
            }
        }
        assertEquals(12, count, "placed-block listener must declare 12 handlers");
        for (Class<?> eventType : List.of(
                org.bukkit.event.block.BlockPlaceEvent.class,
                org.bukkit.event.block.BlockBreakEvent.class,
                org.bukkit.event.block.BlockPistonExtendEvent.class,
                org.bukkit.event.block.BlockPistonRetractEvent.class,
                org.bukkit.event.block.BlockExplodeEvent.class,
                org.bukkit.event.entity.EntityExplodeEvent.class,
                org.bukkit.event.block.BlockBurnEvent.class,
                org.bukkit.event.block.LeavesDecayEvent.class,
                org.bukkit.event.block.BlockFormEvent.class,
                org.bukkit.event.block.BlockFadeEvent.class,
                org.bukkit.event.entity.EntitySpawnEvent.class,
                org.bukkit.event.entity.EntityChangeBlockEvent.class)) {
            assertTrue(handled.contains(eventType), "missing handler for " + eventType.getName());
        }
    }

    @Test
    void pistonAndFallingPropagateExplicitBucketAndUnknown() throws Exception {
        String store = storeSource();
        String listener = listenerSource();
        // Explicit-bucket mark API (piston destinations must keep the source bucket).
        assertTrue(store.contains(
                "public TrackResult mark(Block block, LifeBlockBucketRules.Bucket bucket)"),
                "store missing explicit-bucket mark");
        assertNotNull(
                LifePlacedBlockStore.class.getMethod(
                        "mark", org.bukkit.block.Block.class, LifeBlockBucketRules.Bucket.class));
        assertTrue(store.contains("recentBrokenPlaced.remove(BlockPos.of(block))"),
                "successful mark must clear the one-tick broken memory");
        assertTrue(listener.contains("store.mark(move.destination(), move.bucket())"),
                "piston destination must be re-marked with the source bucket");
        assertFalse(listener.contains("store.mark(move.destination())"),
                "piston destination must not be bucketed by its temporary type");
        assertTrue(listener.contains("store.markChunkUnknown(move.destination(), move.bucket())"),
                "piston unknown propagation must keep the source bucket");
        // Piston partners are only handled when they are in the moving list.
        assertTrue(listener.contains("blocks.contains(other)"),
                "piston paired half must be gated on the moving list");
        // Falling bucket must come from the falling block's own BlockData:
        // by spawn time the origin world position is already air/fluid.
        assertTrue(listener.contains("falling.getBlockData().getMaterial()"),
                "falling bucket must derive from falling block data material");
        assertFalse(listener.contains("LifeBlockBucketRules.bucketFor(materialName(sourceBlock))"),
                "falling bucket must not derive from the replaced origin position");
        // Falling-block ORIGIN_UNKNOWN propagation via entity PDC.
        assertTrue(listener.contains("placed_falling_unknown"),
                "listener missing falling-unknown PDC key");
        assertTrue(listener.contains("PersistentDataType.STRING"));
        assertTrue(listener.contains("isChunkOriginUnknown(sourceBlock, bucket)"),
                "falling spawn must check the source chunk+bucket unknown marker");
        assertTrue(listener.contains("\"BOTH\""),
                "unrecoverable falling material must fail closed with the BOTH flag");
        assertTrue(listener.contains("markBothBucketsUnknown"),
                "BOTH/unreadable falling flags must mark both buckets unknown at landing");
        assertTrue(listener.contains("store.markChunkUnknown(event.getBlock(), bucket)"),
                "falling landing must propagate unknown to the landing chunk+bucket");
        assertTrue(listener.contains("LifeBlockBucketRules.bucketFor(event.getTo().name())"),
                "falling placed landing must bucket by the landing material");
    }

    @Test
    void miningListenerRewardsOnlyNaturalBreaks() throws Exception {
        String mining = miningSource();
        assertTrue(mining.contains("originOf"), "mining listener must consult originOf");
        assertTrue(mining.contains("Origin.NATURAL"),
                "mining listener must reward only NATURAL origin");
        assertTrue(mining.contains("recordMiningActivity"));
        assertFalse(mining.contains("BlockPlaceEvent"),
                "placement tracking must live in LifePlacedBlockListener only");
        assertFalse(mining.contains("consumeIfPlaced"),
                "mining listener must not consume placed markers");
    }
}
