package dev.fugu.rpg.hunt;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Spectacle only. Damage and telegraph timings stay in HuntBossKit. */
public final class HuntFx {
    private static final Particle.DustOptions SAW =
            new Particle.DustOptions(Color.fromRGB(255, 48, 16), 2.4f);
    private static final Particle.DustOptions GOLD =
            new Particle.DustOptions(Color.fromRGB(255, 200, 40), 2.0f);
    private static final Particle.DustOptions BEAM =
            new Particle.DustOptions(Color.fromRGB(80, 220, 255), 2.6f);
    private static final Particle.DustOptions RAGE =
            new Particle.DustOptions(Color.fromRGB(160, 0, 255), 2.8f);
    private static final Color FLASH_WHITE = Color.fromRGB(255, 245, 220);
    private static final Color FLASH_CYAN = Color.fromRGB(120, 230, 255);
    private static final Color FLASH_PURPLE = Color.fromRGB(210, 80, 255);
    private static final Color FLASH_ORANGE = Color.fromRGB(255, 120, 40);

    private HuntFx() {}

    public static void overture(Location arena) {
        World world = world(arena);
        if (world == null) {
            return;
        }
        Location at = arena.clone().add(0, 1.2, 0);
        world.playSound(at, Sound.ENTITY_ENDER_DRAGON_GROWL, 2.4f, 0.55f);
        world.playSound(at, Sound.BLOCK_BEACON_ACTIVATE, 1.8f, 0.6f);
        world.playSound(at, Sound.ENTITY_WITHER_AMBIENT, 1.6f, 0.5f);
        burst(at, Particle.TOTEM_OF_UNDYING, 80, 2.5, 2.2, 2.5, 0.35, null);
        burst(at, Particle.SOUL_FIRE_FLAME, 60, 2.0, 1.5, 2.0, 0.04, null);
        burst(at, Particle.FLASH, 2, 0, 0, 0, 0, FLASH_WHITE);
        ring(at, 8.0, SAW, 64);
        ring(at.clone().add(0, 2.5, 0), 5.5, GOLD, 48);
        world.strikeLightningEffect(at);
        world.strikeLightningEffect(at.clone().add(6, 0, 0));
        world.strikeLightningEffect(at.clone().add(-5, 0, 4));
    }

    public static void presence(LivingEntity boss) {
        Location at = boss.getLocation().add(0, 2.4, 0);
        World world = world(at);
        if (world == null) {
            return;
        }
        world.playSound(at, Sound.ENTITY_WARDEN_EMERGE, 1.8f, 0.7f);
        burst(at, Particle.SCULK_SOUL, 40, 1.4, 2.0, 1.4, 0.02, null);
        burst(at, Particle.SOUL, 30, 1.2, 1.8, 1.2, 0.01, null);
        ring(at, 4.0, RAGE, 40);
    }

    public static void slashWindup(JavaPlugin plugin, Location origin, Vector dir) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location root = origin.clone().add(0, 1.4, 0);
        world.playSound(root, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2.0f, 0.45f);
        world.playSound(root, Sound.ITEM_TRIDENT_RIPTIDE_3, 1.6f, 0.55f);
        world.playSound(root, Sound.ENTITY_BLAZE_SHOOT, 1.2f, 0.4f);
        burst(root, Particle.SWEEP_ATTACK, 8, 1.2, 0.6, 1.2, 0, null);
        for (int tick = 0; tick <= 10; tick += 2) {
            int t = tick;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(root) == null) {
                                    return;
                                }
                                for (int fan = -2; fan <= 2; fan++) {
                                    Vector v = rotateY(dir, Math.toRadians(fan * 20));
                                    for (int i = 1; i <= 7; i++) {
                                        Location p =
                                                root.clone()
                                                        .add(v.clone().multiply(i * 1.35))
                                                        .add(0, Math.sin((t + i) * 0.5) * 0.45, 0);
                                        burst(p, Particle.SOUL_FIRE_FLAME, 4, 0.12, 0.25, 0.12, 0.01, null);
                                        burst(p, Particle.DUST, 1, 0, 0, 0, 0, SAW);
                                        if (i % 2 == 0) {
                                            burst(p, Particle.SWEEP_ATTACK, 1, 0, 0, 0, 0, null);
                                        }
                                    }
                                }
                            },
                            tick);
        }
    }

    public static void spinWindup(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location root = origin.clone();
        world.playSound(root, Sound.ENTITY_ELDER_GUARDIAN_CURSE, 1.8f, 0.6f);
        world.playSound(root, Sound.ITEM_TRIDENT_RIPTIDE_1, 1.5f, 0.35f);
        world.playSound(root, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.3f);
        for (int tick = 0; tick <= 20; tick += 2) {
            int t = tick;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(root) == null) {
                                    return;
                                }
                                double spin = t * 0.55;
                                for (int i = 0; i < 24; i++) {
                                    double a = spin + i * (Math.PI * 2 / 24);
                                    Location p =
                                            root.clone()
                                                    .add(Math.cos(a) * radius, 0.4 + (i % 3) * 0.7, Math.sin(a) * radius);
                                    burst(p, Particle.FLAME, 2, 0.05, 0.05, 0.05, 0.01, null);
                                    burst(p, Particle.DUST, 1, 0, 0, 0, 0, GOLD);
                                }
                                burst(root.clone().add(0, 1.0, 0), Particle.GUST, 3, 0.4, 0.2, 0.4, 0, null);
                            },
                            tick);
        }
    }

    public static void beamWindup(JavaPlugin plugin, Location origin, Vector dir, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location root = origin.clone().add(0, 2.2, 0);
        world.playSound(root, Sound.ENTITY_WITHER_SHOOT, 1.6f, 1.35f);
        world.playSound(root, Sound.BLOCK_BEACON_POWER_SELECT, 2.0f, 1.6f);
        world.playSound(root, Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.7f, 1.2f);
        burst(root, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
        burst(root, Particle.SONIC_BOOM, 1, 0, 0, 0, 0, null);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 2) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(root) == null) {
                                    return;
                                }
                                for (int i = 1; i <= 16; i++) {
                                    Location p = root.clone().add(dir.clone().multiply(i * 1.15));
                                    burst(p, Particle.END_ROD, 3, 0.04, 0.04, 0.04, 0.01, null);
                                    burst(p, Particle.DUST, 2, 0.05, 0.05, 0.05, 0, BEAM);
                                    burst(p, Particle.ELECTRIC_SPARK, 2, 0.15, 0.15, 0.15, 0.02, null);
                                }
                            },
                            tick);
        }
    }

    public static void comboAnnounce(Location origin) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 2.0, 0);
        world.playSound(at, Sound.ENTITY_ENDER_DRAGON_GROWL, 2.2f, 0.8f);
        world.playSound(at, Sound.ENTITY_EVOKER_PREPARE_ATTACK, 1.8f, 0.7f);
        burst(at, Particle.TOTEM_OF_UNDYING, 50, 1.6, 1.8, 1.6, 0.4, null);
        burst(at, Particle.FLASH, 2, 0, 0, 0, 0, FLASH_PURPLE);
        ring(at, 6.0, RAGE, 56);
    }

    public static void impact(Location origin, double radius, boolean launch) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.7, 0);
        world.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 1.8f, launch ? 0.45f : 0.7f);
        world.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 1.4f, 1.35f);
        world.playSound(at, Sound.ITEM_MACE_SMASH_GROUND, 1.6f, 0.7f);
        if (launch) {
            world.playSound(at, Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.8f, 0.55f);
            burst(at, Particle.GUST_EMITTER_LARGE, 3, 0.2, 0.1, 0.2, 0, null);
            burst(at.clone().add(0, 1.2, 0), Particle.SONIC_BOOM, 1, 0, 0, 0, 0, null);
        }
        burst(at, Particle.EXPLOSION, 18, 1.6, 0.5, 1.6, 0, null);
        burst(at, Particle.EXPLOSION_EMITTER, 1, 0, 0, 0, 0, null);
        burst(at, Particle.LAVA, 24, 1.2, 0.4, 1.2, 0, null);
        burst(at, Particle.FLAME, 40, radius * 0.35, 0.6, radius * 0.35, 0.08, null);
        burst(at, Particle.SOUL_FIRE_FLAME, 28, radius * 0.3, 0.5, radius * 0.3, 0.03, null);
        burst(at, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
        ring(at, radius, SAW, 56);
        ring(at.clone().add(0, 1.4, 0), radius * 0.72, GOLD, 40);
        HuntTelegraph.drawStatic(at, radius, Particle.CRIT, 48);
        HuntTelegraph.drawStatic(at, radius * 0.5, Particle.END_ROD, 24);
    }

    public static void addPop(Location at) {
        World world = world(at);
        if (world == null) {
            return;
        }
        Location p = at.clone().add(0, 0.5, 0);
        world.playSound(p, Sound.ENTITY_ZOMBIE_DEATH, 1.1f, 0.6f);
        burst(p, Particle.EXPLOSION, 10, 0.5, 0.3, 0.5, 0, null);
        burst(p, Particle.SOUL, 16, 0.4, 0.5, 0.4, 0.02, null);
        burst(p, Particle.DUST, 12, 0.3, 0.3, 0.3, 0, SAW);
    }

    public static void summon(Location base, int count) {
        World world = world(base);
        if (world == null) {
            return;
        }
        Location at = base.clone().add(0, 1.0, 0);
        world.playSound(at, Sound.ENTITY_ZOMBIE_INFECT, 1.8f, 0.55f);
        world.playSound(at, Sound.ENTITY_EVOKER_CAST_SPELL, 1.4f, 0.7f);
        world.playSound(at, Sound.BLOCK_SCULK_SHRIEKER_SHRIEK, 1.2f, 0.8f);
        burst(at, Particle.TRIAL_SPAWNER_DETECTION, 40, 2.2, 1.0, 2.2, 0, null);
        burst(at, Particle.SOUL, 24, 1.8, 0.8, 1.8, 0.02, null);
        ring(at, 6.0 + count * 0.4, RAGE, 40);
    }

    public static void enrage(LivingEntity boss) {
        Location at = boss.getLocation().add(0, 2.0, 0);
        World world = world(at);
        if (world == null) {
            return;
        }
        boss.setGlowing(true);
        world.playSound(at, Sound.ENTITY_ENDER_DRAGON_GROWL, 2.6f, 0.45f);
        world.playSound(at, Sound.ITEM_TOTEM_USE, 1.8f, 0.55f);
        world.playSound(at, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 2.2f, 0.7f);
        world.playSound(at, Sound.ENTITY_WARDEN_ROAR, 1.6f, 0.8f);
        burst(at, Particle.TOTEM_OF_UNDYING, 120, 2.5, 2.5, 2.5, 0.55, null);
        burst(at, Particle.FLASH, 4, 0.2, 0.2, 0.2, 0, FLASH_PURPLE);
        burst(at, Particle.LAVA, 40, 1.5, 1.0, 1.5, 0, null);
        ring(at, 10.0, RAGE, 72);
        ring(at.clone().add(0, 3, 0), 7.0, SAW, 56);
        world.strikeLightningEffect(at);
        world.strikeLightningEffect(at.clone().add(4, 0, 4));
        world.strikeLightningEffect(at.clone().add(-4, 0, -3));
        world.strikeLightningEffect(at.clone().add(5, 0, -4));
    }

    public static void phaseShift(Location origin) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 1.6, 0);
        world.playSound(at, Sound.BLOCK_BEACON_DEACTIVATE, 1.6f, 0.5f);
        world.playSound(at, Sound.ENTITY_WITHER_HURT, 1.3f, 0.4f);
        burst(at, Particle.WITCH, 40, 1.5, 1.2, 1.5, 0.05, null);
        burst(at, Particle.DUST, 30, 1.2, 1.0, 1.2, 0, RAGE);
        ring(at, 5.0, GOLD, 40);
    }

    public static void blinkWindup(Location from, Location to) {
        World world = world(from);
        if (world == null) {
            return;
        }
        world.playSound(from, Sound.ENTITY_ENDERMAN_TELEPORT, 1.6f, 0.7f);
        burst(from.clone().add(0, 1.4, 0), Particle.PORTAL, 40, 0.8, 1.2, 0.8, 0.4, null);
        if (to != null && to.getWorld() != null) {
            burst(to.clone().add(0, 1.0, 0), Particle.REVERSE_PORTAL, 28, 0.6, 0.8, 0.6, 0.25, null);
            ring(to.clone().add(0, 0.2, 0), HuntAim.LANDING_RADIUS, RAGE, 32);
        }
    }

    public static void blinkArrive(Location at) {
        World world = world(at);
        if (world == null) {
            return;
        }
        world.playSound(at, Sound.ENTITY_ENDERMAN_TELEPORT, 1.8f, 1.15f);
        burst(at.clone().add(0, 1.6, 0), Particle.PORTAL, 50, 1.0, 1.4, 1.0, 0.55, null);
        burst(at.clone().add(0, 1.2, 0), Particle.FLASH, 1, 0, 0, 0, 0, FLASH_PURPLE);
        ring(at.clone().add(0, 0.2, 0), 4.0, SAW, 28);
    }

    public static void ruptureWindup(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        world.playSound(origin, Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.6f, 0.55f);
        ring(origin.clone().add(0, 0.2, 0), radius, SAW, 40);
        burst(origin.clone().add(0, 0.4, 0), Particle.CRIT, 24, radius * 0.3, 0.2, radius * 0.3, 0.15, null);
    }

    public static void spikesWindup(JavaPlugin plugin, Location origin, org.bukkit.util.Vector dir) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        world.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.8f, 0.4f);
        burst(origin.clone().add(0, 1.2, 0), Particle.SWEEP_ATTACK, 6, 1.0, 0.4, 1.0, 0, null);
        ring(origin.clone().add(dir.clone().multiply(4)).add(0, 0.2, 0), 3.0, SAW, 24);
    }

    public static void screamWindup(JavaPlugin plugin, Location origin, org.bukkit.util.Vector dir, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        world.playSound(origin, Sound.ENTITY_ENDER_DRAGON_GROWL, 2.2f, 0.7f);
        burst(origin.clone().add(0, 2.0, 0), Particle.SONIC_BOOM, 3, 0.2, 0.4, 0.2, 0, null);
        burst(origin.clone().add(dir.clone().multiply(3)).add(0, 1.4, 0), Particle.SCULK_SOUL, 20, 0.8, 0.6, 0.8, 0.02, null);
    }

    private static final Particle.DustOptions CRIMSON =
            new Particle.DustOptions(Color.fromRGB(255, 65, 20), 2.6f);
    private static final Particle.DustOptions FROST =
            new Particle.DustOptions(Color.fromRGB(110, 225, 255), 2.5f);
    private static final Particle.DustOptions DEEP_ICE =
            new Particle.DustOptions(Color.fromRGB(45, 130, 255), 2.8f);
    private static final Particle.DustOptions SAFE_RING =
            new Particle.DustOptions(Color.fromRGB(90, 255, 160), 2.2f);

    public static void feastWindup(JavaPlugin plugin, Location origin) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        world.playSound(origin, Sound.ENTITY_EVOKER_PREPARE_ATTACK, 1.8f, 0.5f);
        burst(origin.clone().add(0, 1.4, 0), Particle.FLAME, 30, 0.8, 0.8, 0.8, 0.02, null);
        ring(origin.clone().add(0, 0.2, 0), 3.8, RAGE, 32);
    }

    public static void flameSweepWindup(JavaPlugin plugin, Location origin, Vector dir) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location root = origin.clone().add(0, 1.6, 0);
        world.playSound(root, Sound.ENTITY_ENDER_DRAGON_GROWL, 2.0f, 0.85f);
        world.playSound(root, Sound.ENTITY_BLAZE_SHOOT, 1.8f, 0.55f);
        for (int tick = 0; tick <= 14; tick += 4) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(root) == null) {
                                    return;
                                }
                                for (int fan = -2; fan <= 2; fan++) {
                                    Vector v = rotateY(dir, Math.toRadians(fan * 18));
                                    for (int i = 1; i <= 6; i++) {
                                        Location p = root.clone().add(v.clone().multiply(i * 1.6));
                                        burst(p, Particle.FLAME, 4, 0.18, 0.2, 0.18, 0.02, null);
                                        burst(p, Particle.DUST, 1, 0, 0, 0, 0, CRIMSON);
                                    }
                                }
                            },
                            tick);
        }
    }

    public static void tailWhipWindup(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        world.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2.0f, 0.4f);
        world.playSound(origin, Sound.ENTITY_RAVAGER_ROAR, 1.6f, 0.7f);
        ring(origin.clone().add(0, 0.3, 0), radius, CRIMSON, 48);
        burst(origin.clone().add(0, 0.9, 0), Particle.LAVA, 24, radius * 0.25, 0.4, radius * 0.25, 0, null);
    }

    public static void meteorStompWindup(JavaPlugin plugin, Location target, double radius) {
        World world = world(target);
        if (world == null) {
            return;
        }
        world.playSound(target, Sound.ENTITY_BLAZE_AMBIENT, 1.5f, 0.6f);
        ring(target.clone().add(0, 0.2, 0), radius, CRIMSON, 32);
        burst(target.clone().add(0, 4.5, 0), Particle.FLAME, 22, 0.6, 1.2, 0.6, 0.03, null);
        burst(target.clone().add(0, 2.5, 0), Particle.LAVA, 12, 0.5, 0.5, 0.5, 0, null);
    }

    public static void infernoNovaWindup(
            JavaPlugin plugin, Location origin, double safeInner, double safeOuter, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.3, 0);
        world.playSound(at, Sound.ENTITY_WITHER_SPAWN, 1.8f, 0.75f);
        world.playSound(at, Sound.BLOCK_BEACON_DEACTIVATE, 1.8f, 0.6f);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 4) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(at) == null) {
                                    return;
                                }
                                ring(at, safeInner, SAFE_RING, 44);
                                ring(at, safeOuter, SAFE_RING, 60);
                                ring(at, safeInner * 0.5, CRIMSON, 28);
                                ring(at, safeOuter + 3.5, CRIMSON, 64);
                                burst(at.clone().add(0, 1.5, 0), Particle.LAVA, 18, 1.6, 0.8, 1.6, 0, null);
                            },
                            tick);
        }
    }

    public static void infernoNovaImpact(Location origin, double safeInner, double safeOuter) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.6, 0);
        world.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 2.2f, 0.55f);
        burst(at, Particle.EXPLOSION_EMITTER, 2, 0.5, 0.3, 0.5, 0, null);
        burst(at, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
        ring(at, safeInner - 0.5, CRIMSON, 48);
        ring(at, safeOuter + 2.0, CRIMSON, 64);
        ring(at, (safeInner + safeOuter) * 0.5, SAFE_RING, 44);
    }

    public static void frostLanceWindup(JavaPlugin plugin, Location origin, Vector dir, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location root = origin.clone().add(0, 1.7, 0);
        world.playSound(root, Sound.BLOCK_GLASS_BREAK, 1.6f, 1.5f);
        world.playSound(root, Sound.ENTITY_BREEZE_SHOOT, 1.5f, 1.3f);
        for (int i = 1; i <= 10; i++) {
            Location p = root.clone().add(dir.clone().multiply(i * 1.5));
            burst(p, Particle.SNOWFLAKE, 4, 0.12, 0.12, 0.12, 0.01, null);
            burst(p, Particle.DUST, 2, 0.05, 0.05, 0.05, 0, FROST);
        }
    }

    public static void cryoPrisonWindup(JavaPlugin plugin, Location target, double radius) {
        World world = world(target);
        if (world == null) {
            return;
        }
        world.playSound(target, Sound.BLOCK_POWDER_SNOW_FALL, 1.8f, 0.7f);
        world.playSound(target, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.6f, 1.2f);
        ring(target.clone().add(0, 0.25, 0), radius, FROST, 36);
        burst(target.clone().add(0, 1.0, 0), Particle.SNOWFLAKE, 26, radius * 0.35, 0.6, radius * 0.35, 0.02, null);
    }

    public static void blizzardRingWindup(
            JavaPlugin plugin, Location origin, double safeInner, double outerRadius, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.3, 0);
        world.playSound(at, Sound.ENTITY_BREEZE_IDLE_AIR, 2.0f, 0.7f);
        world.playSound(at, Sound.BLOCK_BEACON_AMBIENT, 1.8f, 1.5f);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 4) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(at) == null) {
                                    return;
                                }
                                ring(at, safeInner, SAFE_RING, 44);
                                ring(at, (safeInner + outerRadius) * 0.5, FROST, 52);
                                ring(at, outerRadius, DEEP_ICE, 64);
                                burst(at.clone().add(0, 1.2, 0), Particle.SNOWFLAKE, 24, outerRadius * 0.3, 0.8, outerRadius * 0.3, 0.03, null);
                            },
                            tick);
        }
    }

    public static void absoluteZeroWindup(JavaPlugin plugin, Location origin, double radius, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.4, 0);
        world.playSound(at, Sound.ENTITY_WARDEN_SONIC_CHARGE, 2.0f, 1.5f);
        world.playSound(at, Sound.BLOCK_GLASS_BREAK, 1.8f, 0.6f);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 6) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (world(at) == null) {
                                    return;
                                }
                                ring(at, radius, DEEP_ICE, 64);
                                ring(at, radius * 0.55, FROST, 44);
                                burst(at.clone().add(0, 1.6, 0), Particle.SNOWFLAKE, 32, radius * 0.25, 1.0, radius * 0.25, 0.02, null);
                            },
                            tick);
        }
    }

    public static void cryoImpact(Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.6, 0);
        world.playSound(at, Sound.BLOCK_GLASS_BREAK, 2.0f, 0.7f);
        world.playSound(at, Sound.ENTITY_PLAYER_HURT_FREEZE, 1.8f, 0.8f);
        burst(at, Particle.SNOWFLAKE, 48, radius * 0.35, 0.8, radius * 0.35, 0.04, null);
        burst(at, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
        ring(at, radius, DEEP_ICE, 56);
        ring(at.clone().add(0, 1.2, 0), radius * 0.65, FROST, 40);
    }

    public static void cagePulse(Location arena, double radius, double height) {
        World world = world(arena);
        if (world == null) {
            return;
        }
        ring(arena.clone().add(0, 0.25, 0), radius, GOLD, 56);
        ring(arena.clone().add(0, height * 0.5, 0), radius, SAW, 48);
        ring(arena.clone().add(0, height, 0), radius, BEAM, 56);
        for (int i = 0; i < 8; i++) {
            double a = i * (Math.PI / 4.0);
            Location p = arena.clone().add(Math.cos(a) * radius, height * 0.45, Math.sin(a) * radius);
            burst(p, Particle.END_ROD, 8, 0.04, height * 0.4, 0.04, 0.01, null);
        }
    }

    public static void telegraphExtra(Location origin, double radius, HuntTelegraph.Kind kind) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        Location at = origin.clone().add(0, 0.2, 0);
        ring(at, radius, kind == HuntTelegraph.Kind.THRUST ? BEAM : SAW, 36);
        ring(at, radius * 0.55, GOLD, 24);
        if (kind == HuntTelegraph.Kind.THRUST) {
            burst(at.clone().add(0, 2.4, 0), Particle.END_ROD, 14, 0.12, 1.6, 0.12, 0.03, null);
            burst(at.clone().add(0, 1.1, 0), Particle.ELECTRIC_SPARK, 10, 0.35, 0.5, 0.35, 0.04, null);
        } else if (kind == HuntTelegraph.Kind.SLAM) {
            burst(at.clone().add(0, 0.8, 0), Particle.FLAME, 10, radius * 0.25, 0.4, radius * 0.25, 0.02, null);
            burst(at, Particle.CRIT, 8, radius * 0.2, 0.2, radius * 0.2, 0.1, null);
        } else if (kind == HuntTelegraph.Kind.LANDING) {
            burst(at.clone().add(0, 0.8, 0), Particle.PORTAL, 18, radius * 0.25, 0.6, radius * 0.25, 0.4, null);
            burst(at, Particle.REVERSE_PORTAL, 12, radius * 0.2, 0.3, radius * 0.2, 0.15, null);
        } else {
            burst(
                    at.clone().add(0, 0.6, 0),
                    Particle.SOUL_FIRE_FLAME,
                    8,
                    radius * 0.2,
                    0.35,
                    radius * 0.2,
                    0.01,
                    null);
        }
    }

    static void ring(Location origin, double radius, Particle.DustOptions dust, int points) {
        int n = Math.max(12, points);
        for (int i = 0; i < n; i++) {
            double a = i * (Math.PI * 2 / n);
            Location p = origin.clone().add(Math.cos(a) * radius, 0.12, Math.sin(a) * radius);
            burst(p, Particle.DUST, 1, 0, 0, 0, 0, dust);
        }
    }

    /**
     * Paper 26 {@code FLASH} needs {@link Color}. Never throw — FX must not abort /hunt start.
     * {@code force} keeps particles visible across the 48-block arena.
     */
    static void burst(
            Location loc,
            Particle particle,
            int count,
            double ox,
            double oy,
            double oz,
            double extra,
            Object data) {
        World world = loc.getWorld();
        if (world == null || particle == null) {
            return;
        }
        try {
            Class<?> need = particle.getDataType();
            if (need == null || need == Void.class) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, null, true);
                return;
            }
            if (Color.class.equals(need)) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, colorOf(data), true);
                return;
            }
            if (Particle.DustOptions.class.equals(need)) {
                Particle.DustOptions dust =
                        data instanceof Particle.DustOptions options
                                ? options
                                : new Particle.DustOptions(colorOf(data), 1.2f);
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, dust, true);
                return;
            }
            if (data != null && need.isInstance(data)) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, data, true);
                return;
            }
            world.spawnParticle(Particle.END_ROD, loc, Math.max(1, count / 2), ox, oy, oz, extra, null, true);
        } catch (RuntimeException ignored) {
            try {
                world.spawnParticle(Particle.END_ROD, loc, Math.max(1, count / 2), ox, oy, oz, extra, null, true);
            } catch (RuntimeException ignoredToo) {
                // never break the hunt
            }
        }
    }

    private static Color colorOf(Object data) {
        if (data instanceof Color color) {
            return color;
        }
        if (data instanceof Particle.DustOptions dust) {
            return dust.getColor();
        }
        return Color.WHITE;
    }

    private static World world(Location origin) {
        return origin == null ? null : origin.getWorld();
    }

    private static Vector rotateY(Vector dir, double yaw) {
        Vector n = dir.clone().setY(0);
        if (n.lengthSquared() < 1.0e-4) {
            n = new Vector(0, 0, 1);
        } else {
            n.normalize();
        }
        double c = Math.cos(yaw);
        double s = Math.sin(yaw);
        return new Vector(n.getX() * c - n.getZ() * s, 0, n.getX() * s + n.getZ() * c);
    }
}
