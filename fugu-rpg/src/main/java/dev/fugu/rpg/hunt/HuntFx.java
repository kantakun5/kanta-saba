package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * AAA sculpted boss combat VFX and stereo sound design. Damage and telegraph timings stay in
 * {@link HuntBossKit}.
 *
 * <p>Camera visibility rule: all particles stay sculpted along the ground ({@code y+0.1..0.8}),
 * perimeter rings, or overhead arcs ({@code y+2.5+}). Never spawns blinding opaque clouds at eye
 * level ({@code y+1.3..1.9}).
 */
public final class HuntFx {
    public static final NamespacedKey VFX_DISPLAY_KEY =
            new NamespacedKey("fugurpg", "fugu_hunt_vfx_display");
    public static final int MAX_LIVE_VFX_DISPLAYS = 96;
    public static final int MIN_VFX_TICKS = 8;
    public static final int MAX_VFX_TICKS = 24;
    private static final float VFX_VIEW_RANGE = 1.5f;

    private static final Map<UUID, BlockDisplay> LIVE_VFX_DISPLAYS = new ConcurrentHashMap<>();
    private static final Set<BukkitTask> LIVE_VFX_TASKS = ConcurrentHashMap.newKeySet();

    private static final Particle.DustOptions SAW =
            new Particle.DustOptions(Color.fromRGB(255, 48, 16), 2.1f);
    private static final Particle.DustOptions GOLD =
            new Particle.DustOptions(Color.fromRGB(255, 200, 40), 1.8f);
    private static final Particle.DustOptions BEAM =
            new Particle.DustOptions(Color.fromRGB(80, 220, 255), 2.2f);
    private static final Particle.DustOptions RAGE =
            new Particle.DustOptions(Color.fromRGB(160, 0, 255), 2.3f);
    private static final Particle.DustOptions CRIMSON =
            new Particle.DustOptions(Color.fromRGB(255, 65, 20), 2.2f);
    private static final Particle.DustOptions FROST =
            new Particle.DustOptions(Color.fromRGB(110, 225, 255), 2.1f);
    private static final Particle.DustOptions DEEP_ICE =
            new Particle.DustOptions(Color.fromRGB(45, 130, 255), 2.3f);
    private static final Particle.DustOptions SAFE_RING =
            new Particle.DustOptions(Color.fromRGB(70, 255, 140), 2.0f);
    private static final Particle.DustOptions ABYSS =
            new Particle.DustOptions(Color.fromRGB(190, 65, 255), 2.1f);
    private static final Particle.DustOptions EMBER_DARK =
            new Particle.DustOptions(Color.fromRGB(196, 52, 18), 1.6f);

    private static final Color FLASH_WHITE = Color.fromRGB(255, 245, 220);
    private static final Color FLASH_CYAN = Color.fromRGB(120, 230, 255);
    private static final Color FLASH_PURPLE = Color.fromRGB(210, 80, 255);
    private static final Color FLASH_ORANGE = Color.fromRGB(255, 120, 40);

    private HuntFx() {}

    // ------------------------------------------------------------------ VFX Display Lifecycle

    public static int clampVfxLifetimeTicks(int ticks) {
        return Math.max(MIN_VFX_TICKS, Math.min(MAX_VFX_TICKS, ticks));
    }

    public static int liveVfxDisplayCount() {
        return LIVE_VFX_DISPLAYS.size();
    }

    public static boolean isTaggedVfxDisplay(Entity entity) {
        if (entity == null) {
            return false;
        }
        try {
            return entity.getPersistentDataContainer().has(VFX_DISPLAY_KEY, PersistentDataType.BYTE);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static void clearAll() {
        for (BukkitTask task : new ArrayList<>(LIVE_VFX_TASKS)) {
            try {
                task.cancel();
            } catch (RuntimeException ignored) {
                // best-effort
            }
        }
        LIVE_VFX_TASKS.clear();
        for (Map.Entry<UUID, BlockDisplay> entry : new ArrayList<>(LIVE_VFX_DISPLAYS.entrySet())) {
            BlockDisplay display = entry.getValue();
            LIVE_VFX_DISPLAYS.remove(entry.getKey());
            if (display != null) {
                try {
                    display.remove();
                } catch (RuntimeException ignored) {
                    // best-effort
                }
            }
        }
        LIVE_VFX_DISPLAYS.clear();
    }

    public static int sweepOrphanDisplays(World world) {
        if (world == null) {
            return 0;
        }
        try {
            return sweepOrphanDisplays(world.getEntitiesByClass(BlockDisplay.class));
        } catch (RuntimeException ignored) {
            try {
                return sweepOrphanDisplays(world.getEntities());
            } catch (RuntimeException ignoredToo) {
                return 0;
            }
        }
    }

    public static int sweepOrphanDisplays(Chunk chunk) {
        if (chunk == null) {
            return 0;
        }
        try {
            Entity[] entities = chunk.getEntities();
            if (entities == null || entities.length == 0) {
                return 0;
            }
            List<Entity> list = new ArrayList<>(entities.length);
            Collections.addAll(list, entities);
            return sweepOrphanDisplays(list);
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    public static int sweepOrphanDisplays(Iterable<? extends Entity> entities) {
        if (entities == null) {
            return 0;
        }
        int removed = 0;
        for (Entity entity : entities) {
            if (entity == null || !isTaggedVfxDisplay(entity)) {
                continue;
            }
            UUID id = safeUuid(entity);
            if (id != null && LIVE_VFX_DISPLAYS.containsKey(id)) {
                continue;
            }
            try {
                entity.remove();
                removed++;
            } catch (RuntimeException ignored) {
                // best-effort
            }
        }
        return removed;
    }

    public static int sweepAllLoadedWorlds() {
        int removed = 0;
        try {
            if (Bukkit.getServer() == null) {
                return 0;
            }
            for (World world : Bukkit.getWorlds()) {
                removed += sweepOrphanDisplays(world);
            }
        } catch (RuntimeException ignored) {
            // unit test environment
        }
        return removed;
    }

    /**
     * Spawns a transient fullbright PDC-tagged 3D {@link BlockDisplay} prop guaranteed to auto-remove
     * within {@code [8..24]} ticks and tracked by {@link #clearAll()}.
     */
    static BlockDisplay spawnTransientProp(
            JavaPlugin plugin,
            Location loc,
            Material material,
            Transformation initial,
            int lifetimeTicks) {
        if (plugin == null || loc == null || loc.getWorld() == null || material == null) {
            return null;
        }
        if (LIVE_VFX_DISPLAYS.size() >= MAX_LIVE_VFX_DISPLAYS) {
            return null;
        }
        int ttl = clampVfxLifetimeTicks(lifetimeTicks);
        World world = loc.getWorld();
        BlockData blockData = safeBlockData(material);
        BlockDisplay spawned;
        try {
            spawned =
                    world.spawn(
                            loc,
                            BlockDisplay.class,
                            display -> {
                                display.setPersistent(false);
                                display.setBillboard(Display.Billboard.FIXED);
                                display.setBrightness(new Display.Brightness(15, 15));
                                display.setShadowRadius(0.0f);
                                display.setShadowStrength(0.0f);
                                display.setViewRange(VFX_VIEW_RANGE);
                                display.setInterpolationDelay(0);
                                display.setInterpolationDuration(2);
                                if (blockData != null) {
                                    display.setBlock(blockData);
                                }
                                if (initial != null) {
                                    display.setTransformation(initial);
                                }
                                display.getPersistentDataContainer()
                                        .set(VFX_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
                            });
        } catch (RuntimeException ignored) {
            return null;
        }
        if (spawned == null) {
            return null;
        }
        UUID id = safeUuid(spawned);
        if (id != null) {
            LIVE_VFX_DISPLAYS.put(id, spawned);
        }
        BukkitTask removeTask = scheduleLater(plugin, () -> removeVfxDisplay(id, spawned), ttl);
        if (removeTask == null) {
            removeVfxDisplay(id, spawned);
            return null;
        }
        return spawned;
    }

    private static void removeVfxDisplay(UUID id, BlockDisplay display) {
        if (id != null) {
            LIVE_VFX_DISPLAYS.remove(id);
        }
        if (display != null) {
            try {
                display.remove();
            } catch (RuntimeException ignored) {
                // best-effort
            }
        }
    }

    private static BukkitTask scheduleLater(JavaPlugin plugin, Runnable action, long delayTicks) {
        if (plugin == null || action == null) {
            return null;
        }
        try {
            final BukkitTask[] holder = new BukkitTask[1];
            BukkitTask task =
                    plugin.getServer()
                            .getScheduler()
                            .runTaskLater(
                                    plugin,
                                    () -> {
                                        if (holder[0] != null) {
                                            LIVE_VFX_TASKS.remove(holder[0]);
                                        }
                                        action.run();
                                    },
                                    Math.max(1L, delayTicks));
            holder[0] = task;
            if (task != null) {
                LIVE_VFX_TASKS.add(task);
            }
            return task;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void animateTransform(
            JavaPlugin plugin, BlockDisplay display, long delayTicks, int interpTicks, Transformation next) {
        if (plugin == null || display == null || next == null) {
            return;
        }
        scheduleLater(
                plugin,
                () -> {
                    try {
                        if (!display.isValid()) {
                            return;
                        }
                        display.setInterpolationDelay(0);
                        display.setInterpolationDuration(Math.max(1, interpTicks));
                        display.setTransformation(next);
                    } catch (RuntimeException ignored) {
                        // best-effort
                    }
                },
                delayTicks);
    }

    static Transformation centeredBoxTransform(
            float sx, float sy, float sz, float rotXRad, float rotYRad, float rotZRad) {
        Quaternionf rot = new Quaternionf().rotateY(rotYRad).rotateX(rotXRad).rotateZ(rotZRad);
        Vector3f trans = rot.transform(new Vector3f(-sx * 0.5f, -sy * 0.5f, -sz * 0.5f));
        return new Transformation(trans, rot, new Vector3f(sx, sy, sz), new Quaternionf());
    }

    static Transformation basePivotTransform(
            float sx, float sy, float sz, float rotXRad, float rotYRad, float rotZRad, float tx, float ty, float tz) {
        Quaternionf rot = new Quaternionf().rotateY(rotYRad).rotateX(rotXRad).rotateZ(rotZRad);
        Vector3f trans = rot.transform(new Vector3f(-sx * 0.5f, 0.0f, -sz * 0.5f));
        trans.add(tx, ty, tz);
        return new Transformation(trans, rot, new Vector3f(sx, sy, sz), new Quaternionf());
    }

    // ------------------------------------------------------------------ Encounter / Shared FX

    public static void overture(Location arena) {
        World world = world(arena);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(arena);
        Location ground = new Location(world, arena.getX(), gy + 0.30d, arena.getZ());
        Location high = new Location(world, arena.getX(), gy + 3.0d, arena.getZ());
        playSound(world, ground, () -> Sound.ENTITY_ENDER_DRAGON_GROWL, 2.4f, 0.55f);
        playSound(world, ground, () -> Sound.BLOCK_BEACON_ACTIVATE, 1.8f, 0.6f);
        playSound(world, ground, () -> Sound.ENTITY_WITHER_AMBIENT, 1.6f, 0.5f);
        burst(high, Particle.TOTEM_OF_UNDYING, 56, 2.4, 0.9, 2.4, 0.30, null);
        burst(ground, Particle.SOUL_FIRE_FLAME, 32, 2.4, 0.20, 2.4, 0.03, null);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_WHITE);
        ring(ground, 8.0, SAW, 56);
        ring(high, 5.5, GOLD, 44);
        world.strikeLightningEffect(ground);
        world.strikeLightningEffect(ground.clone().add(6, 0, 0));
        world.strikeLightningEffect(ground.clone().add(-5, 0, 4));
    }

    public static void presence(LivingEntity boss) {
        Location base = boss.getLocation();
        World world = world(base);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(base);
        Location ground = new Location(world, base.getX(), gy + 0.25d, base.getZ());
        Location high = new Location(world, base.getX(), gy + 2.8d, base.getZ());
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_EMERGE, 1.8f, 0.7f);
        burst(high, Particle.SCULK_SOUL, 24, 1.4, 0.6, 1.4, 0.02, null);
        burst(ground, Particle.SOUL, 20, 1.4, 0.18, 1.4, 0.01, null);
        ring(ground, 4.0, RAGE, 36);
    }

    // ------------------------------------------------------------------ Ashvald dark-fantasy FX (no vanilla confetti)
    // Dedicated to Ashvald only; the shared overture/presence/cagePulse above stay untouched for
    // the other four bosses. Particles hug the ground or sit high so they never blind the camera
    // or fight the Companion 3D renderer (molten glow / slash arcs / ash space).

    public static void ashvaldOverture(Location arena) {
        World world = world(arena);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(arena);
        Location ground = new Location(world, arena.getX(), gy + 0.30d, arena.getZ());
        playSound(world, ground, () -> Sound.ENTITY_WITHER_AMBIENT, 2.2f, 0.45f);
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_EMERGE, 2.0f, 0.55f);
        playSound(world, ground, () -> Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 2.0f, 0.6f);
    }

    public static void ashvaldPresence(LivingEntity boss) {
        Location base = boss.getLocation();
        World world = world(base);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(base);
        Location ground = new Location(world, base.getX(), gy + 0.25d, base.getZ());
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_EMERGE, 1.8f, 0.55f);
    }

    public static void ashvaldCagePulse(Location arena, double radius, double height) {
        World world = world(arena);
        if (world == null) {
            return;
        }
    }

    public static void ashvaldSlashImpact(
            JavaPlugin plugin, Location origin, Vector dir, double range, double halfAngleDeg, boolean molten) {
        World world = world(origin);
        if (world == null || dir == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2.0f, 0.5f);
        playSound(world, ground, () -> Sound.ENTITY_IRON_GOLEM_ATTACK, 1.7f, 0.55f);
    }

    public static void ashvaldFissureImpact(JavaPlugin plugin, Location origin, Vector dir, double length) {
        World world = world(origin);
        if (world == null || dir == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location anchor = new Location(world, origin.getX(), gy + 0.30d, origin.getZ());
        playSound(world, anchor, () -> Sound.BLOCK_BASALT_BREAK, 2.0f, 0.65f);
        playSound(world, anchor, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.8f, 0.65f);
    }

    public static void ashvaldShockwaveImpact(
            JavaPlugin plugin, Location origin, double radius, boolean molten) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.9f, 0.55f);
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 1.7f, 0.5f);
    }

    public static void addPop(Location at) {
        World world = world(at);
        if (world == null) {
            return;
        }
        Location p = new Location(world, at.getX(), HuntGroundAoE.resolveGroundY(at) + 0.35d, at.getZ());
        playSound(world, p, () -> Sound.ENTITY_ZOMBIE_DEATH, 1.1f, 0.6f);
        burst(p, Particle.SOUL, 14, 0.4, 0.2, 0.4, 0.02, null);
        burst(p, Particle.DUST, 12, 0.35, 0.15, 0.35, 0, SAW);
    }

    public static void summon(Location base, int count) {
        World world = world(base);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(base);
        Location ground = new Location(world, base.getX(), gy + 0.28d, base.getZ());
        playSound(world, ground, () -> Sound.ENTITY_ZOMBIE_INFECT, 1.8f, 0.55f);
        playSound(world, ground, () -> Sound.ENTITY_EVOKER_CAST_SPELL, 1.4f, 0.7f);
        playSound(world, ground, () -> Sound.BLOCK_SCULK_SHRIEKER_SHRIEK, 1.2f, 0.8f);
        burst(ground, Particle.TRIAL_SPAWNER_DETECTION, 32, 2.2, 0.25, 2.2, 0, null);
        burst(ground, Particle.SOUL, 20, 1.8, 0.20, 1.8, 0.02, null);
        ring(ground, 6.0 + count * 0.4, RAGE, 40);
    }

    public static void enrage(LivingEntity boss) {
        Location base = boss.getLocation();
        World world = world(base);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(base);
        Location ground = new Location(world, base.getX(), gy + 0.30d, base.getZ());
        Location high = new Location(world, base.getX(), gy + 3.1d, base.getZ());
        boss.setGlowing(true);
        playSound(world, ground, () -> Sound.ENTITY_ENDER_DRAGON_GROWL, 2.6f, 0.45f);
        playSound(world, ground, () -> Sound.ITEM_TOTEM_USE, 1.8f, 0.55f);
        playSound(world, ground, () -> Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 2.2f, 0.7f);
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_ROAR, 1.6f, 0.8f);
        burst(high, Particle.TOTEM_OF_UNDYING, 80, 2.4, 0.9, 2.4, 0.45, null);
        burst(high, Particle.FLASH, 2, 0.2, 0.2, 0.2, 0, FLASH_PURPLE);
        burst(ground, Particle.LAVA, 24, 1.8, 0.20, 1.8, 0, null);
        ring(ground, 10.0, RAGE, 64);
        ring(high, 7.0, SAW, 48);
        world.strikeLightningEffect(ground);
        world.strikeLightningEffect(ground.clone().add(4, 0, 4));
        world.strikeLightningEffect(ground.clone().add(-4, 0, -3));
        world.strikeLightningEffect(ground.clone().add(5, 0, -4));
    }

    public static void phaseShift(Location origin) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.28d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.8d, origin.getZ());
        playSound(world, ground, () -> Sound.BLOCK_BEACON_DEACTIVATE, 1.6f, 0.5f);
        playSound(world, ground, () -> Sound.ENTITY_WITHER_HURT, 1.3f, 0.4f);
        burst(high, Particle.WITCH, 28, 1.5, 0.5, 1.5, 0.04, null);
        ring(ground, 5.0, GOLD, 40);
        ring(high, 3.8, RAGE, 32);
    }

    public static void blinkWindup(Location from, Location to) {
        World world = world(from);
        if (world == null) {
            return;
        }
        double gyFrom = HuntGroundAoE.resolveGroundY(from);
        playSound(world, from, () -> Sound.ENTITY_ENDERMAN_TELEPORT, 1.6f, 0.7f);
        burst(new Location(world, from.getX(), gyFrom + 0.45d, from.getZ()), Particle.PORTAL, 26, 0.7, 0.25, 0.7, 0.3, null);
        burst(new Location(world, from.getX(), gyFrom + 2.7d, from.getZ()), Particle.PORTAL, 22, 0.7, 0.4, 0.7, 0.3, null);
        if (to != null && to.getWorld() != null) {
            double gyTo = HuntGroundAoE.resolveGroundY(to);
            Location toGround = new Location(to.getWorld(), to.getX(), gyTo + 0.22d, to.getZ());
            burst(toGround, Particle.REVERSE_PORTAL, 22, 0.6, 0.2, 0.6, 0.2, null);
            ring(toGround, HuntAim.LANDING_RADIUS, RAGE, 32);
        }
    }

    public static void blinkArrive(Location at) {
        World world = world(at);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(at);
        Location ground = new Location(world, at.getX(), gy + 0.25d, at.getZ());
        Location high = new Location(world, at.getX(), gy + 2.75d, at.getZ());
        playSound(world, ground, () -> Sound.ENTITY_ENDERMAN_TELEPORT, 1.8f, 1.15f);
        burst(ground, Particle.PORTAL, 28, 1.0, 0.25, 1.0, 0.4, null);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_PURPLE);
        ring(ground, 4.0, SAW, 28);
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
            burst(p, Particle.END_ROD, 6, 0.04, height * 0.4, 0.04, 0.01, null);
        }
    }

    /** Ground-hugging telegraph accents (never eye-level clouds). */
    public static void telegraphExtra(Location origin, double radius, HuntTelegraph.Kind kind) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location at = new Location(world, origin.getX(), gy + 0.18d, origin.getZ());
        ring(at, radius, kind == HuntTelegraph.Kind.THRUST ? BEAM : SAW, 24);
        if (kind == HuntTelegraph.Kind.THRUST) {
            burst(at.clone().add(0, 2.6, 0), Particle.END_ROD, 8, 0.12, 0.5, 0.12, 0.02, null);
            burst(at.clone().add(0, 0.25, 0), Particle.ELECTRIC_SPARK, 6, 0.35, 0.12, 0.35, 0.03, null);
        } else if (kind == HuntTelegraph.Kind.SLAM) {
            burst(at.clone().add(0, 0.25, 0), Particle.CRIT, 8, radius * 0.25, 0.12, radius * 0.25, 0.08, null);
        } else if (kind == HuntTelegraph.Kind.LANDING) {
            burst(at.clone().add(0, 0.28, 0), Particle.REVERSE_PORTAL, 12, radius * 0.25, 0.15, radius * 0.25, 0.15, null);
        } else {
            burst(at.clone().add(0, 0.22, 0), Particle.SOUL_FIRE_FLAME, 6, radius * 0.2, 0.12, radius * 0.2, 0.01, null);
        }
    }

    // ------------------------------------------------------------------ Ignis Rex AAA VFX

    public static void flameSweepWindup(JavaPlugin plugin, Location origin, Vector dir) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.30d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.80d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_ENDER_DRAGON_GROWL, 2.0f, 0.85f);
        playSound(world, ground, () -> Sound.ENTITY_BLAZE_SHOOT, 1.8f, 0.55f);
        for (int tick = 0; tick <= 14; tick += 4) {
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(ground) == null) {
                            return;
                        }
                        for (int fan = -2; fan <= 2; fan++) {
                            Vector v = rotateY(dir, Math.toRadians(fan * 19));
                            for (int i = 2; i <= 6; i++) {
                                Location p = ground.clone().add(v.clone().multiply(i * 1.9));
                                burst(p, Particle.DUST, 1, 0.04, 0.04, 0.04, 0, CRIMSON);
                                if (i % 2 == 0) {
                                    burst(p, Particle.LAVA, 1, 0.08, 0.06, 0.08, 0, null);
                                }
                            }
                            Location arc = high.clone().add(v.clone().multiply(5.5));
                            burst(arc, Particle.FLAME, 2, 0.15, 0.15, 0.15, 0.02, null);
                        }
                    },
                    tick);
        }
    }

    /** Ignis Rex fiery wing-sweep 3D arc ribbons across the cone + stereo flame roar. */
    public static void flameSweepImpact(
            JavaPlugin plugin, Location origin, Vector dir, double length, double halfAngleDeg) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location base = new Location(world, origin.getX(), gy, origin.getZ());
        playSound(world, base, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.7f, 0.62f);
        playSound(world, base, () -> Sound.ENTITY_BLAZE_SHOOT, 2.0f, 0.45f);
        playSound(world, base, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.9f, 0.40f);

        float baseYaw = HuntGroundAoE.directionYawRad(dir.getX(), dir.getZ());
        double halfRad = Math.toRadians(halfAngleDeg);
        int ribbons = 7;
        for (int i = 0; i < ribbons; i++) {
            double t = (double) i / (ribbons - 1);
            double ang = baseYaw - halfRad + t * 2.0d * halfRad;
            double distStart = length * 0.25d;
            double distEnd = length * 0.88d;
            double sx0 = base.getX() + Math.sin(ang) * distStart;
            double sz0 = base.getZ() + Math.cos(ang) * distStart;
            Material mat = (i % 2 == 0) ? Material.ORANGE_STAINED_GLASS : Material.MAGMA_BLOCK;
            double yLow = gy + 0.26d + (i % 2) * 0.08d;
            BlockDisplay blade =
                    spawnTransientProp(
                            plugin,
                            new Location(world, sx0, yLow, sz0),
                            mat,
                            basePivotTransform(0.32f, 0.18f, 1.15f, -0.18f, (float) ang, 0.0f, 0f, 0f, 0f),
                            14);
            if (blade != null) {
                float dx = (float) (Math.sin(ang) * (distEnd - distStart));
                float dz = (float) (Math.cos(ang) * (distEnd - distStart));
                animateTransform(
                        plugin,
                        blade,
                        1L,
                        6,
                        basePivotTransform(0.68f, 0.22f, 2.2f, -0.06f, (float) ang, 0.0f, dx, 0.10f, dz));
                animateTransform(
                        plugin,
                        blade,
                        9L,
                        4,
                        basePivotTransform(0.10f, 0.04f, 0.4f, 0.0f, (float) ang, 0.0f, dx, -0.05f, dz));
            }
            // High fiery wing arc well above eye level
            Location highArc =
                    new Location(
                            world,
                            base.getX() + Math.sin(ang) * (length * 0.65d),
                            gy + 2.85d,
                            base.getZ() + Math.cos(ang) * (length * 0.65d));
            burst(highArc, Particle.FLAME, 3, 0.18, 0.15, 0.18, 0.02, null);
            burst(new Location(world, base.getX() + Math.sin(ang) * length, gy + 0.22d, base.getZ() + Math.cos(ang) * length), Particle.LAVA, 2, 0.12, 0.08, 0.12, 0, null);
        }
        burst(new Location(world, base.getX(), gy + 2.9d, base.getZ()), Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
    }

    public static void tailWhipWindup(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2.0f, 0.4f);
        playSound(world, ground, () -> Sound.ENTITY_RAVAGER_ROAR, 1.6f, 0.7f);
        ring(ground, radius, CRIMSON, 44);
        burst(ground, Particle.LAVA, 16, radius * 0.28, 0.14, radius * 0.28, 0, null);
    }

    public static void meteorStompWindup(JavaPlugin plugin, Location target, double radius) {
        meteorStompWindup(plugin, target, radius, 22);
    }

    /**
     * Ignis Rex falling glowing 3D meteor ({@code MAGMA_BLOCK} core + {@code ORANGE_STAINED_GLASS}
     * shell) timed to crash right as the red AoE circle fills.
     */
    public static void meteorStompWindup(
            JavaPlugin plugin, Location target, double radius, int impactDelayTicks) {
        World world = world(target);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(target);
        Location ground = new Location(world, target.getX(), gy + 0.20d, target.getZ());
        playSound(world, ground, () -> Sound.ENTITY_BLAZE_AMBIENT, 1.5f, 0.6f);
        ring(ground, radius, CRIMSON, 28);
        burst(new Location(world, target.getX(), gy + 4.8d, target.getZ()), Particle.FLAME, 14, 0.5, 0.7, 0.5, 0.02, null);
        burst(new Location(world, target.getX(), gy + 3.0d, target.getZ()), Particle.LAVA, 8, 0.4, 0.25, 0.4, 0, null);

        int flightTicks = clampVfxLifetimeTicks(Math.min(20, Math.max(10, impactDelayTicks)));
        long launchDelay = Math.max(0L, impactDelayTicks - flightTicks);
        Runnable launchMeteor =
                () -> {
                    Location spawnTop = new Location(world, target.getX(), gy + 10.5d, target.getZ());
                    BlockDisplay core =
                            spawnTransientProp(
                                    plugin,
                                    spawnTop,
                                    Material.MAGMA_BLOCK,
                                    centeredBoxTransform(0.85f, 0.85f, 0.85f, 0.3f, 0.4f, 0.2f),
                                    flightTicks);
                    BlockDisplay shell =
                            spawnTransientProp(
                                    plugin,
                                    spawnTop,
                                    Material.ORANGE_STAINED_GLASS,
                                    centeredBoxTransform(1.28f, 1.28f, 1.28f, -0.4f, 0.8f, 0.5f),
                                    flightTicks);
                    int dropInterp = Math.max(4, flightTicks - 2);
                    if (core != null) {
                        Transformation landedCore = centeredBoxTransform(1.05f, 1.05f, 1.05f, 2.2f, 3.1f, 1.7f);
                        landedCore.getTranslation().add(0.0f, -10.0f, 0.0f);
                        animateTransform(plugin, core, 1L, dropInterp, landedCore);
                    }
                    if (shell != null) {
                        Transformation landedShell = centeredBoxTransform(1.52f, 1.52f, 1.52f, -2.5f, -2.9f, 2.1f);
                        landedShell.getTranslation().add(0.0f, -10.0f, 0.0f);
                        animateTransform(plugin, shell, 1L, dropInterp, landedShell);
                    }
                };
        if (launchDelay == 0L) {
            launchMeteor.run();
        } else {
            scheduleLater(plugin, launchMeteor, launchDelay);
        }
    }

    /** Ignis Rex expanding floor fire shockwave ring + layered stereo bass audio. */
    public static void ignisShockwaveImpact(
            JavaPlugin plugin, Location origin, double radius, boolean launch) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.95d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.9f, launch ? 0.45f : 0.62f);
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 1.7f, 0.65f);
        playSound(world, ground, () -> Sound.ENTITY_BLAZE_SHOOT, 1.5f, 1.25f);
        if (launch) {
            playSound(world, ground, () -> Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.8f, 0.55f);
        }
        spawnExpandingShockwaveRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                Math.max(0.8d, radius * 0.22d),
                radius,
                8,
                Material.MAGMA_BLOCK,
                Material.ORANGE_STAINED_GLASS,
                14);
        burst(ground, Particle.LAVA, 20, radius * 0.35, 0.14, radius * 0.35, 0, null);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
        ring(ground, radius, CRIMSON, 48);
        ring(high, radius * 0.65, GOLD, 32);
        HuntTelegraph.drawStatic(ground, radius, Particle.CRIT, 36);
    }

    public static void infernoNovaWindup(
            JavaPlugin plugin, Location origin, double safeInner, double safeOuter, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location at = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.2d, origin.getZ());
        playSound(world, at, () -> Sound.ENTITY_WITHER_SPAWN, 1.8f, 0.75f);
        playSound(world, at, () -> Sound.BLOCK_BEACON_DEACTIVATE, 1.8f, 0.6f);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 4) {
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(at) == null) {
                            return;
                        }
                        ring(at, safeInner, SAFE_RING, 36);
                        ring(at, safeOuter, SAFE_RING, 48);
                        ring(high, safeInner * 0.7, CRIMSON, 28);
                        burst(high, Particle.LAVA, 12, 1.4, 0.35, 1.4, 0, null);
                    },
                    tick);
        }
    }

    public static void infernoNovaImpact(Location origin, double safeInner, double safeOuter) {
        infernoNovaImpact(null, origin, safeInner, safeOuter);
    }

    public static void infernoNovaImpact(
            JavaPlugin plugin, Location origin, double safeInner, double safeOuter) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.3d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 2.2f, 0.48f);
        playSound(world, ground, () -> Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1.8f, 0.75f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.5f, 1.35f);
        if (plugin != null) {
            spawnExpandingShockwaveRing(
                    plugin,
                    world,
                    origin.getX(),
                    gy,
                    origin.getZ(),
                    1.0d,
                    safeInner,
                    6,
                    Material.MAGMA_BLOCK,
                    Material.ORANGE_STAINED_GLASS,
                    16);
            spawnExpandingShockwaveRing(
                    plugin,
                    world,
                    origin.getX(),
                    gy,
                    origin.getZ(),
                    safeOuter + 0.5d,
                    22.5d,
                    8,
                    Material.ORANGE_STAINED_GLASS,
                    Material.MAGMA_BLOCK,
                    16);
        }
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
        ring(ground, safeInner - 0.4, CRIMSON, 40);
        ring(ground, safeOuter + 2.0, CRIMSON, 56);
        ring(ground, (safeInner + safeOuter) * 0.5, SAFE_RING, 40);
        ring(high, safeInner, GOLD, 36);
    }

    // ------------------------------------------------------------------ Glacies Mech AAA VFX

    public static void frostLanceWindup(JavaPlugin plugin, Location origin, Vector dir, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.22d, origin.getZ());
        playSound(world, ground, () -> Sound.BLOCK_GLASS_BREAK, 1.6f, 1.5f);
        playSound(world, ground, () -> Sound.ENTITY_BREEZE_SHOOT, 1.5f, 1.3f);
        for (int i = 1; i <= 9; i++) {
            Location p = ground.clone().add(dir.clone().multiply(i * 1.7));
            burst(p, Particle.DUST, 2, 0.06, 0.04, 0.06, 0, FROST);
            burst(p, Particle.END_ROD, 1, 0.04, 0.04, 0.04, 0.01, null);
        }
    }

    /**
     * Glacies Mech flying 3D cryo-lance ({@code BLUE_ICE} spear + {@code LIGHT_BLUE_STAINED_GLASS}
     * fins) zipping along the line well below eye level.
     */
    public static void frostLanceFire(JavaPlugin plugin, Location origin, Vector dir, double length) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location start = new Location(world, origin.getX(), gy + 0.70d, origin.getZ());
        playSound(world, start, () -> Sound.BLOCK_GLASS_BREAK, 1.9f, 1.25f);
        playSound(world, start, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.6f, 1.6f);
        playSound(world, start, () -> Sound.ENTITY_BREEZE_SHOOT, 1.7f, 0.85f);

        float yaw = HuntGroundAoE.directionYawRad(dir.getX(), dir.getZ());
        double travel = Math.max(2.0d, length - 1.5d);
        float dx = (float) (Math.sin(yaw) * travel);
        float dz = (float) (Math.cos(yaw) * travel);

        BlockDisplay shaft =
                spawnTransientProp(
                        plugin,
                        start,
                        Material.BLUE_ICE,
                        basePivotTransform(0.28f, 0.26f, 3.2f, 0.0f, yaw, 0.0f, 0f, 0f, 0f),
                        12);
        BlockDisplay fins =
                spawnTransientProp(
                        plugin,
                        start,
                        Material.LIGHT_BLUE_STAINED_GLASS,
                        basePivotTransform(0.62f, 0.34f, 1.5f, 0.0f, yaw, (float) (Math.PI * 0.25), 0f, 0.04f, 0f),
                        12);
        if (shaft != null) {
            animateTransform(
                    plugin,
                    shaft,
                    1L,
                    7,
                    basePivotTransform(0.28f, 0.26f, 3.4f, 0.0f, yaw, 0.0f, dx, 0.0f, dz));
        }
        if (fins != null) {
            animateTransform(
                    plugin,
                    fins,
                    1L,
                    7,
                    basePivotTransform(0.55f, 0.30f, 1.6f, 0.0f, yaw, (float) (Math.PI * 1.25), dx, 0.04f, dz));
        }
        for (int i = 1; i <= 8; i++) {
            Location rail = new Location(world, origin.getX() + Math.sin(yaw) * (i * length / 8.0d), gy + 0.20d, origin.getZ() + Math.cos(yaw) * (i * length / 8.0d));
            burst(rail, Particle.DUST, 2, 0.10, 0.05, 0.10, 0, DEEP_ICE);
            burst(rail, Particle.SNOWFLAKE, 2, 0.14, 0.08, 0.14, 0.01, null);
        }
    }

    public static void cryoPrisonWindup(JavaPlugin plugin, Location target, double radius) {
        World world = world(target);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(target);
        Location ground = new Location(world, target.getX(), gy + 0.22d, target.getZ());
        playSound(world, ground, () -> Sound.BLOCK_POWDER_SNOW_FALL, 1.8f, 0.7f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.6f, 1.2f);
        ring(ground, radius, FROST, 32);
        burst(ground, Particle.SNOWFLAKE, 12, radius * 0.30, 0.15, radius * 0.30, 0.01, null);
    }

    /** Glacies Mech rising jagged {@code PACKED_ICE}/{@code BLUE_ICE} crystal spires bursting from ground. */
    public static void cryoPrisonBurst(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.22d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.85d, origin.getZ());
        playSound(world, ground, () -> Sound.BLOCK_GLASS_BREAK, 2.0f, 0.65f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.8f, 0.9f);
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_HURT_FREEZE, 1.8f, 0.8f);
        spawnRisingSpireRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                Math.max(1.2d, radius * 0.85d),
                8,
                2.35f,
                -0.22f,
                Material.PACKED_ICE,
                Material.BLUE_ICE,
                22);
        ring(ground, radius, DEEP_ICE, 40);
        ring(high, radius * 0.55, FROST, 24);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
    }

    public static void blizzardRingWindup(
            JavaPlugin plugin, Location origin, double safeInner, double outerRadius, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location at = new Location(world, origin.getX(), gy + 0.22d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.0d, origin.getZ());
        playSound(world, at, () -> Sound.ENTITY_BREEZE_IDLE_AIR, 2.0f, 0.7f);
        playSound(world, at, () -> Sound.BLOCK_BEACON_AMBIENT, 1.8f, 1.5f);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 4) {
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(at) == null) {
                            return;
                        }
                        ring(at, safeInner, SAFE_RING, 36);
                        ring(at, outerRadius, DEEP_ICE, 56);
                        ring(high, (safeInner + outerRadius) * 0.5, FROST, 36);
                    },
                    tick);
        }
    }

    public static void blizzardRingImpact(
            JavaPlugin plugin, Location origin, double safeInner, double outerRadius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.0d, origin.getZ());
        playSound(world, ground, () -> Sound.BLOCK_GLASS_BREAK, 2.1f, 0.55f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.8f, 1.25f);
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_HURT_FREEZE, 1.9f, 0.75f);
        spawnExpandingShockwaveRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                safeInner + 0.5d,
                outerRadius,
                10,
                Material.BLUE_ICE,
                Material.LIGHT_BLUE_STAINED_GLASS,
                16);
        ring(ground, safeInner, SAFE_RING, 36);
        ring(ground, outerRadius, DEEP_ICE, 56);
        ring(high, (safeInner + outerRadius) * 0.5, FROST, 36);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
    }

    public static void absoluteZeroWindup(JavaPlugin plugin, Location origin, double radius, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location at = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.2d, origin.getZ());
        playSound(world, at, () -> Sound.ENTITY_WARDEN_SONIC_CHARGE, 2.0f, 1.5f);
        playSound(world, at, () -> Sound.BLOCK_GLASS_BREAK, 1.8f, 0.6f);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 6) {
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(at) == null) {
                            return;
                        }
                        ring(at, radius, DEEP_ICE, 56);
                        ring(at, radius * 0.55, FROST, 36);
                        ring(high, radius * 0.45, FROST, 32);
                    },
                    tick);
        }
    }

    public static void absoluteZeroImpact(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.2d, origin.getZ());
        playSound(world, ground, () -> Sound.BLOCK_GLASS_BREAK, 2.2f, 0.5f);
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.8f, 0.55f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.9f, 0.85f);
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_HURT_FREEZE, 2.0f, 0.65f);
        spawnExpandingShockwaveRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                1.5d,
                radius,
                10,
                Material.BLUE_ICE,
                Material.LIGHT_BLUE_STAINED_GLASS,
                16);
        spawnRisingSpireRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                radius * 0.72d,
                8,
                2.9f,
                0.24f,
                Material.PACKED_ICE,
                Material.BLUE_ICE,
                20);
        ring(ground, radius, DEEP_ICE, 56);
        ring(high, radius * 0.65, FROST, 40);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
    }

    public static void cryoImpact(Location origin, double radius) {
        cryoImpact(null, origin, radius);
    }

    public static void cryoImpact(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.8d, origin.getZ());
        playSound(world, ground, () -> Sound.BLOCK_GLASS_BREAK, 2.0f, 0.7f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.5f, 1.35f);
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_HURT_FREEZE, 1.8f, 0.8f);
        if (plugin != null) {
            spawnExpandingShockwaveRing(
                    plugin,
                    world,
                    origin.getX(),
                    gy,
                    origin.getZ(),
                    Math.max(0.5d, radius * 0.2d),
                    radius,
                    6,
                    Material.BLUE_ICE,
                    Material.LIGHT_BLUE_STAINED_GLASS,
                    14);
        }
        burst(ground, Particle.SNOWFLAKE, 16, radius * 0.30, 0.16, radius * 0.30, 0.02, null);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
        ring(ground, radius, DEEP_ICE, 44);
        ring(high, radius * 0.60, FROST, 28);
    }

    // ------------------------------------------------------------------ Nikillum & Cho'Gath AAA VFX

    public static void slashWindup(JavaPlugin plugin, Location origin, Vector dir) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.28d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.75d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2.0f, 0.45f);
        playSound(world, ground, () -> Sound.ITEM_TRIDENT_RIPTIDE_3, 1.6f, 0.55f);
        playSound(world, ground, () -> Sound.ENTITY_BLAZE_SHOOT, 1.2f, 0.4f);
        burst(high, Particle.SWEEP_ATTACK, 5, 1.0, 0.3, 1.0, 0, null);
        for (int tick = 0; tick <= 8; tick += 4) {
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(ground) == null) {
                            return;
                        }
                        for (int fan = -2; fan <= 2; fan++) {
                            Vector v = rotateY(dir, Math.toRadians(fan * 20));
                            for (int i = 2; i <= 6; i++) {
                                Location p = ground.clone().add(v.clone().multiply(i * 1.5));
                                burst(p, Particle.DUST, 1, 0, 0, 0, 0, SAW);
                                if (i % 2 == 0) {
                                    burst(p, Particle.SOUL_FIRE_FLAME, 1, 0.08, 0.06, 0.08, 0.01, null);
                                }
                            }
                        }
                    },
                    tick);
        }
    }

    /** Nikillum / Cho'Gath dark obsidian & amethyst slash ribbons sweeping across cone. */
    public static void abyssalSlashImpact(
            JavaPlugin plugin, Location origin, Vector dir, double length, double halfAngleDeg) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 2.0f, 0.38f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.6f, 0.65f);
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 1.4f, 0.80f);

        float baseYaw = HuntGroundAoE.directionYawRad(dir.getX(), dir.getZ());
        double halfRad = Math.toRadians(halfAngleDeg);
        int ribbons = 6;
        for (int i = 0; i < ribbons; i++) {
            double t = (double) i / (ribbons - 1);
            double ang = baseYaw - halfRad + t * 2.0d * halfRad;
            double dist0 = length * 0.20d;
            double dist1 = length * 0.85d;
            Material mat = (i % 2 == 0) ? Material.AMETHYST_BLOCK : Material.PURPLE_STAINED_GLASS;
            BlockDisplay slash =
                    spawnTransientProp(
                            plugin,
                            new Location(world, origin.getX() + Math.sin(ang) * dist0, gy + 0.34d, origin.getZ() + Math.cos(ang) * dist0),
                            mat,
                            basePivotTransform(0.24f, 0.16f, 1.1f, 0.0f, (float) ang, 0.28f, 0f, 0f, 0f),
                            12);
            if (slash != null) {
                float dx = (float) (Math.sin(ang) * (dist1 - dist0));
                float dz = (float) (Math.cos(ang) * (dist1 - dist0));
                animateTransform(
                        plugin,
                        slash,
                        1L,
                        5,
                        basePivotTransform(0.56f, 0.18f, 2.3f, 0.0f, (float) ang, -0.22f, dx, 0.12f, dz));
            }
            Location edge =
                    new Location(
                            world,
                            origin.getX() + Math.sin(ang) * length,
                            gy + 0.24d,
                            origin.getZ() + Math.cos(ang) * length);
            burst(edge, Particle.DUST, 2, 0.10, 0.06, 0.10, 0, ABYSS);
            Location highArc =
                    new Location(
                            world,
                            origin.getX() + Math.sin(ang) * (length * 0.65d),
                            gy + 2.75d,
                            origin.getZ() + Math.cos(ang) * (length * 0.65d));
            burst(highArc, Particle.SWEEP_ATTACK, 1, 0, 0, 0, 0, null);
        }
    }

    public static void spinWindup(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location root = new Location(world, origin.getX(), gy, origin.getZ());
        playSound(world, root, () -> Sound.ENTITY_ELDER_GUARDIAN_CURSE, 1.8f, 0.6f);
        playSound(world, root, () -> Sound.ITEM_TRIDENT_RIPTIDE_1, 1.5f, 0.35f);
        playSound(world, root, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.3f);
        for (int tick = 0; tick <= 18; tick += 3) {
            int t = tick;
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(root) == null) {
                            return;
                        }
                        double spin = t * 0.55;
                        for (int i = 0; i < 20; i++) {
                            double a = spin + i * (Math.PI * 2 / 20);
                            Location p = root.clone().add(Math.cos(a) * radius, 0.28 + (i % 2) * 0.22, Math.sin(a) * radius);
                            burst(p, Particle.DUST, 1, 0, 0, 0, 0, GOLD);
                            if (i % 3 == 0) {
                                burst(root.clone().add(Math.cos(a) * (radius * 0.7), 2.75, Math.sin(a) * (radius * 0.7)), Particle.SOUL_FIRE_FLAME, 1, 0.05, 0.05, 0.05, 0.01, null);
                            }
                        }
                    },
                    tick);
        }
    }

    public static void beamWindup(JavaPlugin plugin, Location origin, Vector dir, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.26d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.70d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_WITHER_SHOOT, 1.6f, 1.35f);
        playSound(world, ground, () -> Sound.BLOCK_BEACON_POWER_SELECT, 2.0f, 1.6f);
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.7f, 1.2f);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_CYAN);
        int last = Math.max(8, warnTicks);
        for (int tick = 0; tick <= last; tick += 4) {
            scheduleLater(
                    plugin,
                    () -> {
                        if (world(ground) == null) {
                            return;
                        }
                        for (int i = 1; i <= 12; i++) {
                            Location lowP = ground.clone().add(dir.clone().multiply(i * 1.45));
                            burst(lowP, Particle.DUST, 1, 0.04, 0.04, 0.04, 0, BEAM);
                            burst(lowP, Particle.ELECTRIC_SPARK, 1, 0.08, 0.06, 0.08, 0.01, null);
                            if (i % 2 == 0) {
                                Location hiP = high.clone().add(dir.clone().multiply(i * 1.45));
                                burst(hiP, Particle.END_ROD, 1, 0.04, 0.04, 0.04, 0.01, null);
                            }
                        }
                    },
                    tick);
        }
    }

    /** Nikillum 3D abyssal energy beam lance + bass boom. */
    public static void abyssalBeamImpact(JavaPlugin plugin, Location origin, Vector dir, double length) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location anchor = new Location(world, origin.getX(), gy + 0.45d, origin.getZ());
        playSound(world, anchor, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.9f, 0.48f);
        playSound(world, anchor, () -> Sound.BLOCK_BEACON_DEACTIVATE, 1.9f, 0.55f);
        playSound(world, anchor, () -> Sound.ENTITY_WARDEN_ROAR, 1.5f, 1.15f);

        float yaw = HuntGroundAoE.directionYawRad(dir.getX(), dir.getZ());
        float len = (float) Math.max(2.0d, length);
        BlockDisplay core =
                spawnTransientProp(
                        plugin,
                        anchor,
                        Material.AMETHYST_BLOCK,
                        HuntGroundAoE.anchoredSlabTransformation(0.55f, 0.36f, len, 0.0f, yaw),
                        14);
        BlockDisplay sheath =
                spawnTransientProp(
                        plugin,
                        new Location(world, origin.getX(), gy + 0.38d, origin.getZ()),
                        Material.PURPLE_STAINED_GLASS,
                        HuntGroundAoE.anchoredSlabTransformation(1.15f, 0.52f, len, 0.0f, yaw),
                        14);
        if (core != null) {
            animateTransform(
                    plugin,
                    core,
                    6L,
                    6,
                    HuntGroundAoE.anchoredSlabTransformation(0.10f, 0.08f, len, 0.0f, yaw));
        }
        if (sheath != null) {
            animateTransform(
                    plugin,
                    sheath,
                    6L,
                    6,
                    HuntGroundAoE.anchoredSlabTransformation(0.18f, 0.10f, len, 0.0f, yaw));
        }
        for (int i = 1; i <= 10; i++) {
            double d = len * (i / 10.0d);
            Location lowP = new Location(world, origin.getX() + Math.sin(yaw) * d, gy + 0.22d, origin.getZ() + Math.cos(yaw) * d);
            burst(lowP, Particle.DUST, 2, 0.12, 0.05, 0.12, 0, BEAM);
            if (i % 2 == 0) {
                Location hiP = new Location(world, origin.getX() + Math.sin(yaw) * d, gy + 2.85d, origin.getZ() + Math.cos(yaw) * d);
                burst(hiP, Particle.END_ROD, 2, 0.06, 0.06, 0.06, 0.02, null);
            }
        }
        burst(new Location(world, origin.getX(), gy + 2.9d, origin.getZ()), Particle.FLASH, 1, 0, 0, 0, 0, FLASH_PURPLE);
    }

    public static void comboAnnounce(Location origin) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.28d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 3.0d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_ENDER_DRAGON_GROWL, 2.2f, 0.8f);
        playSound(world, ground, () -> Sound.ENTITY_EVOKER_PREPARE_ATTACK, 1.8f, 0.7f);
        burst(high, Particle.TOTEM_OF_UNDYING, 36, 1.6, 0.7, 1.6, 0.35, null);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_PURPLE);
        ring(ground, 6.0, RAGE, 48);
    }

    public static void ruptureWindup(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.20d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.6f, 0.55f);
        ring(ground, radius, SAW, 36);
        burst(ground, Particle.CRIT, 16, radius * 0.3, 0.14, radius * 0.3, 0.12, null);
    }

    /** Cho'Gath dark obsidian & amethyst rupture spikes erupting sharply from the ground. */
    public static void ruptureSpikesBurst(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.9d, origin.getZ());
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 2.0f, 0.55f);
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.7f, 0.50f);
        playSound(world, ground, () -> Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.7f, 0.60f);
        spawnRisingSpireRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                Math.max(0.9d, radius * 0.58d),
                7,
                2.35f,
                0.22f,
                Material.OBSIDIAN,
                Material.AMETHYST_BLOCK,
                18);
        ring(ground, radius, ABYSS, 44);
        ring(high, radius * 0.55, SAW, 24);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_PURPLE);
    }

    public static void spikesWindup(JavaPlugin plugin, Location origin, Vector dir) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.8f, 0.4f);
        burst(ground.clone().add(0, 2.5, 0), Particle.SWEEP_ATTACK, 4, 0.9, 0.2, 0.9, 0, null);
        ring(ground.clone().add(dir.clone().multiply(4)), 2.8, SAW, 24);
    }

    public static void screamWindup(JavaPlugin plugin, Location origin, Vector dir, int warnTicks) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.25d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.85d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_ENDER_DRAGON_GROWL, 2.2f, 0.7f);
        playSound(world, ground, () -> Sound.ENTITY_WARDEN_ROAR, 1.7f, 0.65f);
        burst(high, Particle.SONIC_BOOM, 2, 0.2, 0.2, 0.2, 0, null);
        burst(ground.clone().add(dir.clone().multiply(3.5)), Particle.SCULK_SOUL, 16, 0.8, 0.18, 0.8, 0.02, null);
    }

    public static void feastWindup(JavaPlugin plugin, Location origin) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_EVOKER_PREPARE_ATTACK, 1.8f, 0.5f);
        playSound(world, ground, () -> Sound.ENTITY_RAVAGER_ROAR, 1.5f, 0.55f);
        ring(ground, 3.8, RAGE, 32);
        burst(ground, Particle.LAVA, 12, 0.9, 0.15, 0.9, 0, null);
    }

    /** Cho'Gath snapping obsidian/crimson jaw fangs + deep bass crunch. */
    public static void feastImpact(JavaPlugin plugin, Location origin, double radius) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 2.1f, 0.45f);
        playSound(world, ground, () -> Sound.ENTITY_RAVAGER_ROAR, 1.9f, 0.50f);
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.6f, 0.55f);
        spawnRisingSpireRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                Math.max(1.0d, radius * 0.72d),
                6,
                2.1f,
                -0.32f,
                Material.OBSIDIAN,
                Material.RED_CONCRETE,
                14);
        ring(ground, radius, CRIMSON, 36);
        burst(new Location(world, origin.getX(), gy + 2.8d, origin.getZ()), Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
    }

    /** Nikillum / Cho'Gath layered dark obsidian & amethyst shockwave ring. */
    public static void abyssalShockwaveImpact(
            JavaPlugin plugin, Location origin, double radius, boolean launch) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.24d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.9d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.9f, launch ? 0.42f : 0.60f);
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 1.7f, 0.62f);
        playSound(world, ground, () -> Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.5f, 0.65f);
        if (launch) {
            playSound(world, ground, () -> Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.8f, 0.55f);
        }
        spawnExpandingShockwaveRing(
                plugin,
                world,
                origin.getX(),
                gy,
                origin.getZ(),
                Math.max(0.8d, radius * 0.22d),
                radius,
                8,
                Material.OBSIDIAN,
                Material.PURPLE_STAINED_GLASS,
                14);
        ring(ground, radius, ABYSS, 48);
        ring(high, radius * 0.62, RAGE, 32);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_PURPLE);
        HuntTelegraph.drawStatic(ground, radius, Particle.CRIT, 36);
    }

    /**
     * Camera-safe impact burst (replaces legacy blinding EXPLOSION_EMITTER clouds with ground rings
     * and overhead flash).
     */
    public static void impact(Location origin, double radius, boolean launch) {
        World world = world(origin);
        if (world == null) {
            return;
        }
        double gy = HuntGroundAoE.resolveGroundY(origin);
        Location ground = new Location(world, origin.getX(), gy + 0.26d, origin.getZ());
        Location high = new Location(world, origin.getX(), gy + 2.9d, origin.getZ());
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.8f, launch ? 0.45f : 0.7f);
        playSound(world, ground, () -> Sound.ENTITY_GENERIC_EXPLODE, 1.4f, 1.35f);
        playSound(world, ground, () -> Sound.ITEM_MACE_SMASH_GROUND, 1.6f, 0.7f);
        if (launch) {
            playSound(world, ground, () -> Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.8f, 0.55f);
            burst(high, Particle.SONIC_BOOM, 1, 0, 0, 0, 0, null);
        }
        burst(ground, Particle.LAVA, 18, radius * 0.30, 0.14, radius * 0.30, 0, null);
        burst(ground, Particle.SOUL_FIRE_FLAME, 18, radius * 0.28, 0.14, radius * 0.28, 0.02, null);
        burst(high, Particle.FLASH, 1, 0, 0, 0, 0, FLASH_ORANGE);
        ring(ground, radius, SAW, 48);
        ring(high, radius * 0.70, GOLD, 36);
        HuntTelegraph.drawStatic(ground, radius, Particle.CRIT, 36);
        HuntTelegraph.drawStatic(ground, radius * 0.5, Particle.END_ROD, 20);
    }

    // ------------------------------------------------------------------ Reusable 3D Prop Builders

    private static void spawnExpandingShockwaveRing(
            JavaPlugin plugin,
            World world,
            double cx,
            double gy,
            double cz,
            double startRadius,
            double endRadius,
            int count,
            Material primary,
            Material secondary,
            int ttlTicks) {
        if (plugin == null || world == null || count <= 0) {
            return;
        }
        int ttl = clampVfxLifetimeTicks(ttlTicks);
        for (int i = 0; i < count; i++) {
            double angle = i * (2.0d * Math.PI / count);
            double sx = Math.sin(angle);
            double sz = Math.cos(angle);
            Location start = new Location(world, cx + sx * startRadius, gy + 0.16d, cz + sz * startRadius);
            Material mat = (i % 2 == 0) ? primary : secondary;
            float barW = (float) Math.max(0.55d, 2.0d * endRadius * Math.sin(Math.PI / count) * 0.62d);
            BlockDisplay shard =
                    spawnTransientProp(
                            plugin,
                            start,
                            mat,
                            basePivotTransform(barW * 0.45f, 0.26f, 0.42f, -0.25f, (float) angle, 0.0f, 0f, 0f, 0f),
                            ttl);
            if (shard != null) {
                float dr = (float) Math.max(0.2d, endRadius - startRadius);
                animateTransform(
                        plugin,
                        shard,
                        1L,
                        Math.max(4, ttl / 2),
                        basePivotTransform(barW, 0.34f, 0.52f, -0.08f, (float) angle, 0.0f, (float) (sx * dr), 0.06f, (float) (sz * dr)));
                animateTransform(
                        plugin,
                        shard,
                        Math.max(6, ttl - 5),
                        4,
                        basePivotTransform(barW * 0.35f, 0.05f, 0.18f, 0.0f, (float) angle, 0.0f, (float) (sx * dr), -0.04f, (float) (sz * dr)));
            }
        }
    }

    private static void spawnRisingSpireRing(
            JavaPlugin plugin,
            World world,
            double cx,
            double gy,
            double cz,
            double ringRadius,
            int count,
            float peakHeight,
            float tiltRad,
            Material primary,
            Material secondary,
            int ttlTicks) {
        if (plugin == null || world == null || count <= 0) {
            return;
        }
        int ttl = clampVfxLifetimeTicks(ttlTicks);
        for (int i = 0; i < count; i++) {
            double angle = i * (2.0d * Math.PI / count);
            Location at = new Location(world, cx + Math.sin(angle) * ringRadius, gy + 0.02d, cz + Math.cos(angle) * ringRadius);
            Material mat = (i % 2 == 0) ? primary : secondary;
            float h = peakHeight * ((i % 2 == 0) ? 1.0f : 0.78f);
            float w = (i % 2 == 0) ? 0.52f : 0.40f;
            BlockDisplay spire =
                    spawnTransientProp(
                            plugin,
                            at,
                            mat,
                            basePivotTransform(w, 0.15f, w, tiltRad, (float) angle, 0.0f, 0f, 0f, 0f),
                            ttl);
            if (spire != null) {
                animateTransform(
                        plugin,
                        spire,
                        1L,
                        3,
                        basePivotTransform(w, h, w, tiltRad, (float) angle, 0.0f, 0f, 0f, 0f));
                animateTransform(
                        plugin,
                        spire,
                        Math.max(5, ttl - 5),
                        4,
                        basePivotTransform(w * 0.35f, 0.06f, w * 0.35f, tiltRad, (float) angle, 0.0f, 0f, -0.05f, 0f));
            }
        }
    }

    // ------------------------------------------------------------------ Particle Helpers

    static void ring(Location origin, double radius, Particle.DustOptions dust, int points) {
        int n = Math.max(12, points);
        for (int i = 0; i < n; i++) {
            double a = i * (Math.PI * 2 / n);
            Location p = origin.clone().add(Math.cos(a) * radius, 0.10, Math.sin(a) * radius);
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
        World world = loc == null ? null : loc.getWorld();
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

    /**
     * Plays a Bukkit {@link Sound} lazily so headless unit tests (where Paper's RegistryAccess
     * is not bootstrapped and {@code Sound.<clinit>} throws) never fail.
     */
    private static void playSound(
            World world,
            Location loc,
            java.util.function.Supplier<Sound> soundSupplier,
            float volume,
            float pitch) {
        if (world == null || loc == null || soundSupplier == null || Bukkit.getServer() == null) {
            return;
        }
        try {
            Sound sound = soundSupplier.get();
            if (sound != null) {
                world.playSound(loc, sound, volume, pitch);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // never break hunt FX or headless tests
        }
    }

    private static BlockData safeBlockData(Material material) {
        if (material == null) {
            return null;
        }
        try {
            return material.createBlockData();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static UUID safeUuid(Entity entity) {
        try {
            return entity.getUniqueId();
        } catch (RuntimeException ignored) {
            return null;
        }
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
