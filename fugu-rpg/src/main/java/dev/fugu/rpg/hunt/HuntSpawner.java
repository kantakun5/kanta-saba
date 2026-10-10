package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Zombie;
import org.bukkit.plugin.Plugin;

/** Spawns the hunt boss. BetterModel nikillum if present, else Mythic, else scaled zombie. */
public final class HuntSpawner {
    public static final String BOSS_TAG = "fugu_hunt_boss";
    public static final String ADD_TAG = "fugu_hunt_add";
    public static final String ENCOUNTER_TAG = "fugu_hunt_encounter";
    public static final String STEALTH_TAG = "fugu_hunt_stealth";

    public record Spawned(UUID bossId, List<UUID> addIds, boolean mythic) {}

    private final Plugin plugin;

    public HuntSpawner(Plugin plugin) {
        this.plugin = plugin;
    }

    public Spawned spawn(Location loc, String mythicInternalName, double bossHealth, int addCount) {
        return spawn(loc, mythicInternalName, bossHealth, addCount, HuntKitKind.NIKILLUM);
    }

    public Spawned spawn(
            Location loc, String mythicInternalName, double bossHealth, int addCount, HuntKitKind kind) {
        HuntKitKind kit = kind == null ? HuntKitKind.NIKILLUM : kind;
        if (HuntBetterModel.available()) {
            return spawnVanilla(loc, bossHealth, addCount, kit);
        }
        if (Bukkit.getPluginManager().isPluginEnabled("MythicMobs")) {
            Spawned mythic = spawnMythic(loc, mythicInternalName);
            if (mythic != null) {
                return mythic;
            }
            plugin.getLogger().warning("Mythic spawn failed — falling back to vanilla hunt boss");
        }
        return spawnVanilla(loc, bossHealth, addCount, kit);
    }

    public Zombie spawnAdd(Location loc, double health) {
        return spawnAdd(loc, health, false);
    }

    public Zombie spawnAdd(Location loc, double health, boolean stealth) {
        Zombie add =
                loc.getWorld()
                        .spawn(
                                loc,
                                Zombie.class,
                                z -> {
                                    prepZombie(z, health, 3.0, false, 1.0);
                                    z.addScoreboardTag(ADD_TAG);
                                    z.addScoreboardTag(ENCOUNTER_TAG);
                                    HuntDebug.line(
                                            plugin,
                                            "add tags=" + ADD_TAG + "," + ENCOUNTER_TAG + " health=" + health);
                                });
        add.customName(Component.text(stealth ? "潜伏眷属" : "ゾンビ眷属", NamedTextColor.DARK_GRAY));
        add.setCustomNameVisible(!stealth);
        if (stealth) {
            add.addScoreboardTag(STEALTH_TAG);
            add.addPotionEffect(
                    new org.bukkit.potion.PotionEffect(
                            org.bukkit.potion.PotionEffectType.INVISIBILITY, 20 * 60 * 20, 0, false, false, true));
        }
        return add;
    }

    public void despawn(UUID bossId, List<UUID> addIds) {
        HuntBetterModel.detach(bossId);
        remove(bossId);
        if (addIds != null) {
            for (UUID id : addIds) {
                remove(id);
            }
        }
    }

    private Spawned spawnMythic(Location loc, String internalName) {
        String world = loc.getWorld().getName();
        String coords =
                String.format(Locale.ROOT, "%s,%.2f,%.2f,%.2f", world, loc.getX(), loc.getY(), loc.getZ());
        boolean ok =
                Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "mythicmobs:mythicmobs mobs spawn " + internalName + " 1 " + coords);
        if (!ok) {
            ok =
                    Bukkit.dispatchCommand(
                            Bukkit.getConsoleSender(),
                            "mm mobs spawn " + internalName + " 1 " + coords);
        }
        if (!ok) {
            return null;
        }
        LivingEntity found = findNearbyBoss(loc, 8.0);
        if (found == null) {
            return null;
        }
        found.addScoreboardTag(BOSS_TAG);
        found.addScoreboardTag("boss");
        found.addScoreboardTag(ENCOUNTER_TAG);
        return new Spawned(found.getUniqueId(), List.of(), true);
    }

    private Spawned spawnVanilla(Location loc, double bossHealth, int addCount, HuntKitKind kind) {
        HuntKitKind kit = kind == null ? HuntKitKind.NIKILLUM : kind;
        double scale = kit.bossScale();
        Zombie boss =
                loc.getWorld()
                        .spawn(
                                loc,
                                Zombie.class,
                                z -> {
                                    prepZombie(z, bossHealth, 10.0, true, scale);
                                    z.addScoreboardTag(BOSS_TAG);
                                    z.addScoreboardTag("boss");
                                    z.addScoreboardTag(ENCOUNTER_TAG);
                                });
        boss.customName(Component.text(kit.displayName(), NamedTextColor.DARK_RED));
        boss.setCustomNameVisible(true);
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!boss.isValid()) {
                return;
            }
            setAttr(boss, Attribute.MAX_HEALTH, bossHealth);
            if (!boss.isDead()) {
                boss.setHealth(bossHealth);
            }
            HuntBetterModel.attach(plugin, boss, kit.modelId());
            HuntFx.presence(boss);
        });
        List<UUID> adds = new ArrayList<>();
        for (int i = 0; i < addCount; i++) {
            double ang = (Math.PI * 2 * i) / Math.max(1, addCount);
            Location at = loc.clone().add(Math.cos(ang) * 4.5, 0, Math.sin(ang) * 4.5);
            adds.add(spawnAdd(at, Math.max(20.0, bossHealth / 12.0)).getUniqueId());
        }
        return new Spawned(boss.getUniqueId(), List.copyOf(adds), false);
    }

    private static void prepZombie(Zombie z, double health, double damage, boolean giant, double scale) {
        z.setAdult();
        z.setShouldBurnInDay(false);
        z.setVisualFire(false);
        z.setFireTicks(0);
        z.setRemoveWhenFarAway(false);
        z.setPersistent(true);
        z.setCanPickupItems(false);
        z.setCollidable(!giant);
        z.addPotionEffect(
                new org.bukkit.potion.PotionEffect(
                        org.bukkit.potion.PotionEffectType.FIRE_RESISTANCE,
                        org.bukkit.potion.PotionEffect.INFINITE_DURATION,
                        0,
                        false,
                        false,
                        false));
        if (giant) {
            setAttr(z, Attribute.SCALE, scale);
        }
        setAttr(z, Attribute.MAX_HEALTH, health);
        z.setHealth(health);
        setAttr(z, Attribute.ATTACK_DAMAGE, damage);
        setAttr(z, Attribute.KNOCKBACK_RESISTANCE, 1.0);
        setAttr(z, Attribute.FOLLOW_RANGE, 48.0);
        setAttr(z, Attribute.MOVEMENT_SPEED, giant ? 0.28 : 0.33);
    }

    private static void setAttr(LivingEntity entity, Attribute attribute, double value) {
        AttributeInstance inst = entity.getAttribute(attribute);
        if (inst != null) {
            inst.setBaseValue(value);
        }
    }

    private static LivingEntity findNearbyBoss(Location loc, double radius) {
        for (Entity e : loc.getWorld().getNearbyEntities(loc, radius, radius, radius)) {
            if (e instanceof LivingEntity living
                    && (living.getScoreboardTags().contains(BOSS_TAG)
                            || (living.customName() != null))) {
                return living;
            }
        }
        return null;
    }

    private static void remove(UUID id) {
        if (id == null) {
            return;
        }
        Entity e = Bukkit.getEntity(id);
        if (e != null) {
            e.remove();
        }
    }
}
