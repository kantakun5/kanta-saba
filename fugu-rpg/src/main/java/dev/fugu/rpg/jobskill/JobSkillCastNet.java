package dev.fugu.rpg.jobskill;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import dev.fugu.rpg.hunt.HuntColosseumService;
import org.bukkit.HeightMap;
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
        if (caster == null) {
            return;
        }
        // B-257 (B222-D123): raid worlds are always denied; the Hunt colosseum is a
        // protected area for the normal cast but remains the designed arena for hunt casts.
        if (isCastNetBlocked(caster.getLocation(), hunt)) {
            caster.sendMessage("§c[JobSkill] レイド・保護区域では投網を使用できません");
            return;
        }
        Location center = aim(caster);
        if (isCastNetBlocked(center, hunt)) {
            caster.sendMessage("§c[JobSkill] レイド・保護区域では投網を使用できません");
            return;
        }
        World world = center.getWorld();
        world.playSound(center, Sound.ENTITY_FISHING_BOBBER_SPLASH, 1.0f, 0.8f);
        world.spawnParticle(org.bukkit.Particle.BUBBLE, center.clone().add(0, 0.4, 0), 40, 1.6, 0.4, 1.6, 0.02);

        if (!hunt) {
            // B-248 FISHING_CAST_NET (design 5.2, Gate 2 approved): snapshot open-water once at
            // cast start from the aim() landing point, then hand FuguGacha one
            // fish-net:<castBatchUuid>:<fishIndex>:<itemUuid> dedup identity per caught fish.
            boolean openWater = isOpenWaterAt(center);
            int water = countWaterBlocks(center.getBlock());
            int fish = water <= 0 ? 0 : Math.min(MAX_FISH, Math.max(2, water / 8));
            Material drop = fishType(center);
            UUID castBatchUuid = UUID.randomUUID();
            List<UUID> caughtItemUuids = new ArrayList<>(fish);
            for (int i = 0; i < fish; i++) {
                Location at =
                        center.clone()
                                .add(
                                        ThreadLocalRandom.current().nextDouble(-1.5, 1.5),
                                        0.3,
                                        ThreadLocalRandom.current().nextDouble(-1.5, 1.5));
                Item item = world.dropItemNaturally(at, new ItemStack(drop, 1));
                item.setPickupDelay(5);
                caughtItemUuids.add(item.getUniqueId());
            }
            rollCastNetTickets(
                    caster, openWater, castBatchUuid, caughtItemUuids, JobSkillCastNet::rollFishingTicket);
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

    /**
     * Counts only {@link Material#WATER} blocks in the cast cube (B-257 / B222-D123):
     * lava and other liquids never count as water, so a lava pool yields no fish.
     * A null {@code base} counts as zero (fail-closed).
     */
    static int countWaterBlocks(Block base) {
        if (base == null) {
            return 0;
        }
        int water = 0;
        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                for (int dy = -2; dy <= 1; dy++) {
                    Block relative = base.getRelative(dx, dy, dz);
                    if (relative != null && relative.getType() == Material.WATER) {
                        water++;
                    }
                }
            }
        }
        return water;
    }

    /**
     * Fail-closed boundary check (B-257): a null location/world/name is blocked, as is any
     * {@code fugu_raid*} world. The Hunt colosseum ({@code fugu_hunt_arena}) is protected for
     * normal casts; hunt casts keep working there because it is their designed arena.
     */
    static boolean isCastNetBlocked(Location location, boolean hunt) {
        if (location == null || location.getWorld() == null) {
            return true;
        }
        String worldName = location.getWorld().getName();
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        String normalized = worldName.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("fugu_raid")) {
            return true;
        }
        return !hunt
                && (HuntColosseumService.isColosseumWorldName(
                                normalized, HuntColosseumService.DEFAULT_WORLD_NAME)
                        || normalized.contains("hunt_arena")
                        || normalized.contains("colosseum"));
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

    /**
     * Closed-form open-water predicate (B-248 design 5.2, Gate 2 approved), keyed to the surface
     * so an {@code aim()} landing on the seabed, in mid-water, on the surface, from a boat or
     * from shore all resolve against the same water column:
     *
     * <ol>
     *   <li>Anchor: among columns {@code (base.getX()+dx, base.getZ()+dz)} for {@code dx} in an
     *       outer ascending loop and {@code dz} in an inner ascending loop ({@code dx,dz} in
     *       [-5..5], i.e. {@code RADIUS}) that contain {@code Material.WATER} at any
     *       {@code dy} in [-2..1], pick the one with minimal {@code distSq = dx*dx + dz*dz}.
     *       Ties keep the {@code (dx,dz)}-ascending first column (strict {@code <} update only).
     *       No such column &rarr; {@code false}.
     *   <li>{@code anchorTop = world.getHighestBlockAt(ax, az, HeightMap.WORLD_SURFACE)}; if it
     *       is not water (e.g. a roof/indoor ceiling above a pool) &rarr; {@code false}. Otherwise
     *       {@code anchorSurfaceY = anchorTop.getY()}.
     *   <li>All 25 columns of the 5&times;5 square centred on the anchor must have a highest
     *       block that is water, water directly below it (depth &ge; 2), and
     *       {@code |top.getY() - anchorSurfaceY| <= 1}; only then {@code true}.
     * </ol>
     */
    public static boolean isOpenWaterAt(Location center) {
        if (center == null || center.getWorld() == null) {
            return false;
        }
        Block base = center.getBlock();
        int[] anchor = findOpenWaterAnchorColumn(base);
        if (anchor == null) {
            return false;
        }
        World world = center.getWorld();
        Block anchorTop = world.getHighestBlockAt(anchor[0], anchor[1], HeightMap.WORLD_SURFACE);
        if (anchorTop == null || anchorTop.getType() != Material.WATER) {
            return false;
        }
        int anchorSurfaceY = anchorTop.getY();
        for (int x = anchor[0] - 2; x <= anchor[0] + 2; x++) {
            for (int z = anchor[1] - 2; z <= anchor[1] + 2; z++) {
                Block top = world.getHighestBlockAt(x, z, HeightMap.WORLD_SURFACE);
                if (top == null || top.getType() != Material.WATER) {
                    return false;
                }
                Block below = top.getRelative(0, -1, 0);
                if (below == null || below.getType() != Material.WATER) {
                    return false;
                }
                if (Math.abs(top.getY() - anchorSurfaceY) > 1) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Anchor column {@code {ax, az}} per step 1 of {@link #isOpenWaterAt}, or {@code null} when
     * no column within {@code RADIUS} holds water at {@code dy} in [-2..1] around {@code base}.
     */
    static int[] findOpenWaterAnchorColumn(Block base) {
        if (base == null) {
            return null;
        }
        boolean found = false;
        int bestDistSq = Integer.MAX_VALUE;
        int anchorX = 0;
        int anchorZ = 0;
        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                boolean columnHasWater = false;
                for (int dy = -2; dy <= 1; dy++) {
                    Block relative = base.getRelative(dx, dy, dz);
                    if (relative != null && relative.getType() == Material.WATER) {
                        columnHasWater = true;
                        break;
                    }
                }
                if (!columnHasWater) {
                    continue;
                }
                int distSq = dx * dx + dz * dz;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    anchorX = base.getX() + dx;
                    anchorZ = base.getZ() + dz;
                    found = true;
                }
            }
        }
        return found ? new int[] {anchorX, anchorZ} : null;
    }

    /** Sink for one cast-net fish ticket roll (test seam; production delegates to FuguGacha). */
    @FunctionalInterface
    interface FishingTicketRoller {
        void roll(Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid);
    }

    /**
     * Hands one ticket roll per caught fish to {@code roller}, in catch order: the same
     * {@code castBatchUuid} for the whole cast, sequential {@code fishIndex} from 0, and each
     * fish's own {@code itemUuid}. Null batch/items/roller (or a null player) rolls nothing.
     */
    static void rollCastNetTickets(
            Player player,
            boolean openWater,
            UUID castBatchUuid,
            List<UUID> itemUuids,
            FishingTicketRoller roller) {
        if (player == null || castBatchUuid == null || itemUuids == null || roller == null) {
            return;
        }
        for (int fishIndex = 0; fishIndex < itemUuids.size(); fishIndex++) {
            UUID itemUuid = itemUuids.get(fishIndex);
            if (itemUuid == null) {
                continue;
            }
            roller.roll(player, openWater, castBatchUuid, fishIndex, itemUuid);
        }
    }

    /**
     * Calls FuguGacha's extended cast-net entry point
     * {@code rollFishingCatchTickets(Player, boolean, UUID castBatchUuid, int fishIndex, UUID itemUuid)}
     * (dedup key {@code fish-net:<castBatchUuid>:<fishIndex>:<itemUuid>} is built there).
     * Reflection is kept deliberately: an older FuguGacha without the extended signature falls
     * back to the legacy per-fish roll instead of failing to link, matching the pre-B-248 path.
     */
    static void rollFishingTicket(
            Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid) {
        if (player == null || castBatchUuid == null || itemUuid == null) {
            return;
        }
        try {
            Plugin gacha =
                    player.getServer() == null
                            ? null
                            : player.getServer().getPluginManager().getPlugin("FuguGacha");
            if (gacha == null || !gacha.isEnabled()) {
                return;
            }
            try {
                Method extended =
                        gacha.getClass()
                                .getMethod(
                                        "rollFishingCatchTickets",
                                        Player.class,
                                        boolean.class,
                                        UUID.class,
                                        int.class,
                                        UUID.class);
                extended.invoke(gacha, player, openWater, castBatchUuid, fishIndex, itemUuid);
            } catch (NoSuchMethodException oldBuild) {
                Method legacy =
                        gacha.getClass()
                                .getMethod("rollFishingCatchTickets", Player.class, boolean.class);
                legacy.invoke(gacha, player, openWater);
            }
        } catch (InvocationTargetException ignored) {
            // Target threw; preserve the previous silent-ignore behaviour for the soft hook.
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Older FuguGacha without the hook, or plugin manager unavailable.
        }
    }
}
