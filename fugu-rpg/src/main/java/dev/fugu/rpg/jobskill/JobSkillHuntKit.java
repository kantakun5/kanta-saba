package dev.fugu.rpg.jobskill;

import dev.fugu.rpg.hunt.HuntSpawner;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Hunt-only gatherer skills: no solid blocks (D-073). */
public final class JobSkillHuntKit {
    private JobSkillHuntKit() {}

    public static void cleave(Player caster) {
        Location origin = caster.getLocation();
        Vector dir = origin.getDirection().setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            dir = new Vector(0, 0, 1);
        }
        dir.normalize();
        caster.getWorld().playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, 0.85f);
        caster.getWorld().spawnParticle(Particle.SWEEP_ATTACK, origin.clone().add(dir.clone().multiply(2)).add(0, 1, 0), 8, 1.2, 0.3, 1.2, 0);
        double range = 10.0;
        double cosMin = Math.cos(Math.toRadians(55));
        for (Entity e : caster.getNearbyEntities(range, 4, range)) {
            if (!huntFoe(e) || !(e instanceof LivingEntity living)) {
                continue;
            }
            Vector to = living.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (to.lengthSquared() < 1.0e-4) {
                continue;
            }
            if (dir.dot(to.normalize()) < cosMin) {
                continue;
            }
            living.damage(5.0, caster);
            living.setVelocity(living.getVelocity().add(to.normalize().multiply(0.85).setY(0.28)));
        }
    }

    public static void weakPoint(Player caster, JobSkillWeakPointListener marks) {
        LivingEntity target = findMarkTarget(caster);
        if (target == null) {
            caster.sendMessage("§c[JobSkill] 急所の対象がいない");
            return;
        }
        marks.mark(target);
        caster.getWorld().playSound(target.getLocation(), Sound.BLOCK_ANVIL_PLACE, 0.7f, 1.4f);
        caster.sendMessage("§e[JobSkill] 急所 → " + target.getName());
    }

    public static void undercut(Plugin plugin, Player caster) {
        Location origin = caster.getLocation();
        caster.getWorld().playSound(origin, Sound.BLOCK_GRAVEL_BREAK, 1.0f, 0.6f);
        caster.getWorld().spawnParticle(Particle.CLOUD, origin.clone().add(0, 0.2, 0), 28, 2.0, 0.2, 2.0, 0.02);
        Set<UUID> rooted = new HashSet<>();
        for (Entity e : origin.getWorld().getNearbyEntities(origin, 8, 4, 8)) {
            if (huntFoe(e) && e instanceof LivingEntity living) {
                living.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 8 * 20, 3, false, true, true));
                rooted.add(living.getUniqueId());
            }
        }
        org.bukkit.scheduler.BukkitTask[] holder = new org.bukkit.scheduler.BukkitTask[1];
        holder[0] =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    for (UUID id : rooted) {
                                        Entity e = Bukkit.getEntity(id);
                                        if (e instanceof LivingEntity living && !living.isDead()) {
                                            Vector v = living.getVelocity();
                                            if (v.getY() > 0.04) {
                                                living.setVelocity(v.setY(0));
                                            }
                                        }
                                    }
                                },
                                0L,
                                2L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> holder[0].cancel(), 8 * 20L);
    }

    public static void brace(Player caster) {
        Location origin = caster.getLocation();
        caster.getWorld().playSound(origin, Sound.BLOCK_WOODEN_DOOR_OPEN, 0.8f, 1.3f);
        caster.getWorld().spawnParticle(Particle.CLOUD, origin.clone().add(0, 1, 0), 20, 1.5, 0.6, 1.5, 0.02);
        for (Entity e : origin.getWorld().getNearbyEntities(origin, 10, 4, 10)) {
            if (e instanceof Player p) {
                JobSkillEffects.buff(p, PotionEffectType.SLOW_FALLING, 8 * 20, 0);
                JobSkillEffects.buff(p, PotionEffectType.ABSORPTION, 8 * 20, 0);
            }
        }
        JobSkillEffects.buff(caster, PotionEffectType.SLOW_FALLING, 8 * 20, 0);
        JobSkillEffects.buff(caster, PotionEffectType.ABSORPTION, 8 * 20, 0);
    }

    private static LivingEntity findMarkTarget(Player caster) {
        RayTraceResult hit =
                caster.getWorld()
                        .rayTraceEntities(
                                caster.getEyeLocation(),
                                caster.getLocation().getDirection(),
                                24,
                                0.5,
                                e -> huntFoe(e) && !e.equals(caster));
        if (hit != null && hit.getHitEntity() instanceof LivingEntity living) {
            return living;
        }
        LivingEntity boss = null;
        LivingEntity nearest = null;
        double best = 24.0;
        for (Entity e : caster.getNearbyEntities(24, 12, 24)) {
            if (!huntFoe(e) || !(e instanceof LivingEntity living)) {
                continue;
            }
            double d = living.getLocation().distance(caster.getLocation());
            if (living.getScoreboardTags().contains(HuntSpawner.BOSS_TAG)) {
                boss = living;
            }
            if (d < best) {
                best = d;
                nearest = living;
            }
        }
        return boss != null ? boss : nearest;
    }

    static boolean huntFoe(Entity e) {
        if (!(e instanceof LivingEntity living) || living.isDead()) {
            return false;
        }
        if (e instanceof Monster) {
            return true;
        }
        return living.getScoreboardTags().contains(HuntSpawner.BOSS_TAG)
                || living.getScoreboardTags().contains(HuntSpawner.ADD_TAG)
                || living.getScoreboardTags().contains(HuntSpawner.ENCOUNTER_TAG);
    }
}
