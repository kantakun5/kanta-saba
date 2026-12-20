package dev.fugu.qol.feature.b243ce2;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Dispenser;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Dropper;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ChestSorter guard (B-243c-e2 §4, G0-2): middle-click sort ON, Shift+left-click OFF, and
 * 100% non-interference with custom GUIs and protected containers.
 *
 * <p>Middle-click sorting is suppressed by temporarily masking
 * {@code chestsorter.middleclick.sort} (the plugin's listener runs at NORMAL with
 * {@code ignoreCancelled = false} and returns instantly when the permission is false), never
 * by cancelling the click event itself. A world container is sortable only when both the top
 * and clicked inventories are backed by a {@link BlockState}/{@link DoubleChest} holder with a
 * world-container type; every custom-GUI holder (menu, bags, market, auction, gacha, cooking,
 * guide, AxMinions, EnderHolder, OpenInv, BigDoors, ...) reads as non-sortable.
 */
public final class B243ce2ChestSorterGuard implements Listener {

    public static final String PERM_MIDDLE_CLICK_SORT = "chestsorter.middleclick.sort";
    public static final String PERM_SNEAK_SORT = "chestsorter.sneak.sort";

    public static final String MSG_LOOK_BLOCKED = "§c保護されたコンテナは整頓できません。";
    public static final String MSG_COORD_BLOCKED = "§c指定座標のコンテナは保護または範囲外のため整頓できません。";

    /** Maximum distance (blocks) for coordinate sorting by non-OP players. */
    public static final double MAX_COORD_DISTANCE = 8.0;

    /**
     * Sortable inventory type names (string form only: referencing {@code InventoryType}
     * constants here would run the enum {@code <clinit>} and break headless class loading).
     */
    private static final Set<String> SORTABLE_TYPE_NAMES =
            Set.of("CHEST", "BARREL", "SHULKER_BOX", "DISPENSER", "DROPPER");

    private static final Set<String> SORT_COMMANDS =
            Set.of("sortcontainer", "sc", "chestsorter:sortcontainer", "chestsorter:sc");

    /** Command decision for {@code /sortcontainer} (cancel flag + nullable message). */
    public record SortCommandDecision(boolean cancel, String message) {}

    private final B243ce2FacilityProbe probe;
    private final B243ce2TransientPermMask mask;

    /** Live guard. */
    public B243ce2ChestSorterGuard(JavaPlugin owner, B243ce2FacilityProbe probe) {
        this(probe, new B243ce2TransientPermMask(owner));
    }

    /** Seam constructor for unit tests. */
    B243ce2ChestSorterGuard(B243ce2FacilityProbe probe, B243ce2TransientPermMask mask) {
        this.probe = probe != null ? probe : new B243ce2FacilityProbe();
        this.mask = mask != null ? mask : new B243ce2TransientPermMask((JavaPlugin) null);
    }

    // ---- pure container rules ----

    /** Holder rule: only real world blocks (BlockState / DoubleChest) count as containers. */
    public static boolean isWorldContainerHolder(Object holder) {
        return isSortableStorageHolder(holder);
    }

    /** Pure inventory-type-name rule (string form; never touches InventoryType constants). */
    public static boolean isSortableInventoryTypeName(String name) {
        return name != null && SORTABLE_TYPE_NAMES.contains(name.strip());
    }

    /** Sortable storage materials (chests, barrel, dispenser, dropper, any shulker box). */
    public static boolean isSortableStorageMaterial(Material material) {
        if (material == null) {
            return false;
        }
        return material == Material.CHEST
                || material == Material.TRAPPED_CHEST
                || material == Material.BARREL
                || material == Material.DISPENSER
                || material == Material.DROPPER
                || material.name().endsWith("SHULKER_BOX");
    }

    /** Sortable-storage holder rule (real container block states only, never custom GUIs). */
    public static boolean isSortableStorageHolder(Object holder) {
        if (holder instanceof DoubleChest
                || holder instanceof Chest
                || holder instanceof Barrel
                || holder instanceof ShulkerBox
                || holder instanceof Dispenser
                || holder instanceof Dropper) {
            return true;
        }
        if (holder instanceof BlockState state) {
            Material type;
            try {
                type = state.getType();
            } catch (Throwable ex) {
                return false;
            }
            return isSortableStorageMaterial(type);
        }
        return false;
    }

    /**
     * Sortable-world-container rule: view, clicked inventory and top inventory are all present,
     * both holders are sortable storage holders, and the clicked type name (when readable) is a
     * world container type. A null type is tolerated so headless tests can avoid InventoryType.
     */
    public static boolean isSortableWorldContainer(InventoryView view, Inventory clickedInventory) {
        if (view == null || clickedInventory == null) {
            return false;
        }
        Inventory top;
        Object topHolder;
        Object clickedHolder;
        InventoryType clickedType;
        try {
            top = view.getTopInventory();
            if (top == null) {
                return false;
            }
            topHolder = top.getHolder();
            clickedHolder = clickedInventory.getHolder();
            clickedType = clickedInventory.getType();
        } catch (Throwable ex) {
            return false;
        }
        return isSortableStorageHolder(topHolder)
                && isSortableStorageHolder(clickedHolder)
                && (clickedType == null || isSortableInventoryTypeName(clickedType.name()));
    }

    /** Blocks backing one container inventory (both halves for a DoubleChest). */
    public static List<Block> containerBlocksOf(Inventory inventory) {
        List<Block> out = new ArrayList<>();
        if (inventory == null) {
            return out;
        }
        Object holder;
        try {
            holder = inventory.getHolder();
        } catch (Throwable ex) {
            return out;
        }
        collectBlocks(
                holder,
                out,
                new LinkedHashSet<>(),
                java.util.Collections.<Object>newSetFromMap(
                        new java.util.IdentityHashMap<Object, Boolean>()));
        return out;
    }

    private static void collectBlocks(
            Object holder, List<Block> out, Set<String> seen, Set<Object> visitedHolders) {
        if (holder == null || !visitedHolders.add(holder)) {
            return;
        }
        if (holder instanceof DoubleChest doubleChest) {
            // getLeftSide()/getRightSide() return the half holders (BlockState or Inventory
            // depending on API revision); both shapes are unwrapped generically.
            collectBlocks(safeDoubleChestSide(doubleChest, true), out, seen, visitedHolders);
            collectBlocks(safeDoubleChestSide(doubleChest, false), out, seen, visitedHolders);
            addBlock(safeBlockStateBlock(holder), out, seen);
            return;
        }
        if (holder instanceof Inventory sideInventory) {
            Object sideHolder;
            try {
                sideHolder = sideInventory.getHolder();
            } catch (Throwable ex) {
                return;
            }
            collectBlocks(sideHolder, out, seen, visitedHolders);
            return;
        }
        if (holder instanceof BlockState state) {
            addBlock(safeBlockStateBlock(state), out, seen);
        }
    }

    private static Object safeDoubleChestSide(DoubleChest doubleChest, boolean left) {
        try {
            return left ? doubleChest.getLeftSide() : doubleChest.getRightSide();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Block safeBlockStateBlock(Object holder) {
        if (holder instanceof BlockState state) {
            try {
                return state.getBlock();
            } catch (Throwable ex) {
                return null;
            }
        }
        return null;
    }

    private static void addBlock(Block block, List<Block> out, Set<String> seen) {
        if (block == null) {
            return;
        }
        String key;
        try {
            World world = block.getWorld();
            String worldKey = world == null ? "?" : String.valueOf(world.getUID());
            key = worldKey + ":" + block.getX() + "," + block.getY() + "," + block.getZ();
        } catch (Throwable ex) {
            key = String.valueOf(System.identityHashCode(block));
        }
        if (seen.add(key)) {
            out.add(block);
        }
    }

    /** Verdict arm of the sort-block rule (SELF and UNOWNED chests stay sortable). */
    public static boolean isSortBlockedVerdict(Verdict verdict) {
        return verdict == null
                || verdict == Verdict.PROTECTED_ARENA_WORLD
                || verdict == Verdict.ACTION_RESTRICTED
                || verdict == Verdict.UNKNOWN
                || verdict == Verdict.OWNED_BY_OTHER
                || verdict == Verdict.OWNED_BY_SYSTEM;
    }

    /**
     * Single-block sort block: arena/restricted/unknown/other/system verdicts, FuguTv cells,
     * AxMinions cells (linked chest only for non-OP), and non-OP WorldGuard denial.
     */
    public boolean isSortBlockedContainerBlock(Block block, Player actor) {
        if (block == null) {
            return true;
        }
        Location location;
        try {
            location = block.getLocation();
        } catch (Throwable ex) {
            return true;
        }
        if (location == null) {
            return true;
        }
        if (probe.isArenaWorld(location)) {
            return true;
        }
        if (isSortBlockedVerdict(probe.classify(location, actor))) {
            return true;
        }
        if (probe.isFuguTvProtected(block)) {
            return true;
        }
        boolean includeLinked = actor == null || !safeIsOp(actor);
        if (probe.isAxMinionsProtected(block, includeLinked)) {
            return true;
        }
        return actor != null && !safeIsOp(actor) && probe.isWorldGuardBuildDenied(actor, location);
    }

    /** Inventory form: blocked when any backing block (both double-chest halves) is blocked. */
    public boolean isSortBlockedContainerBlock(Inventory inventory, Player actor) {
        List<Block> blocks = containerBlocksOf(inventory);
        if (blocks.isEmpty()) {
            return true;
        }
        for (Block block : blocks) {
            if (isSortBlockedContainerBlock(block, actor)) {
                return true;
            }
        }
        return false;
    }

    // ---- command parsing (pure) ----

    /** First label token of a chat command message, lower-cased, without the leading slash. */
    public static String commandLabel(String message) {
        if (message == null) {
            return "";
        }
        String trimmed = message.strip();
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).strip();
        }
        if (trimmed.isEmpty()) {
            return "";
        }
        int split = firstWhitespace(trimmed);
        String label = split < 0 ? trimmed : trimmed.substring(0, split);
        return label.toLowerCase(Locale.ROOT);
    }

    private static int firstWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    /** True for {@code /sortcontainer}, {@code /sc} and their namespaced forms. */
    public static boolean isSortContainerCommandLabel(String label) {
        return label != null && SORT_COMMANDS.contains(label.strip().toLowerCase(Locale.ROOT));
    }

    /** Resolves one coordinate token ({@code 123}, {@code ~}, {@code ~5}, {@code ~-2}); null = unparseable. */
    public static Integer resolveCoordinateToken(String token, int base) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String text = token.strip();
        try {
            if (text.equals("~")) {
                return base;
            }
            if (text.startsWith("~")) {
                return base + Integer.parseInt(text.substring(1));
            }
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Resolves exactly three coordinate tokens; null when malformed or unparseable. */
    public static int[] resolveCoordinates(String[] tokens, int baseX, int baseY, int baseZ) {
        if (tokens == null || tokens.length != 3) {
            return null;
        }
        Integer x = resolveCoordinateToken(tokens[0], baseX);
        Integer y = resolveCoordinateToken(tokens[1], baseY);
        Integer z = resolveCoordinateToken(tokens[2], baseZ);
        if (x == null || y == null || z == null) {
            return null;
        }
        return new int[] {x, y, z};
    }

    /**
     * Full {@code /sortcontainer} decision. No args sorts the looked-at block; three coordinate
     * args (with {@code ~} support) fail closed on parse failure, arena worlds, unloaded chunks
     * (never force-loads), non-OP distance over 8 blocks, or a protected container.
     */
    public SortCommandDecision decideSortCommand(Player player, String[] args) {
        if (player == null) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        if (args == null || args.length == 0) {
            Block target = safeTargetBlock(player);
            if (target != null && isSortBlockedContainerBlock(target, player)) {
                return new SortCommandDecision(true, MSG_LOOK_BLOCKED);
            }
            return new SortCommandDecision(false, null);
        }
        if (args.length != 3) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        Location playerLocation = safeLocation(player);
        if (playerLocation == null) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        World world;
        try {
            world = playerLocation.getWorld();
        } catch (Throwable ex) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        if (world == null) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        int[] coords = resolveCoordinates(
                args,
                playerLocation.getBlockX(),
                playerLocation.getBlockY(),
                playerLocation.getBlockZ());
        if (coords == null) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        int bx = coords[0];
        int by = coords[1];
        int bz = coords[2];
        String worldName;
        try {
            worldName = world.getName();
        } catch (Throwable ex) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        if (probe.isArenaWorld(world) || B243ce2FacilityProbe.isArenaWorldName(worldName)) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        boolean chunkLoaded;
        try {
            chunkLoaded = world.isChunkLoaded(bx >> 4, bz >> 4);
        } catch (Throwable ex) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        if (!chunkLoaded) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        if (!safeIsOp(player)) {
            double dx = bx - playerLocation.getX();
            double dy = by - playerLocation.getY();
            double dz = bz - playerLocation.getZ();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance > MAX_COORD_DISTANCE) {
                return new SortCommandDecision(true, MSG_COORD_BLOCKED);
            }
        }
        Block block;
        try {
            block = world.getBlockAt(bx, by, bz);
        } catch (Throwable ex) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        if (block == null || isSortBlockedContainerBlock(block, player)) {
            return new SortCommandDecision(true, MSG_COORD_BLOCKED);
        }
        return new SortCommandDecision(false, null);
    }

    // ---- events ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInventoryClickMask(InventoryClickEvent event) {
        if (event == null) {
            return;
        }
        ClickType click;
        InventoryView view;
        Inventory clicked;
        HumanEntity who;
        try {
            click = event.getClick();
            view = event.getView();
            clicked = event.getClickedInventory();
            who = event.getWhoClicked();
        } catch (Throwable ex) {
            return;
        }
        if (click != ClickType.MIDDLE || !(who instanceof Player player)) {
            return;
        }
        if (!isSortableWorldContainer(view, clicked)
                || isSortBlockedContainerBlock(clicked, player)) {
            mask.maskFalse(player, PERM_MIDDLE_CLICK_SORT);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onInventoryClickRelease(InventoryClickEvent event) {
        if (event == null) {
            return;
        }
        try {
            if (event.getWhoClicked() instanceof Player player) {
                mask.release(player);
            }
        } catch (Throwable ignored) {
            // Release is best-effort; quit/cleanup are the safety net.
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerInteractMask(PlayerInteractEvent event) {
        if (event == null || event.getAction() != Action.LEFT_CLICK_BLOCK) {
            return;
        }
        Player player;
        try {
            player = event.getPlayer();
        } catch (Throwable ex) {
            return;
        }
        if (player != null && safeSneaking(player)) {
            mask.maskFalse(player, PERM_SNEAK_SORT);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerInteractRelease(PlayerInteractEvent event) {
        if (event == null) {
            return;
        }
        try {
            mask.release(event.getPlayer());
        } catch (Throwable ignored) {
            // Release is best-effort; quit/cleanup are the safety net.
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onSortCommand(PlayerCommandPreprocessEvent event) {
        if (event == null) {
            return;
        }
        String message;
        Player player;
        try {
            message = event.getMessage();
            player = event.getPlayer();
        } catch (Throwable ex) {
            return;
        }
        if (player == null || !isSortContainerCommandLabel(commandLabel(message))) {
            return;
        }
        SortCommandDecision decision = decideSortCommand(player, commandArgs(message));
        if (decision.cancel()) {
            event.setCancelled(true);
            B243ce2FacilityProbe.sendSafely(player, decision.message());
        }
    }

    /** Tokens after the label of a chat command message (empty for malformed messages). */
    static String[] commandArgs(String message) {
        if (message == null) {
            return new String[0];
        }
        String trimmed = message.strip();
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).strip();
        }
        if (trimmed.isEmpty()) {
            return new String[0];
        }
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length <= 1) {
            return new String[0];
        }
        String[] args = new String[tokens.length - 1];
        System.arraycopy(tokens, 1, args, 0, args.length);
        return args;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event == null) {
            return;
        }
        try {
            mask.release(event.getPlayer());
        } catch (Throwable ignored) {
            // Release is best-effort at quit.
        }
    }

    /** Releases every transient mask held by this guard. */
    public void cleanup() {
        mask.cleanup();
    }

    /** Attached mask (diagnostics/tests). */
    public B243ce2TransientPermMask mask() {
        return mask;
    }

    private static Block safeTargetBlock(Player player) {
        try {
            return player.getTargetBlockExact(5);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Location safeLocation(Player player) {
        try {
            return player == null ? null : player.getLocation();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static boolean safeSneaking(Player player) {
        try {
            return player != null && player.isSneaking();
        } catch (Throwable ex) {
            return false;
        }
    }

    private static boolean safeIsOp(Player player) {
        try {
            return player != null && player.isOp();
        } catch (Throwable ex) {
            return false;
        }
    }
}
