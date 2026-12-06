package dev.fugu.enchant;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Trident Loyalty (fast throw + fast return) / Channeling / Riptide from main×off bridge power.
 */
public final class TridentEnchantBridgeListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyLoyaltySoft;
    /**
     * Interact events that were already cancelled at LOWEST. Paper pre-cancels vanilla no-ops
     * (e.g. {@code RIGHT_CLICK_AIR}), so this flag separates a vanilla-origin cancellation from a
     * later protection/deny. Identity is correct: events are unique objects.
     */
    private final java.util.Set<PlayerInteractEvent> preCancelledInteracts =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    public TridentEnchantBridgeListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyLoyaltySoft = new NamespacedKey(plugin, "bridge_loyalty_soft");
    }

    public void start() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickLoyaltyReturn, 1L, 1L);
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
        if (player == null) {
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
    }

    /**
     * Record whether Paper already cancelled this interact before any plugin ran. Vanilla fires
     * {@code PlayerInteractEvent} cancelled when its own behaviour is "do nothing"; Riptide is
     * triggered by a separate vanilla path, so the flag does not mean "denied by a plugin".
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onRiptidePreCancel(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.isCancelled()) {
            preCancelledInteracts.add(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onRiptide(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        // Always consumed: only LOWEST added main-hand events, and leaving entries behind would
        // leak one object per interact.
        boolean preCancelled = preCancelledInteracts.remove(event);
        if (!config.enabled()) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        // A cancellation that was NOT there at LOWEST belongs to another plugin/protection layer.
        // Only the vanilla pre-cancellation may be handled anyway.
        if (!shouldHandleInteract(preCancelled, event.isCancelled())) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack main = player.getInventory().getItemInMainHand();
        if (main == null || main.getType() != Material.TRIDENT) {
            return;
        }
        int softCap = config.softCap(Enchantment.RIPTIDE);
        int mainRaw = EnchantLevels.level(main, Enchantment.RIPTIDE);
        int offRaw = EnchantLevels.level(player.getInventory().getItemInOffHand(), Enchantment.RIPTIDE);
        int soft = riptideSoftLevel(mainRaw, offRaw, softCap);
        boolean onCooldown = player.hasCooldown(Material.TRIDENT);
        boolean environmentOk = canRiptide(player);
        if (soft <= 0 || !environmentOk) {
            // Not a Riptide situation: leave vanilla throwing alone.
            return;
        }
        // Another plugin denying item use must not burn the cooldown either.
        if (event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        if (!canStartRiptide(onCooldown, environmentOk, soft)) {
            // Suppress vanilla's Riptide (which would bypass the 12.0 cap) but do not reset or
            // consume our cooldown.
            event.setCancelled(true);
            return;
        }
        Vector dir = player.getLocation().getDirection();
        if (dir.lengthSquared() < 1.0e-6) {
            event.setCancelled(true);
            return;
        }
        dir.normalize();
        double strength = config.riptideStrength(soft);
        if (strength <= 0.0) {
            event.setCancelled(true);
            return;
        }
        // Own the launch so the main-hand soft level scales (vanilla caps at LvIII).
        event.setCancelled(true);
        player.setVelocity(dir.multiply(strength));
        player.setFallDistance(0);
        player.setCooldown(Material.TRIDENT, config.riptideCooldownTicks());
    }

    /**
     * Two-stage cancellation gate. {@code preCancelled} is the state observed at LOWEST, before
     * any plugin ran. If the event is not cancelled now, handle it. If it is cancelled now, handle
     * it only when Paper had already cancelled it for vanilla reasons (no-op interact); a cancel
     * introduced later by another plugin is respected.
     */
    static boolean shouldHandleInteract(boolean preCancelled, boolean cancelledNow) {
        return !cancelledNow || preCancelled;
    }

    /**
     * Vanilla Riptide uses the main hand only; the off-hand level is intentionally ignored. The
     * parameter exists so the regression test can prove a high off-hand cannot contribute.
     */
    static int riptideSoftLevel(int mainRawLevel, int offRawLevel, int softCap) {
        return EnchantHands.soft(mainRawLevel, softCap);
    }

    /** Gate all launch conditions before cancelling the event or applying a cooldown. */
    static boolean canStartRiptide(boolean onCooldown, boolean environmentOk, int mainSoft) {
        return !onCooldown && environmentOk && mainSoft > 0;
    }

    private static boolean canRiptide(Player player) {
        if (player.isInWater() || player.isSwimming()) {
            return true;
        }
        World world = player.getWorld();
        return world.hasStorm() || world.isThundering();
    }
}
