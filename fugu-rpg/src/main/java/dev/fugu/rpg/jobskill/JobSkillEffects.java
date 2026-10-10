package dev.fugu.rpg.jobskill;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public final class JobSkillEffects {
    private final Plugin plugin;
    private final JobSkillModes modes;
    private final JobSkillHitListener hits;
    private final JobSkillWeakPointListener weakPoints;

    public JobSkillEffects(
            Plugin plugin,
            JobSkillModes modes,
            JobSkillHitListener hits,
            JobSkillWeakPointListener weakPoints) {
        this.plugin = plugin;
        this.modes = modes;
        this.hits = hits;
        this.weakPoints = weakPoints;
    }

    public void apply(Player caster, Player targetOrNull, JobSkillType skill, boolean hunt) {
        Player target = targetOrNull != null ? targetOrNull : caster;
        Location origin = caster.getLocation();
        caster.getWorld().playSound(origin, sound(skill, hunt), 0.8f, 1.05f);
        caster.getWorld()
                .spawnParticle(Particle.HAPPY_VILLAGER, origin.clone().add(0, 1, 0), 12, 0.5, 0.4, 0.5, 0.02);
        if (hunt && skill.huntSwaps()) {
            switch (skill) {
                case WOODCUTTER -> JobSkillHuntKit.cleave(caster);
                case MINER -> JobSkillHuntKit.weakPoint(caster, weakPoints);
                case DIGGER -> JobSkillHuntKit.undercut(plugin, caster);
                case BUILDER -> JobSkillHuntKit.brace(caster);
                default -> {
                    /* unreachable */
                }
            }
            return;
        }
        switch (skill) {
            case WOODCUTTER, DIGGER, BUILDER -> modes.start(caster, skill);
            case MINER -> {
                modes.start(caster, skill);
                buff(caster, PotionEffectType.HASTE, skill.modeDurationSec() * 20, 1);
            }
            case EXPLORER -> {
                modes.start(caster, skill);
                buff(caster, PotionEffectType.NIGHT_VISION, skill.modeDurationSec() * 20, 0);
            }
            case FARMER -> farmer(caster, target, hunt);
            case FISHERMAN -> JobSkillCastNet.throwNet(caster, hunt);
            case HUNTER -> taunt(caster, hunt);
            case CRAFTER, GENERIC -> buff(caster, PotionEffectType.RESISTANCE, (hunt ? 12 : 8) * 20, 0);
            case WEAPONSMITH -> hits.arm(caster, hunt ? 5 : 3);
            case ENCHANTER -> {
                if (hunt) {
                    for (Entity e : origin.getWorld().getNearbyEntities(origin, 10, 4, 10)) {
                        if (e instanceof Player p) {
                            buff(p, PotionEffectType.ABSORPTION, 16 * 20, 0);
                        }
                    }
                    buff(caster, PotionEffectType.ABSORPTION, 16 * 20, 0);
                } else {
                    buff(target, PotionEffectType.ABSORPTION, 12 * 20, 0);
                }
                target.getWorld()
                        .spawnParticle(
                                Particle.ENCHANT, target.getLocation().add(0, 1, 0), 28, 0.5, 0.6, 0.5, 0.4);
            }
            case BREWER -> {
                if (hunt) {
                    cleanseNearby(caster);
                } else {
                    JobSkillBrewScatter.scatter(caster, 4);
                }
            }
        }
    }

    private void farmer(Player caster, Player target, boolean hunt) {
        Location origin = target.getLocation();
        if (!hunt) {
            growCrops(origin, 2);
        }
        int ticks = (hunt ? 16 : 12) * 20;
        for (int t = 0; t <= ticks; t += 20) {
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!caster.isOnline()) {
                                    return;
                                }
                                for (Entity e : origin.getWorld().getNearbyEntities(origin, 6, 4, 6)) {
                                    if (e instanceof Player p) {
                                        buff(p, PotionEffectType.REGENERATION, 40, 0);
                                    }
                                }
                                origin.getWorld()
                                        .spawnParticle(
                                                Particle.HAPPY_VILLAGER, origin.clone().add(0, 0.4, 0), 8, 1.2, 0.3, 1.2, 0.01);
                            },
                            t);
        }
    }

    private static void growCrops(Location origin, int radius) {
        Block base = origin.getBlock();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    Block block = base.getRelative(dx, dy, dz);
                    if (block.getBlockData() instanceof Ageable ageable
                            && ageable.getAge() < ageable.getMaximumAge()) {
                        ageable.setAge(ageable.getAge() + 1);
                        block.setBlockData(ageable, true);
                    }
                }
            }
        }
    }

    private static void taunt(Player caster, boolean hunt) {
        Location origin = caster.getLocation();
        buff(caster, PotionEffectType.RESISTANCE, (hunt ? 10 : 6) * 20, 0);
        double r = hunt ? 18.0 : 10.0;
        for (Entity e : origin.getWorld().getNearbyEntities(origin, r, 6, r)) {
            if (e instanceof Monster m) {
                m.setTarget(caster);
            }
        }
    }

    private static void cleanseNearby(Player caster) {
        caster.removePotionEffect(PotionEffectType.SLOWNESS);
        caster.removePotionEffect(PotionEffectType.WEAKNESS);
        for (Entity e : caster.getNearbyEntities(10, 4, 10)) {
            if (e instanceof Player p) {
                p.removePotionEffect(PotionEffectType.SLOWNESS);
                p.removePotionEffect(PotionEffectType.WEAKNESS);
            }
        }
        caster.sendMessage("§b[JobSkill] 解毒");
    }

    static void buff(Player entity, PotionEffectType type, int ticks, int amplifier) {
        entity.addPotionEffect(new PotionEffect(type, ticks, amplifier, false, true, true));
    }

    private static Sound sound(JobSkillType skill, boolean hunt) {
        if (hunt && skill == JobSkillType.WOODCUTTER) {
            return Sound.ENTITY_PLAYER_ATTACK_SWEEP;
        }
        return switch (skill) {
            case WOODCUTTER -> Sound.BLOCK_WOOD_BREAK;
            case MINER -> Sound.BLOCK_STONE_BREAK;
            case DIGGER -> Sound.BLOCK_GRAVEL_BREAK;
            case BUILDER -> Sound.BLOCK_SCAFFOLDING_PLACE;
            case FARMER -> Sound.ITEM_BONE_MEAL_USE;
            case FISHERMAN -> Sound.ENTITY_FISHING_BOBBER_THROW;
            case HUNTER -> Sound.ENTITY_RAVAGER_ROAR;
            case EXPLORER -> Sound.ITEM_SPYGLASS_USE;
            case WEAPONSMITH -> Sound.BLOCK_GRINDSTONE_USE;
            case ENCHANTER -> Sound.BLOCK_ENCHANTMENT_TABLE_USE;
            case BREWER -> Sound.ITEM_BOTTLE_FILL;
            default -> Sound.ENTITY_ILLUSIONER_CAST_SPELL;
        };
    }
}
