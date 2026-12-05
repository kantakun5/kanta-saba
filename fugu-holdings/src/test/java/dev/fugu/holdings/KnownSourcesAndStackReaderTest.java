package dev.fugu.holdings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.DecoratedPotInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnownSourcesAndStackReaderTest {
    private static final Set<String> TRACKED = Set.of(
            "minecraft:diamond",
            "minecraft:emerald",
            "minecraft:bundle",
            "minecraft:shulker_box",
            "minecraft:decorated_pot");

    @Test
    void knownSourcesPersistAtomicallyAndPurgeRemovedChunksAndMissingWorlds(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("known-sources.txt");
        KnownSourcesStore.SequencedWriter writer = new KnownSourcesStore.SequencedWriter(file);

        assertTrue(writer.writeIfNewer(2L, Set.of("world:0:0", "world:1:1", "gone_world:4:-2")));
        assertFalse(writer.writeIfNewer(1L, Set.of("stale:0:0")));
        assertFalse(Files.exists(tempDir.resolve("known-sources.txt.tmp")));

        // Simulate server restart: reload known sources into reportedChunks.
        Set<String> reportedChunks = new LinkedHashSet<>(KnownSourcesStore.load(file));
        assertEquals(Set.of("world:0:0", "world:1:1", "gone_world:4:-2"), reportedChunks);

        // Chunk world:0:0 now has no containers and is empty -> must report empty once to purge Core!
        assertTrue(HoldingsLogic.trackChunkReport(reportedChunks, "world:0:0", true, false));
        assertFalse(reportedChunks.contains("world:0:0"));
        // Subsequent empty check for world:0:0 is skipped again.
        assertFalse(HoldingsLogic.trackChunkReport(reportedChunks, "world:0:0", true, false));

        // Unloaded world:1:1 stays tracked until visited, while deleted world keys are flagged for purge.
        assertTrue(reportedChunks.contains("world:1:1"));
        assertEquals(
                List.of("gone_world:4:-2"),
                KnownSourcesStore.findMissingWorldKeys(reportedChunks, Set.of("world")));
    }

    @Test
    void stackReaderHandlesNestedBundlesCycleGuardAndShulkerBoxWithContents() {
        ItemStack diamond = item(Material.DIAMOND, 4, null);
        ItemStack emerald = item(Material.EMERALD, 3, null);
        ItemStack innerBundle = item(Material.BUNDLE, 1, bundleMeta(List.of(diamond)));
        ItemStack outerBundle = item(Material.BUNDLE, 2, bundleMeta(List.of(innerBundle, emerald)));
        ItemStack shulker = item(Material.SHULKER_BOX, 1, blockStateMeta(shulkerBox(new ItemStack[] {outerBundle})));

        HoldingsLogic.Stack parsed = StackReader.read(shulker);
        assertNotNull(parsed);
        Map<String, Long> counts = HoldingsLogic.count(List.of(parsed), TRACKED);
        assertEquals(1L, counts.get("minecraft:shulker_box"));
        assertEquals(4L, counts.get("minecraft:bundle"));
        assertEquals(6L, counts.get("minecraft:emerald"));
        assertEquals(8L, counts.get("minecraft:diamond"));

        // Cyclic BundleMeta list must terminate safely via visiting/depth guard.
        List<ItemStack> cyclicItems = new ArrayList<>();
        ItemStack cyclicBundle = item(Material.BUNDLE, 1, bundleMeta(cyclicItems));
        cyclicItems.add(cyclicBundle);
        cyclicItems.add(item(Material.DIAMOND, 2, null));
        HoldingsLogic.Stack cyclicParsed = StackReader.read(cyclicBundle);
        assertNotNull(cyclicParsed);
        Map<String, Long> cyclicCounts = HoldingsLogic.count(List.of(cyclicParsed), TRACKED);
        assertEquals(2L, cyclicCounts.get("minecraft:diamond"));
        assertEquals(1L, cyclicCounts.get("minecraft:bundle"));
    }

    @Test
    void stackReaderReadsDecoratedPotInChunkAndAsBlockStateItem() {
        ItemStack potItem = item(
                Material.DECORATED_POT,
                1,
                blockStateMeta(decoratedPot(new ItemStack[] {item(Material.DIAMOND, 5, null)})));
        Map<String, Long> heldCounts = HoldingsLogic.count(List.of(StackReader.read(potItem)), TRACKED);
        assertEquals(1L, heldCounts.get("minecraft:decorated_pot"));
        assertEquals(5L, heldCounts.get("minecraft:diamond"));

        ItemStack bundleInPot = item(
                Material.BUNDLE, 1, bundleMeta(List.of(item(Material.EMERALD, 7, null))));
        DecoratedPot placedPot = decoratedPot(new ItemStack[] {bundleInPot});
        Chunk chunk = chunkProxy(new BlockState[] {placedPot});

        assertTrue(StackReader.hasContainer(chunk));
        List<HoldingsLogic.Stack> piles = StackReader.fromChunk(chunk);
        assertNotNull(piles);
        Map<String, Long> chunkCounts = HoldingsLogic.count(piles, TRACKED);
        assertEquals(1L, chunkCounts.get("minecraft:bundle"));
        assertEquals(7L, chunkCounts.get("minecraft:emerald"));
    }

    private static ItemStack item(Material type, int amount, ItemMeta meta) {
        return new FakeItemStack(type, amount, meta);
    }

    private static BundleMeta bundleMeta(List<ItemStack> items) {
        return (BundleMeta) Proxy.newProxyInstance(
                BundleMeta.class.getClassLoader(),
                new Class<?>[] {BundleMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasItems" -> items != null && !items.isEmpty();
                    case "getItems" -> items == null ? List.of() : items;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static BlockStateMeta blockStateMeta(BlockState state) {
        return (BlockStateMeta) Proxy.newProxyInstance(
                BlockStateMeta.class.getClassLoader(),
                new Class<?>[] {BlockStateMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasBlockState" -> state != null;
                    case "getBlockState" -> state;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static ShulkerBox shulkerBox(ItemStack[] storageContents) {
        Inventory inv = inventoryProxy(Inventory.class, storageContents);
        return (ShulkerBox) Proxy.newProxyInstance(
                ShulkerBox.class.getClassLoader(),
                new Class<?>[] {ShulkerBox.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getInventory" -> inv;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static DecoratedPot decoratedPot(ItemStack[] contents) {
        DecoratedPotInventory inv = inventoryProxy(DecoratedPotInventory.class, contents);
        return (DecoratedPot) Proxy.newProxyInstance(
                DecoratedPot.class.getClassLoader(),
                new Class<?>[] {DecoratedPot.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getInventory" -> inv;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static <T extends Inventory> T inventoryProxy(Class<T> iface, ItemStack[] contents) {
        return iface.cast(Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] {iface},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getStorageContents", "getContents" -> contents;
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    private static Chunk chunkProxy(BlockState[] tiles) {
        return (Chunk) Proxy.newProxyInstance(
                Chunk.class.getClassLoader(),
                new Class<?>[] {Chunk.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isLoaded" -> true;
                    case "getTileEntities" -> tiles;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private final int amount;
        private final ItemMeta meta;

        FakeItemStack(Material type, int amount, ItemMeta meta) {
            super();
            this.type = type;
            this.amount = amount;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }
    }
}
