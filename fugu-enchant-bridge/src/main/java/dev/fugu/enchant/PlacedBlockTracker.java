package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Tracks player-placed blocks in Chunk PDC ({@code fugu-enchant-bridge:placed_blocks}) so Silk
 * Touch chest ticket rolls and high-level Fortune extra drops cannot be farmed via place-and-break
 * loops (H-34).
 *
 * <p>Handles piston moves (2-pass), explosions, falling blocks, fire/decay, and 1-tick deferred
 * break memory so {@link BlockBreakEvent} and {@link org.bukkit.event.block.BlockDropItemEvent}
 * observe the exact placed state regardless of listener ordering.
 */
public final class PlacedBlockTracker implements Listener {
    static final int MAX_PLACED_PER_CHUNK = 4096;
    private static final long Y_OFFSET = 2048L;

    private record BlockPos(UUID worldId, int x, int y, int z) {
        static BlockPos of(Block block) {
            World w = block.getWorld();
            return new BlockPos(w == null ? null : w.getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    private final JavaPlugin plugin;
    private final EnchantBridgeConfig config;
    private final NamespacedKey placedBlocksKey;
    private final NamespacedKey fallingKey;
    private final Set<BlockPos> recentBrokenPlaced = ConcurrentHashMap.newKeySet();

    public PlacedBlockTracker(JavaPlugin plugin, EnchantBridgeConfig config) {
        this.plugin = plugin;
        this.config = config;
        this.placedBlocksKey = new NamespacedKey(plugin, "placed_blocks");
        this.fallingKey = new NamespacedKey(plugin, "placed_falling_block");
    }

    public void stop() {
        recentBrokenPlaced.clear();
    }

    public boolean isPlayerPlaced(Block block) {
        if (block == null) {
            return false;
        }
        if (recentBrokenPlaced.contains(BlockPos.of(block))) {
            return true;
        }
        if (hasPlacedMark(block)) {
            return true;
        }
        Block other = pairedHalf(block);
        return other != null
                && (recentBrokenPlaced.contains(BlockPos.of(other)) || hasPlacedMark(other));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (config != null && !config.enabled()) {
            return;
        }
        Block block = event.getBlockPlaced();
        if (block == null || !shouldTrackPlacement(block.getType(), block.getBlockData())) {
            return;
        }
        markPlaced(block);
        Block other = pairedHalf(block);
        if (other != null) {
            markPlaced(other);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block == null) {
            return;
        }
        boolean wasPlaced = consumePlacedMark(block);
        Block other = pairedHalf(block);
        if (other != null) {
            wasPlaced |= consumePlacedMark(other);
        }
        if (wasPlaced) {
            rememberBrokenForTick(block);
            if (other != null) {
                rememberBrokenForTick(other);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        handlePistonMove(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        handlePistonMove(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        clearExploded(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        clearExploded(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        consumePlacedMark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        consumePlacedMark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        if (config != null && !config.enabled()) {
            return;
        }
        if (event instanceof EntityBlockFormEvent) {
            return;
        }
        if (isFormedGeneratorBlock(event.getNewState().getType())) {
            markPlaced(event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        Material oldType = event.getBlock().getType();
        Material newType = event.getNewState().getType();
        if (PlacedEnchantSnapshotListener.isCoral(oldType)
                && PlacedEnchantSnapshotListener.isCoral(newType)) {
            return;
        }
        consumePlacedMark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingSpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof FallingBlock falling)) {
            return;
        }
        Location source = falling.getOrigin() != null ? falling.getOrigin() : falling.getLocation();
        if (source == null || source.getWorld() == null) {
            return;
        }
        if (consumePlacedMark(source.getBlock())) {
            falling.getPersistentDataContainer().set(fallingKey, PersistentDataType.BYTE, (byte) 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (event.getEntity() instanceof FallingBlock falling) {
            if (falling.getPersistentDataContainer().has(fallingKey, PersistentDataType.BYTE)
                    && !FortuneRules.isAir(event.getTo())) {
                markPlaced(event.getBlock());
                falling.getPersistentDataContainer().remove(fallingKey);
            }
            return;
        }
        if (FortuneRules.isAir(event.getTo())) {
            consumePlacedMark(event.getBlock());
        }
    }

    private void rememberBrokenForTick(Block block) {
        BlockPos pos = BlockPos.of(block);
        recentBrokenPlaced.add(pos);
        if (plugin.isEnabled()) {
            plugin.getServer()
                    .getScheduler()
                    .runTask(plugin, () -> recentBrokenPlaced.remove(pos));
        }
    }

    private void clearExploded(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return;
        }
        for (Block block : blocks) {
            consumePlacedMark(block);
        }
    }

    private void handlePistonMove(List<Block> blocks, BlockFace direction) {
        if (blocks == null || blocks.isEmpty() || direction == null) {
            return;
        }
        List<Block> moved = new ArrayList<>();
        for (Block block : blocks) {
            if (consumePlacedMark(block)) {
                moved.add(block);
            }
        }
        for (Block block : moved) {
            markPlaced(block.getRelative(direction));
        }
    }

    private void markPlaced(Block block) {
        if (block == null) {
            return;
        }
        recentBrokenPlaced.remove(BlockPos.of(block));
        Chunk chunk = block.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] existing = pdc.get(placedBlocksKey, PersistentDataType.LONG_ARRAY);
        long packed = packLocalPos(block.getX(), block.getY(), block.getZ());
        if (containsPlacedKey(existing, packed)) {
            return;
        }
        long[] updated = appendPlacedKey(existing, packed, MAX_PLACED_PER_CHUNK);
        pdc.set(placedBlocksKey, PersistentDataType.LONG_ARRAY, updated);
    }

    private boolean hasPlacedMark(Block block) {
        if (block == null) {
            return false;
        }
        Chunk chunk = block.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] existing = pdc.get(placedBlocksKey, PersistentDataType.LONG_ARRAY);
        if (existing == null || existing.length == 0) {
            return false;
        }
        return containsPlacedKey(existing, packLocalPos(block.getX(), block.getY(), block.getZ()));
    }

    private boolean consumePlacedMark(Block block) {
        if (block == null) {
            return false;
        }
        Chunk chunk = block.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] existing = pdc.get(placedBlocksKey, PersistentDataType.LONG_ARRAY);
        if (existing == null || existing.length == 0) {
            return false;
        }
        long packed = packLocalPos(block.getX(), block.getY(), block.getZ());
        if (!containsPlacedKey(existing, packed)) {
            return false;
        }
        long[] updated = removePlacedKey(existing, packed);
        if (updated.length == 0) {
            pdc.remove(placedBlocksKey);
        } else {
            pdc.set(placedBlocksKey, PersistentDataType.LONG_ARRAY, updated);
        }
        return true;
    }

    static boolean shouldTrackPlacement(Material type, BlockData data) {
        return shouldTrackPlacement(type, data instanceof Ageable);
    }

    /**
     * Track all player-placed blocks except Ageable crops (which are already protected by {@code
     * age < maxAge} for Fortune and ineligible for Silk Touch chest procs).
     */
    static boolean shouldTrackPlacement(Material type, boolean isAgeableData) {
        if (FortuneRules.isAir(type)) {
            return false;
        }
        if (isAgeableData && isAgeableFarmCrop(type)) {
            return false;
        }
        return true;
    }

    private static boolean isAgeableFarmCrop(Material type) {
        return switch (type) {
            case WHEAT,
                    CARROTS,
                    POTATOES,
                    BEETROOTS,
                    NETHER_WART,
                    COCOA,
                    SWEET_BERRY_BUSH,
                    MELON_STEM,
                    PUMPKIN_STEM,
                    TORCHFLOWER_CROP,
                    PITCHER_CROP -> true;
            default -> false;
        };
    }

    static boolean isFormedGeneratorBlock(Material type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case COBBLESTONE, STONE, OBSIDIAN, BASALT, COBBLED_DEEPSLATE, DEEPSLATE -> true;
            default -> false;
        };
    }

    private static Block pairedHalf(Block block) {
        if (block == null) {
            return null;
        }
        BlockData data = block.getBlockData();
        BlockFace offset = pairedHalfOffset(data);
        if (offset == null) {
            return null;
        }
        Block other = block.getRelative(offset);
        return isMatchedPairedHalf(block.getType(), data, other.getType(), other.getBlockData())
                ? other
                : null;
    }

    static BlockFace pairedHalfOffset(BlockData data) {
        if (data == null || data instanceof Stairs || data instanceof TrapDoor) {
            return null;
        }
        if (data instanceof Bisected bisected) {
            return bisected.getHalf() == Bisected.Half.TOP ? BlockFace.DOWN : BlockFace.UP;
        }
        if (data instanceof Bed bed) {
            return bed.getPart() == Bed.Part.HEAD
                    ? bed.getFacing().getOppositeFace()
                    : bed.getFacing();
        }
        return null;
    }

    static boolean isMatchedPairedHalf(
            Material selfType, BlockData selfData, Material otherType, BlockData otherData) {
        if (selfType == null || otherType == null || selfType != otherType) {
            return false;
        }
        if (selfData instanceof Stairs || selfData instanceof TrapDoor) {
            return false;
        }
        if (selfData instanceof Bisected selfBi && otherData instanceof Bisected otherBi) {
            return selfBi.getHalf() != otherBi.getHalf();
        }
        if (selfData instanceof Bed selfBed && otherData instanceof Bed otherBed) {
            return selfBed.getPart() != otherBed.getPart();
        }
        return false;
    }

    static long packLocalPos(int x, int y, int z) {
        return ((long) (x & 15)) | (((long) (z & 15)) << 4) | (((long) y + Y_OFFSET) << 8);
    }

    static int unpackLocalX(long packed) {
        return (int) (packed & 0xFL);
    }

    static int unpackLocalZ(long packed) {
        return (int) ((packed >>> 4) & 0xFL);
    }

    static int unpackY(long packed) {
        return (int) (packed >> 8) - (int) Y_OFFSET;
    }

    static boolean containsPlacedKey(long[] existing, long packed) {
        if (existing == null) {
            return false;
        }
        for (long entry : existing) {
            if (entry == packed) {
                return true;
            }
        }
        return false;
    }

    static long[] appendPlacedKey(long[] existing, long packed, int cap) {
        if (existing == null || existing.length == 0) {
            return new long[] {packed};
        }
        if (containsPlacedKey(existing, packed)) {
            return existing;
        }
        int effectiveCap = Math.max(1, cap);
        if (existing.length >= effectiveCap) {
            long[] next = new long[effectiveCap];
            int keep = effectiveCap - 1;
            System.arraycopy(existing, existing.length - keep, next, 0, keep);
            next[keep] = packed;
            return next;
        }
        long[] next = new long[existing.length + 1];
        System.arraycopy(existing, 0, next, 0, existing.length);
        next[existing.length] = packed;
        return next;
    }

    static long[] removePlacedKey(long[] existing, long packed) {
        if (existing == null || existing.length == 0) {
            return new long[0];
        }
        int idx = -1;
        for (int i = 0; i < existing.length; i++) {
            if (existing[i] == packed) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            return existing;
        }
        if (existing.length == 1) {
            return new long[0];
        }
        long[] next = new long[existing.length - 1];
        if (idx > 0) {
            System.arraycopy(existing, 0, next, 0, idx);
        }
        if (idx < existing.length - 1) {
            System.arraycopy(existing, idx + 1, next, idx, existing.length - 1 - idx);
        }
        return next;
    }
}
