package dev.fugu.rpg;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Boss;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.projectiles.ProjectileSource;

/** Applies ATK01/02 + ATK08 crit + ATK09–11 contextual damage multipliers to PvE hits. */
public final class AttackEffectListener implements Listener {
    private final AttackTreeService attackTree;
    private final BooleanSupplier delegatedSupplier;

    public AttackEffectListener(AttackTreeService attackTree) {
        this(attackTree, () -> false);
    }

    public AttackEffectListener(AttackTreeService attackTree, BooleanSupplier delegatedSupplier) {
        this.attackTree = attackTree;
        this.delegatedSupplier = delegatedSupplier == null ? () -> false : delegatedSupplier;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim) || victim instanceof Player) {
            return;
        }
        Player attacker = resolvePlayerAttacker(event);
        if (attacker == null) {
            return;
        }
        boolean undead = isUndead(victim);
        boolean boss = isBossLike(victim);
        boolean night = isNight(victim.getWorld());
        boolean critical = event.isCritical();
        var unlocked = attackTree.unlocked(attacker.getUniqueId());
        double mult =
                effectiveMultiplier(
                        attacker.getUniqueId(), undead, boss, night, critical);
        if (mult <= 1.0d) {
            return;
        }
        double before = event.getDamage();
        double after = before * mult;
        event.setDamage(after);

        var at = victim.getLocation().add(0, victim.getHeight() * 0.6, 0);
        victim.getWorld().spawnParticle(Particle.CRIT, at, 12, 0.25, 0.35, 0.25, 0.12);
        victim.getWorld().spawnParticle(Particle.ENCHANTED_HIT, at, 8, 0.2, 0.3, 0.2, 0.0);
        if (critical && unlocked.contains("ATK08")) {
            victim.getWorld().spawnParticle(Particle.DAMAGE_INDICATOR, at, 6, 0.2, 0.25, 0.2, 0.0);
            attacker.playSound(
                    attacker.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 0.85f);
        } else {
            attacker.playSound(
                    attacker.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.7f, 1.15f);
        }

        double bonus = after - before;
        if (victim.getScoreboardTags().contains("fugu_hunt_boss")
                || victim.getScoreboardTags().contains("fugu_hunt_add")
                || victim.getScoreboardTags().contains("fugu_hunt_encounter")) {
            return;
        }
        String tags = contextTags(undead, boss, night, critical, unlocked);
        ActionBarOutbox.show("FuguRpg", attacker,
                Component.text(
                                String.format(
                                        Locale.ROOT,
                                        "ATK x%.2f  +%.1f  (%.1f→%.1f)%s",
                                        mult,
                                        bonus,
                                        before,
                                        after,
                                        tags))
                        .color(NamedTextColor.GOLD)
                        .decorate(TextDecoration.BOLD));
    }

    double effectiveMultiplier(
            UUID attackerId, boolean undead, boolean boss, boolean night, boolean critical) {
        if (delegatedSupplier.getAsBoolean()) {
            return 1.0d;
        }
        return attackTree.outgoingDamageMultiplier(attackerId, undead, boss, night, critical);
    }

    static boolean isUndead(LivingEntity victim) {
        EntityType t = victim.getType();
        return t == EntityType.ZOMBIE
                || t == EntityType.ZOMBIE_VILLAGER
                || t == EntityType.HUSK
                || t == EntityType.DROWNED
                || t == EntityType.SKELETON
                || t == EntityType.STRAY
                || t == EntityType.WITHER_SKELETON
                || t == EntityType.PHANTOM
                || t == EntityType.WITHER
                || t == EntityType.ZOGLIN
                || t == EntityType.SKELETON_HORSE
                || t == EntityType.ZOMBIE_HORSE
                || t == EntityType.BOGGED;
    }

    static boolean isBossLike(LivingEntity victim) {
        if (victim instanceof Boss) {
            return true;
        }
        EntityType t = victim.getType();
        if (t == EntityType.WARDEN
                || t == EntityType.ELDER_GUARDIAN
                || t == EntityType.RAVAGER
                || t == EntityType.WITHER
                || t == EntityType.ENDER_DRAGON) {
            return true;
        }
        if (victim.getScoreboardTags().contains("fugu_hunt_boss")
                || victim.getScoreboardTags().contains("boss")) {
            return true;
        }
        // ネームド（D-065）
        return victim.isCustomNameVisible() && victim.customName() != null;
    }

    static boolean isNight(World world) {
        if (world == null) {
            return false;
        }
        long t = world.getTime() % 24000L;
        return t >= 13000L && t < 23000L;
    }

    private static String contextTags(
            boolean undead,
            boolean boss,
            boolean night,
            boolean critical,
            java.util.Set<String> unlocked) {
        StringBuilder sb = new StringBuilder();
        if (critical && unlocked.contains("ATK08")) {
            sb.append(" [crit]");
        }
        if (boss && unlocked.contains("ATK09")) {
            sb.append(" [boss]");
        }
        if (night && unlocked.contains("ATK10")) {
            sb.append(" [night]");
        }
        if (undead && unlocked.contains("ATK11")) {
            sb.append(" [undead]");
        }
        return sb.toString();
    }

    private static Player resolvePlayerAttacker(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player) {
            return player;
        }
        if (event.getDamager() instanceof Projectile projectile) {
            ProjectileSource source = projectile.getShooter();
            if (source instanceof Player player) {
                return player;
            }
        }
        return null;
    }
}
