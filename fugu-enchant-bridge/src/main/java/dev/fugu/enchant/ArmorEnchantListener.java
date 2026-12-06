package dev.fugu.enchant;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Protection-family (percentage reduction) + Thorns. Protection counts worn armor + hands +
 * consumed true levels, each soft-capped; the sum reaches full invincibility at
 * {@code protection-invincible-level} (default 2048). Thorns becomes a guaranteed kill only at its
 * soft-cap.
 */
public final class ArmorEnchantListener implements Listener {
    private static final ThreadLocal<Boolean> IN_THORNS = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    public ArmorEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        EntityDamageEvent.DamageCause cause = event.getCause();

        // Percentage reduction: total true Protection-family level / invincible level.
        int totalProtectionLevel = protectionLevelForCause(player, cause);
        double ratio = config.protectionReductionRatio(totalProtectionLevel);
        double reduced = reducedDamage(event.getDamage(), ratio);
        if (reduced != event.getDamage()) {
            event.setDamage(reduced);
        }

        int fireSoft =
                EnchantHands.gearPowerSum(
                        player, Enchantment.FIRE_PROTECTION, config.softCap(Enchantment.FIRE_PROTECTION));
        if (fireSoft > 0 && isFireCause(cause)) {
            int ticks = player.getFireTicks();
            if (ticks > 0) {
                int cut = config.fireBurnReduceTicks(fireSoft);
                player.setFireTicks(Math.max(0, ticks - cut));
            }
        }
        int blastSoft =
                EnchantHands.gearPowerSum(
                        player, Enchantment.BLAST_PROTECTION, config.softCap(Enchantment.BLAST_PROTECTION));
        if (blastSoft > 0 && isBlastCause(cause)) {
            double cut = config.blastKnockbackReduce(blastSoft);
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                Vector v = player.getVelocity();
                                double speed = v.length();
                                if (speed <= 1.0e-6) {
                                    return;
                                }
                                double next = Math.max(0.0, speed - cut);
                                if (next <= 1.0e-6) {
                                    player.setVelocity(new Vector(0, 0, 0));
                                } else {
                                    player.setVelocity(v.multiply(next / speed));
                                }
                            });
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        int fireSoft =
                EnchantHands.gearPowerSum(
                        player, Enchantment.FIRE_PROTECTION, config.softCap(Enchantment.FIRE_PROTECTION));
        if (fireSoft <= 0) {
            return;
        }
        int cut = config.fireBurnReduceTicks(fireSoft);
        float duration = event.getDuration();
        event.setDuration(Math.max(0.0f, duration - cut));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onThorns(EntityDamageByEntityEvent event) {
        if (!config.enabled() || IN_THORNS.get()) {
            return;
        }
        if (event.getCause() == EntityDamageEvent.DamageCause.THORNS) {
            return;
        }
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        if (!(event.getDamager() instanceof LivingEntity attacker)) {
            return;
        }
        int softCap = config.softCap(Enchantment.THORNS);
        int pieces = 0;
        int[] worn = new int[4];
        ItemStack[] armor = victim.getInventory().getArmorContents();
        for (int i = 0; i < worn.length; i++) {
            int trueLevel =
                    armor != null && i < armor.length
                            ? EnchantLevels.level(armor[i], Enchantment.THORNS)
                            : 0;
            worn[i] = trueLevel;
            if (EnchantHands.soft(trueLevel, softCap) > 0) {
                pieces++;
            }
        }
        // Hands/consumed count too, but main hand is ignored for Thorns (armor 4 + offhand + food).
        int offTrue =
                EnchantLevels.level(
                        victim.getInventory().getItemInOffHand(), Enchantment.THORNS);
        if (EnchantHands.soft(offTrue, softCap) > 0) {
            pieces++;
        }
        int consumedTrue = ConsumedEnchantStore.level(victim, Enchantment.THORNS);
        if (EnchantHands.soft(consumedTrue, softCap) > 0) {
            pieces++;
        }
        if (pieces <= 0) {
            return;
        }
        // True levels (NOT vanilla-store headroom): one Lv2048 piece must hit soft == softCap so
        // the Lv2048 instant-kill condition is reliable (2048, not 2048 - vanilla 3).
        int soft =
                EnchantHands.soft(
                        enchantTrueLevelTotal(worn, 0, offTrue, consumedTrue, softCap), softCap);
        onThorns(attacker, victim, event.getCause(), event.getFinalDamage(), soft, softCap, pieces);
    }

    /**
     * Handler body without Bukkit event/enchant-registry construction, so unit tests can drive the
     * real reflect path offline. The event handler above is the only production caller.
     */
    void onThorns(
            LivingEntity attacker,
            Entity victim,
            EntityDamageEvent.DamageCause cause,
            double incoming,
            int soft,
            int softCap,
            int pieces) {
        if (!config.enabled() || IN_THORNS.get()) {
            return;
        }
        if (cause == EntityDamageEvent.DamageCause.THORNS) {
            return;
        }
        if (attacker == null || pieces <= 0 || incoming <= 0.0) {
            return;
        }
        double chance = config.thornsProcChance(pieces);
        if (ThreadLocalRandom.current().nextDouble() >= chance) {
            return;
        }
        double reflect =
                computeThornsDamage(
                        soft,
                        softCap,
                        incoming,
                        attacker.getHealth(),
                        attacker.getAbsorptionAmount(),
                        config);
        if (reflect <= 0.0) {
            return;
        }
        IN_THORNS.set(Boolean.TRUE);
        try {
            attacker.damage(reflect, victim);
        } finally {
            IN_THORNS.set(Boolean.FALSE);
        }
    }

    /**
     * Reflect damage for one Thorns proc. At the soft-cap this is a guaranteed lethal hit; below
     * the cap it is clamped so the attacker always keeps at least 1 HP (never a sub-cap kill).
     */
    static double computeThornsDamage(
            int soft,
            int softCap,
            double incoming,
            double attackerHealth,
            double attackerAbsorption,
            EnchantBridgeConfig config) {
        if (config == null || incoming <= 0.0) {
            return 0.0;
        }
        double reflect = config.thornsReflectDamage(soft, softCap, incoming);
        if (config.thornsIsInstantKill(soft, softCap)) {
            double lethal =
                    Math.max(0.0, attackerHealth)
                            + Math.max(0.0, attackerAbsorption)
                            + 1000.0;
            return Math.max(reflect, lethal);
        }
        double effectiveHp =
                Math.max(0.0, attackerHealth) + Math.max(0.0, attackerAbsorption);
        double maxNonLethal = Math.max(0.0, effectiveHp - 1.0);
        return Math.min(reflect, maxNonLethal);
    }

    /**
     * Damage after percentage protection. {@code ratio >= 1.0} is full invincibility (0 damage);
     * otherwise the damage is scaled by {@code 1 - ratio}.
     */
    static double reducedDamage(double damage, double ratio) {
        double base = Math.max(0.0, damage);
        if (ratio <= 0.0) {
            return base;
        }
        if (ratio >= 1.0) {
            return 0.0;
        }
        return base * (1.0 - ratio);
    }

    /** Sum of the Protection-family true levels that apply to this damage cause. */
    int protectionLevelForCause(Player player, EntityDamageEvent.DamageCause cause) {
        long total = 0L;
        total += trueLevelTotal(player, Enchantment.PROTECTION);
        if (isFallCause(cause)) {
            total += trueLevelTotal(player, Enchantment.FEATHER_FALLING);
        }
        if (isFireCause(cause)) {
            total += trueLevelTotal(player, Enchantment.FIRE_PROTECTION);
        }
        if (isBlastCause(cause)) {
            total += trueLevelTotal(player, Enchantment.BLAST_PROTECTION);
        }
        if (isProjectileCause(cause)) {
            total += trueLevelTotal(player, Enchantment.PROJECTILE_PROTECTION);
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    /**
     * Worn armor (4) + main/off hand + consumed true levels for one enchant, each clamped by its
     * own soft-cap. Vanilla-store subtraction is intentionally NOT applied here: a Lv2048 piece
     * must reach the invincibility cap on its own.
     */
    int trueLevelTotal(Player player, Enchantment enchantment) {
        int softCap = config.softCap(enchantment);
        int[] worn = new int[4];
        ItemStack[] armor = player.getInventory().getArmorContents();
        for (int i = 0; i < worn.length; i++) {
            worn[i] =
                    armor != null && i < armor.length
                            ? EnchantLevels.level(armor[i], enchantment)
                            : 0;
        }
        int main = EnchantLevels.level(player.getInventory().getItemInMainHand(), enchantment);
        int off = EnchantLevels.level(player.getInventory().getItemInOffHand(), enchantment);
        int consumed = ConsumedEnchantStore.level(player, enchantment);
        return enchantTrueLevelTotal(worn, main, off, consumed, softCap);
    }

    /**
     * Pure helper for both listeners and tests: true-level sum of one enchant with every slot
     * clamped by {@code softCap}. The total is not capped across slots (a full set can exceed the
     * cap; ratio math saturates at 100%).
     */
    static int enchantTrueLevelTotal(
            int[] wornTrueLevels,
            int mainTrueLevel,
            int offTrueLevel,
            int consumedTrueLevel,
            int softCap) {
        long sum = 0L;
        if (wornTrueLevels != null) {
            for (int level : wornTrueLevels) {
                sum += EnchantHands.soft(level, softCap);
            }
        }
        sum += EnchantHands.soft(mainTrueLevel, softCap);
        sum += EnchantHands.soft(offTrueLevel, softCap);
        sum += EnchantHands.soft(consumedTrueLevel, softCap);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    static boolean isFallCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.FALL;
    }

    static boolean isFireCause(EntityDamageEvent.DamageCause cause) {
        return switch (cause) {
            case FIRE, FIRE_TICK, LAVA, HOT_FLOOR -> true;
            default -> {
                try {
                    yield cause == EntityDamageEvent.DamageCause.valueOf("CAMPFIRE");
                } catch (IllegalArgumentException ex) {
                    yield false;
                }
            }
        };
    }

    static boolean isBlastCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION;
    }

    static boolean isProjectileCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.PROJECTILE;
    }
}
