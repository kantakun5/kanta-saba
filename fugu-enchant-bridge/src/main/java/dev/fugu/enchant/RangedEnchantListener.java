package dev.fugu.enchant;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Bow / crossbow / fishing enchants from main×off bridge power: Power, Punch, Flame, Infinity,
 * Piercing, Multishot, Quick Charge, Lure, Luck of the Sea.
 */
public final class RangedEnchantListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyFlameFireTicks;
    /** One fan spawn per player per world tick (vanilla Multishot fires multiple shoot events). */
    private final Map<UUID, Long> multishotFanTick = new HashMap<>();
    /** Real elapsed draw ticks per player to avoid compounding setActiveItemRemainingTime feedback. */
    private final Map<UUID, ActiveChargeState> activeCharges = new HashMap<>();
    private BukkitTask quickChargeTask;

    public RangedEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyFlameFireTicks = new NamespacedKey(plugin, "flame_fire_ticks");
    }

    /**
     * Records consumed bow/crossbow/fishing-rod right-clicks into the shared input history so
     * same-tick consumers (e.g. BetterMending) can exclude this input. Recording only — this
     * handler never cancels or alters the event.
     */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onInteractClaim(PlayerInteractEvent event) {
        if (!config.enabled() || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack main = event.getPlayer().getInventory().getItemInMainHand();
        if (main == null
                || (main.getType() != Material.BOW
                        && main.getType() != Material.CROSSBOW
                        && main.getType() != Material.FISHING_ROD)) {
            return;
        }
        try {
            long tick = org.bukkit.Bukkit.getCurrentTick();
            if (action == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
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

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        multishotFanTick.remove(id);
        activeCharges.remove(id);
    }

    public void start() {
        quickChargeTask =
                plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickQuickCharge, 1L, 1L);
    }

    public void stop() {
        if (quickChargeTask != null) {
            quickChargeTask.cancel();
            quickChargeTask = null;
        }
        multishotFanTick.clear();
        activeCharges.clear();
    }

    private void tickQuickCharge() {
        if (!config.enabled()) {
            return;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            if (!player.hasActiveItem()) {
                activeCharges.remove(id);
                continue;
            }
            ItemStack using = player.getActiveItem();
            if (using == null || using.getType().isAir()) {
                activeCharges.remove(id);
                continue;
            }
            Material type = using.getType();
            if (type != Material.CROSSBOW && type != Material.BOW && type != Material.TRIDENT) {
                activeCharges.remove(id);
                continue;
            }
            int softCap = config.softCap(Enchantment.QUICK_CHARGE);
            int soft =
                    EnchantHands.mainOffProduct(player, Enchantment.QUICK_CHARGE, softCap);
            if (soft <= 0) {
                activeCharges.remove(id);
                continue;
            }
            EquipmentSlot hand = player.getActiveItemHand();
            int remaining = player.getActiveItemRemainingTime();
            int used = player.getActiveItemUsedTime();
            int maxDuration = remaining + used;
            if (maxDuration <= 0) {
                activeCharges.remove(id);
                continue;
            }
            int chargeTicks = config.quickChargeTicks(soft, softCap, type);
            int readyTicks = vanillaReadyTicks(type);
            ActiveChargeState state =
                    advanceChargeState(activeCharges.get(id), hand, type, maxDuration, remaining);
            activeCharges.put(id, state);
            int nextRemaining =
                    computeQuickChargeRemaining(
                            maxDuration, state.realElapsedTicks, readyTicks, chargeTicks);
            if (nextRemaining < remaining && nextRemaining >= 1 && nextRemaining <= maxDuration) {
                player.setActiveItemRemainingTime(nextRemaining);
                state.lastSetRemaining = nextRemaining;
            } else {
                state.lastSetRemaining = remaining;
            }
        }
    }

    static final class ActiveChargeState {
        final EquipmentSlot hand;
        final Material type;
        final int maxDuration;
        int realElapsedTicks;
        int lastSetRemaining;

        ActiveChargeState(
                EquipmentSlot hand,
                Material type,
                int maxDuration,
                int realElapsedTicks,
                int lastSetRemaining) {
            this.hand = hand;
            this.type = type;
            this.maxDuration = maxDuration;
            this.realElapsedTicks = realElapsedTicks;
            this.lastSetRemaining = lastSetRemaining;
        }
    }

    static ActiveChargeState advanceChargeState(
            ActiveChargeState prev,
            EquipmentSlot hand,
            Material type,
            int maxDuration,
            int remaining) {
        if (prev == null
                || prev.hand != hand
                || prev.type != type
                || prev.maxDuration != maxDuration
                || remaining > prev.lastSetRemaining) {
            int initialElapsed = Math.max(1, Math.min(1, maxDuration - remaining));
            return new ActiveChargeState(hand, type, maxDuration, initialElapsed, remaining);
        }
        prev.realElapsedTicks++;
        return prev;
    }

    static int vanillaReadyTicks(Material type) {
        return switch (type) {
            case BOW -> 20;
            case CROSSBOW -> 25;
            case TRIDENT -> 10;
            default -> 20;
        };
    }

    static int computeQuickChargeRemaining(
            int maxDuration,
            int realElapsedTicks,
            int vanillaReadyTicks,
            int targetChargeTicks) {
        if (maxDuration <= 0 || targetChargeTicks >= vanillaReadyTicks || realElapsedTicks <= 0) {
            return maxDuration;
        }
        int desiredUsed =
                (int)
                        Math.min(
                                (long) vanillaReadyTicks,
                                (long)
                                        Math.ceil(
                                                (double) realElapsedTicks
                                                        * vanillaReadyTicks
                                                        / Math.max(1, targetChargeTicks)));
        return Math.max(1, maxDuration - desiredUsed);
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
            int ticks = config.clampFireTicks((int) Math.min(Integer.MAX_VALUE, 80L * flameCombined));
            arrow.setFireTicks(Math.max(arrow.getFireTicks(), ticks));
            if (ticks > 0) {
                arrow.getPersistentDataContainer()
                        .set(keyFlameFireTicks, PersistentDataType.INTEGER, ticks);
            }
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

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFlameCombust(EntityCombustByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getCombuster() instanceof AbstractArrow arrow)) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim)
                || victim.getType() == EntityType.ENDERMAN) {
            return;
        }
        Integer flameTicks =
                arrow.getPersistentDataContainer()
                        .get(keyFlameFireTicks, PersistentDataType.INTEGER);
        if (flameTicks == null || flameTicks <= 0) {
            return;
        }
        float seconds = flameTicks / 20.0f;
        if (seconds > event.getDuration()) {
            event.setDuration(seconds);
        }
    }

    private void spawnFanArrows(Player player, AbstractArrow primary, int extras) {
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

    private void spawnClone(Player player, AbstractArrow primary, Vector velocity) {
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
        Integer flameTicks =
                primary.getPersistentDataContainer()
                        .get(keyFlameFireTicks, PersistentDataType.INTEGER);
        if (flameTicks != null && flameTicks > 0) {
            clone.getPersistentDataContainer()
                    .set(keyFlameFireTicks, PersistentDataType.INTEGER, flameTicks);
        }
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
}
