package dev.fugu.enchant;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Trident Loyalty (fast throw + fast return) / Channeling / Riptide from main×off bridge power.
 */
public final class TridentEnchantBridgeListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyLoyaltySoft;
    private BukkitTask loyaltyTask;

    public TridentEnchantBridgeListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyLoyaltySoft = new NamespacedKey(plugin, "bridge_loyalty_soft");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        CombatReentryGuard.clear(event.getPlayer().getUniqueId());
    }

    public void start() {
        loyaltyTask =
                plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickLoyaltyReturn, 1L, 1L);
    }

    public void stop() {
        if (loyaltyTask != null) {
            loyaltyTask.cancel();
            loyaltyTask = null;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpawn(EntitySpawnEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Trident trident)) {
            return;
        }
        if (!(trident.getShooter() instanceof Player player)) {
            return;
        }
        int softCap = config.softCap(Enchantment.LOYALTY);
        int soft = EnchantHands.mainOffProduct(player, Enchantment.LOYALTY, softCap);
        if (soft <= 0) {
            return;
        }
        trident.getPersistentDataContainer().set(keyLoyaltySoft, PersistentDataType.INTEGER, soft);
        // Max API loyalty for fastest vanilla return path, plus our pull tick.
        trident.setLoyaltyLevel(127);
        double mult = config.loyaltyThrowSpeedMultiplier(soft, softCap);
        Vector vel = trident.getVelocity();
        if (vel.lengthSquared() > 1.0e-6 && mult > 1.0) {
            trident.setVelocity(vel.multiply(mult));
        }
    }

    private void tickLoyaltyReturn() {
        if (!config.enabled()) {
            return;
        }
        for (World world : plugin.getServer().getWorlds()) {
            for (Trident trident : world.getEntitiesByClass(Trident.class)) {
                Integer softBox =
                        trident.getPersistentDataContainer()
                                .get(keyLoyaltySoft, PersistentDataType.INTEGER);
                if (softBox == null || softBox <= 0) {
                    continue;
                }
                if (!(trident.getShooter() instanceof Player player) || !player.isOnline()) {
                    continue;
                }
                // After it has stopped flying outbound (hit block/entity or slowed), yank home.
                if (!shouldYankHome(trident)) {
                    continue;
                }
                int softCap = config.softCap(Enchantment.LOYALTY);
                double speed = config.loyaltyReturnSpeed(softBox, softCap);
                Location eye = player.getEyeLocation();
                Vector to = eye.toVector().subtract(trident.getLocation().toVector());
                double dist = to.length();
                if (dist < 1.25) {
                    // Close enough — force pickup-like return by flinging into player.
                    trident.setVelocity(to.multiply(2.0));
                    continue;
                }
                // Cap per-tick travel so we don't overshoot wildly through the world.
                double step = Math.min(speed, dist);
                trident.setVelocity(to.normalize().multiply(step));
            }
        }
    }

    private static boolean shouldYankHome(Trident trident) {
        // Dealt damage / stuck in ground → returning. Also yank after a short flight so high soft
        // feels instantly loyal.
        if (trident.isInBlock()) {
            return true;
        }
        try {
            if (trident.hasDealtDamage()) {
                return true;
            }
        } catch (Throwable ignored) {
            // older API
        }
        Vector vel = trident.getVelocity();
        // Slowed down outbound throw
        if (vel.lengthSquared() < 0.04 && trident.getTicksLived() > 4) {
            return true;
        }
        // Soft-cap-tier soft always yanks after a few ticks of flight
        return trident.getTicksLived() > 8;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChanneling(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof org.bukkit.entity.LivingEntity victim)) {
            return;
        }
        Player player = null;
        if (event.getDamager() instanceof Trident trident
                && trident.getShooter() instanceof Player shooter) {
            player = shooter;
        } else if (event.getDamager() instanceof Player p) {
            ItemStack main = p.getInventory().getItemInMainHand();
            if (main != null && main.getType() == Material.TRIDENT) {
                player = p;
            }
        }
        if (player == null || CombatReentryGuard.isActive(player.getUniqueId())) {
            return;
        }
        World world = victim.getWorld();
        if (!world.isThundering()) {
            return;
        }
        int softCap = config.softCap(Enchantment.CHANNELING);
        int soft = EnchantHands.mainOffProduct(player, Enchantment.CHANNELING, softCap);
        if (soft <= 0) {
            return;
        }
        Location loc = victim.getLocation();
        // Soften sky gate: allow if open sky OR soft is high enough that Bridge owns the strike.
        if (world.getHighestBlockYAt(loc) > loc.getBlockY() + 1 && soft < softCap / 4) {
            return;
        }
        int bolts = config.channelingBolts(soft);
        strikeGuaranteed(world, victim, player, bolts);
    }

    /**
     * Strike lightning on the victim's feet {@code bolts} times and apply direct lightning-like
     * damage so the mob always takes the hits.
     */
    private void strikeGuaranteed(
            World world,
            org.bukkit.entity.LivingEntity victim,
            Player source,
            int bolts) {
        if (bolts <= 0 || victim.isDead() || !victim.isValid()) {
            return;
        }
        if (!CombatReentryGuard.tryEnter(source.getUniqueId())) {
            return;
        }
        try {
            Location base = victim.getLocation();
            for (int i = 0; i < bolts; i++) {
                Location at = base.clone();
                if (bolts > 1) {
                    // Tiny jitter so stacked bolts render; still on the mob.
                    at.add((i % 3) * 0.05, 0, ((i / 3) % 3) * 0.05);
                }
                world.strikeLightning(at);
            }
            // Guarantee: vanilla lightning can miss/absorb; force damage on the target.
            double perBolt = 5.0; // vanilla-ish lightning hit
            double total = config.clampBonusDamage(perBolt * bolts);
            if (total > 0.05 && victim.isValid() && !victim.isDead()) {
                victim.damage(total, source);
                victim.setFireTicks(Math.max(victim.getFireTicks(), 100));
            }
        } finally {
            CombatReentryGuard.exit(source.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRiptide(PlayerInteractEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack main = player.getInventory().getItemInMainHand();
        if (main == null || main.getType() != Material.TRIDENT) {
            return;
        }
        int softCap = config.softCap(Enchantment.RIPTIDE);
        int soft = EnchantHands.mainOffProduct(player, Enchantment.RIPTIDE, softCap);
        if (soft <= 0) {
            return;
        }
        if (!canRiptide(player)) {
            return;
        }
        claimRiptideInteract(event);
        // Own the launch so soft scales (vanilla Riptide caps ~Lv3).
        event.setCancelled(true);
        Vector dir = player.getLocation().getDirection();
        if (dir.lengthSquared() < 1.0e-6) {
            return;
        }
        dir.normalize();
        double strength = config.riptideStrength(soft);
        player.setVelocity(dir.multiply(strength));
        player.setFallDistance(0);
    }

    /** Records the consumed riptide right-click in the shared input history (LinkageError-isolated). */
    private void claimRiptideInteract(PlayerInteractEvent event) {
        try {
            long tick = org.bukkit.Bukkit.getCurrentTick();
            if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
                EnchantInputClaimAdapter.claimRightClickBlock(
                        event.getPlayer().getUniqueId(),
                        tick,
                        event.getClickedBlock().getWorld().getUID(),
                        event.getClickedBlock().getX(),
                        event.getClickedBlock().getY(),
                        event.getClickedBlock().getZ(),
                        "FuguEnchantBridge");
            } else {
                EnchantInputClaimAdapter.claimRightClickAir(
                        event.getPlayer().getUniqueId(), tick, "FuguEnchantBridge");
            }
        } catch (LinkageError ignored) {
            // core-api unavailable: history recording is best-effort
        }
    }

    private static boolean canRiptide(Player player) {
        if (player.isInWater() || player.isSwimming()) {
            return true;
        }
        World world = player.getWorld();
        return world.hasStorm() || world.isThundering();
    }
}
