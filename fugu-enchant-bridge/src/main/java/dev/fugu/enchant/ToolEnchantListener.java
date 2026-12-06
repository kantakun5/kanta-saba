package dev.fugu.enchant;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Tool enchants from main × off (product when both). Efficiency / Silk / Fortune use combined
 * hand power.
 */
public final class ToolEnchantListener implements Listener {
    /**
     * Upper bound for the in-memory placed-block set. Reaching it only weakens the ticket guard
     * (placed blocks may roll once), never blocks play.
     */
    static final int MAX_TRACKED_PLACED_BLOCKS = 100_000;

    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyEfficiency;
    private final Set<UUID> efficiencyAoe = new HashSet<>();
    /**
     * Player-placed block positions. Silk ticket rolls are skipped for these so place → break
     * farming cannot roll chest tickets. Movement (falling/piston) transfers the marker; fluid,
     * fire, fade and explosions remove it. Reset on restart/overflow (documented risk).
     */
    private final PlacedBlockTracker placedBlocks =
            new PlacedBlockTracker(MAX_TRACKED_PLACED_BLOCKS);
    /** Source -> landing marker transfer for falling blocks (S4/S5 order). */
    private final FallingMarkerTracker fallingMarkers = new FallingMarkerTracker(placedBlocks);
    private PlacedEnchantSnapshotListener placedSnapshots;
    private EnchantLoreService loreService;

    public ToolEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyEfficiency = new NamespacedKey(plugin, "bridge_efficiency");
    }

    public void setPlacedSnapshots(PlacedEnchantSnapshotListener placedSnapshots) {
        this.placedSnapshots = placedSnapshots;
    }

    public void setLoreService(EnchantLoreService loreService) {
        this.loreService = loreService;
    }

    public void start() {
        plugin.getServer()
                .getScheduler()
                .runTaskTimer(plugin, this::tickEfficiency, 40L, 10L);
    }

    private void tickEfficiency() {
        if (!config.enabled()) {
            return;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            refreshEfficiency(player);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshEfficiency(event.getPlayer()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clearEfficiency(event.getPlayer());
        efficiencyAoe.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshEfficiency(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshEfficiency(event.getPlayer()));
    }

    /** Efficiency → mining efficiency from main × off product. */
    void refreshEfficiency(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!config.enabled()) {
            clearEfficiency(player);
            return;
        }
        int softCap = config.softCap(Enchantment.EFFICIENCY);
        int eff = EnchantHands.mainOffProduct(player, Enchantment.EFFICIENCY, softCap);
        double amount =
                eff <= 0
                        ? 0.0
                        : Math.min(
                                config.efficiencyAttributeCap(),
                                1.0 + (double) eff * (double) eff);
        setMiningModifier(player, amount);
    }

    private void clearEfficiency(Player player) {
        setMiningModifier(player, 0.0);
    }

    private void setMiningModifier(Player player, double amount) {
        AttributeInstance inst = player.getAttribute(Attribute.MINING_EFFICIENCY);
        if (inst == null) {
            inst = player.getAttribute(Attribute.BLOCK_BREAK_SPEED);
        }
        if (inst == null) {
            return;
        }
        AttributeModifier existing = inst.getModifier(keyEfficiency);
        if (existing != null) {
            inst.removeModifier(existing);
        }
        if (amount <= 0.0) {
            return;
        }
        inst.addModifier(
                new AttributeModifier(
                        keyEfficiency,
                        amount,
                        AttributeModifier.Operation.ADD_NUMBER,
                        EquipmentSlotGroup.ANY));
    }

    /**
     * Soft 2048 only: left-click bedrock to break instantly (vanilla never starts the break).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBedrockClick(PlayerInteractEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getAction() != Action.LEFT_CLICK_BLOCK) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.BEDROCK) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        int soft =
                EnchantHands.mainOffProduct(
                        player, Enchantment.EFFICIENCY, config.softCap(Enchantment.EFFICIENCY));
        if (!config.efficiencyCanBreakBedrock(soft)) {
            return;
        }
        event.setCancelled(true);
        forceBreak(player, block);
    }

    /**
     * Face-plane AoE + tunnel at {@code efficiency-aoe-range-scale} (default ¼ side). Capped by
     * {@code efficiency-aoe-max-extra-breaks} — each extra {@code breakBlock} hits Jobs chunk PDC.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEfficiencyAoe(BlockBreakEvent event) {
        if (!config.enabled() || !config.efficiencyAoeEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (efficiencyAoe.contains(player.getUniqueId())) {
            return;
        }
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        int soft =
                EnchantHands.mainOffProduct(
                        player, Enchantment.EFFICIENCY, config.softCap(Enchantment.EFFICIENCY));
        if (soft <= 0) {
            return;
        }
        Block origin = event.getBlock();
        int half = config.efficiencyAoeHalfExtent(soft);
        boolean instant =
                AquaMining.wouldInstantBreak(
                        player, origin, soft, config.efficiencyAttributeCap());
        int depth = config.efficiencyAoeTunnelDepth(soft, instant);
        if (half <= 0 && depth <= 0) {
            return;
        }
        int maxExtra = config.efficiencyAoeMaxExtraBreaks();
        // B-131: half/depth are clamped to the 2048 soft-cap in the config, and every candidate
        // (including air / excluded blocks) consumes this budget. The full clamped face plane is
        // at most 15×15×11 = 2,475 positions, so an empty area can no longer run ~10^9 scans.
        long scanBudget = EfficiencyMining.scanVolume(half, depth);
        BlockFace face = EfficiencyMining.digFace(player, origin);
        efficiencyAoe.add(player.getUniqueId());
        try {
            int broken = 0;
            outer:
            for (int d = 0; d <= depth; d++) {
                Block planeOrigin = d == 0 ? origin : origin.getRelative(face, d);
                for (int a = -half; a <= half; a++) {
                    for (int b = -half; b <= half; b++) {
                        if (scanBudget-- <= 0) {
                            break outer;
                        }
                        if (d == 0 && a == 0 && b == 0) {
                            continue;
                        }
                        if (maxExtra > 0 && broken >= maxExtra) {
                            break outer;
                        }
                        Block next = offsetOnFace(planeOrigin, face, a, b);
                        if (breakEfficiencyExtra(player, next, soft)) {
                            broken++;
                        }
                    }
                }
            }
        } finally {
            efficiencyAoe.remove(player.getUniqueId());
        }
    }

    /** @return true if a block was broken */
    private boolean breakEfficiencyExtra(Player player, Block next, int soft) {
        if (!EfficiencyMining.canAoeBreak(
                player, next, soft, config.efficiencyBedrockLevel())) {
            return false;
        }
        if (next.getType() == Material.BEDROCK) {
            forceBreak(player, next);
        } else {
            player.breakBlock(next);
        }
        return true;
    }

    private static Block offsetOnFace(Block origin, BlockFace dig, int u, int v) {
        return switch (dig) {
            case EAST, WEST -> origin.getRelative(0, u, v);
            case UP, DOWN -> origin.getRelative(u, 0, v);
            default -> origin.getRelative(u, v, 0); // NORTH / SOUTH
        };
    }

    private void forceBreak(Player player, Block block) {
        if (block.getType().isAir()) {
            return;
        }
        // Fire a break event so Silk/Fortune/other listeners can observe; then clear.
        BlockBreakEvent breakEvent = new BlockBreakEvent(block, player);
        plugin.getServer().getPluginManager().callEvent(breakEvent);
        if (breakEvent.isCancelled() && player.getGameMode() != GameMode.CREATIVE) {
            return;
        }
        Material type = block.getType();
        if (!breakEvent.isDropItems() || player.getGameMode() == GameMode.CREATIVE) {
            block.setType(Material.AIR, false);
            return;
        }
        if (type == Material.BEDROCK) {
            block.setType(Material.AIR, false);
            return;
        }
        block.breakNaturally(player.getInventory().getItemInMainHand(), true);
    }

    /**
     * Bridge Silk Touch returns only what vanilla Silk Touch would return (B-131 PC-06). The
     * vanilla loot table is probed with a Silk Touch 1 tool; budding amethyst and other blocks that
     * vanilla never returns are left alone.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreakSilk(BlockBreakEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        int silk =
                EnchantHands.mainOffProduct(
                        player, Enchantment.SILK_TOUCH, config.softCap(Enchantment.SILK_TOUCH));
        if (silk <= 0) {
            return;
        }
        Block block = event.getBlock();
        // Enchanted placed blocks: snapshot listener restores the enchanted item — do not also
        // drop a plain silk block.
        if (placedSnapshots != null && placedSnapshots.hasSnapshot(block)) {
            return;
        }
        Material type = block.getType();
        if (type.isAir() || !type.isItem()) {
            return;
        }
        if (block.getState() instanceof TileState) {
            // Containers, lecterns, pots, beehives, spawners: let vanilla / the snapshot path own
            // this so contents are never cloned.
            return;
        }
        // Respect doTileDrops: a manual drop must not bypass the world rule.
        if (Boolean.FALSE.equals(block.getWorld().getGameRuleValue(GameRule.DO_TILE_DROPS))) {
            return;
        }
        ItemStack vanillaDrop = SilkMining.vanillaSilkDrop(block, player);
        if (vanillaDrop == null) {
            return;
        }
        event.setDropItems(false);
        event.setExpToDrop(0);
        block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), vanillaDrop);
    }

    /** Soft-scaled chance to run overworld gacha chest ticket rolls (FuguGacha softdepend). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSilkChestProc(BlockBreakEvent event) {
        if (!config.enabled()) {
            return;
        }
        Block block = event.getBlock();
        // Always consume the placed marker so the set does not grow. Player-placed blocks never
        // roll tickets, which closes the place → break farming loop.
        if (placedBlocks.remove(blockKey(block))) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        int silk =
                EnchantHands.mainOffProduct(
                        player, Enchantment.SILK_TOUCH, config.softCap(Enchantment.SILK_TOUCH));
        if (silk <= 0) {
            return;
        }
        double chance = SilkMining.chestProcChance(silk);
        if (chance <= 0.0 || ThreadLocalRandom.current().nextDouble() >= chance) {
            return;
        }
        trySilkChestRoll(player, block.getLocation());
    }

    /** Remember player placements so their break cannot roll chest tickets. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTrackPlace(BlockPlaceEvent event) {
        if (!config.enabled()) {
            return;
        }
        Block placed = event.getBlockPlaced();
        if (placed == null) {
            return;
        }
        placedBlocks.add(blockKey(placed));
        // Doors / beds / tall plants place two blocks; remember the other half as well.
        Block paired = PlacedEnchantSnapshotListener.pairedHalf(placed);
        if (paired != null) {
            placedBlocks.add(blockKey(paired));
        }
    }

    /** Explosion cleanup: a destroyed placed block must not keep a stale marker. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplodePlaced(BlockExplodeEvent event) {
        forgetPlaced(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplodePlaced(EntityExplodeEvent event) {
        forgetPlaced(event.blockList());
    }

    private void forgetPlaced(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return;
        }
        for (Block block : blocks) {
            if (block != null) {
                placedBlocks.remove(blockKey(block));
            }
        }
    }

    /**
     * Falling sand/gravel/concrete powder: move the marker from the spawn origin to the landing
     * block so a placed block cannot become "natural" by falling.
     *
     * <p>Paper fires this event twice: first for the source block turning to air (origin null,
     * {@code to=AIR}), then for the landing block. The first event must NOT remove the marker;
     * only record the source. Deleting it there is what let landed placed sand roll a ticket.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingLand(EntityChangeBlockEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof FallingBlock falling)) {
            return;
        }
        if (event.getTo().isAir()) {
            fallingMarkers.noteSource(falling.getUniqueId(), blockKey(event.getBlock()));
            return;
        }
        Location origin = fallingOrigin(falling);
        fallingMarkers.land(
                falling.getUniqueId(),
                origin == null ? null : blockKey(origin),
                blockKey(event.getBlock()));
    }

    /** A falling block that dies without landing must not leave its old marker behind. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onFallingRemove(EntityRemoveEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof FallingBlock falling)) {
            return;
        }
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return; // keep the marker; the entity may land after the chunk reloads
        }
        Location origin = fallingOrigin(falling);
        fallingMarkers.remove(
                falling.getUniqueId(), origin == null ? null : blockKey(origin));
    }

    /** Only a real origin is safe here; the current location may already be the landing block. */
    private static Location fallingOrigin(FallingBlock falling) {
        return falling.getOrigin();
    }

    /** Sticky pistons and slime/honey chains: transfer every moved marker to its new position. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        transferPiston(event.getBlocks(), pistonFacing(event.getBlock(), event.getDirection()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        BlockFace facing = pistonFacing(event.getBlock(), event.getDirection());
        transferPiston(event.getBlocks(), facing.getOppositeFace());
    }

    /** Prefer the actual piston block data; event.getDirection() is a fallback. */
    private static BlockFace pistonFacing(Block piston, BlockFace fallback) {
        if (piston != null
                && piston.getBlockData() instanceof org.bukkit.block.data.Directional directional) {
            return directional.getFacing();
        }
        return fallback;
    }

    private void transferPiston(List<Block> blocks, BlockFace move) {
        if (!config.enabled() || blocks == null || blocks.isEmpty() || move == null) {
            return;
        }
        Map<String, String> moves = new HashMap<>();
        for (Block block : blocks) {
            if (block == null) {
                continue;
            }
            String from = blockKey(block);
            if (!placedBlocks.contains(from)) {
                continue;
            }
            moves.put(from, blockKey(block.getRelative(move)));
        }
        placedBlocks.transferAll(moves);
    }

    /** Water/lava flow replaces the destination block; do not leave a natural-looking marker. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        if (!config.enabled()) {
            return;
        }
        placedBlocks.remove(blockKey(event.getToBlock()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (!config.enabled()) {
            return;
        }
        placedBlocks.remove(blockKey(event.getBlock()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        if (!config.enabled()) {
            return;
        }
        Material oldType = event.getBlock().getType();
        Material newType = event.getNewState().getType();
        if (PlacedEnchantSnapshotListener.isCoral(oldType)
                && PlacedEnchantSnapshotListener.isCoral(newType)) {
            return; // live -> dead coral stays at the same position; keep the marker
        }
        placedBlocks.remove(blockKey(event.getBlock()));
    }

    /** Enderman/other entity block changes remove the marker (falling blocks are handled above). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangePlaced(EntityChangeBlockEvent event) {
        if (!config.enabled() || event.getEntity() instanceof FallingBlock) {
            return;
        }
        placedBlocks.remove(blockKey(event.getBlock()));
    }

    static String blockKey(String worldId, int x, int y, int z) {
        return (worldId == null ? "world" : worldId) + ":" + x + ":" + y + ":" + z;
    }

    private static String blockKey(Block block) {
        return blockKey(block.getWorld().getUID().toString(), block.getX(), block.getY(), block.getZ());
    }

    private static String blockKey(Location location) {
        if (location == null || location.getWorld() == null) {
            return null;
        }
        return blockKey(
                location.getWorld().getUID().toString(),
                location.getBlockX(),
                location.getBlockY(),
                location.getBlockZ());
    }

    private void trySilkChestRoll(Player player, org.bukkit.Location at) {
        org.bukkit.plugin.Plugin gacha = plugin.getServer().getPluginManager().getPlugin("FuguGacha");
        if (!(gacha instanceof dev.fugu.gacha.FuguGachaPlugin fg) || !gacha.isEnabled()) {
            return;
        }
        fg.rollOverworldChestTickets(player, at);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDropFortune(BlockDropItemEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!VanillaFortuneBlocks.affects(event.getBlockState().getType())) {
            return;
        }
        Player player = event.getPlayer();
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
        var drops = event.getItems();
        if (drops.isEmpty()) {
            return;
        }
        int extraRolls = config.fortuneRolls(fortune);
        double chance = config.fortuneChance(fortune);
        // Extras are separate item entities and the server may merge them into stacks. Counting
        // entities therefore under-reports the number of rolls; measure total ItemStack.amount.
        for (int i = 0; i < extraRolls; i++) {
            if (ThreadLocalRandom.current().nextDouble() < chance) {
                var sample = drops.get(ThreadLocalRandom.current().nextInt(drops.size()));
                ItemStack stack = sample.getItemStack().clone();
                stack.setAmount(1);
                event.getBlock().getWorld().dropItemNaturally(sample.getLocation(), stack);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExp(PlayerExpChangeEvent event) {
        if (!config.enabled()) {
            return;
        }
        int amount = event.getAmount();
        if (amount <= 0) {
            return;
        }
        Player player = event.getPlayer();
        int remaining = amount;
        remaining = tryMend(player.getInventory().getItemInMainHand(), remaining);
        remaining = tryMend(player.getInventory().getItemInOffHand(), remaining);
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            remaining = tryMend(armor, remaining);
        }
        if (remaining != amount) {
            event.setAmount(Math.max(0, remaining));
        }
    }

    private int tryMend(ItemStack stack, int xp) {
        if (xp <= 0 || stack == null || stack.getType().isAir()) {
            return xp;
        }
        int raw = EnchantLevels.level(stack, Enchantment.MENDING);
        if (raw <= 0) {
            return xp;
        }
        int soft = EnchantHands.soft(raw, config.softCap(Enchantment.MENDING));
        int perXp = config.mendingRepairPerXp(soft);
        if (perXp <= 0) {
            return xp;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable damageable)) {
            return xp;
        }
        int damage = damageable.getDamage();
        if (damage <= 0) {
            return xp;
        }
        int repair = (int) Math.min(damage, (long) xp * (long) perXp);
        int usedXp = (repair + perXp - 1) / perXp;
        damageable.setDamage(damage - repair);
        stack.setItemMeta(meta);
        if (loreService != null) {
            loreService.refresh(stack);
        }
        return xp - usedXp;
    }
}
