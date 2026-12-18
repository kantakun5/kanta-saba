package dev.fugu.life.plugin;

import dev.fugu.life.placed.LifeBlockBucketRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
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
 * Placed-block tracking events for {@link LifePlacedBlockStore} (B-245b Slice 2A),
 * mirroring the enchant-bridge {@code PlacedBlockTracker} coverage: placements,
 * breaks (with one-tick memory), two-pass piston moves, explosions, burn/decay,
 * formed/generator blocks, fading, falling blocks and paired halves
 * ({@link Bisected} blocks except stairs/trapdoors, and {@link Bed} halves).
 *
 * <p>Every handler is {@code MONITOR}/{@code ignoreCancelled} and guards the
 * tick with a {@code RuntimeException} catch that only logs at FINE. Placement
 * tracking applies to every placement regardless of the placing player's
 * mode: any placed block is foreign to natural mining rewards.
 */
public final class LifePlacedBlockListener implements Listener {

    private record PistonMove(
            Block source,
            Block destination,
            LifeBlockBucketRules.Bucket bucket,
            boolean wasPlaced,
            boolean wasUnknown) {}

    private final JavaPlugin plugin;
    private final LifePlacedBlockStore store;
    private final NamespacedKey fallingKey;
    private final NamespacedKey fallingUnknownKey;
    private final Logger logger;

    public LifePlacedBlockListener(JavaPlugin plugin, LifePlacedBlockStore store) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.store = Objects.requireNonNull(store, "store");
        this.fallingKey = new NamespacedKey(plugin, "placed_falling_block");
        this.fallingUnknownKey = new NamespacedKey(plugin, "placed_falling_unknown");
        this.logger = resolveLogger(plugin);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        try {
            if (event.getPlayer() == null) {
                return;
            }
            Block block = event.getBlockPlaced();
            if (block == null) {
                return;
            }
            boolean isAgeableData = block.getBlockData() instanceof Ageable;
            if (!LifeBlockBucketRules.isTrackablePlacement(materialName(block), isAgeableData)) {
                return;
            }
            store.mark(block);
            Block other = pairedHalf(block);
            if (other != null) {
                store.mark(other);
            }
        } catch (RuntimeException ex) {
            logFine("life placed-block place handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        try {
            if (event.getPlayer() == null) {
                return;
            }
            Block block = event.getBlock();
            if (block == null) {
                return;
            }
            boolean wasPlaced = store.consume(block);
            Block other = pairedHalf(block);
            if (other != null) {
                wasPlaced |= store.consume(other);
            }
            if (wasPlaced) {
                store.rememberBrokenForTick(block);
                if (other != null) {
                    store.rememberBrokenForTick(other);
                }
            }
        } catch (RuntimeException ex) {
            logFine("life placed-block break handling skipped", ex);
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
        try {
            clearExploded(event.blockList());
        } catch (RuntimeException ex) {
            logFine("life placed-block explode handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        try {
            clearExploded(event.blockList());
        } catch (RuntimeException ex) {
            logFine("life placed-block entity explode handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        try {
            consumeWithPairedHalf(event.getBlock());
        } catch (RuntimeException ex) {
            logFine("life placed-block burn handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        try {
            consumeWithPairedHalf(event.getBlock());
        } catch (RuntimeException ex) {
            logFine("life placed-block decay handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        try {
            if (event instanceof EntityBlockFormEvent) {
                return;
            }
            if (event.getNewState() == null) {
                return;
            }
            Material newType = event.getNewState().getType();
            String newTypeName = newType == null ? null : newType.name();
            if (LifeBlockBucketRules.isFormedGeneratorBlock(newTypeName)) {
                store.mark(event.getBlock());
            }
        } catch (RuntimeException ex) {
            logFine("life placed-block form handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        try {
            Block block = event.getBlock();
            if (block == null) {
                return;
            }
            Material oldType = block.getType();
            Material newType = event.getNewState() == null ? null : event.getNewState().getType();
            if (isCoral(oldType) && isCoral(newType)) {
                return;
            }
            consumeWithPairedHalf(block);
        } catch (RuntimeException ex) {
            logFine("life placed-block fade handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingSpawn(EntitySpawnEvent event) {
        try {
            if (!(event.getEntity() instanceof FallingBlock falling)) {
                return;
            }
            Location source = falling.getOrigin() != null
                    ? falling.getOrigin()
                    : falling.getLocation();
            if (source == null || source.getWorld() == null) {
                return;
            }
            Block sourceBlock = source.getBlock();
            if (sourceBlock == null) {
                return;
            }
            // The origin position is already air/fluid by spawn time, so the
            // falling block's own BlockData carries the true material/bucket.
            String fallingMaterial = fallingMaterialName(falling);
            if (isUnknownMaterialName(fallingMaterial)) {
                // Material unrecoverable: fail closed across both buckets.
                boolean anyUnknown = store.isChunkOriginUnknown(
                                sourceBlock, LifeBlockBucketRules.Bucket.HIGH_VALUE)
                        || store.isChunkOriginUnknown(
                                sourceBlock, LifeBlockBucketRules.Bucket.GENERAL);
                if (anyUnknown) {
                    falling.getPersistentDataContainer()
                            .set(fallingUnknownKey, PersistentDataType.STRING, "BOTH");
                    return;
                }
            } else {
                LifeBlockBucketRules.Bucket bucket =
                        LifeBlockBucketRules.bucketFor(fallingMaterial);
                if (store.isChunkOriginUnknown(sourceBlock, bucket)) {
                    // Origin-unknown propagates through the fall; the origin
                    // chunk's unknown marker is persistent and not consumed.
                    falling.getPersistentDataContainer()
                            .set(fallingUnknownKey, PersistentDataType.STRING, bucket.name());
                    return;
                }
            }
            if (store.consume(sourceBlock)) {
                falling.getPersistentDataContainer()
                        .set(fallingKey, PersistentDataType.BYTE, (byte) 1);
            }
        } catch (RuntimeException ex) {
            logFine("life placed-block falling spawn handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        try {
            if (event.getEntity() instanceof FallingBlock falling) {
                handleFallingLanding(event, falling);
                return;
            }
            Material to = event.getTo();
            if (to != null && to.isAir()) {
                consumeWithPairedHalf(event.getBlock());
            }
        } catch (RuntimeException ex) {
            logFine("life placed-block entity change handling skipped", ex);
        }
    }

    /**
     * Falling-block landing. Each PDC flag is read in its own try/catch: a
     * type-mismatch or other PDC failure must neither leave stale flags nor
     * lose the unknown propagation, so unreadable state fails closed by
     * marking both buckets unknown at the landing block (and best-effort
     * removing both flags).
     */
    private void handleFallingLanding(EntityChangeBlockEvent event, FallingBlock falling) {
        Material to = event.getTo();
        boolean landedOnSolidBlock = to != null && !to.isAir();
        PersistentDataContainer pdc = falling.getPersistentDataContainer();

        String unknownBucketName = null;
        boolean unknownUnreadable = false;
        try {
            unknownBucketName = pdc.get(fallingUnknownKey, PersistentDataType.STRING);
        } catch (RuntimeException ex) {
            unknownUnreadable = true;
            logFine("life placed-block falling unknown flag unreadable", ex);
        }
        if (unknownUnreadable) {
            removeQuietly(pdc, fallingUnknownKey);
            removeQuietly(pdc, fallingKey);
            if (landedOnSolidBlock) {
                markBothBucketsUnknown(event.getBlock());
            }
            return;
        }
        if (unknownBucketName != null) {
            removeQuietly(pdc, fallingUnknownKey);
            removeQuietly(pdc, fallingKey);
            if (landedOnSolidBlock) {
                String normalized = unknownBucketName.trim().toUpperCase(Locale.ROOT);
                if ("BOTH".equals(normalized)) {
                    markBothBucketsUnknown(event.getBlock());
                } else {
                    LifeBlockBucketRules.Bucket bucket = parseBucket(normalized);
                    if (bucket != null) {
                        store.markChunkUnknown(event.getBlock(), bucket);
                    } else {
                        // Corrupt flag value: fail closed on both buckets.
                        markBothBucketsUnknown(event.getBlock());
                    }
                }
            }
            return;
        }

        boolean placedFlagUnreadable = false;
        boolean placedFlag = false;
        try {
            placedFlag = pdc.has(fallingKey, PersistentDataType.BYTE);
        } catch (RuntimeException ex) {
            placedFlagUnreadable = true;
            logFine("life placed-block falling placed flag unreadable", ex);
        }
        if (placedFlagUnreadable) {
            removeQuietly(pdc, fallingUnknownKey);
            removeQuietly(pdc, fallingKey);
            if (landedOnSolidBlock) {
                markBothBucketsUnknown(event.getBlock());
            }
            return;
        }
        if (placedFlag) {
            removeQuietly(pdc, fallingKey);
            if (landedOnSolidBlock) {
                store.mark(event.getBlock(),
                        LifeBlockBucketRules.bucketFor(event.getTo().name()));
            } else {
                store.consume(event.getBlock());
            }
        }
    }

    private void markBothBucketsUnknown(Block block) {
        store.markChunkUnknown(block, LifeBlockBucketRules.Bucket.HIGH_VALUE);
        store.markChunkUnknown(block, LifeBlockBucketRules.Bucket.GENERAL);
    }

    private static void removeQuietly(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            pdc.remove(key);
        } catch (RuntimeException ignored) {
            // Best-effort flag cleanup; propagation above already failed closed.
        }
    }

    private static LifeBlockBucketRules.Bucket parseBucket(String name) {
        if (name == null) {
            return null;
        }
        try {
            return LifeBlockBucketRules.Bucket.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * True material name of a falling block from its own BlockData. By spawn
     * time the origin world position is already replaced (air/fluid), so the
     * source block's type cannot be trusted for bucketing.
     */
    private static String fallingMaterialName(FallingBlock falling) {
        try {
            if (falling.getBlockData() != null && falling.getBlockData().getMaterial() != null) {
                return falling.getBlockData().getMaterial().name();
            }
        } catch (RuntimeException ignored) {
            // Fall through to the direct material accessor.
        }
        try {
            Material material = falling.getMaterial();
            return material == null ? null : material.name();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isUnknownMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return true;
        }
        return materialName.equals("AIR")
                || materialName.equals("CAVE_AIR")
                || materialName.equals("VOID_AIR")
                || materialName.equals("STRUCTURE_VOID");
    }

    /**
     * Two-pass piston handling: first consume every moving source (remembering
     * whether it was placed and/or origin-unknown), then — after all sources
     * are consumed so chained destinations cannot be overwritten — mark each
     * destination, or propagate the unknown marker to it. A paired half is
     * only treated as a moving source when it is itself in the event's moving
     * list; partners outside the list are never consumed or marked. The
     * destination bucket is the moving block's own bucket (material unchanged
     * by the move), passed explicitly to the store.
     */
    private void handlePistonMove(List<Block> blocks, BlockFace direction) {
        try {
            if (blocks == null || blocks.isEmpty() || direction == null) {
                return;
            }
            List<Block> sources = new ArrayList<>();
            for (Block block : blocks) {
                if (block == null) {
                    continue;
                }
                if (!containsBlockAt(sources, block)) {
                    sources.add(block);
                }
                Block other = pairedHalf(block);
                if (other != null
                        && blocks.contains(other)
                        && !containsBlockAt(sources, other)) {
                    sources.add(other);
                }
            }
            List<PistonMove> moves = new ArrayList<>();
            for (Block source : sources) {
                LifeBlockBucketRules.Bucket bucket =
                        LifeBlockBucketRules.bucketFor(materialName(source));
                boolean wasUnknown = store.isChunkOriginUnknown(source, bucket);
                boolean wasPlaced = store.consume(source);
                moves.add(new PistonMove(
                        source, source.getRelative(direction), bucket, wasPlaced, wasUnknown));
            }
            for (PistonMove move : moves) {
                if (move.destination() == null) {
                    continue;
                }
                if (move.wasUnknown()) {
                    store.markChunkUnknown(move.destination(), move.bucket());
                } else if (move.wasPlaced()) {
                    // Explicit source bucket: the destination's current type may
                    // still be air / the next chain block at MONITOR time.
                    store.mark(move.destination(), move.bucket());
                }
            }
        } catch (RuntimeException ex) {
            logFine("life placed-block piston handling skipped", ex);
        }
    }

    /**
     * Position-based membership test for piston source lists: the same
     * position in the same world counts as present even when Bukkit hands
     * back different {@link Block} instances for it.
     */
    private static boolean containsBlockAt(List<Block> blocks, Block target) {
        if (blocks == null || target == null) {
            return false;
        }
        for (Block candidate : blocks) {
            if (candidate == null) {
                continue;
            }
            if (candidate == target || candidate.equals(target)) {
                return true;
            }
            try {
                if (candidate.getX() == target.getX()
                        && candidate.getY() == target.getY()
                        && candidate.getZ() == target.getZ()
                        && sameWorld(candidate, target)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
                // Identity/equals above already had their chance.
            }
        }
        return false;
    }

    private static boolean sameWorld(Block left, Block right) {
        try {
            if (left.getWorld() == null || right.getWorld() == null) {
                return left.getWorld() == right.getWorld();
            }
            return left.getWorld().getUID().equals(right.getWorld().getUID());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean consumeWithPairedHalf(Block block) {
        if (block == null) {
            return false;
        }
        boolean consumed = store.consume(block);
        Block other = pairedHalf(block);
        if (other != null) {
            consumed |= store.consume(other);
        }
        return consumed;
    }

    private void clearExploded(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return;
        }
        for (Block block : blocks) {
            if (block != null) {
                consumeWithPairedHalf(block);
            }
        }
    }

    private void logFine(String message, RuntimeException ex) {
        try {
            if (logger != null) {
                logger.log(Level.FINE, message, ex);
            }
        } catch (RuntimeException ignored) {
            // Logging must never break the tick.
        }
    }

    private static Logger resolveLogger(JavaPlugin plugin) {
        try {
            Logger resolved = plugin.getLogger();
            if (resolved != null) {
                return resolved;
            }
        } catch (RuntimeException ignored) {
            // Fall through to the class logger.
        }
        return Logger.getLogger(LifePlacedBlockListener.class.getName());
    }

    private static String materialName(Block block) {
        Material type = block.getType();
        return type == null ? null : type.name();
    }

    static boolean isCoral(Material material) {
        return material != null && material.name().contains("CORAL");
    }

    static Block pairedHalf(Block block) {
        if (block == null) {
            return null;
        }
        try {
            BlockData data = block.getBlockData();
            BlockFace offset = pairedHalfOffset(data);
            if (offset == null) {
                return null;
            }
            Block other = block.getRelative(offset);
            if (other == null) {
                return null;
            }
            return isMatchedPairedHalf(
                            block.getType(), data, other.getType(), other.getBlockData())
                    ? other
                    : null;
        } catch (RuntimeException ignored) {
            return null;
        }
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
}
