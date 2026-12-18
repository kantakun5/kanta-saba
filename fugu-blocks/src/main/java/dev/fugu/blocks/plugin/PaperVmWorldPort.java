package dev.fugu.blocks.plugin;

import dev.fugu.blocks.vm.VmWorldPort;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Paper-backed {@link VmWorldPort} (B-233b design 4.3): live world queries
 * (chunk load, border, day, redstone, radius scan, teleport safety probe with
 * footing/headroom evidence) and effects (message, sound, particle, effect,
 * launch, teleport). {@code BREAK_SELF} routes through the single real
 * {@code BlockBreakEvent} entry so every listener (including this plugin's
 * protection adapter) sees it exactly once. Unknown sound/particle/effect
 * ids fail loudly instead of silently no-oping.
 */
public final class PaperVmWorldPort implements VmWorldPort {

    @Override
    public boolean isChunkLoaded(String worldUuid, int blockX, int blockZ) {
        World world = world(worldUuid);
        return world != null && world.isChunkLoaded(Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16));
    }

    @Override
    public boolean isWithinWorldBorder(String worldUuid, double x, double z) {
        World world = world(worldUuid);
        return world != null && world.getWorldBorder().isInside(new Location(world, x, 0, z));
    }

    @Override
    public boolean isActorAliveOnline(String actorUuid) {
        Player player = player(actorUuid);
        return player != null && player.isOnline() && !player.isDead();
    }

    @Override
    public boolean isDay(String worldUuid) {
        World world = world(worldUuid);
        return world != null && world.isDayTime();
    }

    @Override
    public boolean isRedstonePowered(String worldUuid, int x, int y, int z) {
        World world = world(worldUuid);
        return world != null && world.getBlockAt(x, y, z).isBlockPowered();
    }

    @Override
    public boolean hasPlayerWithinRadius(String worldUuid, double x, double y, double z, int radius) {
        World world = world(worldUuid);
        if (world == null) {
            return false;
        }
        double limit = (double) radius * radius;
        for (Player player : world.getPlayers()) {
            if (player.isDead()) {
                continue;
            }
            Location loc = player.getLocation();
            double dx = loc.getX() - x;
            double dy = loc.getY() - y;
            double dz = loc.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= limit) {
                return true;
            }
        }
        return false;
    }

    @Override
    public TeleportSafetyEvidence probeTeleport(
            String actorUuid, String actorWorldUuid, TeleportDestination destination, double distance) {
        World destWorld = world(destination.worldUuid());
        Player actor = player(actorUuid);
        // TeleportSafetyEvidence rejects negative/non-finite distances (the
        // old -1.0 "unknown" sentinel included): when no same-world distance
        // can be measured, fall back to the requested finite distance, else
        // 0.0 — the boolean safety facts (all false) carry the refusal.
        double actual;
        if (actor != null && destWorld != null && Objects.equals(actor.getWorld(), destWorld)) {
            actual = actor.getLocation().distance(new Location(
                    destWorld, destination.x(), destination.y(), destination.z()));
        } else {
            actual = Double.isFinite(distance) && distance >= 0 ? distance : 0.0;
        }
        if (!Double.isFinite(actual) || actual < 0) {
            actual = 0.0;
        }
        boolean sameWorld = actorWorldUuid != null && actorWorldUuid.equals(destination.worldUuid());
        if (destWorld == null) {
            return new TeleportSafetyEvidence(actorWorldUuid, destination.worldUuid(), "", 
                    destination.x(), destination.y(), destination.z(), actual, sameWorld,
                    false, false, false, false, false);
        }
        int bx = (int) Math.floor(destination.x());
        int by = (int) Math.floor(destination.y());
        int bz = (int) Math.floor(destination.z());
        boolean withinBorder = destWorld.getWorldBorder().isInside(new Location(destWorld, destination.x(), 0, destination.z()));
        boolean chunkLoaded = destWorld.isChunkLoaded(Math.floorDiv(bx, 16), Math.floorDiv(bz, 16));
        Block footing = destWorld.getBlockAt(bx, by - 1, bz);
        boolean footingSafe = footing.getType().isSolid()
                && !footing.getType().name().contains("LAVA")
                && !footing.getType().name().contains("MAGMA")
                && destWorld.getBlockAt(bx, by, bz).getType().isAir()
                && destWorld.getBlockAt(bx, by + 1, bz).getType().isAir();
        boolean headroom = destWorld.getBlockAt(bx, by, bz).isPassable()
                && destWorld.getBlockAt(bx, by + 1, bz).isPassable();
        boolean landingSafe = withinBorder && chunkLoaded && footingSafe && headroom;
        return new TeleportSafetyEvidence(actorWorldUuid, destination.worldUuid(), destWorld.getName(),
                destination.x(), destination.y(), destination.z(), actual, sameWorld,
                withinBorder, chunkLoaded, footingSafe, headroom, landingSafe);
    }

    @Override
    public void sendMessage(String actorUuid, String message) {
        Player player = player(actorUuid);
        if (player != null) {
            player.sendMessage(message);
        }
    }

    @Override
    public void playSound(String worldUuid, double x, double y, double z, String soundId) {
        World world = requireWorld(worldUuid);
        world.playSound(new Location(world, x, y, z), sound(soundId), 1.0f, 1.0f);
    }

    @Override
    public void spawnParticle(String worldUuid, double x, double y, double z, String particleId) {
        World world = requireWorld(worldUuid);
        world.spawnParticle(particle(particleId), new Location(world, x, y, z), 1, 0.0, 0.0, 0.0, 0.0);
    }

    @Override
    public void applyEffect(String actorUuid, String effectId, int amplifier, int durationSeconds) {
        Player player = player(actorUuid);
        if (player == null) {
            throw new IllegalStateException("effect actor offline: " + actorUuid);
        }
        player.addPotionEffect(new PotionEffect(
                effectType(effectId), Math.max(1, durationSeconds * 20), amplifier, true, true, true));
    }

    @Override
    public void launchActor(String actorUuid, double speed) {
        Player player = player(actorUuid);
        if (player == null) {
            throw new IllegalStateException("launch actor offline: " + actorUuid);
        }
        var direction = player.getLocation().getDirection();
        if (direction.lengthSquared() < 1.0e-9) {
            direction = new org.bukkit.util.Vector(0, 1, 0);
        }
        player.setVelocity(direction.normalize().multiply(speed));
    }

    @Override
    public void teleportActor(String actorUuid, TeleportDestination destination) {
        Player player = player(actorUuid);
        if (player == null) {
            throw new IllegalStateException("teleport actor offline: " + actorUuid);
        }
        World world = requireWorld(destination.worldUuid());
        player.teleport(new Location(world, destination.x(), destination.y(), destination.z()));
    }

    @Override
    public void glowCell(String worldUuid, int x, int y, int z, int durationTicks) {
        // VmWorldPort.glowCell is void (no boolean unsupported signal exists in
        // the contract), and Paper has no sustained block-only glow primitive
        // reachable from this port (no scheduler handle). Apply the real
        // visible glow-particle effect at the cell instead of unconditionally
        // throwing, which would force every GLOW action into UNKNOWN_PARTIAL
        // even in a live world. Unknown worlds still fail via requireWorld,
        // consistently with playSound/spawnParticle above.
        World world = requireWorld(worldUuid);
        Particle glow;
        try {
            glow = particle("minecraft:glow");
        } catch (RuntimeException ex) {
            glow = Particle.END_ROD;
        }
        int bursts = Math.min(10, Math.max(1, (Math.max(0, durationTicks) + 19) / 20));
        Location centre = new Location(world, x + 0.5, y + 0.5, z + 0.5);
        for (int i = 0; i < bursts; i++) {
            world.spawnParticle(glow, centre, 8, 0.25, 0.25, 0.25, 0.0);
        }
    }

    @Override
    public boolean requestBreakSelf(String worldUuid, int x, int y, int z, String actorUuid) {
        World world = world(worldUuid);
        Player player = player(actorUuid);
        if (world == null || player == null) {
            return false;
        }
        Block block = world.getBlockAt(x, y, z);
        if (block.getType() == Material.AIR) {
            return false;
        }
        BlockBreakEvent event = new BlockBreakEvent(block, player);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return false;
        }
        try {
            block.setType(Material.AIR);
        } catch (RuntimeException ex) {
            return false;
        }
        return block.getType() == Material.AIR;
    }

    // ------------------------------------------------------------------ helpers

    private static World world(String worldUuid) {
        if (worldUuid == null) {
            return null;
        }
        try {
            return Bukkit.getWorld(UUID.fromString(worldUuid));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static World requireWorld(String worldUuid) {
        World world = world(worldUuid);
        if (world == null) {
            throw new IllegalArgumentException("unknown world: " + worldUuid);
        }
        return world;
    }

    private static Player player(String actorUuid) {
        if (actorUuid == null) {
            return null;
        }
        try {
            return Bukkit.getPlayer(UUID.fromString(actorUuid));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static String enumName(String namespacedId) {
        Objects.requireNonNull(namespacedId, "namespacedId");
        String id = namespacedId;
        int colon = id.indexOf(':');
        if (colon >= 0) {
            id = id.substring(colon + 1);
        }
        return id.toUpperCase(Locale.ROOT)
                .replace('.', '_').replace('/', '_').replace('-', '_');
    }

    private static Sound sound(String soundId) {
        Sound sound = org.bukkit.Registry.SOUNDS.get(
                org.bukkit.NamespacedKey.fromString(soundId.toLowerCase(Locale.ROOT)));
        if (sound == null) {
            throw new IllegalArgumentException("unknown sound id: " + soundId);
        }
        return sound;
    }

    private static Particle particle(String particleId) {
        Particle particle = org.bukkit.Registry.PARTICLE_TYPE.get(
                org.bukkit.NamespacedKey.fromString(particleId.toLowerCase(Locale.ROOT)));
        if (particle == null) {
            throw new IllegalArgumentException("unknown particle id: " + particleId);
        }
        return particle;
    }

    private static PotionEffectType effectType(String effectId) {
        PotionEffectType type = org.bukkit.Registry.POTION_EFFECT_TYPE.get(
                org.bukkit.NamespacedKey.fromString(effectId.toLowerCase(Locale.ROOT)));
        if (type == null) {
            throw new IllegalArgumentException("unknown effect id: " + effectId);
        }
        return type;
    }
}
