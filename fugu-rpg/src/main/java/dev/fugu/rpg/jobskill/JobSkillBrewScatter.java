package dev.fugu.rpg.jobskill;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** Brewer: scatter random beneficial splash potions. */
public final class JobSkillBrewScatter {
    private static final PotionEffectType[] BUFFS = {
        PotionEffectType.SPEED,
        PotionEffectType.REGENERATION,
        PotionEffectType.STRENGTH,
        PotionEffectType.RESISTANCE,
        PotionEffectType.JUMP_BOOST,
        PotionEffectType.FIRE_RESISTANCE,
        PotionEffectType.ABSORPTION,
        PotionEffectType.NIGHT_VISION,
        PotionEffectType.HASTE
    };

    private JobSkillBrewScatter() {}

    public static void scatter(Player caster, int count) {
        Location origin = caster.getLocation().add(0, 1.1, 0);
        World world = origin.getWorld();
        world.playSound(origin, Sound.ENTITY_SPLASH_POTION_THROW, 0.9f, 1.1f);
        int n = Math.max(3, count);
        for (int i = 0; i < n; i++) {
            double ang = (Math.PI * 2 * i) / n + ThreadLocalRandom.current().nextDouble(-0.2, 0.2);
            ThrownPotion thrown = world.spawn(origin, ThrownPotion.class);
            thrown.setShooter(caster);
            ItemStack stack = new ItemStack(Material.SPLASH_POTION);
            PotionMeta meta = (PotionMeta) stack.getItemMeta();
            PotionEffectType type = BUFFS[ThreadLocalRandom.current().nextInt(BUFFS.length)];
            meta.addCustomEffect(new PotionEffect(type, durationTicks(type), amplifier(type), false, true, true), true);
            meta.setColor(color(type));
            stack.setItemMeta(meta);
            thrown.setItem(stack);
            thrown.setVelocity(new Vector(Math.cos(ang) * 0.55, 0.28, Math.sin(ang) * 0.55));
        }
    }

    private static int durationTicks(PotionEffectType type) {
        if (type.equals(PotionEffectType.INSTANT_HEALTH) || type.equals(PotionEffectType.HASTE)) {
            return 8 * 20;
        }
        if (type.equals(PotionEffectType.ABSORPTION) || type.equals(PotionEffectType.REGENERATION)) {
            return 12 * 20;
        }
        return 10 * 20;
    }

    private static int amplifier(PotionEffectType type) {
        if (type.equals(PotionEffectType.STRENGTH) || type.equals(PotionEffectType.RESISTANCE)) {
            return 0;
        }
        return 0;
    }

    private static Color color(PotionEffectType type) {
        if (type.equals(PotionEffectType.SPEED)) {
            return Color.fromRGB(0x7CAFC6);
        }
        if (type.equals(PotionEffectType.REGENERATION)) {
            return Color.fromRGB(0xCD5CAB);
        }
        if (type.equals(PotionEffectType.STRENGTH)) {
            return Color.fromRGB(0x932423);
        }
        if (type.equals(PotionEffectType.RESISTANCE)) {
            return Color.fromRGB(0x99453A);
        }
        if (type.equals(PotionEffectType.FIRE_RESISTANCE)) {
            return Color.fromRGB(0xE49A3A);
        }
        return Color.fromRGB(0x88FF88);
    }
}
