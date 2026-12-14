package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.plugin.Plugin;

/** Spawns the hunt boss. BetterModel appearance when present, else a scaled zombie. */
public final class HuntSpawner {
    public static final String BOSS_TAG = "fugu_hunt_boss";
    public static final String ADD_TAG = "fugu_hunt_add";
    public static final String ENCOUNTER_TAG = "fugu_hunt_encounter";
    public static final String STEALTH_TAG = "fugu_hunt_stealth";
    public static final double VIRTUAL_BOSS_ENTITY_MAX_HEALTH = 1024.0d;

    public record Spawned(UUID bossId, List<UUID> addIds) {}

    private final Plugin plugin;

    public HuntSpawner(Plugin plugin) {
        this.plugin = plugin;
    }

    public Spawned spawn(Location loc, double bossHealth, int addCount, HuntKitKind kind) {
        return spawnVanilla(loc, bossHealth, addCount, kind == null ? HuntKitKind.NIKILLUM : kind);
    }

    public Zombie spawnAdd(Location loc, double health) {
        return spawnAdd(loc, health, false, null);
    }

    public Zombie spawnAdd(Location loc, double health, boolean stealth) {
        return spawnAdd(loc, health, stealth, null);
    }

    public Zombie spawnAdd(Location loc, double health, boolean stealth, HuntKitKind kind) {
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
        add.customName(addDisplayName(kind, stealth));
        add.setCustomNameVisible(!stealth);
        if (stealth) {
            add.addScoreboardTag(STEALTH_TAG);
            add.addPotionEffect(
                    new org.bukkit.potion.PotionEffect(
                            org.bukkit.potion.PotionEffectType.INVISIBILITY, 20 * 60 * 20, 0, false, false, true));
        } else {
            equipThemedAdd(add, kind);
        }
        return add;
    }

    static Component addDisplayName(HuntKitKind kind, boolean stealth) {
        if (stealth) {
            return Component.text("潜伏眷属", NamedTextColor.DARK_GRAY);
        }
        if (kind == HuntKitKind.IGNIS_REX) {
            return Component.text("紅蓮眷属", NamedTextColor.RED);
        }
        if (kind == HuntKitKind.GLACIES_MECH) {
            return Component.text("氷結眷属", NamedTextColor.AQUA);
        }
        return Component.text("ゾンビ眷属", NamedTextColor.DARK_GRAY);
    }

    static void equipThemedAdd(LivingEntity add, HuntKitKind kind) {
        if (add == null || kind == null) {
            return;
        }
        EntityEquipment eq = add.getEquipment();
        if (eq == null) {
            return;
        }
        if (kind == HuntKitKind.IGNIS_REX) {
            eq.setHelmet(dyedLeather(Material.LEATHER_HELMET, Color.fromRGB(0xC8281E)));
            eq.setChestplate(dyedLeather(Material.LEATHER_CHESTPLATE, Color.fromRGB(0xE86A17)));
            eq.setItemInMainHand(new ItemStack(Material.BLAZE_ROD));
            zeroDropChances(eq);
        } else if (kind == HuntKitKind.GLACIES_MECH) {
            eq.setHelmet(dyedLeather(Material.LEATHER_HELMET, Color.fromRGB(0x38D4F0)));
            eq.setChestplate(dyedLeather(Material.LEATHER_CHESTPLATE, Color.fromRGB(0x1E5AA8)));
            eq.setItemInMainHand(new ItemStack(Material.BLUE_ICE));
            zeroDropChances(eq);
        }
    }

    private static void zeroDropChances(EntityEquipment eq) {
        eq.setHelmetDropChance(0.0f);
        eq.setChestplateDropChance(0.0f);
        eq.setLeggingsDropChance(0.0f);
        eq.setBootsDropChance(0.0f);
        eq.setItemInMainHandDropChance(0.0f);
        eq.setItemInOffHandDropChance(0.0f);
    }

    private static ItemStack dyedLeather(Material material, Color color) {
        ItemStack stack = new ItemStack(material);
        if (stack.getItemMeta() instanceof LeatherArmorMeta meta) {
            meta.setColor(color);
            stack.setItemMeta(meta);
        }
        return stack;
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

    private Spawned spawnVanilla(Location loc, double bossHealth, int addCount, HuntKitKind kind) {
        HuntKitKind kit = kind == null ? HuntKitKind.NIKILLUM : kind;
        double scale = kit.bossScale(plugin.getConfig());
        boolean customRenderer = kit.usesCustomCompanionRenderer();
        double entityHealth = kit.usesVirtualHealthPool() ? VIRTUAL_BOSS_ENTITY_MAX_HEALTH : bossHealth;
        Zombie boss =
                loc.getWorld()
                        .spawn(
                                loc,
                                Zombie.class,
                                z -> {
                                    prepZombie(z, entityHealth, 10.0, true, scale);
                                    if (kit == HuntKitKind.ASHVALD) {
                                        // V3.39 heavy sovereign march (~1.7 m/s, ~1.0s/step): deliberate ground-planting stride synced with 3.6m GLB walk cycle.
                                        setAttr(z, Attribute.MOVEMENT_SPEED, 0.165d);
                                    }
                                    z.addScoreboardTag(BOSS_TAG);
                                    z.addScoreboardTag("boss");
                                    z.addScoreboardTag(ENCOUNTER_TAG);
                                });
        boss.customName(Component.text(kit.displayName(), NamedTextColor.DARK_RED));
        boss.setCustomNameVisible(!customRenderer);
        boss.setInvisible(customRenderer);
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!boss.isValid() || boss.isDead()) {
                return;
            }
            applyClampedMaxHealth(boss, entityHealth);
            if (customRenderer) {
                boss.setInvisible(true);
                boss.setCustomNameVisible(false);
                if (kit == HuntKitKind.ASHVALD) {
                    HuntFx.ashvaldPresence(boss);
                } else {
                    HuntFx.presence(boss);
                }
                return;
            }
            boolean attached = HuntBetterModel.attach(plugin, boss, kit.modelId());
            if (HuntBetterModel.available()) {
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    if (!boss.isValid() || boss.isDead()) {
                        return;
                    }
                    if (attached) {
                        HuntBetterModel.reapplyHide(plugin, boss);
                    } else {
                        HuntBetterModel.attach(plugin, boss, kit.modelId());
                    }
                }, 5L);
            }
            HuntFx.presence(boss);
        });
        List<UUID> adds = new ArrayList<>();
        for (int i = 0; i < addCount; i++) {
            double ang = (Math.PI * 2 * i) / Math.max(1, addCount);
            Location at = loc.clone().add(Math.cos(ang) * 4.5, 0, Math.sin(ang) * 4.5);
            adds.add(spawnAdd(at, Math.max(20.0, bossHealth / 12.0), false, kit).getUniqueId());
        }
        return new Spawned(boss.getUniqueId(), List.copyOf(adds));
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
        applyClampedMaxHealth(z, health);
        setAttr(z, Attribute.ATTACK_DAMAGE, damage);
        setAttr(z, Attribute.KNOCKBACK_RESISTANCE, 1.0);
        setAttr(z, Attribute.FOLLOW_RANGE, 48.0);
        setAttr(z, Attribute.MOVEMENT_SPEED, giant ? 0.28 : 0.33);
    }

    static double clampHealth(double requested, double effectiveMax) {
        double cap = Double.isFinite(effectiveMax) && effectiveMax > 0.0d ? effectiveMax : 20.0d;
        if (!Double.isFinite(requested) || requested <= 0.0d) {
            return Math.min(1.0d, cap);
        }
        return Math.max(Math.min(1.0d, cap), Math.min(requested, cap));
    }

    private static void applyClampedMaxHealth(LivingEntity entity, double requestedHealth) {
        if (entity == null) {
            return;
        }
        double safeReq = Double.isFinite(requestedHealth) && requestedHealth > 0.0d ? requestedHealth : 20.0d;
        setAttr(entity, Attribute.MAX_HEALTH, safeReq);
        AttributeInstance inst = entity.getAttribute(Attribute.MAX_HEALTH);
        double effectiveMax = inst != null ? inst.getValue() : safeReq;
        double clamped = clampHealth(safeReq, effectiveMax);
        if (!entity.isDead()) {
            entity.setHealth(clamped);
        }
    }

    private static void setAttr(LivingEntity entity, Attribute attribute, double value) {
        AttributeInstance inst = entity.getAttribute(attribute);
        if (inst != null) {
            inst.setBaseValue(value);
        }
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
