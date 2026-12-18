package dev.fugu.enchant;

import dev.fugu.api.skill.BulkMiningGuard;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Movement / environment armor enchants: Aqua Affinity (efficiency-like + tunnel), Soul Speed, Swift
 * Sneak, Frost Walker (+ Depth Strider, Respiration). Gear uses {@link EnchantHands#gearPowerSum}
 * (armor true−vanilla headroom + hands).
 */
public final class MovementEnchantListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyAqua;
    private final NamespacedKey keyAquaEff;
    private final NamespacedKey keySwift;
    private final NamespacedKey keySwiftMove;
    private final NamespacedKey keyDepth;
    private final NamespacedKey keyDepthWater;
    private final NamespacedKey keyResp;
    private final NamespacedKey keySoul;
    private final NamespacedKey keyFall;
    private final NamespacedKey keyBurn;
    private final NamespacedKey keyBlastKb;
    private final Map<UUID, Boolean> lastInWater = new ConcurrentHashMap<>();
    private final AtomicLong bulkGeneration = new AtomicLong(0L);
    private BukkitTask tickTask;

    public MovementEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyAqua = new NamespacedKey(plugin, "bridge_aqua_affinity");
        this.keyAquaEff = new NamespacedKey(plugin, "bridge_aqua_efficiency");
        this.keySwift = new NamespacedKey(plugin, "bridge_swift_sneak");
        this.keySwiftMove = new NamespacedKey(plugin, "swift_sneak_move_speed");
        this.keyDepth = new NamespacedKey(plugin, "bridge_depth_strider");
        this.keyDepthWater = new NamespacedKey(plugin, "depth_strider_water_speed");
        this.keyResp = new NamespacedKey(plugin, "bridge_respiration");
        this.keySoul = new NamespacedKey(plugin, "bridge_soul_speed");
        this.keyFall = new NamespacedKey(plugin, "bridge_feather_falling");
        this.keyBurn = new NamespacedKey(plugin, "bridge_fire_prot_burn");
        this.keyBlastKb = new NamespacedKey(plugin, "bridge_blast_kb");
    }

    public void start() {
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickOnline, 20L, 10L);
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            clearAll(player);
        }
        lastInWater.clear();
    }

    private void tickOnline() {
        if (!config.enabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshAttributes(player);
            refreshSoulSpeed(player);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshAll(event.getPlayer()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clearAll(event.getPlayer());
        BulkMiningGuard guard = BulkMiningGuard.shared();
        guard.currentLease(event.getPlayer().getUniqueId())
                .filter(lease -> lease.operationId().startsWith("enchant_"))
                .ifPresent(guard::release);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshAll(event.getPlayer()));
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent event) {
        refreshAll(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshAll(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshAll(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInv(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            Bukkit.getScheduler().runTask(plugin, () -> refreshAll(player));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        clearAll(event.getEntity());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getTo() == null) {
            return;
        }
        Player player = event.getPlayer();
        boolean inWater = player.isInWater();
        Boolean prevWater = lastInWater.put(player.getUniqueId(), inWater);
        boolean waterChanged = prevWater == null || prevWater != inWater;
        if (!event.hasChangedBlock() && !waterChanged) {
            return;
        }
        if (event.hasChangedBlock()) {
            refreshSoulSpeed(player);
            applyFrostWalker(player, event.getTo());
        }
        refreshAttributes(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleSneak(PlayerToggleSneakEvent event) {
        if (!config.enabled()) {
            return;
        }
        refreshSwiftSneakMove(event.getPlayer(), event.isSneaking());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAirChange(EntityAirChangeEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.getAmount() >= player.getRemainingAir()) {
            return;
        }
        int totalResp =
                totalGearLevel(
                        player,
                        Enchantment.RESPIRATION,
                        config.softCap(Enchantment.RESPIRATION));
        double skipChance = respirationExtraSkipChance(totalResp);
        if (skipChance > 0.0 && ThreadLocalRandom.current().nextDouble() < skipChance) {
            event.setCancelled(true);
        }
    }

    static double respirationExtraSkipChance(int totalResp) {
        if (totalResp <= 1024) {
            return 0.0;
        }
        return 1.0 - (1025.0 / (totalResp + 1.0));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAquaTunnel(BlockBreakEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (BulkMiningGuard.shared().currentLease(player.getUniqueId()).isPresent()) {
            return;
        }
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (!isEyeSubmerged(player)) {
            return;
        }
        int aqua =
                EnchantHands.gearPowerSum(
                        player, Enchantment.AQUA_AFFINITY, config.softCap(Enchantment.AQUA_AFFINITY));
        if (aqua <= 0) {
            return;
        }
        Block origin = event.getBlock();
        boolean instant =
                AquaMining.wouldInstantBreak(
                        player, origin, aqua, config.aquaMiningEfficiencyCap());
        int depth =
                Math.min(
                        AquaMining.tunnelDepth(aqua, instant, config.aquaTunnelLevelStep()),
                        config.aquaTunnelMaxBreaks());
        if (depth <= 0) {
            return;
        }
        BlockFace dig = digDirection(player, origin);
        if (dig == BlockFace.SELF) {
            return;
        }
        BulkMiningGuard guard = BulkMiningGuard.shared();
        BulkMiningGuard.AcquireResult acquired =
                guard.tryAcquire(
                        player.getUniqueId(),
                        "enchant_aqua_tunnel:" + UUID.randomUUID(),
                        bulkGeneration.getAndIncrement(),
                        depth,
                        Duration.ofSeconds(5));
        if (acquired.status() != BulkMiningGuard.AcquireStatus.ACQUIRED) {
            return;
        }
        BulkMiningGuard.Lease lease = acquired.lease();
        try {
            for (int i = 1; i <= depth; i++) {
                Block next = origin.getRelative(dig, i);
                if (!canAquaTunnelBreak(player, next)) {
                    break;
                }
                if (!guard.tryConsume(lease, 1)) {
                    break;
                }
                player.breakBlock(next);
            }
        } finally {
            guard.release(lease);
        }
    }

    private static BlockFace digDirection(Player player, Block origin) {
        var eye = player.getEyeLocation().toVector();
        var center = origin.getLocation().add(0.5, 0.5, 0.5).toVector();
        var delta = center.subtract(eye);
        double ax = Math.abs(delta.getX());
        double ay = Math.abs(delta.getY());
        double az = Math.abs(delta.getZ());
        if (ax >= ay && ax >= az) {
            return delta.getX() >= 0 ? BlockFace.EAST : BlockFace.WEST;
        }
        if (ay >= ax && ay >= az) {
            return delta.getY() >= 0 ? BlockFace.UP : BlockFace.DOWN;
        }
        return delta.getZ() >= 0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    private static boolean canAquaTunnelBreak(Player player, Block block) {
        Material type = block.getType();
        if (type.isAir() || type == Material.BEDROCK || type == Material.BARRIER) {
            return false;
        }
        if (type.getHardness() < 0.0f) {
            return false;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return true;
        }
        return !block.getDrops(player.getInventory().getItemInMainHand()).isEmpty()
                || type.getHardness() == 0.0f;
    }

    private static boolean isEyeSubmerged(Player player) {
        Material eye = player.getEyeLocation().getBlock().getType();
        return eye == Material.WATER || eye == Material.BUBBLE_COLUMN;
    }

    void refreshAll(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!config.enabled()) {
            clearAll(player);
            return;
        }
        refreshAttributes(player);
        refreshSoulSpeed(player);
    }

    private void refreshAttributes(Player player) {
        int aqua =
                EnchantHands.gearPowerSum(
                        player, Enchantment.AQUA_AFFINITY, config.softCap(Enchantment.AQUA_AFFINITY));
        int swift =
                EnchantHands.gearPowerSum(
                        player, Enchantment.SWIFT_SNEAK, config.softCap(Enchantment.SWIFT_SNEAK));
        int depth =
                EnchantHands.gearPowerSum(
                        player, Enchantment.DEPTH_STRIDER, config.softCap(Enchantment.DEPTH_STRIDER));
        int resp =
                EnchantHands.gearPowerSum(
                        player, Enchantment.RESPIRATION, config.softCap(Enchantment.RESPIRATION));

        setModifier(player, Attribute.SUBMERGED_MINING_SPEED, keyAqua, aqua > 0 ? 0.8 : 0.0);

        double aquaEff =
                aqua > 0 && isEyeSubmerged(player)
                        ? AquaMining.efficiencyLikeBonus(aqua, config.aquaMiningEfficiencyCap())
                        : 0.0;
        Attribute miningAttr = Attribute.MINING_EFFICIENCY;
        if (player.getAttribute(miningAttr) == null) {
            miningAttr = Attribute.BLOCK_BREAK_SPEED;
        }
        setModifier(player, miningAttr, keyAquaEff, aquaEff);

        setModifier(
                player,
                Attribute.SNEAKING_SPEED,
                keySwift,
                Math.min(1.0, config.swiftSneakSpeed(swift)));
        setModifier(
                player,
                Attribute.WATER_MOVEMENT_EFFICIENCY,
                keyDepth,
                Math.min(1.0, config.depthStriderEfficiency(depth)));
        setModifier(player, Attribute.OXYGEN_BONUS, keyResp, Math.min(1024.0, (double) resp));
        refreshDepthStriderWaterSpeed(player);
        refreshSwiftSneakMove(player, player.isSneaking());

        clearModifier(player, Attribute.FALL_DAMAGE_MULTIPLIER, keyFall);
        clearModifier(player, Attribute.BURNING_TIME, keyBurn);
        clearModifier(player, Attribute.EXPLOSION_KNOCKBACK_RESISTANCE, keyBlastKb);
    }

    private void refreshDepthStriderWaterSpeed(Player player) {
        int totalDepth =
                totalGearLevel(
                        player,
                        Enchantment.DEPTH_STRIDER,
                        config.softCap(Enchantment.DEPTH_STRIDER));
        double bonus =
                player.isInWater() ? config.depthStriderWaterSpeedBonus(totalDepth) : 0.0;
        lastInWater.put(player.getUniqueId(), player.isInWater());
        setModifier(
                player,
                Attribute.MOVEMENT_SPEED,
                keyDepthWater,
                bonus,
                AttributeModifier.Operation.ADD_SCALAR);
    }

    private void refreshSwiftSneakMove(Player player, boolean sneaking) {
        int totalSwift =
                totalGearLevel(
                        player,
                        Enchantment.SWIFT_SNEAK,
                        config.softCap(Enchantment.SWIFT_SNEAK));
        double bonus = sneaking ? config.swiftSneakBonusScalar(totalSwift) : 0.0;
        setModifier(
                player,
                Attribute.MOVEMENT_SPEED,
                keySwiftMove,
                bonus,
                AttributeModifier.Operation.ADD_SCALAR);
    }

    static int totalGearLevel(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        long sum = 0;
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            sum += EnchantHands.soft(EnchantLevels.level(armor, enchantment), softCap);
        }
        sum += EnchantHands.mainOffSum(player, enchantment, softCap);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    private void refreshSoulSpeed(Player player) {
        int soul =
                EnchantHands.gearPowerSum(
                        player, Enchantment.SOUL_SPEED, config.softCap(Enchantment.SOUL_SPEED));
        double amount = 0.0;
        if (soul > 0 && isOnSoulSpeedBlock(player)) {
            amount = config.soulSpeedScalar(soul);
        }
        setModifier(
                player,
                Attribute.MOVEMENT_SPEED,
                keySoul,
                amount,
                AttributeModifier.Operation.ADD_SCALAR);
    }

    private void applyFrostWalker(Player player, Location to) {
        if (player.getGameMode() == GameMode.SPECTATOR || player.isFlying() || player.isGliding()) {
            return;
        }
        if (!player.isOnGround()) {
            return;
        }
        if (player.isInWater() || player.isSwimming()) {
            return;
        }
        int frost =
                EnchantHands.gearPowerSum(
                        player, Enchantment.FROST_WALKER, config.softCap(Enchantment.FROST_WALKER));
        if (frost <= 0) {
            return;
        }
        int radius = config.frostWalkerRadius(frost);
        Block center = to.getBlock().getRelative(0, -1, 0);
        World world = center.getWorld();
        int cx = center.getX();
        int cz = center.getZ();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) {
                    continue;
                }
                if (!world.isChunkLoaded((cx + dx) >> 4, (cz + dz) >> 4)) {
                    continue;
                }
                Block b = center.getRelative(dx, 0, dz);
                if (!isFreezableWater(b)) {
                    continue;
                }
                Block above = b.getRelative(0, 1, 0);
                if (!above.getType().isAir()) {
                    continue;
                }
                BlockData data = Material.FROSTED_ICE.createBlockData();
                if (data instanceof Ageable ageable) {
                    ageable.setAge(0);
                }
                b.setBlockData(data, true);
            }
        }
    }

    private static boolean isFreezableWater(Block block) {
        Material type = block.getType();
        if (type != Material.WATER) {
            return false;
        }
        if (block.getBlockData() instanceof Levelled levelled) {
            return levelled.getLevel() == 0;
        }
        return true;
    }

    private static boolean isOnSoulSpeedBlock(Player player) {
        Location loc = player.getLocation();
        Block under = loc.clone().subtract(0.0, 0.05, 0.0).getBlock();
        Block feet = loc.getBlock().getRelative(0, -1, 0);
        return isSoul(under) || isSoul(feet);
    }

    private static boolean isSoul(Block block) {
        try {
            return Tag.SOUL_SPEED_BLOCKS.isTagged(block.getType());
        } catch (Throwable ignored) {
            Material m = block.getType();
            return m == Material.SOUL_SAND || m == Material.SOUL_SOIL;
        }
    }

    private void clearAll(Player player) {
        clearModifier(player, Attribute.SUBMERGED_MINING_SPEED, keyAqua);
        clearModifier(player, Attribute.MINING_EFFICIENCY, keyAquaEff);
        clearModifier(player, Attribute.BLOCK_BREAK_SPEED, keyAquaEff);
        clearModifier(player, Attribute.SNEAKING_SPEED, keySwift);
        clearModifier(player, Attribute.MOVEMENT_SPEED, keySwiftMove);
        clearModifier(player, Attribute.WATER_MOVEMENT_EFFICIENCY, keyDepth);
        clearModifier(player, Attribute.MOVEMENT_SPEED, keyDepthWater);
        clearModifier(player, Attribute.OXYGEN_BONUS, keyResp);
        clearModifier(player, Attribute.MOVEMENT_SPEED, keySoul);
        clearModifier(player, Attribute.FALL_DAMAGE_MULTIPLIER, keyFall);
        clearModifier(player, Attribute.BURNING_TIME, keyBurn);
        clearModifier(player, Attribute.EXPLOSION_KNOCKBACK_RESISTANCE, keyBlastKb);
        lastInWater.remove(player.getUniqueId());
    }

    private void setModifier(Player player, Attribute attribute, NamespacedKey key, double amount) {
        setModifier(player, attribute, key, amount, AttributeModifier.Operation.ADD_NUMBER);
    }

    private void setModifier(
            Player player,
            Attribute attribute,
            NamespacedKey key,
            double amount,
            AttributeModifier.Operation op) {
        AttributeInstance inst = player.getAttribute(attribute);
        if (inst == null) {
            return;
        }
        AttributeModifier existing = inst.getModifier(key);
        if (existing != null) {
            inst.removeModifier(existing);
        }
        if (amount == 0.0) {
            return;
        }
        inst.addModifier(new AttributeModifier(key, amount, op, EquipmentSlotGroup.ANY));
    }

    private void clearModifier(Player player, Attribute attribute, NamespacedKey key) {
        AttributeInstance inst = player.getAttribute(attribute);
        if (inst == null) {
            return;
        }
        AttributeModifier existing = inst.getModifier(key);
        if (existing != null) {
            inst.removeModifier(existing);
        }
    }
}
