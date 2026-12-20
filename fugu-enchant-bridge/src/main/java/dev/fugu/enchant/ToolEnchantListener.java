package dev.fugu.enchant;

import dev.fugu.api.skill.BulkMiningGuard;
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Ageable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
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
import org.bukkit.scheduler.BukkitTask;
import java.util.Optional;
import java.util.UUID;

/**
 * Tool enchants from main × off (product when both). Efficiency / Silk / Fortune use combined
 * hand power.
 */
public final class ToolEnchantListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyEfficiency;
    private PlacedEnchantSnapshotListener placedSnapshots;
    private PlacedBlockTracker placedBlocks;
    private EnchantLoreService loreService;
    private BukkitTask efficiencyTask;
    private final AtomicLong bulkGeneration = new AtomicLong(0L);

    public ToolEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this(config, plugin, new NamespacedKey(plugin, "bridge_efficiency"));
    }

    ToolEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin, NamespacedKey keyEfficiency) {
        this.config = config;
        this.plugin = plugin;
        this.keyEfficiency = keyEfficiency;
    }

    public void setPlacedSnapshots(PlacedEnchantSnapshotListener placedSnapshots) {
        this.placedSnapshots = placedSnapshots;
    }

    public void setPlacedBlocks(PlacedBlockTracker placedBlocks) {
        this.placedBlocks = placedBlocks;
    }

    public void setLoreService(EnchantLoreService loreService) {
        this.loreService = loreService;
    }

    public void start() {
        efficiencyTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(plugin, this::tickEfficiency, 40L, 10L);
    }

    public void stop() {
        if (efficiencyTask != null) {
            efficiencyTask.cancel();
            efficiencyTask = null;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            clearEfficiency(player);
        }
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
        BulkMiningGuard guard = BulkMiningGuard.shared();
        guard.currentLease(event.getPlayer().getUniqueId())
                .filter(lease -> lease.operationId().startsWith("enchant_"))
                .ifPresent(guard::release);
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
                EnchantHands.mainOffSum(
                        player, Enchantment.EFFICIENCY, config.softCap(Enchantment.EFFICIENCY));
        if (!EfficiencyMining.canBreakBedrockAt(
                block.getWorld().getEnvironment(),
                block.getY(),
                soft,
                config.efficiencyBedrockLevel())) {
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
        if (ExternalMiningVisualCompatListener.isVeinminerChainEvent(event)) {
            return;
        }
        if (!config.enabled() || !config.efficiencyAoeEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (BulkMiningGuard.shared().currentLease(player.getUniqueId()).isPresent()) {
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
        BlockFace face = EfficiencyMining.digFace(player, origin);
        BulkMiningGuard guard = BulkMiningGuard.shared();
        BulkMiningGuard.AcquireResult acquired =
                guard.tryAcquire(
                        player.getUniqueId(),
                        "enchant_eff_aoe:" + UUID.randomUUID(),
                        bulkGeneration.getAndIncrement(),
                        efficiencyBulkMaxBlocks(maxExtra, half, depth),
                        Duration.ofSeconds(5));
        if (acquired.status() != BulkMiningGuard.AcquireStatus.ACQUIRED) {
            return;
        }
        BulkMiningGuard.Lease lease = acquired.lease();
        try {
            int broken = 0;
            outer:
            for (int d = 0; d <= depth; d++) {
                Block planeOrigin = d == 0 ? origin : origin.getRelative(face, d);
                for (int a = -half; a <= half; a++) {
                    for (int b = -half; b <= half; b++) {
                        if (d == 0 && a == 0 && b == 0) {
                            continue;
                        }
                        if (maxExtra > 0 && broken >= maxExtra) {
                            break outer;
                        }
                        Block next = offsetOnFace(planeOrigin, face, a, b);
                        if (!EfficiencyMining.canAoeBreak(
                                player, next, soft, config.efficiencyBedrockLevel())) {
                            continue;
                        }
                        if (!guard.tryConsume(lease, 1)) {
                            break outer;
                        }
                        player.breakBlock(next);
                        broken++;
                    }
                }
            }
        } finally {
            guard.release(lease);
        }
    }

    /**
     * Lease budget for Efficiency AoE: the configured extra-break cap when positive, otherwise
     * the loop's theoretical candidate count {@code (2*half+1)^2 * (depth+1) - 1} (origin
     * excluded), computed overflow-safely and floored at 1.
     */
    static int efficiencyBulkMaxBlocks(int maxExtra, int half, int depth) {
        if (maxExtra > 0) {
            return maxExtra;
        }
        long side = 2L * Math.max(0, half) + 1L;
        long planes = (long) Math.max(0, depth) + 1L;
        BigInteger theoretical =
                BigInteger.valueOf(side)
                        .multiply(BigInteger.valueOf(side))
                        .multiply(BigInteger.valueOf(planes))
                        .subtract(BigInteger.ONE);
        if (theoretical.signum() <= 0) {
            return 1;
        }
        if (theoretical.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
            return Integer.MAX_VALUE;
        }
        return Math.max(1, theoretical.intValue());
    }

    private static Block offsetOnFace(Block origin, BlockFace dig, int u, int v) {
        return switch (dig) {
            case EAST, WEST -> origin.getRelative(0, u, v);
            case UP, DOWN -> origin.getRelative(u, 0, v);
            default -> origin.getRelative(u, v, 0); // NORTH / SOUTH
        };
    }

    private void forceBreak(Player player, Block block) {
        if (FortuneRules.isAir(block.getType())) {
            return;
        }
        BulkMiningGuard guard = BulkMiningGuard.shared();
        BulkMiningGuard.AcquireResult acquired =
                guard.tryAcquire(
                        player.getUniqueId(),
                        "enchant_force_break:" + UUID.randomUUID(),
                        bulkGeneration.getAndIncrement(),
                        1,
                        Duration.ofSeconds(5));
        if (acquired.status() != BulkMiningGuard.AcquireStatus.ACQUIRED) {
            return;
        }
        BulkMiningGuard.Lease lease = acquired.lease();
        try {
            if (!guard.tryConsume(lease, 1)) {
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
        } finally {
            guard.release(lease);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreakSilk(BlockBreakEvent event) {
        if (ExternalMiningVisualCompatListener.isVeinminerChainEvent(event)) {
            return;
        }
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
        boolean hasDropsWithTool =
                !block.getDrops(player.getInventory().getItemInMainHand()).isEmpty();
        if (!SilkMining.isAllowedSilkBridgeBlock(
                type,
                block.getBlockData(),
                block.getState() instanceof TileState,
                hasDropsWithTool,
                type.getHardness())) {
            return;
        }
        event.setDropItems(false);
        event.setExpToDrop(0);
        block.getWorld()
                .dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), new ItemStack(type, 1));
    }

    /**
     * Soft-scaled chance to run overworld gacha chest ticket rolls (FuguGacha softdepend).
     * B-248 SILK: the authoritative {@code attemptId} is minted exactly once, only after every
     * gate and the existing silk probability have passed; non-proc breaks (cancelled events are
     * ignored, creative/spectator, re-entry, ineligible/placed blocks, silk &le; 0, failed rolls)
     * never reach FuguGacha. This handler is independent of {@link #onBreakSilk}.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSilkChestProc(BlockBreakEvent event) {
        if (ExternalMiningVisualCompatListener.isVeinminerChainEvent(event)) {
            return;
        }
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        boolean reentryActive =
                BulkMiningGuard.shared().currentLease(player.getUniqueId()).isPresent();
        boolean creativeOrSpectator =
                player.getGameMode() == GameMode.CREATIVE
                        || player.getGameMode() == GameMode.SPECTATOR;
        Block block = event.getBlock();
        boolean playerPlaced = placedBlocks != null && placedBlocks.isPlayerPlaced(block);
        boolean eligibleBlock =
                SilkMining.isEligibleChestProcBlock(
                        block.getType(), block.getBlockData(), playerPlaced);
        int silk =
                eligibleBlock
                        ? EnchantHands.mainOffSum(
                                player,
                                Enchantment.SILK_TOUCH,
                                config.softCap(Enchantment.SILK_TOUCH))
                        : 0;
        double chance = silk > 0 ? config.silkChestProcChance(silk) : 0.0;
        double roll = ThreadLocalRandom.current().nextDouble();
        if (!isSilkChestProcAttempt(
                true, reentryActive, creativeOrSpectator, eligibleBlock, silk, chance, roll)) {
            return;
        }
        mintSilkAttemptId(true)
                .ifPresent(
                        attemptId -> trySilkChestRoll(player, block.getLocation(), attemptId));
    }

    /**
     * Pure SILK proc gate: every eligibility condition plus the existing probability roll
     * ({@code roll < chance}, matching the legacy {@code nextDouble() >= chance} rejection).
     */
    static boolean isSilkChestProcAttempt(
            boolean enabled,
            boolean reentryActive,
            boolean creativeOrSpectator,
            boolean eligibleBlock,
            int silkLevel,
            double chance,
            double roll) {
        return enabled
                && !reentryActive
                && !creativeOrSpectator
                && eligibleBlock
                && silkLevel > 0
                && chance > 0.0
                && roll < chance;
    }

    /** One authoritative attempt id per proc; a non-proc mints nothing (never a fresh id). */
    static Optional<UUID> mintSilkAttemptId(boolean procPassed) {
        return procPassed ? Optional.of(UUID.randomUUID()) : Optional.empty();
    }

    private void trySilkChestRoll(Player player, org.bukkit.Location at, UUID attemptId) {
        org.bukkit.plugin.Plugin gacha =
                plugin.getServer().getPluginManager().getPlugin("FuguGacha");
        if (!(gacha instanceof dev.fugu.gacha.FuguGachaPlugin fg) || !gacha.isEnabled()) {
            return;
        }
        try {
            fg.trySilkChestRoll(player, at, attemptId);
        } catch (LinkageError ignored) {
            // Old FuguGacha without the id entry point: UNAVAILABLE. Never fall back to the
            // legacy no-id shim (it is refused as unavailable by design).
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDropFortune(BlockDropItemEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null
                || player.getGameMode() == GameMode.CREATIVE
                || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        BlockState brokenState = event.getBlockState();
        boolean playerPlaced = placedBlocks != null && placedBlocks.isPlayerPlaced(event.getBlock());
        if (!FortuneRules.canApplyBridgeFortune(
                brokenState.getType(), brokenState.getBlockData(), playerPlaced)) {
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
        var drops = event.getItems();
        if (drops.isEmpty()) {
            return;
        }
        boolean isAgeableCrop = brokenState.getBlockData() instanceof Ageable;
        List<Item> eligible = new ArrayList<>(drops.size());
        for (Item item : drops) {
            if (item == null) {
                continue;
            }
            if (FortuneRules.canMultiplyDrop(
                    brokenState.getType(), isAgeableCrop, item.getItemStack().getType())) {
                eligible.add(item);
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
            Item sample = eligible.get(idx);
            ItemStack template = sample.getItemStack();
            for (int chunk : stackChunkSizes(total, template.getMaxStackSize())) {
                ItemStack stack = template.clone();
                stack.setAmount(chunk);
                event.getBlock().getWorld().dropItemNaturally(sample.getLocation(), stack);
            }
        }
    }

    static List<Integer> stackChunkSizes(int total, int maxStackSize) {
        if (total <= 0) {
            return List.of();
        }
        int max = Math.max(1, maxStackSize);
        List<Integer> chunks = new ArrayList<>();
        int remaining = total;
        while (remaining > 0) {
            int chunk = Math.min(max, remaining);
            chunks.add(chunk);
            remaining -= chunk;
        }
        return chunks;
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
        var inv = event.getPlayer().getInventory();
        int remaining = amount;
        ItemStack main = inv.getItemInMainHand();
        int afterMain = tryMend(main, remaining);
        if (afterMain != remaining) {
            inv.setItemInMainHand(main);
            remaining = afterMain;
        }
        ItemStack off = inv.getItemInOffHand();
        int afterOff = tryMend(off, remaining);
        if (afterOff != remaining) {
            inv.setItemInOffHand(off);
            remaining = afterOff;
        }
        ItemStack[] armor = inv.getArmorContents();
        if (armor != null) {
            boolean armorChanged = false;
            for (ItemStack piece : armor) {
                int afterArmor = tryMend(piece, remaining);
                if (afterArmor != remaining) {
                    armorChanged = true;
                    remaining = afterArmor;
                }
            }
            if (armorChanged) {
                inv.setArmorContents(armor);
            }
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
        long[] step = computeMendStep(damage, xp, perXp);
        int repair = (int) Math.min(damage, step[0]);
        int usedXp = (int) Math.min(xp, step[1]);
        if (repair <= 0 || usedXp <= 0) {
            return xp;
        }
        damageable.setDamage(Math.max(0, damage - repair));
        stack.setItemMeta(meta);
        if (loreService != null) {
            loreService.refresh(stack);
        }
        return xp - usedXp;
    }

    static long[] computeMendStep(int damage, int xp, int perXp) {
        if (damage <= 0 || xp <= 0 || perXp <= 0) {
            return new long[] {0L, 0L};
        }
        long maxRepair = (long) xp * (long) perXp;
        long repaired = Math.min((long) damage, maxRepair);
        if (repaired <= 0L) {
            return new long[] {0L, 0L};
        }
        long xpSpent = Math.min((long) xp, (repaired + (long) perXp - 1L) / (long) perXp);
        xpSpent = Math.max(1L, xpSpent);
        return new long[] {repaired, xpSpent};
    }
}
