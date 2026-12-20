package dev.fugu.enchant;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bukkit.Axis;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockCanBuildEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockExpEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * B-243c-2 external-plugin compatibility: Veinminer chain/drop handling, extended-durability wear
 * leases (in-memory only, no new PDC keys), TreeRecovery bark-restore guard, and natural-tree
 * sapling replanting. No compile-time dependency on Veinminer/TreeRecovery.
 */
public final class ExternalMiningVisualCompatListener implements Listener {
    static final String VEINMINER_EVENT_CLASS = "de.miraculixx.veinminer.VeinMinerEvent$VeinminerEvent";
    static final String VEINMINER_DROP_EVENT_CLASS =
            "de.miraculixx.veinminer.VeinMinerEvent$VeinminerDropEvent";
    static final String VEINMINER_PLUGIN_NAME = "Veinminer";
    static final String TREE_RECOVERY_PLUGIN_NAME = "TreeRecovery";

    /** Veinminer maxChain is 100; +5 slack for the same-event virtual-wear window. */
    static final int VIRTUAL_WEAR_WINDOW = 105;
    static final int MAX_TREE_COMPONENT_LOGS = 192;
    static final long NATURAL_BASE_CACHE_TTL_MILLIS = 60_000L;
    static final int NATURAL_BASE_CACHE_MAX = 2048;
    static final long REPLANT_DELAY_TICKS = 60L;

    private static final Set<Material> REPLANT_SOILS =
            EnumSet.of(
                    Material.DIRT,
                    Material.GRASS_BLOCK,
                    Material.PODZOL,
                    Material.COARSE_DIRT,
                    Material.ROOTED_DIRT,
                    Material.MOSS_BLOCK,
                    Material.MUD,
                    Material.MUDDY_MANGROVE_ROOTS,
                    Material.FARMLAND,
                    Material.MYCELIUM);

    static {
        Material paleMoss = Material.getMaterial("PALE_MOSS_BLOCK");
        if (paleMoss != null) {
            REPLANT_SOILS.add(paleMoss);
        }
    }

    /** In-memory-only lease: never persisted, never written to ItemStack PDC. */
    record ActiveWearLease(ItemStack item, int offset, int virtualDamage, int maxDamage) {}

    /** Pure virtual-wear projection for a 2048LV extended-max-durability stack. */
    record VirtualWear(
            int virtualDamage, int virtualRemaining, int trueRemaining, int offset, int maxDamage) {}

    record BlockPosKey(UUID worldId, int x, int y, int z) {
        static BlockPosKey of(Block block) {
            World world = block == null ? null : block.getWorld();
            return new BlockPosKey(
                    world == null ? null : world.getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    record ReplantKey(BlockPosKey pos, Material sapling) {}

    record NaturalTreeNode(
            BlockPosKey pos, Material type, BlockData data, boolean playerPlaced, boolean belowValidSoil) {}

    record NaturalTreeComponent(List<NaturalTreeNode> logs, boolean hasNaturalLeaf) {}

    @FunctionalInterface
    interface SnapshotCellGuard {
        boolean isProtected(UUID worldId, int x, int y, int z);
    }

    private final EnchantBridgeConfig config;
    private final Plugin plugin;
    private Function<Material, ItemStack> singleItemFactory = m -> new ItemStack(m, 1);
    private Function<Material, BlockData> blockDataFactory = Material::createBlockData;
    private PlacedBlockTracker placedBlocks;
    private SnapshotCellGuard snapshotGuard;
    private EnchantActionGuardHelper guardHelper;

    // VeinminerDropEvent has no HandlerList of its own (it inherits BlockExpEvent's), so it must
    // NOT be registered via PluginManager#registerEvent: that would hook every BlockBreakEvent.
    // Instead onVeinminerDrop(BlockExpEvent) name-guards in O(1) and resolves accessors lazily
    // against the first genuine VeinminerDropEvent class actually seen.
    private volatile Class<?> cachedDropClass;
    private volatile Method veinminerGetPlayer;
    private volatile Method veinminerGetBlockState;
    private volatile Method veinminerGetBlock;
    private volatile Method veinminerGetItems;

    private final Map<UUID, ActiveWearLease> wearLeases = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> wearLeaseTasks = new ConcurrentHashMap<>();

    private final Map<PlayerInteractEvent, Event.Result> treeRecoverySuppressed =
            Collections.synchronizedMap(new IdentityHashMap<>());
    // Weak keys: a break cancelled after HIGH never reaches MONITOR, so the entry must not leak.
    private final Map<BlockBreakEvent, Boolean> replantPlacedPrecheck =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final Map<BlockPosKey, Long> naturalBaseCache = new ConcurrentHashMap<>();
    private final Set<ReplantKey> pendingReplants = ConcurrentHashMap.newKeySet();
    private final Map<ReplantKey, BukkitTask> replantTasks = new ConcurrentHashMap<>();

    public ExternalMiningVisualCompatListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this(config, (Plugin) plugin);
    }

    ExternalMiningVisualCompatListener(EnchantBridgeConfig config, Plugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    void setSingleItemFactoryForTest(Function<Material, ItemStack> factory) {
        this.singleItemFactory = factory;
    }

    void setBlockDataFactoryForTest(Function<Material, BlockData> factory) {
        this.blockDataFactory = factory;
    }

    public void setPlacedBlocks(PlacedBlockTracker placedBlocks) {
        this.placedBlocks = placedBlocks;
    }

    public void setPlacedSnapshots(PlacedEnchantSnapshotListener placedSnapshots) {
        this.snapshotGuard = placedSnapshots == null ? null : placedSnapshots::isProtected;
    }

    void setSnapshotGuardForTest(SnapshotCellGuard guard) {
        this.snapshotGuard = guard;
    }

    public void setGuardHelper(EnchantActionGuardHelper guardHelper) {
        this.guardHelper = guardHelper;
    }

    public void start() {
        // No dynamic registration: VeinminerDropEvent shares BlockExpEvent's HandlerList.
        // Drop accessors are resolved lazily on the first genuine VeinminerDropEvent.
    }

    public void stop() {
        for (UUID playerId : new ArrayList<>(wearLeases.keySet())) {
            reconcileWearLease(playerId);
        }
        wearLeases.clear();
        for (BukkitTask task : wearLeaseTasks.values()) {
            task.cancel();
        }
        wearLeaseTasks.clear();
        for (BukkitTask task : replantTasks.values()) {
            task.cancel();
        }
        replantTasks.clear();
        pendingReplants.clear();
        naturalBaseCache.clear();
        treeRecoverySuppressed.clear();
        replantPlacedPrecheck.clear();
    }

    // ------------------------------------------------------------------
    // 1) Veinminer chain guard + VeinminerDropEvent fortune
    // ------------------------------------------------------------------

    public static boolean isVeinminerChainEvent(BlockBreakEvent event) {
        return event != null && isVeinminerChainEventName(event.getClass().getName());
    }

    public static boolean isVeinminerChainEventName(String className) {
        return VEINMINER_EVENT_CLASS.equals(className);
    }

    public static boolean isVeinminerDropEvent(Event event) {
        return event != null && isVeinminerDropEventName(event.getClass().getName());
    }

    public static boolean isVeinminerDropEventName(String className) {
        return VEINMINER_DROP_EVENT_CLASS.equals(className);
    }

    /**
     * VeinminerDropEvent inherits BlockExpEvent's HandlerList, so a normal BlockExpEvent handler
     * also receives every BlockBreakEvent. The class-name guard drops those in O(1), silently.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onVeinminerDrop(BlockExpEvent event) {
        if (!isVeinminerDropEvent(event)) {
            return;
        }
        applyVeinminerDropFortune(event);
    }

    private synchronized boolean ensureDropMethods(Class<?> dropClass) {
        if (cachedDropClass == dropClass) {
            return veinminerGetPlayer != null
                    && veinminerGetBlockState != null
                    && veinminerGetBlock != null
                    && veinminerGetItems != null;
        }
        Method player = findNoArgMethod(dropClass, "getPlayer");
        Method blockState = findNoArgMethod(dropClass, "getBlockState");
        Method block = findNoArgMethod(dropClass, "getBlock");
        Method items = findNoArgMethod(dropClass, "getItems");
        if (player == null || blockState == null || block == null || items == null) {
            return false;
        }
        veinminerGetPlayer = player;
        veinminerGetBlockState = blockState;
        veinminerGetBlock = block;
        veinminerGetItems = items;
        cachedDropClass = dropClass;
        return true;
    }

    private static Method findNoArgMethod(Class<?> clazz, String name) {
        for (Class<?> type = clazz; type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // walk superclasses
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    void applyVeinminerDropFortune(Event event) {
        // Name guard first: plain BlockExpEvent / BlockBreakEvent must exit silently, and a
        // cached Method from a different declaring class must never be invoked on them.
        if (!isVeinminerDropEvent(event) || config == null || !config.enabled()) {
            return;
        }
        // Fail-Closed: without the placed-block tracker a player-placed block could farm the
        // fortune bonus, so the drop stays untouched.
        if (placedBlocks == null) {
            return;
        }
        try {
            if (!ensureDropMethods(event.getClass()) || cachedDropClass != event.getClass()) {
                return;
            }
            Object playerObj = veinminerGetPlayer.invoke(event);
            Object stateObj = veinminerGetBlockState.invoke(event);
            Object blockObj = veinminerGetBlock.invoke(event);
            Object itemsObj = veinminerGetItems.invoke(event);
            if (!(playerObj instanceof Player player)
                    || !(stateObj instanceof BlockState state)
                    || !(blockObj instanceof Block block)
                    || !(itemsObj instanceof List<?> rawItems)) {
                return;
            }
            if (player.getGameMode() == GameMode.CREATIVE
                    || player.getGameMode() == GameMode.SPECTATOR) {
                return;
            }
            boolean playerPlaced = placedBlocks != null && placedBlocks.isPlayerPlaced(block);
            if (!FortuneRules.canApplyBridgeFortune(state.getType(), state.getBlockData(), playerPlaced)) {
                return;
            }
            if (EnchantHands.mainOffProduct(
                            player, Enchantment.SILK_TOUCH, config.softCap(Enchantment.SILK_TOUCH))
                    > 0) {
                return;
            }
            int fortune =
                    EnchantHands.mainOffProduct(
                            player, Enchantment.FORTUNE, config.softCap(Enchantment.FORTUNE));
            if (fortune <= 0) {
                return;
            }
            List<ItemStack> items = (List<ItemStack>) rawItems;
            boolean ageableCrop = state.getBlockData() instanceof Ageable;
            List<ItemStack> eligible = new ArrayList<>();
            for (ItemStack drop : items) {
                if (drop == null || FortuneRules.isAir(drop.getType())) {
                    continue;
                }
                if (FortuneRules.canMultiplyDrop(state.getType(), ageableCrop, drop.getType())) {
                    eligible.add(drop);
                }
            }
            if (eligible.isEmpty()) {
                return;
            }
            int extraRolls = config.fortuneRolls(fortune);
            double chance = config.fortuneChance(fortune);
            int[] counts = new int[eligible.size()];
            for (int i = 0; i < extraRolls; i++) {
                if (ThreadLocalRandom.current().nextDouble() < chance) {
                    counts[ThreadLocalRandom.current().nextInt(eligible.size())]++;
                }
            }
            for (int idx = 0; idx < eligible.size(); idx++) {
                int total = counts[idx];
                if (total <= 0) {
                    continue;
                }
                ItemStack template = eligible.get(idx);
                for (int chunk : ToolEnchantListener.stackChunkSizes(total, template.getMaxStackSize())) {
                    ItemStack extra = template.clone();
                    extra.setAmount(chunk);
                    items.add(extra);
                }
            }
        } catch (Throwable e) {
            if (plugin != null) {
                plugin.getLogger().warning("VeinminerDropEvent fortune skipped: " + e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------
    // 2) Extended-durability virtual-wear lease (memory only, no PDC)
    // ------------------------------------------------------------------

    static Optional<VirtualWear> computeVirtualWear(
            int vanillaMax, int maxDamage, int trueDamage, boolean hasMaxDamage, boolean unbreakable) {
        if (vanillaMax <= 0 || unbreakable || !hasMaxDamage || maxDamage <= vanillaMax) {
            return Optional.empty();
        }
        int damage = Math.max(0, trueDamage);
        int trueRemaining = maxDamage - damage;
        if (trueRemaining <= 1) {
            return Optional.empty();
        }
        if (vanillaMax - damage > VIRTUAL_WEAR_WINDOW) {
            return Optional.empty();
        }
        int virtualRemaining = Math.min(vanillaMax, trueRemaining);
        int virtualDamage = vanillaMax - virtualRemaining;
        int offset = damage - virtualDamage;
        if (offset <= 0) {
            return Optional.empty();
        }
        return Optional.of(new VirtualWear(virtualDamage, virtualRemaining, trueRemaining, offset, maxDamage));
    }

    static Optional<VirtualWear> computeVirtualWear(ItemStack item) {
        if (item == null || FortuneRules.isAir(item.getType())) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return Optional.empty();
        }
        int vanillaMax = item.getType().getMaxDurability();
        int maxDamage = damageable.hasMaxDamage() ? damageable.getMaxDamage() : 0;
        int trueDamage = damageable.hasDamage() ? damageable.getDamage() : 0;
        return computeVirtualWear(vanillaMax, maxDamage, trueDamage, damageable.hasMaxDamage(), meta.isUnbreakable());
    }

    /** current (virtual + any Veinminer wear) damage restored to the true damage, capped. */
    static int restoredDamage(int currentDamage, int offset, int maxDamage) {
        if (maxDamage <= 0) {
            return Math.max(0, currentDamage);
        }
        long restored = (long) Math.max(0, currentDamage) + (long) Math.max(0, offset);
        return (int) Math.min((long) maxDamage, restored);
    }

    private boolean isPlayerPlacedBlock(Block block) {
        return placedBlocks != null && block != null && placedBlocks.isPlayerPlaced(block);
    }

    private boolean isVeinminerEnabled() {
        try {
            return plugin != null
                    && plugin.getServer() != null
                    && plugin.getServer().getPluginManager().isPluginEnabled(VEINMINER_PLUGIN_NAME);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isTreeRecoveryEnabled() {
        try {
            return plugin != null
                    && plugin.getServer() != null
                    && plugin.getServer().getPluginManager().isPluginEnabled(TREE_RECOVERY_PLUGIN_NAME);
        } catch (Throwable ignored) {
            return false;
        }
    }

    boolean tryApplyVirtualWear(UUID playerId, ItemStack item) {
        if (playerId == null || item == null || FortuneRules.isAir(item.getType())) {
            return false;
        }
        // A stale lease must be restored to true damage before a fresh one is taken, so the
        // offset is never stacked twice (in-memory only: no new ItemStack PDC keys, ever).
        if (wearLeases.containsKey(playerId)) {
            reconcileWearLease(playerId);
        }
        Optional<VirtualWear> wear = computeVirtualWear(item);
        if (wear.isEmpty()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return false;
        }
        damageable.setDamage(wear.get().virtualDamage());
        item.setItemMeta(meta);
        wearLeases.put(
                playerId,
                new ActiveWearLease(item, wear.get().offset(), wear.get().virtualDamage(), wear.get().maxDamage()));
        return true;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlockDamageApplyVirtualWear(BlockDamageEvent event) {
        if (!isVeinminerEnabled() || event.getPlayer() == null) {
            return;
        }
        UUID playerId = event.getPlayer().getUniqueId();
        if (wearLeases.containsKey(playerId)) {
            reconcileWearLease(playerId);
        }
        ItemStack mainHand = event.getPlayer().getInventory().getItemInMainHand();
        if (tryApplyVirtualWear(playerId, mainHand)) {
            event.getPlayer().getInventory().setItemInMainHand(mainHand);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockDamageReconcileVirtualWear(BlockDamageEvent event) {
        if (event.getPlayer() != null) {
            reconcileWearLease(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreakWearLease(BlockBreakEvent event) {
        if (isVeinminerChainEvent(event) || !isVeinminerEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || !player.isSneaking()) {
            return;
        }
        GameMode mode = player.getGameMode();
        if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (wearLeases.containsKey(playerId)) {
            reconcileWearLease(playerId);
        }
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        if (!tryApplyVirtualWear(playerId, mainHand)) {
            return;
        }
        // getItemInMainHand may be a copy; persist the virtual damage where Veinminer reads it.
        player.getInventory().setItemInMainHand(mainHand);
        BukkitTask task =
                plugin.getServer()
                        .getScheduler()
                        .runTaskLater(plugin, () -> reconcileWearLease(playerId), 2L);
        BukkitTask previous = wearLeaseTasks.put(playerId, task);
        if (previous != null) {
            previous.cancel();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseQuit(PlayerQuitEvent event) {
        reconcileWearLease(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseInteract(PlayerInteractEvent event) {
        reconcileWearLease(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            reconcileWearLease(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseDropItem(PlayerDropItemEvent event) {
        reconcileWearLease(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseSwapHand(PlayerSwapHandItemsEvent event) {
        reconcileWearLease(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseItemHeld(PlayerItemHeldEvent event) {
        reconcileWearLease(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeaseInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            reconcileWearLease(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onWearLeasePlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (player != null) {
            reconcileWearLease(player.getUniqueId());
        }
    }

    /**
     * Lease-candidate match (type + expanded max + damage at/after the virtual projection).
     * Pure so the alias double-restore regression can be pinned without a live server.
     */
    static boolean isWearLeaseCandidate(
            Material stackType,
            Material leaseType,
            int stackMaxDamage,
            int leaseMaxDamage,
            int currentDamage,
            int leaseVirtualDamage) {
        return stackType != null
                && (leaseType == null || stackType.equals(leaseType))
                && stackMaxDamage == leaseMaxDamage
                && currentDamage >= leaseVirtualDamage;
    }

    private static boolean isWearLeaseCandidate(ItemStack stack, ActiveWearLease lease) {
        if (stack == null || FortuneRules.isAir(stack.getType())) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable) || !damageable.hasMaxDamage()) {
            return false;
        }
        int current = damageable.hasDamage() ? damageable.getDamage() : 0;
        Material leaseType = lease.item() == null ? null : lease.item().getType();
        return isWearLeaseCandidate(
                stack.getType(), leaseType, damageable.getMaxDamage(), lease.maxDamage(),
                current, lease.virtualDamage());
    }

    void reconcileWearLease(UUID playerId) {
        if (playerId == null) {
            return;
        }
        ActiveWearLease lease = wearLeases.remove(playerId);
        BukkitTask task = wearLeaseTasks.remove(playerId);
        if (task != null && !task.isCancelled()) {
            task.cancel();
        }
        if (lease == null) {
            return;
        }
        Player player = null;
        try {
            if (plugin != null && plugin.getServer() != null) {
                player = plugin.getServer().getPlayer(playerId);
            }
        } catch (Throwable ignored) {
            player = null;
        }
        if (player != null && player.isOnline()) {
            // Paper returns distinct CraftItemStack wrappers over the same NMS handle, so
            // restoring lease.item() AND a getContents() alias would add the offset twice
            // (visible when offset <= 256, e.g. gold tools). Restore exactly one stack:
            // main hand first, then the first matching inventory slot, then stop.
            ItemStack mainHand = player.getInventory().getItemInMainHand();
            if (isWearLeaseCandidate(mainHand, lease)
                    && restoreDamageOnStack(mainHand, lease)) {
                player.getInventory().setItemInMainHand(mainHand);
                return;
            }
            ItemStack[] contents = player.getInventory().getContents();
            if (contents != null) {
                for (int slot = 0; slot < contents.length; slot++) {
                    ItemStack stack = contents[slot];
                    if (isWearLeaseCandidate(stack, lease)
                            && restoreDamageOnStack(stack, lease)) {
                        player.getInventory().setItem(slot, stack);
                        return;
                    }
                }
            }
        }
        // Offline / no server (unit tests) or lease stack no longer in the inventory:
        // restore the leased reference itself, exactly once.
        restoreDamageOnStack(lease.item(), lease);
    }

    private static boolean restoreDamageOnStack(ItemStack stack, ActiveWearLease lease) {
        if (stack == null || FortuneRules.isAir(stack.getType())) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable) || !damageable.hasMaxDamage()) {
            return false;
        }
        int current = damageable.hasDamage() ? damageable.getDamage() : 0;
        damageable.setDamage(restoredDamage(current, lease.offset(), damageable.getMaxDamage()));
        stack.setItemMeta(meta);
        return true;
    }

    // ------------------------------------------------------------------
    // 3) TreeRecovery bark-restore guard
    // ------------------------------------------------------------------

    static Material unstrippedMaterial(Material strippedType) {
        if (strippedType == null) {
            return null;
        }
        String name = strippedType.name();
        if (!name.startsWith("STRIPPED_")) {
            return null;
        }
        return Material.getMaterial(name.substring("STRIPPED_".length()));
    }

    static BlockData withPreservedAxis(BlockData source, BlockData target) {
        if (source instanceof Orientable orientableSource
                && target instanceof Orientable orientableTarget) {
            Axis axis = orientableSource.getAxis();
            if (axis != null) {
                orientableTarget.setAxis(axis);
            }
        }
        return target;
    }

    BlockData restoredDataFor(BlockData strippedData, Material strippedType) {
        Material unstripped = unstrippedMaterial(strippedType);
        if (unstripped == null) {
            return null;
        }
        BlockData restored = blockDataFactory.apply(unstripped);
        return restored == null ? null : withPreservedAxis(strippedData, restored);
    }

    static boolean isAxeMaterial(Material type) {
        if (type == null) {
            return false;
        }
        try {
            if (Tag.ITEMS_AXES.isTagged(type)) {
                return true;
            }
        } catch (Throwable ignored) {
            // offline / registry not ready: fall through to the name check
        }
        return type.name().endsWith("_AXE");
    }

    private boolean isTreeRecoveryTarget(PlayerInteractEvent event) {
        if (!config.enabled() || !isTreeRecoveryEnabled()) {
            return false;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return false;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return false;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || unstrippedMaterial(clicked.getType()) == null) {
            return false;
        }
        ItemStack item = event.getItem();
        if (item == null || !isAxeMaterial(item.getType())) {
            return false;
        }
        Player player = event.getPlayer();
        return player != null && player.getGameMode() != GameMode.SPECTATOR;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = false)
    public void onTreeRecoverySuppress(PlayerInteractEvent event) {
        if (!isTreeRecoveryTarget(event)) {
            return;
        }
        if (event.useInteractedBlock() == Event.Result.DENY
                || event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        treeRecoverySuppressed.put(event, event.useItemInHand());
        event.setUseItemInHand(Event.Result.DENY);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onTreeRecoveryRestore(PlayerInteractEvent event) {
        Event.Result original = treeRecoverySuppressed.remove(event);
        if (original == null) {
            return;
        }
        if (event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || unstrippedMaterial(clicked.getType()) == null) {
            return;
        }
        World clickedWorld = clicked.getWorld();
        if (clickedWorld == null) {
            event.setCancelled(true);
            return;
        }
        if (snapshotGuard != null
                && snapshotGuard.isProtected(
                        clickedWorld.getUID(), clicked.getX(), clicked.getY(), clicked.getZ())) {
            event.setCancelled(true);
            return;
        }
        if (guardHelper != null
                && guardHelper.aggregateProtectedBlock(
                                clickedWorld.getUID(), clicked.getX(), clicked.getY(), clicked.getZ())
                        != EnchantActionGuardHelper.BlockVerdict.UNOWNED) {
            // Layer 6 Fail-Closed: OWNED and UNKNOWN both block the bark restore.
            event.setCancelled(true);
            return;
        }
        Player player = event.getPlayer();
        if (player == null || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        if (mainHand == null || !isAxeMaterial(mainHand.getType())) {
            return;
        }
        BlockData restoredData = restoredDataFor(clicked.getBlockData(), clicked.getType());
        if (restoredData == null) {
            return;
        }
        Material expectedStripped = clicked.getType();
        // The synthetic place must carry the restored block item, not the axe: BindingCurse
        // (and similar guards) would otherwise cancel the event for a cursed axe hand.
        BlockPlaceEvent placeEvent =
                new BlockPlaceEvent(
                        clicked,
                        clicked.getState(),
                        clicked,
                        singleItemFactory.apply(restoredData.getMaterial()),
                        player,
                        true,
                        EquipmentSlot.HAND);
        plugin.getServer().getPluginManager().callEvent(placeEvent);
        if (placeEvent.isCancelled() || !placeEvent.canBuild()) {
            event.setCancelled(true);
            return;
        }
        // Re-verify after the event round-trip: the cell is still the suppressed stripped log
        // and the player still holds an axe before any world/inventory mutation.
        ItemStack currentHand = player.getInventory().getItemInMainHand();
        if (clicked.getType() != expectedStripped
                || currentHand == null
                || !isAxeMaterial(currentHand.getType())) {
            event.setCancelled(true);
            return;
        }
        event.setCancelled(true);
        clicked.setBlockData(restoredData);
        player.swingMainHand();
        try {
            clickedWorld.playSound(clicked.getLocation(), Sound.ITEM_AXE_STRIP, 1.0f, 1.0f);
        } catch (Throwable ignored) {
            // Cosmetic feedback only: a sound failure must never skip the axe wear below.
        }
        if (player.getGameMode() != GameMode.CREATIVE) {
            ItemStack damaged = currentHand.damage(1, player);
            player.getInventory().setItemInMainHand(damaged == null ? currentHand : damaged);
        }
    }

    // ------------------------------------------------------------------
    // 4) Natural-tree sapling replant after 3 seconds
    // ------------------------------------------------------------------

    static Material saplingForNaturalLog(Material type) {
        if (type == null) {
            return null;
        }
        String name = type.name();
        if (name.startsWith("STRIPPED_")) {
            return null;
        }
        return switch (type) {
            case CRIMSON_STEM, CRIMSON_HYPHAE -> Material.CRIMSON_FUNGUS;
            case WARPED_STEM, WARPED_HYPHAE -> Material.WARPED_FUNGUS;
            case MANGROVE_LOG, MANGROVE_WOOD -> Material.MANGROVE_PROPAGULE;
            case OAK_LOG, OAK_WOOD -> Material.OAK_SAPLING;
            case SPRUCE_LOG, SPRUCE_WOOD -> Material.SPRUCE_SAPLING;
            case BIRCH_LOG, BIRCH_WOOD -> Material.BIRCH_SAPLING;
            case JUNGLE_LOG, JUNGLE_WOOD -> Material.JUNGLE_SAPLING;
            case ACACIA_LOG, ACACIA_WOOD -> Material.ACACIA_SAPLING;
            case DARK_OAK_LOG, DARK_OAK_WOOD -> Material.DARK_OAK_SAPLING;
            case CHERRY_LOG, CHERRY_WOOD -> Material.CHERRY_SAPLING;
            case PALE_OAK_LOG, PALE_OAK_WOOD -> Material.PALE_OAK_SAPLING;
            default -> dynamicSapling(name);
        };
    }

    private static Material dynamicSapling(String name) {
        String base = null;
        if (name.endsWith("_LOG")) {
            base = name.substring(0, name.length() - "_LOG".length());
        } else if (name.endsWith("_WOOD")) {
            base = name.substring(0, name.length() - "_WOOD".length());
        }
        if (base == null || base.isEmpty()) {
            return null;
        }
        return Material.getMaterial(base + "_SAPLING");
    }

    static boolean isValidReplantSoil(Material sapling, Material soil) {
        if (sapling == null || soil == null) {
            return false;
        }
        if (REPLANT_SOILS.contains(soil)) {
            return true;
        }
        if (sapling == Material.CRIMSON_FUNGUS || sapling == Material.WARPED_FUNGUS) {
            return soil == Material.CRIMSON_NYLIUM
                    || soil == Material.WARPED_NYLIUM
                    || soil == Material.NETHERRACK
                    || soil == Material.SOUL_SOIL;
        }
        return false;
    }

    static boolean isNaturalLeaf(Material type, BlockData data, boolean netherTree) {
        if (type == null) {
            return false;
        }
        if (netherTree
                && (type == Material.NETHER_WART_BLOCK || type == Material.WARPED_WART_BLOCK)) {
            return true;
        }
        if (data instanceof Leaves leaves) {
            return !leaves.isPersistent();
        }
        try {
            return Tag.LEAVES.isTagged(type);
        } catch (Throwable ignored) {
            return type.name().endsWith("_LEAVES");
        }
    }

    static List<BlockPosKey> selectNaturalRoots(
            Collection<NaturalTreeNode> logs, boolean hasNaturalLeaf) {
        if (logs == null || logs.isEmpty() || !hasNaturalLeaf) {
            return List.of();
        }
        List<BlockPosKey> roots = new ArrayList<>();
        for (NaturalTreeNode node : logs) {
            if (node != null && !node.playerPlaced() && node.belowValidSoil()) {
                roots.add(node.pos());
            }
        }
        return roots;
    }

    static boolean isNaturalBaseCached(Map<BlockPosKey, Long> cache, BlockPosKey pos, long nowMillis) {
        if (cache == null || pos == null) {
            return false;
        }
        Long expiry = cache.get(pos);
        return expiry != null && expiry > nowMillis;
    }

    static void putNaturalBaseCache(
            Map<BlockPosKey, Long> cache, BlockPosKey pos, long nowMillis, int maxEntries) {
        if (cache == null || pos == null) {
            return;
        }
        cache.entrySet().removeIf(entry -> entry.getValue() == null || entry.getValue() <= nowMillis);
        int max = Math.max(1, maxEntries);
        while (cache.size() >= max) {
            // Evict the oldest (smallest timestamp) entry, never an arbitrary iteration pick:
            // ConcurrentHashMap order is unspecified, so a fresh base could be dropped instead.
            Map.Entry<BlockPosKey, Long> eldest = null;
            for (Map.Entry<BlockPosKey, Long> entry : cache.entrySet()) {
                if (eldest == null || entry.getValue() < eldest.getValue()) {
                    eldest = entry;
                }
            }
            if (eldest == null) {
                break;
            }
            cache.remove(eldest.getKey());
        }
        cache.put(pos, nowMillis + NATURAL_BASE_CACHE_TTL_MILLIS);
    }

    /**
     * A broken block qualifies as a natural-tree base when this BFS found leaves and the base
     * itself (base on valid soil), or when the base was cached during an earlier upper-log cut and
     * the stump node still sits on valid soil.
     */
    static boolean isNaturalBase(
            BlockPosKey pos,
            Collection<NaturalTreeNode> logs,
            boolean hasNaturalLeaf,
            Map<BlockPosKey, Long> cache,
            long nowMillis) {
        if (pos == null || logs == null) {
            return false;
        }
        if (selectNaturalRoots(logs, hasNaturalLeaf).contains(pos)) {
            return true;
        }
        if (!isNaturalBaseCached(cache, pos, nowMillis)) {
            return false;
        }
        for (NaturalTreeNode node : logs) {
            if (node != null && pos.equals(node.pos()) && !node.playerPlaced() && node.belowValidSoil()) {
                return true;
            }
        }
        return false;
    }

    static NaturalTreeComponent collectNaturalTreeComponent(
            Block start, Material sapling, Predicate<Block> playerPlacedPredicate) {
        if (start == null || sapling == null) {
            return new NaturalTreeComponent(List.of(), false);
        }
        Predicate<Block> placed = playerPlacedPredicate == null ? block -> false : playerPlacedPredicate;
        if (placed.test(start)) {
            return new NaturalTreeComponent(List.of(), false);
        }
        boolean netherTree =
                sapling == Material.CRIMSON_FUNGUS || sapling == Material.WARPED_FUNGUS;
        Set<BlockPosKey> visited = new HashSet<>();
        Queue<Block> queue = new ArrayDeque<>();
        List<NaturalTreeNode> logs = new ArrayList<>();
        boolean hasNaturalLeaf = false;
        visited.add(BlockPosKey.of(start));
        queue.add(start);
        while (!queue.isEmpty() && logs.size() < MAX_TREE_COMPONENT_LOGS) {
            Block current = queue.poll();
            BlockPosKey pos = BlockPosKey.of(current);
            BlockData data = safeBlockData(current);
            Material belowType = safeType(current.getRelative(BlockFace.DOWN));
            logs.add(
                    new NaturalTreeNode(
                            pos, current.getType(), data, placed.test(current),
                            isValidReplantSoil(sapling, belowType)));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        Block neighbor = current.getRelative(dx, dy, dz);
                        if (neighbor == null) {
                            continue;
                        }
                        // Never force-load an unloaded chunk synchronously from the BFS:
                        // cells in unloaded chunks are simply out of scope for this tree.
                        World neighborWorld = neighbor.getWorld();
                        if (neighborWorld == null
                                || !neighborWorld.isChunkLoaded(
                                        neighbor.getX() >> 4, neighbor.getZ() >> 4)) {
                            continue;
                        }
                        Material neighborType = safeType(neighbor);
                        if (neighborType == null || FortuneRules.isAir(neighborType)) {
                            continue;
                        }
                        if (isNaturalLeaf(neighborType, safeBlockData(neighbor), netherTree)) {
                            hasNaturalLeaf = true;
                        }
                        if (logs.size() + queue.size() >= MAX_TREE_COMPONENT_LOGS) {
                            continue;
                        }
                        if (saplingForNaturalLog(neighborType) != sapling) {
                            continue;
                        }
                        if (placed.test(neighbor)) {
                            continue;
                        }
                        if (visited.add(BlockPosKey.of(neighbor))) {
                            queue.add(neighbor);
                        }
                    }
                }
            }
        }
        return new NaturalTreeComponent(List.copyOf(logs), hasNaturalLeaf);
    }

    private static Material safeType(Block block) {
        return block == null ? null : block.getType();
    }

    private static BlockData safeBlockData(Block block) {
        try {
            return block == null ? null : block.getBlockData();
        } catch (Throwable ignored) {
            return null;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onNaturalTreeBreakPrecheck(BlockBreakEvent event) {
        if (!hasReplantEligibleTool(event)) {
            return;
        }
        Block block = event.getBlock();
        replantPlacedPrecheck.put(event, isPlayerPlacedBlock(block));
    }

    private boolean hasReplantEligibleTool(BlockBreakEvent event) {
        if (event == null || !config.enabled()) {
            return false;
        }
        Player player = event.getPlayer();
        if (player == null) {
            return false;
        }
        GameMode mode = player.getGameMode();
        if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) {
            return false;
        }
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        return mainHand != null && isAxeMaterial(mainHand.getType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNaturalTreeReplantSchedule(BlockBreakEvent event) {
        Boolean prePlaced = replantPlacedPrecheck.remove(event);
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        GameMode mode = player.getGameMode();
        if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) {
            return;
        }
        if (!hasReplantEligibleTool(event)) {
            return;
        }
        Block block = event.getBlock();
        Material sapling = saplingForNaturalLog(block.getType());
        if (sapling == null) {
            return;
        }
        boolean wasPlayerPlaced =
                prePlaced != null ? prePlaced : isPlayerPlacedBlock(block);
        if (wasPlayerPlaced) {
            return;
        }
        NaturalTreeComponent component =
                collectNaturalTreeComponent(block, sapling, this::isPlayerPlacedBlock);
        if (component.logs().isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (BlockPosKey root : selectNaturalRoots(component.logs(), component.hasNaturalLeaf())) {
            putNaturalBaseCache(naturalBaseCache, root, now, NATURAL_BASE_CACHE_MAX);
        }
        BlockPosKey brokenPos = BlockPosKey.of(block);
        if (!isNaturalBase(brokenPos, component.logs(), component.hasNaturalLeaf(), naturalBaseCache, now)) {
            return;
        }
        Material belowType = safeType(block.getRelative(BlockFace.DOWN));
        if (!isValidReplantSoil(sapling, belowType)) {
            return;
        }
        scheduleReplant(block, sapling, player);
    }

    boolean scheduleReplant(Block target, Material sapling, Player player) {
        if (target == null || sapling == null || plugin == null) {
            return false;
        }
        ReplantKey key = new ReplantKey(BlockPosKey.of(target), sapling);
        if (!pendingReplants.add(key)) {
            return false;
        }
        UUID playerId = player == null ? null : player.getUniqueId();
        BukkitTask task =
                plugin.getServer()
                        .getScheduler()
                        .runTaskLater(plugin, () -> executeReplant(key, playerId), REPLANT_DELAY_TICKS);
        replantTasks.put(key, task);
        return true;
    }

    void executeReplant(ReplantKey key, UUID playerId) {
        pendingReplants.remove(key);
        replantTasks.remove(key);
        try {
            BlockPosKey pos = key.pos();
            if (pos.worldId() == null || plugin == null || plugin.getServer() == null) {
                return;
            }
            // Full protection re-verification at plant time (Fail-Closed): protection may have
            // been claimed during the 3s delay, so every layer is re-checked right before the
            // world mutation — never plant through a snapshot or an OWNED/UNKNOWN verdict.
            if (snapshotGuard != null
                    && snapshotGuard.isProtected(pos.worldId(), pos.x(), pos.y(), pos.z())) {
                return;
            }
            if (guardHelper != null
                    && guardHelper.aggregateProtectedBlock(pos.worldId(), pos.x(), pos.y(), pos.z())
                            != EnchantActionGuardHelper.BlockVerdict.UNOWNED) {
                return;
            }
            World world = plugin.getServer().getWorld(pos.worldId());
            if (world == null || !world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) {
                return;
            }
            Player player = playerId == null ? null : plugin.getServer().getPlayer(playerId);
            if (player == null
                    || !player.isOnline()
                    || player.getGameMode() == GameMode.SPECTATOR
                    || !world.equals(player.getWorld())) {
                // Fail-Closed: an absent/offline/wrong-world player must not let the delayed
                // replant slip past the protection outcomes above.
                return;
            }
            Block target = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (!FortuneRules.isAir(target.getType())) {
                return;
            }
            Block below = target.getRelative(BlockFace.DOWN);
            if (!isValidReplantSoil(key.sapling(), safeType(below))) {
                return;
            }
            BlockData saplingData = blockDataFactory.apply(key.sapling());
            if (saplingData == null) {
                return;
            }
            BlockCanBuildEvent canBuild =
                    new BlockCanBuildEvent(target, player, saplingData, true);
            plugin.getServer().getPluginManager().callEvent(canBuild);
            if (!canBuild.isBuildable()) {
                return;
            }
            BlockPlaceEvent placeEvent =
                    new BlockPlaceEvent(
                            target,
                            target.getState(),
                            below,
                            singleItemFactory.apply(key.sapling()),
                            player,
                            true,
                            EquipmentSlot.HAND);
            plugin.getServer().getPluginManager().callEvent(placeEvent);
            if (placeEvent.isCancelled() || !placeEvent.canBuild()) {
                return;
            }
            // Re-verify the cell after the event round-trip before mutating the world.
            Block belowAfter = target.getRelative(BlockFace.DOWN);
            if (!FortuneRules.isAir(target.getType())
                    || !isValidReplantSoil(key.sapling(), safeType(belowAfter))) {
                return;
            }
            target.setBlockData(saplingData, true);
        } catch (Throwable e) {
            if (plugin != null && plugin.getLogger() != null) {
                plugin.getLogger().warning("sapling replant skipped: " + e.getMessage());
            }
        }
    }

    // Visible for tests / patrols: cache bookkeeping without a live server.
    Map<BlockPosKey, Long> naturalBaseCacheView() {
        return naturalBaseCache;
    }

}
