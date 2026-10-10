package dev.fugu.rpg.jobskill;

import java.lang.reflect.Method;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Fisherman 投網: scoop fish from nearby water; snare mobs. Fishing ticket rolls per fish. */
public final class JobSkillCastNet {
    static final int RADIUS = 5;
    static final int MAX_FISH = 8;

    private JobSkillCastNet() {}

    public static void throwNet(Player caster, boolean hunt) {
        Location center = aim(caster);
        World world = center.getWorld();
        world.playSound(center, Sound.ENTITY_FISHING_BOBBER_SPLASH, 1.0f, 0.8f);
        world.spawnParticle(org.bukkit.Particle.BUBBLE, center.clone().add(0, 0.4, 0), 40, 1.6, 0.4, 1.6, 0.02);

        if (!hunt) {
            int water = 0;
            Block base = center.getBlock();
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                    for (int dy = -2; dy <= 1; dy++) {
                        if (base.getRelative(dx, dy, dz).isLiquid()) {
                            water++;
                        }
                    }
                }
            }
            int fish = water <= 0 ? 0 : Math.min(MAX_FISH, Math.max(2, water / 8));
            Material drop = fishType(center);
            for (int i = 0; i < fish; i++) {
                Location at =
                        center.clone()
                                .add(
                                        ThreadLocalRandom.current().nextDouble(-1.5, 1.5),
                                        0.3,
                                        ThreadLocalRandom.current().nextDouble(-1.5, 1.5));
                Item item = world.dropItemNaturally(at, new ItemStack(drop, 1));
                item.setPickupDelay(5);
                rollFishingTicket(caster, true);
            }
            if (fish > 0) {
                caster.sendMessage("§b[JobSkill] 投網 " + fish + "尾");
            } else {
                caster.sendMessage("§7[JobSkill] 水が足りない — 敵を絡めた");
            }
        }

        int radius = hunt ? 10 : RADIUS;
        int slowTicks = hunt ? 120 : 80;
        int slowAmp = hunt ? 2 : 1;
        double pullStr = hunt ? 0.65 : 0.45;
        for (Entity e : world.getNearbyEntities(center, radius, 3, radius)) {
            if (e instanceof Monster m) {
                m.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, slowAmp, false, true, true));
                Vector pull =
                        caster.getLocation().toVector().subtract(m.getLocation().toVector()).setY(0);
                if (pull.lengthSquared() > 1.0e-4) {
                    m.setVelocity(pull.normalize().multiply(pullStr).setY(0.15));
                }
            }
        }
        if (hunt) {
            caster.sendMessage("§b[JobSkill] 投網 — 眷属を絡めた");
        }
    }

    public static void throwNet(Player caster) {
        throwNet(caster, false);
    }

    private static Location aim(Player caster) {
        RayTraceResult hit = caster.rayTraceBlocks(12);
        if (hit != null && hit.getHitPosition() != null) {
            return hit.getHitPosition().toLocation(caster.getWorld());
        }
        return caster.getLocation().add(caster.getLocation().getDirection().multiply(4));
    }

    private static Material fishType(Location at) {
        Biome biome = at.getBlock().getBiome();
        String n = biome.toString().toLowerCase(java.util.Locale.ROOT);
        if (n.contains("river") || n.contains("frozen")) {
            return Material.SALMON;
        }
        if (n.contains("warm") || n.contains("jungle") || n.contains("lukewarm")) {
            return Material.TROPICAL_FISH;
        }
        if (ThreadLocalRandom.current().nextBoolean()) {
            return Material.COD;
        }
        return Material.SALMON;
    }

    private static void rollFishingTicket(Player player, boolean openWater) {
        Plugin gacha = player.getServer().getPluginManager().getPlugin("FuguGacha");
        if (gacha == null || !gacha.isEnabled()) {
            return;
        }
        try {
            Method m = gacha.getClass().getMethod("rollFishingCatchTickets", Player.class, boolean.class);
            m.invoke(gacha, player, openWater);
        } catch (ReflectiveOperationException ignored) {
            // older FuguGacha without the hook
        }
    }
}
