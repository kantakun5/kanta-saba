package dev.fugu.enchant;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Bow / crossbow / fishing enchants from main×off bridge power: Power, Punch, Flame, Infinity,
 * Piercing, Multishot, Quick Charge, Lure, Luck of the Sea.
 */
public final class RangedEnchantListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    /** One fan spawn per player per world tick (vanilla Multishot fires multiple shoot events). */
    private final Map<UUID, Long> multishotFanTick = new HashMap<>();

    public RangedEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    public void start() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickQuickCharge, 1L, 1L);
    }

    private void tickQuickCharge() {
        if (!config.enabled()) {
            return;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            ItemStack using = player.getItemInUse();
            if (using == null) {
                continue;
            }
            Material type = using.getType();
            if (type != Material.CROSSBOW && type != Material.BOW && type != Material.TRIDENT) {
                continue;
            }
            int softCap = config.softCap(Enchantment.QUICK_CHARGE);
            int soft =
                    EnchantHands.mainOffProduct(player, Enchantment.QUICK_CHARGE, softCap);
            if (soft <= 0) {
                continue;
            }
            int chargeTicks = config.quickChargeTicks(soft, softCap, type);
            int remaining = player.getItemUseRemainingTime();
            if (remaining > chargeTicks) {
                trySetUseRemaining(player, chargeTicks);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShoot(EntityShootBowEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (!(event.getProjectile() instanceof AbstractArrow arrow)) {
            return;
        }
        ItemStack bow = event.getBow();

        int powerCombined = EnchantHands.mainOffProduct(player, Enchantment.POWER, config.softCap(Enchantment.POWER));
        int punchCombined = EnchantHands.mainOffProduct(player, Enchantment.PUNCH, config.softCap(Enchantment.PUNCH));
        int flameCombined = EnchantHands.mainOffProduct(player, Enchantment.FLAME, config.softCap(Enchantment.FLAME));
        int pierceCombined = EnchantHands.mainOffProduct(player, Enchantment.PIERCING, config.softCap(Enchantment.PIERCING));
        int multiCombined =
                EnchantHands.mainOffProduct(
                        player, Enchantment.MULTISHOT, config.softCap(Enchantment.MULTISHOT));
        int infinityCombined =
                EnchantHands.mainOffProduct(
                        player, Enchantment.INFINITY, config.softCap(Enchantment.INFINITY));

        int multiMain =
                EnchantHands.soft(
                        EnchantLevels.level(bow, Enchantment.MULTISHOT),
                        config.softCap(Enchantment.MULTISHOT));

        // Same as Sharpness: +0.5×soft + 0.5 (main×off product, soft-capped).
        if (powerCombined > 0) {
            arrow.setDamage(
                    arrow.getDamage()
                            + config.clampBonusDamage(0.5 * powerCombined + 0.5));
        }

        // Punch: suppress vanilla arrow KB; apply Knockback-same velocity on hit.
        if (punchCombined > 0) {
            arrow.setKnockbackStrength(0);
        }

        // Flame: same as Fire Aspect — 80 × soft ticks (fire-ticks-cap shared).
        if (flameCombined > 0) {
            int ticks = config.clampFireTicks(80L * flameCombined);
            arrow.setFireTicks(Math.max(arrow.getFireTicks(), ticks));
            // Vanilla may overwrite the arrow's fire after this event; cap the final total next
            // tick. The arrow is new, so there is no pre-existing fire to preserve.
            plugin.getServer()
                    .getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (arrow.isValid()) {
                                    arrow.setFireTicks(
                                            CombatEnchantListener.capAttackFireTicks(
                                                    arrow.getFireTicks(),
                                                    0,
                                                    config.fireTicksCap()));
                                }
                            });
        }

        // Piercing: scales to piercing-meters-at-max (16) at soft-cap — bows and crossbows.
        double pierceMeters = config.piercingMeters(pierceCombined);
        int pierceLv = PiercingBridge.entityPierceLevel(pierceMeters);
        if (pierceLv > 0) {
            arrow.setPierceLevel(pierceLv);
        }

        if (infinityCombined > 0
                && bow != null
                && bow.getType() == Material.BOW
                && player.getGameMode() != GameMode.CREATIVE) {
            event.setConsumeItem(false);
            plugin.getServer().getScheduler().runTask(plugin, player::updateInventory);
        }

        // Multishot: soft→ up to 64 arrows on bow or crossbow (fan).
        if (multiCombined > 0
                && bow != null
                && (bow.getType() == Material.BOW || bow.getType() == Material.CROSSBOW)) {
            long tick = player.getWorld().getFullTime();
            Long prev = multishotFanTick.put(player.getUniqueId(), tick);
            if (prev != null && prev == tick) {
                return;
            }
            int total = config.multishotTotalArrows(multiCombined);
            // Vanilla Multishot already contributes 2 side arrows when the weapon has it.
            int vanillaSides = multiMain > 0 ? 2 : 0;
            int extras = Math.max(0, total - 1 - vanillaSides);
            spawnFanArrows(player, arrow, extras);
        }
    }

    /** Punch uses the same push formula as melee Knockback: 0.4 × soft. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPunchHit(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getDamager() instanceof AbstractArrow arrow)) {
            return;
        }
        if (!(arrow.getShooter() instanceof Player player)) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        int punch =
                EnchantHands.mainOffProduct(
                        player, Enchantment.PUNCH, config.softCap(Enchantment.PUNCH));
        if (punch <= 0) {
            return;
        }
        Vector dir =
                victim.getLocation().toVector().subtract(player.getLocation().toVector());
        if (dir.lengthSquared() <= 1.0e-6) {
            dir = arrow.getVelocity().clone();
        }
        if (dir.lengthSquared() <= 1.0e-6) {
            return;
        }
        dir.normalize();
        double strength = config.clampKnockback(0.4 * punch);
        victim.setVelocity(victim.getVelocity().add(dir.multiply(strength).setY(0.1)));
    }

    private static void spawnFanArrows(Player player, AbstractArrow primary, int extras) {
        if (extras <= 0) {
            return;
        }
        Vector vel = primary.getVelocity();
        if (vel.lengthSquared() < 1.0e-6) {
            return;
        }
        double speed = vel.length();
        Vector forward = vel.clone().normalize();
        Vector up = new Vector(0, 1, 0);
        Vector right = forward.clone().crossProduct(up);
        if (right.lengthSquared() < 1.0e-6) {
            right = forward.clone().crossProduct(new Vector(1, 0, 0));
        }
        right.normalize();
        Vector trueUp = right.clone().crossProduct(forward).normalize();
        // Widen fan with count (cap ~70° half-angle).
        double halfDeg = Math.min(70.0, 8.0 + extras * 0.9);
        for (int i = 0; i < extras; i++) {
            double t = extras == 1 ? 0.0 : (i / (double) (extras - 1)) * 2.0 - 1.0; // -1..1
            double rad = Math.toRadians(halfDeg * t);
            Vector dir =
                    forward
                            .clone()
                            .multiply(Math.cos(rad))
                            .add(right.clone().multiply(Math.sin(rad)));
            // slight vertical ripple so dense fans don't fully overlap
            if (extras > 8) {
                double pitch = Math.toRadians(3.0 * Math.sin(i * 1.7));
                dir.add(trueUp.clone().multiply(Math.sin(pitch)));
            }
            if (dir.lengthSquared() < 1.0e-6) {
                continue;
            }
            dir.normalize().multiply(speed);
            spawnClone(player, primary, dir);
        }
    }

    private static void spawnClone(Player player, AbstractArrow primary, Vector velocity) {
        Projectile spawned =
                player.launchProjectile(Arrow.class, velocity);
        if (!(spawned instanceof AbstractArrow clone)) {
            spawned.remove();
            return;
        }
        clone.setDamage(primary.getDamage());
        clone.setPierceLevel(primary.getPierceLevel());
        clone.setFireTicks(primary.getFireTicks());
        clone.setKnockbackStrength(primary.getKnockbackStrength());
        clone.setCritical(primary.isCritical());
        clone.setShooter(player);
        clone.setPickupStatus(AbstractArrow.PickupStatus.CREATIVE_ONLY);
        clone.setShotFromCrossbow(primary.isShotFromCrossbow());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();

        if (event.getHook() instanceof FishHook hook) {
            applyLureToHook(player, hook, event.getState());
        }

        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
            return;
        }
        int softCap = config.softCap(Enchantment.LUCK_OF_THE_SEA);
        int soft =
                EnchantHands.mainOffProduct(player, Enchantment.LUCK_OF_THE_SEA, softCap);
        if (soft <= 0) {
            return;
        }
        if (!(event.getCaught() instanceof Item item)) {
            return;
        }
        int extras = config.luckOfTheSeaExtraItems(soft);
        if (extras <= 0) {
            return;
        }
        ItemStack sample = item.getItemStack();
        for (int i = 0; i < extras; i++) {
            ItemStack bonus = sample.clone();
            bonus.setAmount(1);
            item.getWorld().dropItemNaturally(item.getLocation(), bonus);
        }
    }

    private void applyLureToHook(Player player, FishHook hook, PlayerFishEvent.State state) {
        int softCap = config.softCap(Enchantment.LURE);
        int soft = LureScaling.effectiveSoft(player, softCap);
        if (soft <= 0) {
            return;
        }
        switch (state) {
            case FISHING, LURED, BITE -> LureFishHook.apply(hook, config, soft, softCap);
            case CAUGHT_FISH, CAUGHT_ENTITY -> Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (hook.isValid() && !hook.isDead()) {
                                    LureFishHook.apply(hook, config, soft, softCap);
                                }
                            });
            default -> {}
        }
    }

    private static void trySetUseRemaining(Player player, int ticks) {
        try {
            player.getClass().getMethod("setActiveItemRemaining", int.class).invoke(player, ticks);
            return;
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            player.getClass()
                    .getMethod("setItemUseRemainingTime", int.class)
                    .invoke(player, ticks);
        } catch (Throwable ignored) {
            // Paper version without setter — QC bridge is best-effort.
        }
    }
}
