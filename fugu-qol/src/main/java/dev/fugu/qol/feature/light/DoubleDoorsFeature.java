package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.type.Door;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

/**
 * Q-07 DoubleDoors (B-243a §3.1): opening/closing one leaf of a symmetric non-iron double door
 * syncs the other leaf. Flow: HIGHEST captures the before-image of all 4 cells (both halves of
 * both doors) and requires {@code PROVEN_UNOWNED} for them; a next-tick confirmation task (not
 * MONITOR — Paper applies the vanilla door toggle only after every {@code PlayerInteractEvent}
 * listener has run, so a MONITOR-phase re-read would still see the pre-toggle state and always
 * discard the sync) re-reads the source door, requires that {@code open} actually flipped and
 * that the twin still equals its before-image — any intervening operation/redstone/break/piston
 * change discards the sync — and only then syncs the twin leaf in the same task. If the twin's
 * post-apply re-read disagrees, only the twin is rolled back to its before-image (the confirmed
 * source door is never touched).
 */
public final class DoubleDoorsFeature implements Listener {

    /** Immutable before/after image of one door cell. */
    public record DoorCell(String material, String facing, String hinge, String half, boolean powered, boolean open) {}

    /** Horizontal offset from a door leaf to its twin (pure, unit-testable). */
    public static int[] twinOffset(String facingName, String hingeName) {
        if (facingName == null || hingeName == null) {
            return null;
        }
        // LEFT hinge: twin is clockwise from this leaf; RIGHT hinge: counter-clockwise.
        boolean clockwise = "LEFT".equals(hingeName);
        return switch (facingName) {
            case "NORTH" -> clockwise ? new int[] {1, 0} : new int[] {-1, 0};
            case "EAST" -> clockwise ? new int[] {0, 1} : new int[] {0, -1};
            case "SOUTH" -> clockwise ? new int[] {-1, 0} : new int[] {1, 0};
            case "WEST" -> clockwise ? new int[] {0, -1} : new int[] {0, 1};
            default -> null;
        };
    }

    /** Symmetric-pair predicate: same material/facing, opposite hinges (pure). */
    public static boolean isSymmetricPair(DoorCell aBottom, DoorCell bBottom) {
        if (aBottom == null || bBottom == null) {
            return false;
        }
        if (!Objects.equals(aBottom.material(), bBottom.material())) {
            return false;
        }
        if (!Objects.equals(aBottom.facing(), bBottom.facing())) {
            return false;
        }
        return ("LEFT".equals(aBottom.hinge()) && "RIGHT".equals(bBottom.hinge()))
                || ("RIGHT".equals(aBottom.hinge()) && "LEFT".equals(bBottom.hinge()));
    }

    public static boolean isIronDoor(String materialName) {
        return Material.IRON_DOOR.name().equals(materialName);
    }

    private record PendingSync(
            UUID worldId,
            int sourceX,
            int sourceY,
            int sourceZ,
            int twinX,
            int twinY,
            int twinZ,
            DoorCell sourceBottomBefore,
            DoorCell sourceTopBefore,
            DoorCell twinBottomBefore,
            DoorCell twinTopBefore,
            DoorCell sourceBottomAfter,
            DoorCell sourceTopAfter,
            long capturedSpiGen) {}

    /**
     * Pure chunk-coordinate closure: every {@code (cx,cz)} touched by the given cells plus their
     * 6-face neighbours. Pre-checked with {@code isChunkLoaded} before any block reference.
     */
    public static List<int[]> chunkCoordsForCells(int[][] cells) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        List<int[]> out = new ArrayList<>();
        if (cells == null) {
            return out;
        }
        int[][] faces = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] cell : cells) {
            if (cell == null || cell.length < 3) {
                continue;
            }
            addChunkCoord(unique, out, cell[0], cell[2]);
            for (int[] f : faces) {
                addChunkCoord(unique, out, cell[0] + f[0], cell[2] + f[2]);
            }
        }
        return out;
    }

    private static void addChunkCoord(Set<String> seen, List<int[]> out, int blockX, int blockZ) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        String key = cx + "," + cz;
        if (seen.add(key)) {
            out.add(new int[] {cx, cz});
        }
    }

    /** Pure SPI-generation match: captured generation must be readable (>= 0) and unchanged. */
    public static boolean spiGenMatches(long capturedSpiGen, long currentSpiGen) {
        return capturedSpiGen >= 0L && currentSpiGen == capturedSpiGen;
    }

    /** Chunk-closure probe over plain coordinates (predicate failures read as not loaded). */
    public static boolean allChunksLoaded(int[][] cells, BiPredicate<Integer, Integer> chunkLoaded) {
        if (cells == null || chunkLoaded == null) {
            return false;
        }
        for (int[] cc : chunkCoordsForCells(cells)) {
            boolean loaded;
            try {
                loaded = chunkLoaded.test(cc[0], cc[1]);
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
            if (!loaded) {
                return false;
            }
        }
        return true;
    }

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;
    private final ConcurrentHashMap<UUID, PendingSync> pendingByPlayer = new ConcurrentHashMap<>();

    public DoubleDoorsFeature(
            Plugin plugin, Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, LightQolPorts.Ports ports) {
        this(plugin, configSupplier, prefs, ports, () -> true);
    }

    /** Intake-supplying variant: capture and next-tick apply both require an open intake. */
    public DoubleDoorsFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.Ports ports,
            BooleanSupplier intakeOpenSupplier) {
        this.plugin = plugin;
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteractHighest(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.isCancelled() || event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        if (!event.hasBlock() || event.getPlayer().isSneaking()) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (!(clicked.getBlockData() instanceof Door)) {
            return;
        }
        if (isIronDoor(clicked.getType().name())) {
            return;
        }
        UUID playerId = event.getPlayer().getUniqueId();
        World world = clicked.getWorld();
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q07_DOUBLE_DOORS, playerId, world.getName(), intakeOpenSupplier)) {
            return;
        }
        PendingSync pending = capture(clicked);
        if (pending == null) {
            pendingByPlayer.remove(playerId);
            return;
        }
        pendingByPlayer.put(playerId, pending);
        // Do NOT judge the toggle in a MONITOR handler of this same event: Paper runs the
        // vanilla block use (the door toggle) only after all PlayerInteractEvent listeners
        // finish, so at MONITOR time the source door still shows its before state. Schedule
        // the confirmation for the next tick, when the post-toggle state is readable.
        LightFeatureSupport.runNextTick(plugin, () -> confirmToggleNextTick(playerId, pending));
    }

    /**
     * Next-tick confirmation task (replaces the former MONITOR handler; intentionally NOT an
     * {@code @EventHandler}): by the time this runs, every {@code PlayerInteractEvent} listener
     * has finished and Paper has applied the vanilla door toggle, so the source door's
     * post-toggle state is finally readable. Fail-closed throughout: a replaced pending entry,
     * an offline player, a closed intake, a missing world, an unloaded chunk in the closure, an
     * SPI-generation change, a non-{@code PROVEN_UNOWNED} protection verdict, an iron door, a
     * source door that did not actually toggle (or whose shape changed), or a drifted twin all
     * abort the sync untouched. Only a confirmed toggle proceeds to {@link #applySync} (in this
     * same tick, so no intervening tick can slip between confirmation and application; applySync
     * still re-verifies intake/world/chunks/SPI/source-after/twin-before before writing).
     */
    private void confirmToggleNextTick(UUID playerId, PendingSync pending) {
        if (playerId == null || pending == null) {
            return;
        }
        // Identity match, not just equality: a newer interact may have replaced this entry;
        // abort without touching (in particular without removing) the newer pending sync.
        if (pendingByPlayer.get(playerId) != pending) {
            return;
        }
        try {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            if (!LightFeatureSupport.isIntakeOpen(intakeOpenSupplier)) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            World world = Bukkit.getWorld(pending.worldId());
            if (world == null) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            // Chunk pre-check (4 cells + 6-face neighbours) before any block reference: a sync
            // chunk load must never be triggered by confirmation re-reads either.
            int[][] allCells = cellsOf(pending);
            if (!allChunksLoaded(allCells, (cx, cz) -> world.isChunkLoaded(cx, cz))) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            if (!spiGenMatches(pending.capturedSpiGen(), ports.spiGenerationValue())) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            if (!spiProvenUnowned(pending.worldId(), allCells)) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            Block sourceBottom = world.getBlockAt(pending.sourceX(), pending.sourceY(), pending.sourceZ());
            Block sourceTop = sourceBottom.getRelative(BlockFace.UP);
            Block twinBottom = world.getBlockAt(pending.twinX(), pending.twinY(), pending.twinZ());
            Block twinTop = twinBottom.getRelative(BlockFace.UP);
            DoorCell sourceBottomAfter = cellOf(sourceBottom);
            DoorCell sourceTopAfter = cellOf(sourceTop);
            if (sourceBottomAfter == null
                    || sourceTopAfter == null
                    || isIronDoor(sourceBottomAfter.material())
                    || isIronDoor(sourceTopAfter.material())
                    // The vanilla toggle flips only `open`; any other change to the source
                    // door shape (material/facing/hinge/half) is intervening drift: discard.
                    || !sameDoorShapeExceptOpen(pending.sourceBottomBefore(), sourceBottomAfter)
                    || !sameDoorShapeExceptOpen(pending.sourceTopBefore(), sourceTopAfter)
                    // The twin must still equal its captured before-image.
                    || !pending.twinBottomBefore().equals(cellOf(twinBottom))
                    || !pending.twinTopBefore().equals(cellOf(twinTop))) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            // The source door must actually have toggled; otherwise there is nothing to sync.
            if (sourceBottomAfter.open() == pending.sourceBottomBefore().open()) {
                pendingByPlayer.remove(playerId, pending);
                return;
            }
            PendingSync confirmed =
                    new PendingSync(
                            pending.worldId(),
                            pending.sourceX(),
                            pending.sourceY(),
                            pending.sourceZ(),
                            pending.twinX(),
                            pending.twinY(),
                            pending.twinZ(),
                            pending.sourceBottomBefore(),
                            pending.sourceTopBefore(),
                            pending.twinBottomBefore(),
                            pending.twinTopBefore(),
                            sourceBottomAfter,
                            sourceTopAfter,
                            pending.capturedSpiGen());
            pendingByPlayer.put(playerId, confirmed);
            applySync(playerId, confirmed);
        } catch (RuntimeException | LinkageError ex) {
            // Fail-closed. remove(key, value) only removes while the entry is still ours;
            // applySync may already have removed `confirmed`, and a newer interact's entry
            // must never be evicted here.
            pendingByPlayer.remove(playerId, pending);
        }
    }

    /** Door identity ignoring the toggle itself: material/facing/hinge/half must be unchanged. */
    private static boolean sameDoorShapeExceptOpen(DoorCell before, DoorCell after) {
        return before != null
                && after != null
                && Objects.equals(before.material(), after.material())
                && Objects.equals(before.facing(), after.facing())
                && Objects.equals(before.hinge(), after.hinge())
                && Objects.equals(before.half(), after.half());
    }

    private PendingSync capture(Block clicked) {
        try {
            // The clicked block itself is already referenced by the interact event; everything
            // else is resolved arithmetically first so that no twin/top block reference (which
            // could synchronously load a chunk) happens before the chunk pre-check below.
            World world = clicked.getWorld();
            DoorCell clickedCell = cellOf(clicked);
            if (clickedCell == null || isIronDoor(clickedCell.material())) {
                return null;
            }
            int bottomY = clicked.getY() - ("TOP".equals(clickedCell.half()) ? 1 : 0);
            int[] offset = twinOffset(clickedCell.facing(), clickedCell.hinge());
            if (offset == null) {
                return null;
            }
            int sourceX = clicked.getX();
            int sourceZ = clicked.getZ();
            int twinX = sourceX + offset[0];
            int twinZ = sourceZ + offset[1];
            int[][] cells = {
                {sourceX, bottomY, sourceZ},
                {sourceX, bottomY + 1, sourceZ},
                {twinX, bottomY, twinZ},
                {twinX, bottomY + 1, twinZ}
            };
            // Pre-check (before any getBlockAt/getRelative): every chunk touched by the 4 cells
            // and their 6-face neighbours must already be loaded; otherwise abort untouched.
            if (!allChunksLoaded(cells, (cx, cz) -> world.isChunkLoaded(cx, cz))) {
                return null;
            }
            // SPI inquiry over the same closure (4 cells + 6-face neighbours): any verdict
            // other than PROVEN_UNOWNED (including UNKNOWN/exception) fails closed.
            if (!spiProvenUnowned(world.getUID(), cells)) {
                return null;
            }
            long capturedSpiGen = ports.spiGenerationValue();
            if (capturedSpiGen < 0L) {
                return null; // SPI generation unreadable: cannot re-verify next tick
            }
            // Chunks are proven loaded now, so block references below cannot load anything.
            Block bottom = world.getBlockAt(sourceX, bottomY, sourceZ);
            Block sourceTop = bottom.getRelative(BlockFace.UP);
            Block twinBottom = world.getBlockAt(twinX, bottomY, twinZ);
            Block twinTop = twinBottom.getRelative(BlockFace.UP);
            DoorCell bottomCell = cellOf(bottom);
            DoorCell topCell = cellOf(sourceTop);
            DoorCell twinBottomCell = cellOf(twinBottom);
            DoorCell twinTopCell = cellOf(twinTop);
            if (bottomCell == null || topCell == null || twinBottomCell == null || twinTopCell == null) {
                return null;
            }
            if (!isSymmetricPair(bottomCell, twinBottomCell)) {
                return null;
            }
            return new PendingSync(
                    world.getUID(),
                    sourceX,
                    bottomY,
                    sourceZ,
                    twinX,
                    bottomY,
                    twinZ,
                    bottomCell,
                    topCell,
                    twinBottomCell,
                    twinTopCell,
                    bottomCell,
                    topCell,
                    capturedSpiGen);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Coordinate form of a pending sync's 4 cells (no block references needed). */
    private static int[][] cellsOf(PendingSync pending) {
        return new int[][] {
            {pending.sourceX(), pending.sourceY(), pending.sourceZ()},
            {pending.sourceX(), pending.sourceY() + 1, pending.sourceZ()},
            {pending.twinX(), pending.twinY(), pending.twinZ()},
            {pending.twinX(), pending.twinY() + 1, pending.twinZ()}
        };
    }

    /**
     * SPI inquiry over the 4 cells plus their 6-face-neighbour cells (unique): every cell must
     * answer PROVEN_UNOWNED. Ports are already fail-closed wrapped, but exceptions are still
     * collapsed to UNKNOWN here for raw delegates.
     */
    private boolean spiProvenUnowned(UUID worldId, int[][] cells) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        int[][] faces = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] cell : cells) {
            if (!spiCellUnowned(worldId, unique, cell[0], cell[1], cell[2])) {
                return false;
            }
            for (int[] f : faces) {
                if (!spiCellUnowned(worldId, unique, cell[0] + f[0], cell[1] + f[1], cell[2] + f[2])) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean spiCellUnowned(UUID worldId, Set<String> seen, int x, int y, int z) {
        if (!seen.add(x + "," + y + "," + z)) {
            return true;
        }
        try {
            var verdict = ports.protection().queryBlock(worldId, x, y, z);
            return verdict != null && verdict.isProvenUnowned();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private void applySync(UUID playerId, PendingSync pending) {
        pendingByPlayer.remove(playerId, pending);
        World world = Bukkit.getWorld(pending.worldId());
        if (world == null) {
            return;
        }
        if (!LightFeatureSupport.isIntakeOpen(intakeOpenSupplier)) {
            return;
        }
        int[][] cells = cellsOf(pending);
        // Chunk pre-check before any block reference on the next tick as well.
        if (!allChunksLoaded(cells, (cx, cz) -> world.isChunkLoaded(cx, cz))) {
            return;
        }
        // SPI generation re-verification: the SPI state captured at HIGHEST must be unchanged.
        if (!spiGenMatches(pending.capturedSpiGen(), ports.spiGenerationValue())) {
            return;
        }
        if (!spiProvenUnowned(pending.worldId(), cells)) {
            return;
        }
        Block sourceBottom = world.getBlockAt(pending.sourceX(), pending.sourceY(), pending.sourceZ());
        Block sourceTop = sourceBottom.getRelative(BlockFace.UP);
        Block twinBottom = world.getBlockAt(pending.twinX(), pending.twinY(), pending.twinZ());
        Block twinTop = twinBottom.getRelative(BlockFace.UP);
        // Re-verification: source must still equal the next-tick-confirmed image and the
        // twin must still equal its before-image; any drift (use/redstone/break/piston) discards.
        if (!pending.sourceBottomAfter().equals(cellOf(sourceBottom))
                || !pending.sourceTopAfter().equals(cellOf(sourceTop))
                || !pending.twinBottomBefore().equals(cellOf(twinBottom))
                || !pending.twinTopBefore().equals(cellOf(twinTop))) {
            return;
        }
        boolean desiredOpen = pending.sourceBottomAfter().open();
        BlockData twinBottomData = twinBottom.getBlockData();
        BlockData twinTopData = twinTop.getBlockData();
        if (!(twinBottomData instanceof Openable newBottom) || !(twinTopData instanceof Openable newTop)) {
            return;
        }
        try {
            newBottom.setOpen(desiredOpen);
            twinBottom.setBlockData(newBottom, false);
            newTop.setOpen(desiredOpen);
            twinTop.setBlockData(newTop, false);
        } catch (RuntimeException ex) {
            rollbackTwin(world, pending);
            return;
        }
        DoorCell afterBottom = cellOf(twinBottom);
        DoorCell afterTop = cellOf(twinTop);
        if (afterBottom == null
                || afterTop == null
                || afterBottom.open() != desiredOpen
                || afterTop.open() != desiredOpen) {
            rollbackTwin(world, pending);
        }
    }

    private void rollbackTwin(World world, PendingSync pending) {
        // Never synchronously load a chunk just to roll back: only rewrite proven-loaded cells.
        int[][] twinCells = {
            {pending.twinX(), pending.twinY(), pending.twinZ()},
            {pending.twinX(), pending.twinY() + 1, pending.twinZ()}
        };
        if (!allChunksLoaded(twinCells, (cx, cz) -> world.isChunkLoaded(cx, cz))) {
            return;
        }
        try {
            restoreCell(world.getBlockAt(pending.twinX(), pending.twinY(), pending.twinZ()), pending.twinBottomBefore());
            restoreCell(
                    world.getBlockAt(pending.twinX(), pending.twinY() + 1, pending.twinZ()), pending.twinTopBefore());
        } catch (RuntimeException ignored) {
            // Best effort: the source door is deliberately never rolled back.
        }
    }

    private static void restoreCell(Block block, DoorCell before) {
        BlockData data = block.getBlockData();
        if (data instanceof Openable openable) {
            openable.setOpen(before.open());
        }
        if (data instanceof Powerable powerable) {
            powerable.setPowered(before.powered());
        }
        block.setBlockData(data, false);
    }

    static DoorCell cellOf(Block block) {
        if (block == null) {
            return null;
        }
        try {
            BlockData data = block.getBlockData();
            if (!(data instanceof Door door)) {
                return null;
            }
            return new DoorCell(
                    block.getType().name(),
                    door.getFacing().name(),
                    door.getHinge().name(),
                    door.getHalf().name(),
                    door.isPowered(),
                    door.isOpen());
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
