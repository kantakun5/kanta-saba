package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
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
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * AAA boss VFX system for all 4 Fugu Raid bosses combining transient 3D {@link BlockDisplay} props,
 * sculpted floor/perimeter/overhead particles (strictly avoiding eye-height blinding clouds), and
 * multi-layer stereo audio.
 */
public final class RaidBossFx {
    public static final NamespacedKey VFX_DISPLAY_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:fugu_raid_vfx_display"));
    public static final String VFX_SCOREBOARD_TAG = "fugu_raid_vfx_display";
    public static final float VIEW_RANGE = 1.5f;
    public static final int MIN_PROP_LIFETIME_TICKS = 10;
    public static final int MAX_PROP_LIFETIME_TICKS = 25;

    private static final String ANONYMOUS_RUN_KEY = "__no_run__";
    private static final Set<PropBurst> ACTIVE_BURSTS = ConcurrentHashMap.newKeySet();
    private static final Map<String, Set<PropBurst>> BURSTS_BY_RUN = new ConcurrentHashMap<>();
    private static final Set<UUID> ACTIVE_DISPLAY_IDS = ConcurrentHashMap.newKeySet();

    private static final Particle.DustOptions WARDEN_DUST =
            new Particle.DustOptions(Color.fromRGB(215, 78, 42), 1.35f);
    private static final Particle.DustOptions LICH_PURPLE_DUST =
            new Particle.DustOptions(Color.fromRGB(165, 50, 235), 1.35f);
    private static final Particle.DustOptions LICH_CRIMSON_DUST =
            new Particle.DustOptions(Color.fromRGB(220, 35, 80), 1.25f);
    private static final Particle.DustOptions TITAN_MOLTEN_DUST =
            new Particle.DustOptions(Color.fromRGB(255, 110, 20), 1.45f);
    private static final Particle.DustOptions VOID_VIOLET_DUST =
            new Particle.DustOptions(Color.fromRGB(190, 40, 255), 1.35f);
    private static final Particle.DustOptions VOID_CRIMSON_DUST =
            new Particle.DustOptions(Color.fromRGB(225, 30, 145), 1.35f);
    private static final Particle.DustOptions VOID_ABYSS_DUST =
            new Particle.DustOptions(Color.fromRGB(125, 28, 210), 1.40f);

    private RaidBossFx() {}

    // ------------------------------------------------------------------ Tier 1: Iron Warden

    /** Floor-level ember/iron charge sparks spiraling inward during Iron Warden slam windup. */
    public static void wardenShockwaveWindup(
            World world, Location center, double radius, double progress) {
        if (world == null || center == null) {
            return;
        }
        double p = clamp01(progress);
        double ringR = Math.max(1.0, radius * (1.0 - 0.55 * p));
        double baseAngle = p * Math.PI * 2.5;
        for (int i = 0; i < 12; i++) {
            double a = baseAngle + (i * Math.PI * 2.0 / 12.0);
            Location pt =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * ringR,
                            center.getY() + 0.22,
                            center.getZ() + Math.sin(a) * ringR);
            safeParticle(world, (i % 2 == 0) ? Particle.ELECTRIC_SPARK : Particle.FLAME, pt, 1, 0.08, 0.05, 0.08, 0.02);
        }
        // Overhead metallic glint (strictly above eye height)
        Location overhead = center.clone().add(0.0, 2.7, 0.0);
        safeParticle(world, Particle.CRIT, overhead, 6, 0.45, 0.20, 0.45, 0.08);
        if (p <= 0.05) {
            safeSound(world, center, Sound.BLOCK_ANVIL_PLACE, 0.95f, 0.55f);
            safeSound(world, center, Sound.ENTITY_IRON_GOLEM_REPAIR, 0.85f, 0.65f);
        }
    }

    /** Radial cracking deepslate/cracked-stone floor fissures + shockwave ring + heavy anvil impact. */
    public static void wardenShockwaveImpact(
            Plugin plugin, World world, String runId, Location center, double radius) {
        if (world == null || center == null) {
            return;
        }
        double safeR = Math.max(2.0, radius);
        BlockData deepslate = resolveBlockData(Material.DEEPSLATE);
        BlockData cracked = resolveBlockData(Material.CRACKED_STONE_BRICKS);
        List<BlockDisplay> props = new ArrayList<>(8);

        for (int i = 0; i < 8; i++) {
            double angle = (i * Math.PI * 2.0) / 8.0;
            double dist = safeR * (i % 2 == 0 ? 0.52 : 0.78);
            Location loc =
                    new Location(
                            world,
                            center.getX() + Math.cos(angle) * dist,
                            center.getY() + 0.02,
                            center.getZ() + Math.sin(angle) * dist);
            Quaternionf rot =
                    new Quaternionf()
                            .rotateY((float) -angle)
                            .rotateZ((float) Math.toRadians(22.0 + (i % 3) * 5.0));
            float sx = 0.55f;
            float sy = 0.35f;
            float sz = 1.15f;
            Vector3f trans = rot.transform(new Vector3f(-0.5f * sx, -0.15f, -0.5f * sz));
            Transformation tx = new Transformation(trans, rot, new Vector3f(sx, sy, sz), new Quaternionf());
            BlockDisplay d =
                    spawnVfxProp(
                            world, runId, loc, (i % 2 == 0) ? deepslate : cracked, tx);
            if (d != null) {
                props.add(d);
            }
        }
        trackAndScheduleCleanup(plugin, runId, props, 20);

        // Sculpted floor-level shockwave rings (y + 0.18..0.35, zero eye-height cloud)
        spawnDustRing(world, center, safeR, 0.20, 24, WARDEN_DUST);
        spawnDustRing(world, center, safeR * 0.58, 0.28, 16, WARDEN_DUST);
        if (deepslate != null) {
            for (int i = 0; i < 12; i++) {
                double a = (i * Math.PI * 2.0) / 12.0;
                Location pt =
                        new Location(
                                world,
                                center.getX() + Math.cos(a) * safeR * 0.72,
                                center.getY() + 0.25,
                                center.getZ() + Math.sin(a) * safeR * 0.72);
                safeParticleData(world, Particle.BLOCK, pt, 3, 0.15, 0.08, 0.15, 0.05, deepslate);
            }
        }
        safeSound(world, center, Sound.BLOCK_ANVIL_LAND, 1.0f, 0.55f);
        safeSound(world, center, Sound.ENTITY_IRON_GOLEM_ATTACK, 1.1f, 0.65f);
        safeSound(world, center, Sound.ENTITY_GENERIC_EXPLODE, 0.65f, 0.72f);
    }

    // ------------------------------------------------------------------ Tier 2: Arch Lich

    /** Draws overhead soul-fire tether beams between Arch Lich and active seal pillars. */
    public static void archLichPillarTether(
            World world, Location bossLoc, List<Location> pillarLocations) {
        if (world == null || bossLoc == null || pillarLocations == null || pillarLocations.isEmpty()) {
            return;
        }
        Location bossAnchor = bossLoc.clone().add(0.0, 2.4, 0.0);
        for (Location pillarLoc : pillarLocations) {
            if (pillarLoc == null) {
                continue;
            }
            Location pillarAnchor = pillarLoc.clone().add(0.0, 2.1, 0.0);
            drawParticleLine(world, pillarAnchor, bossAnchor, 8, Particle.SOUL_FIRE_FLAME, null);
            drawParticleLine(world, pillarAnchor, bossAnchor, 5, Particle.DUST, LICH_PURPLE_DUST);
        }
        safeSound(world, bossLoc, Sound.BLOCK_RESPAWN_ANCHOR_CHARGE, 0.75f, 0.75f);
    }

    /** Rotating purple/crimson arcane rune ring + pillar tethers during Arch Lich curse windup. */
    public static void archLichCurseWindup(
            World world,
            Location center,
            double radius,
            double progress,
            List<Location> activePillarLocations) {
        if (world == null || center == null) {
            return;
        }
        double p = clamp01(progress);
        double rot = p * Math.PI * 1.5;
        for (int i = 0; i < 16; i++) {
            double a = rot + (i * Math.PI * 2.0 / 16.0);
            Location pt =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * radius,
                            center.getY() + 0.22,
                            center.getZ() + Math.sin(a) * radius);
            safeParticleData(
                    world,
                    Particle.DUST,
                    pt,
                    1,
                    0.04,
                    0.03,
                    0.04,
                    0.0,
                    (i % 2 == 0) ? LICH_PURPLE_DUST : LICH_CRIMSON_DUST);
        }
        // Overhead arcane glyph halo (y + 2.6)
        Location crown = center.clone().add(0.0, 2.6, 0.0);
        safeParticle(world, Particle.ENCHANT, crown, 8, 0.9, 0.25, 0.9, 0.15);
        if (activePillarLocations != null && !activePillarLocations.isEmpty()) {
            Location bossAnchor = center.clone().add(0.0, 2.4, 0.0);
            for (Location pLoc : activePillarLocations) {
                if (pLoc != null) {
                    drawParticleLine(
                            world,
                            pLoc.clone().add(0.0, 2.1, 0.0),
                            bossAnchor,
                            6,
                            Particle.SOUL_FIRE_FLAME,
                            null);
                }
            }
        }
        if (p <= 0.05) {
            safeSound(world, center, Sound.ENTITY_EVOKER_PREPARE_ATTACK, 0.90f, 0.70f);
            safeSound(world, center, Sound.BLOCK_ENCHANTMENT_TABLE_USE, 0.85f, 0.65f);
        }
    }

    /** Erupting amethyst/crying-obsidian curse columns + floor rune burst + wither/enchant audio. */
    public static void archLichCurseImpact(
            Plugin plugin, World world, String runId, Location center, double radius) {
        if (world == null || center == null) {
            return;
        }
        double safeR = Math.max(2.5, radius);
        BlockData amethyst = resolveBlockData(Material.AMETHYST_BLOCK);
        BlockData cryingObsidian = resolveBlockData(Material.CRYING_OBSIDIAN);
        List<BlockDisplay> props = new ArrayList<>(6);
        List<Transformation> finalTransforms = new ArrayList<>(6);

        for (int i = 0; i < 6; i++) {
            double a = (i * Math.PI * 2.0) / 6.0;
            double dist = safeR * 0.62;
            Location loc =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * dist,
                            center.getY() + 0.02,
                            center.getZ() + Math.sin(a) * dist);
            Transformation startTx = RaidGroundAoE.centeredSlabTransform(0.42f, 0.25f, 0.42f, (float) a);
            Transformation endTx = RaidGroundAoE.centeredSlabTransform(0.46f, 2.20f, 0.46f, (float) a);
            BlockDisplay d =
                    spawnVfxProp(
                            world, runId, loc, (i % 2 == 0) ? amethyst : cryingObsidian, startTx);
            if (d != null) {
                props.add(d);
                finalTransforms.add(endTx);
            }
        }
        scheduleInterpolationStep(plugin, props, finalTransforms, 1, 4);
        trackAndScheduleCleanup(plugin, runId, props, 22);

        spawnParticleRing(world, center, safeR, 0.25, 20, Particle.SOUL_FIRE_FLAME, 0.03);
        spawnParticleRing(world, center, safeR * 0.55, 0.35, 16, Particle.WITCH, 0.02);
        safeParticle(world, Particle.ENCHANT, center.clone().add(0.0, 2.8, 0.0), 16, 1.4, 0.3, 1.4, 0.25);
        safeSound(world, center, Sound.ENTITY_WITHER_SHOOT, 0.90f, 0.65f);
        safeSound(world, center, Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 1.0f, 0.75f);
        safeSound(world, center, Sound.ENTITY_EVOKER_CAST_SPELL, 0.90f, 0.72f);
    }

    // ------------------------------------------------------------------ Tier 3: Forge Titan

    /** Molten hammer windup ember spiral around the target impact ring and overhead crest. */
    public static void forgeTitanSlamWindup(
            World world, Location center, double radius, double progress) {
        if (world == null || center == null) {
            return;
        }
        double p = clamp01(progress);
        double rot = p * Math.PI * 3.0;
        for (int i = 0; i < 12; i++) {
            double a = rot + (i * Math.PI * 2.0 / 12.0);
            double r = radius * (0.40 + 0.60 * (1.0 - p));
            Location pt =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * r,
                            center.getY() + 0.24,
                            center.getZ() + Math.sin(a) * r);
            safeParticle(world, (i % 3 == 0) ? Particle.LAVA : Particle.FLAME, pt, 1, 0.06, 0.04, 0.06, 0.02);
        }
        Location crest = center.clone().add(0.0, 2.8 + 0.5 * p, 0.0);
        safeParticle(world, Particle.FLAME, crest, 8, 0.45, 0.20, 0.45, 0.04);
        if (p <= 0.05) {
            safeSound(world, center, Sound.BLOCK_BLASTFURNACE_FIRE_CRACKLE, 1.1f, 0.60f);
            safeSound(world, center, Sound.ITEM_FIRECHARGE_USE, 0.85f, 0.55f);
        }
    }

    /** Flying glowing magma-block slag debris + molten floor shockwave + deep lava blast roar. */
    public static void forgeTitanSlamImpact(
            Plugin plugin, World world, String runId, Location center, double radius) {
        if (world == null || center == null) {
            return;
        }
        double safeR = Math.max(2.0, radius);
        BlockData magma = resolveBlockData(Material.MAGMA_BLOCK);
        BlockData obsidian = resolveBlockData(Material.OBSIDIAN);
        List<BlockDisplay> props = new ArrayList<>(8);
        List<Transformation> arcTransforms = new ArrayList<>(8);

        for (int i = 0; i < 8; i++) {
            double a = (i * Math.PI * 2.0) / 8.0;
            Location loc = center.clone().add(Math.cos(a) * 0.9, 0.15, Math.sin(a) * 0.9);
            float size = (i % 2 == 0) ? 0.52f : 0.38f;
            Quaternionf startRot = new Quaternionf().rotateY((float) a);
            Transformation startTx =
                    new Transformation(
                            new Vector3f(-0.5f * size, 0f, -0.5f * size),
                            startRot,
                            new Vector3f(size, size, size),
                            new Quaternionf());
            float outDist = (float) (safeR * (i % 2 == 0 ? 0.68 : 0.48));
            Quaternionf endRot =
                    new Quaternionf()
                            .rotateY((float) a)
                            .rotateX((float) Math.toRadians(65.0))
                            .rotateZ((float) Math.toRadians(35.0));
            Vector3f endTrans =
                    new Vector3f(
                            (float) (Math.cos(a) * outDist) - 0.5f * size,
                            0.35f + (i % 3) * 0.20f,
                            (float) (Math.sin(a) * outDist) - 0.5f * size);
            Transformation endTx =
                    new Transformation(endTrans, endRot, new Vector3f(size, size, size), new Quaternionf());
            BlockDisplay d =
                    spawnVfxProp(
                            world, runId, loc, (i % 4 == 3) ? obsidian : magma, startTx);
            if (d != null) {
                props.add(d);
                arcTransforms.add(endTx);
            }
        }
        scheduleInterpolationStep(plugin, props, arcTransforms, 1, 6);
        trackAndScheduleCleanup(plugin, runId, props, 18);

        spawnDustRing(world, center, safeR, 0.25, 22, TITAN_MOLTEN_DUST);
        spawnParticleRing(world, center, safeR * 0.65, 0.22, 16, Particle.FLAME, 0.04);
        spawnParticleRing(world, center, safeR * 0.40, 0.20, 10, Particle.LAVA, 0.02);
        safeSound(world, center, Sound.ENTITY_GENERIC_EXPLODE, 0.90f, 0.60f);
        safeSound(world, center, Sound.BLOCK_LAVA_EXTINGUISH, 1.0f, 0.65f);
        safeSound(world, center, Sound.BLOCK_ANVIL_LAND, 0.95f, 0.50f);
    }

    /** Phase 2 overheat furnace vent flame jets pulsing during windup. */
    public static void forgeTitanOverheatWindup(
            World world, Location center, double radius, double progress) {
        if (world == null || center == null) {
            return;
        }
        double p = clamp01(progress);
        double jetDist = Math.max(1.2, radius * (0.35 + 0.65 * p));
        for (int i = 0; i < 6; i++) {
            double a = (i * Math.PI * 2.0) / 6.0 + p * 0.6;
            Location vent =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * jetDist,
                            center.getY() + 0.25,
                            center.getZ() + Math.sin(a) * jetDist);
            safeParticle(world, (i % 2 == 0) ? Particle.FLAME : Particle.SOUL_FIRE_FLAME, vent, 2, 0.08, 0.06, 0.08, 0.04);
        }
        safeParticle(world, Particle.FLAME, center.clone().add(0.0, 3.0, 0.0), 10, 0.85, 0.25, 0.85, 0.04);
        if (p <= 0.05) {
            safeSound(world, center, Sound.ENTITY_BLAZE_AMBIENT, 1.0f, 0.55f);
            safeSound(world, center, Sound.BLOCK_BEACON_ACTIVATE, 0.80f, 0.65f);
        }
    }

    /** Phase 2 overheat furnace vent burst with magma vent spires and radial flame jets. */
    public static void forgeTitanOverheatImpact(
            Plugin plugin, World world, String runId, Location center, double radius) {
        if (world == null || center == null) {
            return;
        }
        double safeR = Math.max(2.5, radius);
        BlockData magma = resolveBlockData(Material.MAGMA_BLOCK);
        List<BlockDisplay> props = new ArrayList<>(10);
        List<Transformation> riseTransforms = new ArrayList<>(10);

        for (int i = 0; i < 6; i++) {
            double a = (i * Math.PI * 2.0) / 6.0;
            Location loc =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * safeR * 0.58,
                            center.getY() + 0.02,
                            center.getZ() + Math.sin(a) * safeR * 0.58);
            Transformation startTx = RaidGroundAoE.centeredSlabTransform(0.55f, 0.25f, 0.55f, (float) a);
            Transformation endTx = RaidGroundAoE.centeredSlabTransform(0.55f, 1.85f, 0.55f, (float) a);
            BlockDisplay d = spawnVfxProp(world, runId, loc, magma, startTx);
            if (d != null) {
                props.add(d);
                riseTransforms.add(endTx);
            }
        }
        scheduleInterpolationStep(plugin, props, riseTransforms, 1, 4);
        trackAndScheduleCleanup(plugin, runId, props, 24);

        // 8 radial floor-level furnace flame jets
        for (int i = 0; i < 8; i++) {
            double a = (i * Math.PI * 2.0) / 8.0;
            Location start = center.clone().add(Math.cos(a) * 1.0, 0.24, Math.sin(a) * 1.0);
            Location end = center.clone().add(Math.cos(a) * safeR, 0.24, Math.sin(a) * safeR);
            drawParticleLine(world, start, end, 7, Particle.FLAME, null);
        }
        spawnDustRing(world, center, safeR, 0.28, 24, TITAN_MOLTEN_DUST);
        spawnParticleRing(world, center, safeR * 0.5, 2.9, 16, Particle.FLAME, 0.04);
        safeSound(world, center, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.80f, 0.55f);
        safeSound(world, center, Sound.ENTITY_BLAZE_SHOOT, 1.1f, 0.60f);
        safeSound(world, center, Sound.ENTITY_GENERIC_EXPLODE, 0.80f, 0.55f);
    }

    // ------------------------------------------------------------------ Tier 4: Void Sovereign

    /** Violet-crimson corridor edge sparks + destination lock ring during blink_slash windup. */
    public static void voidSovereignBlinkSlashWindup(
            World world, Location origin, Location dest, double halfWidth, double progress) {
        if (world == null || dest == null) {
            return;
        }
        double p = clamp01(progress);
        Location start = origin != null ? origin : dest;
        Location floorStart = start.clone().add(0.0, 0.25, 0.0);
        Location floorDest = dest.clone().add(0.0, 0.25, 0.0);
        drawParticleLine(world, floorStart, floorDest, 8, Particle.DUST, VOID_VIOLET_DUST);
        spawnDustRing(world, dest, Math.max(1.5, halfWidth * 1.4), 0.24, 12, VOID_CRIMSON_DUST);
        if (p <= 0.05) {
            safeSound(world, start, Sound.ENTITY_ENDERMAN_STARE, 0.65f, 1.35f);
            safeSound(world, dest, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.90f, 0.65f);
        }
    }

    /** Spatial rift ribbon (purple stained glass + end rod anchors) + violet-crimson slash trail. */
    public static void voidSovereignBlinkSlashImpact(
            Plugin plugin,
            World world,
            String runId,
            Location origin,
            Location dest,
            double impactRadius) {
        if (world == null || dest == null) {
            return;
        }
        Location start = origin != null ? origin : dest;
        BlockData purpleGlass = resolveBlockData(Material.PURPLE_STAINED_GLASS);
        BlockData amethyst = resolveBlockData(Material.AMETHYST_BLOCK);
        List<BlockDisplay> props = new ArrayList<>(6);

        double vx = dest.getX() - start.getX();
        double vz = dest.getZ() - start.getZ();
        double dist = Math.hypot(vx, vz);
        float yaw = dist > 1e-4 ? (float) Math.atan2(vx, vz) : 0.0f;

        int panes = dist > 1.5 ? 4 : 2;
        for (int i = 0; i < panes; i++) {
            double t = (i + 0.5) / panes;
            Location loc =
                    new Location(
                            world,
                            start.getX() + vx * t,
                            dest.getY() + 0.65,
                            start.getZ() + vz * t);
            Quaternionf rot =
                    new Quaternionf()
                            .rotateY(yaw)
                            .rotateZ((float) Math.toRadians(28.0 * (i % 2 == 0 ? 1 : -1)));
            float sx = 0.14f;
            float sy = 1.65f;
            float sz = (float) Math.max(0.9, (dist / panes) * 0.95);
            Vector3f trans = rot.transform(new Vector3f(-0.5f * sx, 0f, -0.5f * sz));
            Transformation tx = new Transformation(trans, rot, new Vector3f(sx, sy, sz), new Quaternionf());
            BlockDisplay d = spawnVfxProp(world, runId, loc, purpleGlass, tx);
            if (d != null) {
                props.add(d);
            }
        }
        for (int s : new int[] {-1, 1}) {
            Location anchor =
                    dest.clone().add(Math.cos(yaw) * 1.1 * s, 0.05, -Math.sin(yaw) * 1.1 * s);
            Transformation tx =
                    RaidGroundAoE.centeredSlabTransform(0.32f, 1.9f, 0.32f, yaw + s * 0.4f);
            BlockDisplay d = spawnVfxProp(world, runId, anchor, amethyst, tx);
            if (d != null) {
                props.add(d);
            }
        }
        trackAndScheduleCleanup(plugin, runId, props, 14);

        // Crisp violet-crimson slash ribbon (floor + overhead, never blinding eye cloud)
        drawParticleLine(
                world,
                start.clone().add(0.0, 0.35, 0.0),
                dest.clone().add(0.0, 0.35, 0.0),
                12,
                Particle.END_ROD,
                null);
        drawParticleLine(
                world,
                start.clone().add(0.0, 2.45, 0.0),
                dest.clone().add(0.0, 2.45, 0.0),
                10,
                Particle.DUST,
                VOID_CRIMSON_DUST);
        spawnDustRing(world, dest, Math.max(2.0, impactRadius), 0.25, 18, VOID_VIOLET_DUST);
        spawnParticleRing(world, dest, Math.max(1.5, impactRadius * 0.7), 0.30, 14, Particle.REVERSE_PORTAL, 0.05);
        safeSound(world, dest, Sound.ENTITY_ENDERMAN_TELEPORT, 1.1f, 0.65f);
        safeSound(world, dest, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.2f, 0.70f);
        safeSound(world, dest, Sound.BLOCK_AMETHYST_CLUSTER_BREAK, 0.95f, 1.25f);
    }

    /** Swirling gravitational accretion ring pulling visually inward during void_pull windup. */
    public static void voidSovereignVoidPullWindup(
            World world, Location center, double radius, double progress) {
        if (world == null || center == null) {
            return;
        }
        double p = clamp01(progress);
        double r = Math.max(1.5, radius * (1.0 - 0.50 * p));
        double spin = p * Math.PI * 3.0;
        for (int i = 0; i < 20; i++) {
            double a = spin + (i * Math.PI * 2.0 / 20.0);
            Location pt =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * r,
                            center.getY() + 0.22,
                            center.getZ() + Math.sin(a) * r);
            if (i % 2 == 0) {
                safeParticleData(world, Particle.DUST, pt, 1, 0.04, 0.03, 0.04, 0.0, VOID_ABYSS_DUST);
            } else {
                safeParticle(world, Particle.REVERSE_PORTAL, pt, 1, 0.06, 0.05, 0.06, 0.04);
            }
        }
        spawnParticleRing(world, center, 1.8, 2.9, 10, Particle.END_ROD, 0.01);
        if (p <= 0.05) {
            safeSound(world, center, Sound.BLOCK_PORTAL_TRIGGER, 0.55f, 1.40f);
            safeSound(world, center, Sound.ENTITY_WARDEN_SONIC_CHARGE, 0.70f, 1.20f);
        }
    }

    /** Imploding gravity shards + sculpted singularity pulse for void_pull impact. */
    public static void voidSovereignVoidPullImpact(
            Plugin plugin, World world, String runId, Location center, double radius) {
        if (world == null || center == null) {
            return;
        }
        double safeR = Math.max(3.0, radius);
        BlockData amethyst = resolveBlockData(Material.AMETHYST_BLOCK);
        BlockData cryingObsidian = resolveBlockData(Material.CRYING_OBSIDIAN);
        List<BlockDisplay> props = new ArrayList<>(6);
        List<Transformation> implodeTransforms = new ArrayList<>(6);

        for (int i = 0; i < 6; i++) {
            double a = (i * Math.PI * 2.0) / 6.0;
            Location loc = center.clone().add(0.0, 0.30, 0.0);
            float size = 0.45f;
            float outer = (float) (safeR * 0.62);
            float inner = (float) (safeR * 0.16);
            Quaternionf rot = new Quaternionf().rotateY((float) a).rotateX((float) Math.toRadians(35.0));
            Transformation startTx =
                    new Transformation(
                            new Vector3f(
                                    (float) (Math.cos(a) * outer) - 0.5f * size,
                                    0.15f,
                                    (float) (Math.sin(a) * outer) - 0.5f * size),
                            rot,
                            new Vector3f(size, size, size),
                            new Quaternionf());
            Transformation endTx =
                    new Transformation(
                            new Vector3f(
                                    (float) (Math.cos(a) * inner) - 0.5f * size,
                                    0.35f,
                                    (float) (Math.sin(a) * inner) - 0.5f * size),
                            new Quaternionf().rotateY((float) (a + 1.2)).rotateZ((float) Math.toRadians(50.0)),
                            new Vector3f(size * 0.6f, size * 0.6f, size * 0.6f),
                            new Quaternionf());
            BlockDisplay d =
                    spawnVfxProp(
                            world, runId, loc, (i % 2 == 0) ? amethyst : cryingObsidian, startTx);
            if (d != null) {
                props.add(d);
                implodeTransforms.add(endTx);
            }
        }
        scheduleInterpolationStep(plugin, props, implodeTransforms, 1, 6);
        trackAndScheduleCleanup(plugin, runId, props, 18);

        spawnParticleRing(world, center, safeR, 0.25, 24, Particle.REVERSE_PORTAL, 0.06);
        spawnDustRing(world, center, safeR * 0.55, 0.22, 18, VOID_ABYSS_DUST);
        for (int i = 0; i < 6; i++) {
            double a = (i * Math.PI * 2.0) / 6.0;
            drawParticleLine(
                    world,
                    center.clone().add(Math.cos(a) * safeR * 0.85, 0.22, Math.sin(a) * safeR * 0.85),
                    center.clone().add(Math.cos(a) * 1.0, 0.22, Math.sin(a) * 1.0),
                    6,
                    Particle.END_ROD,
                    null);
        }
        safeSound(world, center, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.65f, 1.35f);
        safeSound(world, center, Sound.ENTITY_ENDERMAN_TELEPORT, 0.90f, 0.55f);
    }

    /** Phase 2 amethyst crystal nova burst for Void Sovereign. */
    public static void voidSovereignPhase2Nova(
            Plugin plugin, World world, String runId, Location center) {
        if (world == null || center == null) {
            return;
        }
        BlockData amethyst = resolveBlockData(Material.AMETHYST_BLOCK);
        BlockData budding = resolveBlockData(Material.BUDDING_AMETHYST);
        List<BlockDisplay> props = new ArrayList<>(8);
        List<Transformation> burstTransforms = new ArrayList<>(8);

        for (int i = 0; i < 8; i++) {
            double a = (i * Math.PI * 2.0) / 8.0;
            Location loc =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * 3.8,
                            center.getY() + 0.02,
                            center.getZ() + Math.sin(a) * 3.8);
            Quaternionf rot =
                    new Quaternionf()
                            .rotateY((float) -a)
                            .rotateZ((float) Math.toRadians(26.0));
            Transformation startTx =
                    new Transformation(
                            rot.transform(new Vector3f(-0.22f, 0f, -0.22f)),
                            rot,
                            new Vector3f(0.44f, 0.30f, 0.44f),
                            new Quaternionf());
            Transformation endTx =
                    new Transformation(
                            rot.transform(new Vector3f(-0.24f, 0f, -0.24f)),
                            rot,
                            new Vector3f(0.48f, 2.55f, 0.48f),
                            new Quaternionf());
            BlockDisplay d =
                    spawnVfxProp(world, runId, loc, (i % 2 == 0) ? amethyst : budding, startTx);
            if (d != null) {
                props.add(d);
                burstTransforms.add(endTx);
            }
        }
        scheduleInterpolationStep(plugin, props, burstTransforms, 1, 5);
        trackAndScheduleCleanup(plugin, runId, props, 25);

        spawnParticleRing(world, center, 4.5, 0.28, 24, Particle.REVERSE_PORTAL, 0.08);
        spawnParticleRing(world, center, 3.0, 2.9, 16, Particle.END_ROD, 0.04);
        safeSound(world, center, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.95f, 0.72f);
        safeSound(world, center, Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 1.1f, 0.75f);
    }

    // ------------------------------------------------------------------ Lifecycle & Orphan Sweep

    /** Returns {@code true} if {@code entity} carries the raid boss VFX display PDC marker. */
    public static boolean isVfxDisplay(Entity entity) {
        if (entity == null) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc != null) {
            if (pdc.has(VFX_DISPLAY_KEY, PersistentDataType.BYTE)) {
                Byte marker = pdc.get(VFX_DISPLAY_KEY, PersistentDataType.BYTE);
                if (marker != null && marker == (byte) 1) {
                    return true;
                }
            } else if (pdc.has(VFX_DISPLAY_KEY, PersistentDataType.INTEGER)) {
                Integer intMarker = pdc.get(VFX_DISPLAY_KEY, PersistentDataType.INTEGER);
                if (intMarker != null && intMarker == 1) {
                    return true;
                }
            }
        }
        Set<String> tags = entity.getScoreboardTags();
        return tags != null && tags.contains(VFX_SCOREBOARD_TAG);
    }

    /** Reads the {@link RaidBossService#MOB_RUN_ID_KEY} stored on a VFX display, or null. */
    public static String vfxRunId(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(RaidBossService.MOB_RUN_ID_KEY, PersistentDataType.STRING);
    }

    public static boolean isTrackedDisplay(UUID entityId) {
        return entityId != null && ACTIVE_DISPLAY_IDS.contains(entityId);
    }

    /** Clears and removes all active transient VFX props for {@code runId}. */
    public static int clearRun(String runId) {
        String key = normalizeRunKey(runId);
        Set<PropBurst> bursts = BURSTS_BY_RUN.remove(key);
        if (bursts == null || bursts.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (PropBurst burst : List.copyOf(bursts)) {
            if (burst != null) {
                removed += burst.clear();
            }
        }
        return removed;
    }

    /** Clears and removes all active transient VFX props across all runs. */
    public static int clearAll() {
        List<PropBurst> snapshot = List.copyOf(ACTIVE_BURSTS);
        ACTIVE_BURSTS.clear();
        BURSTS_BY_RUN.clear();
        int removed = 0;
        for (PropBurst burst : snapshot) {
            if (burst != null) {
                removed += burst.clear();
            }
        }
        ACTIVE_DISPLAY_IDS.clear();
        return removed;
    }

    /** Sweeps orphaned VFX displays loaded in {@code raidWorldName}. */
    public static int sweepOrphans(EntitiesLoadEvent event, String raidWorldName) {
        if (event == null || event.getWorld() == null) {
            return 0;
        }
        if (raidWorldName != null
                && !raidWorldName.isBlank()
                && !raidWorldName.equals(event.getWorld().getName())) {
            return 0;
        }
        return sweepOrphans(event.getEntities(), null);
    }

    /** Removes any VFX display entity that is untracked or belongs to a stale {@code runId}. */
    public static int sweepOrphans(Collection<? extends Entity> entities, String expectedRunId) {
        if (entities == null || entities.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (Entity entity : new ArrayList<>(entities)) {
            if (entity == null) {
                continue;
            }
            try {
                if (!isVfxDisplay(entity)) {
                    continue;
                }
                UUID id = safeUuid(entity);
                boolean tracked = id != null && ACTIVE_DISPLAY_IDS.contains(id);
                boolean staleRun =
                        expectedRunId != null && !expectedRunId.equals(vfxRunId(entity));
                if (!tracked || staleRun) {
                    entity.remove();
                    if (id != null) {
                        ACTIVE_DISPLAY_IDS.remove(id);
                    }
                    removed++;
                }
            } catch (RuntimeException ignored) {
                // Best-effort orphan sweep
            }
        }
        return removed;
    }

    public static int activePropCount() {
        return ACTIVE_DISPLAY_IDS.size();
    }

    // ------------------------------------------------------------------ Internal Helpers

    private static final class PropBurst {
        final String runId;
        final List<BlockDisplay> displays;
        final AtomicBoolean cleared = new AtomicBoolean(false);

        PropBurst(String runId, List<BlockDisplay> displays) {
            this.runId = runId;
            this.displays = List.copyOf(displays);
        }

        int clear() {
            if (!cleared.compareAndSet(false, true)) {
                return 0;
            }
            ACTIVE_BURSTS.remove(this);
            String key = normalizeRunKey(runId);
            Set<PropBurst> set = BURSTS_BY_RUN.get(key);
            if (set != null) {
                set.remove(this);
                if (set.isEmpty()) {
                    BURSTS_BY_RUN.remove(key, set);
                }
            }
            int removed = 0;
            for (BlockDisplay d : displays) {
                if (d == null) {
                    continue;
                }
                UUID id = safeUuid(d);
                if (id != null) {
                    ACTIVE_DISPLAY_IDS.remove(id);
                }
                try {
                    d.remove();
                    removed++;
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup
                }
            }
            return removed;
        }
    }

    private static BlockDisplay spawnVfxProp(
            World world, String runId, Location loc, BlockData data, Transformation transform) {
        if (world == null || loc == null) {
            return null;
        }
        try {
            BlockDisplay spawned =
                    world.spawn(
                            loc,
                            BlockDisplay.class,
                            display -> {
                                display.setPersistent(false);
                                display.setInvulnerable(true);
                                display.setGravity(false);
                                display.setShadowRadius(0f);
                                display.setShadowStrength(0f);
                                display.setViewRange(VIEW_RANGE);
                                display.setBillboard(Display.Billboard.FIXED);
                                display.setBrightness(new Display.Brightness(15, 15));
                                display.addScoreboardTag(VFX_SCOREBOARD_TAG);
                                PersistentDataContainer pdc = display.getPersistentDataContainer();
                                if (pdc != null) {
                                    pdc.set(VFX_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
                                    if (runId != null && !runId.isBlank()) {
                                        pdc.set(
                                                RaidBossService.MOB_RUN_ID_KEY,
                                                PersistentDataType.STRING,
                                                runId);
                                    }
                                }
                                if (data != null) {
                                    display.setBlock(data);
                                }
                                display.setTransformation(transform);
                            });
            if (spawned == null) {
                return null;
            }
            UUID id = safeUuid(spawned);
            if (id != null) {
                ACTIVE_DISPLAY_IDS.add(id);
            }
            return spawned;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void trackAndScheduleCleanup(
            Plugin plugin, String runId, List<BlockDisplay> displays, int lifetimeTicks) {
        if (displays == null || displays.isEmpty()) {
            return;
        }
        int clampedTicks =
                Math.max(MIN_PROP_LIFETIME_TICKS, Math.min(MAX_PROP_LIFETIME_TICKS, lifetimeTicks));
        PropBurst burst = new PropBurst(runId, displays);
        ACTIVE_BURSTS.add(burst);
        BURSTS_BY_RUN
                .computeIfAbsent(normalizeRunKey(runId), ignored -> ConcurrentHashMap.newKeySet())
                .add(burst);
        if (plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        try {
            scheduler.runTaskLater(plugin, burst::clear, clampedTicks);
        } catch (RuntimeException ignored) {
            // Plugin disabled or mock scheduler without delayed execution
        }
    }

    private static void scheduleInterpolationStep(
            Plugin plugin,
            List<BlockDisplay> displays,
            List<Transformation> nextTransforms,
            long delayTicks,
            int durationTicks) {
        if (displays.isEmpty()
                || nextTransforms.size() != displays.size()
                || plugin == null
                || !plugin.isEnabled()
                || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        List<BlockDisplay> copyDisplays = List.copyOf(displays);
        List<Transformation> copyTx = List.copyOf(nextTransforms);
        try {
            scheduler.runTaskLater(
                    plugin,
                    () -> {
                        for (int i = 0; i < copyDisplays.size(); i++) {
                            BlockDisplay d = copyDisplays.get(i);
                            if (d == null) {
                                continue;
                            }
                            try {
                                if (d.isValid() && !d.isDead()) {
                                    d.setInterpolationDelay(0);
                                    d.setInterpolationDuration(durationTicks);
                                    d.setTransformation(copyTx.get(i));
                                }
                            } catch (RuntimeException ignored) {
                                // Ignore mock/despawned display
                            }
                        }
                    },
                    Math.max(1L, delayTicks));
        } catch (RuntimeException ignored) {
            // Ignore scheduler unavailability in tests/shutdown
        }
    }

    private static void spawnDustRing(
            World world,
            Location center,
            double radius,
            double yOffset,
            int points,
            Particle.DustOptions dust) {
        for (int i = 0; i < points; i++) {
            double a = (i * Math.PI * 2.0) / points;
            Location pt =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * radius,
                            center.getY() + yOffset,
                            center.getZ() + Math.sin(a) * radius);
            safeParticleData(world, Particle.DUST, pt, 1, 0.05, 0.03, 0.05, 0.0, dust);
        }
    }

    private static void spawnParticleRing(
            World world,
            Location center,
            double radius,
            double yOffset,
            int points,
            Particle particle,
            double extra) {
        for (int i = 0; i < points; i++) {
            double a = (i * Math.PI * 2.0) / points;
            Location pt =
                    new Location(
                            world,
                            center.getX() + Math.cos(a) * radius,
                            center.getY() + yOffset,
                            center.getZ() + Math.sin(a) * radius);
            safeParticle(world, particle, pt, 1, 0.05, 0.04, 0.05, extra);
        }
    }

    private static void drawParticleLine(
            World world,
            Location start,
            Location end,
            int steps,
            Particle particle,
            Object data) {
        if (world == null || start == null || end == null || steps <= 0) {
            return;
        }
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            Location pt =
                    new Location(
                            world,
                            start.getX() + (end.getX() - start.getX()) * t,
                            start.getY() + (end.getY() - start.getY()) * t,
                            start.getZ() + (end.getZ() - start.getZ()) * t);
            if (data != null) {
                safeParticleData(world, particle, pt, 1, 0.03, 0.03, 0.03, 0.0, data);
            } else {
                safeParticle(world, particle, pt, 1, 0.04, 0.04, 0.04, 0.01);
            }
        }
    }

    private static void safeParticle(
            World world,
            Particle particle,
            Location loc,
            int count,
            double ox,
            double oy,
            double oz,
            double extra) {
        if (world == null || particle == null || loc == null) {
            return;
        }
        try {
            world.spawnParticle(particle, loc, count, ox, oy, oz, extra);
        } catch (Throwable ignored) {
            // Mock/test double safety
        }
    }

    private static void safeParticleData(
            World world,
            Particle particle,
            Location loc,
            int count,
            double ox,
            double oy,
            double oz,
            double extra,
            Object data) {
        if (world == null || particle == null || loc == null || data == null) {
            return;
        }
        try {
            world.spawnParticle(particle, loc, count, ox, oy, oz, extra, data);
        } catch (Throwable ignored) {
            // Mock/test double safety
        }
    }

    private static void safeSound(
            World world, Location loc, Sound sound, float volume, float pitch) {
        if (world == null
                || loc == null
                || sound == null
                || Bukkit.getServer() == null
                || Bukkit.getVersion() == null) {
            return;
        }
        try {
            world.playSound(loc, sound, volume, pitch);
        } catch (Throwable ignored) {
            // Mock/test double safety
        }
    }

    private static BlockData resolveBlockData(Material material) {
        if (material == null || Bukkit.getServer() == null) {
            return null;
        }
        try {
            return Bukkit.createBlockData(material);
        } catch (Throwable ignored) {
            try {
                return material.createBlockData();
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static String normalizeRunKey(String runId) {
        return (runId == null || runId.isBlank()) ? ANONYMOUS_RUN_KEY : runId;
    }

    private static double clamp01(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static UUID safeUuid(Entity entity) {
        try {
            return entity.getUniqueId();
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
