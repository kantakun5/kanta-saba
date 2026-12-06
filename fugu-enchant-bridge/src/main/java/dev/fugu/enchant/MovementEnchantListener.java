package dev.fugu.enchant;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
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
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.plugin.java.JavaPlugin;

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
    private final NamespacedKey keyDepth;
    private final NamespacedKey keyResp;
    private final NamespacedKey keySoul;
    private final NamespacedKey keyFall;
    private final NamespacedKey keyBurn;
    private final NamespacedKey keyBlastKb;
    private final Set<UUID> aquaTunneling = ConcurrentHashMap.newKeySet();

    public MovementEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyAqua = new NamespacedKey(plugin, "bridge_aqua_affinity");
        this.keyAquaEff = new NamespacedKey(plugin, "bridge_aqua_efficiency");
        this.keySwift = new NamespacedKey(plugin, "bridge_swift_sneak");
        this.keyDepth = new NamespacedKey(plugin, "bridge_depth_strider");
        this.keyResp = new NamespacedKey(plugin, "bridge_respiration");
        this.keySoul = new NamespacedKey(plugin, "bridge_soul_speed");
        this.keyFall = new NamespacedKey(plugin, "bridge_feather_falling");
        this.keyBurn = new NamespacedKey(plugin, "bridge_fire_prot_burn");
        this.keyBlastKb = new NamespacedKey(plugin, "bridge_blast_kb");
    }

    public void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tickOnline, 20L, 10L);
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
        aquaTunneling.remove(event.getPlayer().getUniqueId());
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
        if (event.getTo() == null || !event.hasChangedBlock()) {
            return;
        }
        Player player = event.getPlayer();
        refreshSoulSpeed(player);
        refreshAttributes(player);
        applyFrostWalker(player, event.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAquaTunnel(BlockBreakEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (aquaTunneling.contains(player.getUniqueId())) {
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
        int depth = AquaMining.tunnelDepth(aqua, instant, config.aquaTunnelLevelStep());
        if (depth <= 0) {
            return;
        }
        BlockFace dig = digDirection(player, origin);
        if (dig == BlockFace.SELF) {
            return;
        }
        aquaTunneling.add(player.getUniqueId());
        try {
            for (int i = 1; i <= depth; i++) {
                Block next = origin.getRelative(dig, i);
                if (!canAquaTunnelBreak(player, next)) {
                    break;
                }
                player.breakBlock(next);
            }
        } finally {
            aquaTunneling.remove(player.getUniqueId());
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

        setModifier(player, Attribute.SNEAKING_SPEED, keySwift, config.swiftSneakSpeed(swift));
        setModifier(
                player,
                Attribute.WATER_MOVEMENT_EFFICIENCY,
                keyDepth,
                config.depthStriderEfficiency(depth));
        setModifier(player, Attribute.OXYGEN_BONUS, keyResp, (double) resp);

        clearModifier(player, Attribute.FALL_DAMAGE_MULTIPLIER, keyFall);
        clearModifier(player, Attribute.BURNING_TIME, keyBurn);
        clearModifier(player, Attribute.EXPLOSION_KNOCKBACK_RESISTANCE, keyBlastKb);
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
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) {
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

    /**
     * Total Frost Walker cap. Vanilla can form ice from saved Lv255 boots after the Bridge move
     * handler. The entity-form event is fired per created block, so cancel only new FROSTED_ICE
     * outside the same block-circle used by {@link #applyFrostWalker}. Existing ice is untouched.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFrostForm(EntityBlockFormEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getNewState().getType() != Material.FROSTED_ICE) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return; // armor stands/foxes keep vanilla behavior (not a Bridge target)
        }
        if (!hasFrostWalker(player)) {
            return;
        }
        Block block = event.getBlock();
        Block center = player.getLocation().getBlock().getRelative(0, -1, 0);
        if (block.getY() != center.getY()) {
            return;
        }
        if (isOutsideFrostRadius(
                block.getX() - center.getX(),
                block.getZ() - center.getZ(),
                config.frostWalkerRadiusCap())) {
            event.setCancelled(true);
        }
    }

    private boolean hasFrostWalker(Player player) {
        var boots = player.getInventory().getBoots();
        if (EnchantLevels.level(boots, Enchantment.FROST_WALKER) > 0) {
            return true;
        }
        return EnchantHands.gearPowerSum(
                        player,
                        Enchantment.FROST_WALKER,
                        config.softCap(Enchantment.FROST_WALKER))
                > 0;
    }

    /** Same block-coordinate circle as applyFrostWalker: dx² + dz² > radius². */
    static boolean isOutsideFrostRadius(int dx, int dz, int radius) {
        if (radius <= 0) {
            return true;
        }
        long r = (long) radius * (long) radius;
        long d = (long) dx * (long) dx + (long) dz * (long) dz;
        return d > r;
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
        clearModifier(player, Attribute.WATER_MOVEMENT_EFFICIENCY, keyDepth);
        clearModifier(player, Attribute.OXYGEN_BONUS, keyResp);
        clearModifier(player, Attribute.MOVEMENT_SPEED, keySoul);
        clearModifier(player, Attribute.FALL_DAMAGE_MULTIPLIER, keyFall);
        clearModifier(player, Attribute.BURNING_TIME, keyBurn);
        clearModifier(player, Attribute.EXPLOSION_KNOCKBACK_RESISTANCE, keyBlastKb);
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
