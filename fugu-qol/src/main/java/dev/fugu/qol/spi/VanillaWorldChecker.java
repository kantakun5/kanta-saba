package dev.fugu.qol.spi;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.VanillaLevelDatChecker;
import dev.fugu.qol.feature.creeper.CreeperPorts;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.util.BoundingBox;

/**
 * Real Q-12 ports that need no SPI (B-243a section 4.2 (2) and restore point 5): the
 * vanilla-standard world gate ({@code getGenerator() == null}, no populators, and the
 * {@code level.dat} standard-preset check of {@link VanillaLevelDatChecker}, cached per
 * level.dat file stamp) and the entity-conflict probe (any entity AABB overlapping the cell;
 * unreadable state reads as conflict). Bukkit-only; no {@code dev.fugu.api.qol.*} types, so
 * this class is safe in Profile S.
 */
public final class VanillaWorldChecker {

    private record CachedPreset(Path levelDat, long size, long mtimeMillis, boolean standard) {}

    private static final ConcurrentHashMap<UUID, CachedPreset> PRESET_CACHE = new ConcurrentHashMap<>();
    private static final CreeperPorts.VanillaWorldPort VANILLA_PORT = VanillaWorldChecker::isVanillaStandardWorld;
    private static final CreeperPorts.EntityConflictPort CONFLICT_PORT = VanillaWorldChecker::cellIntersectsEntity;

    private VanillaWorldChecker() {}

    public static CreeperPorts.VanillaWorldPort port() {
        return VANILLA_PORT;
    }

    public static CreeperPorts.EntityConflictPort conflictPort() {
        return CONFLICT_PORT;
    }

    /** Vanilla-standard world gate; any failure (unknown world, custom generator, unreadable level.dat) is false. */
    public static boolean isVanillaStandardWorld(UUID worldUuid, String worldName) {
        try {
            if (worldUuid == null) {
                return false;
            }
            World world = Bukkit.getWorld(worldUuid);
            if (world == null) {
                return false;
            }
            if (world.getGenerator() != null) {
                return false;
            }
            var populators = world.getPopulators();
            if (populators != null && !populators.isEmpty()) {
                return false;
            }
            Path levelDat = levelDatOf(world);
            if (levelDat == null) {
                return false;
            }
            return hasStandardPresetCached(worldUuid, levelDat);
        } catch (Throwable ex) {
            return false;
        }
    }

    /** True when any entity bounding box overlaps the cell; unreadable state is a conflict (fail-closed). */
    public static boolean cellIntersectsEntity(UUID worldUuid, int x, int y, int z) {
        try {
            if (worldUuid == null) {
                return true;
            }
            World world = Bukkit.getWorld(worldUuid);
            if (world == null) {
                return true;
            }
            BoundingBox cell = new BoundingBox(x, y, z, x + 1.0, y + 1.0, z + 1.0);
            for (Entity entity : world.getNearbyEntities(
                    new org.bukkit.Location(world, x + 0.5, y + 0.5, z + 0.5), 1.5, 1.5, 1.5)) {
                try {
                    if (entity != null && entity.getBoundingBox().overlaps(cell)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ex) {
            return true;
        }
    }

    private static Path levelDatOf(World world) {
        try {
            if (world.getWorldFolder() == null) {
                return null;
            }
            Path root = PlayerDatVerifier.resolveLevelRoot(world.getWorldFolder().toPath());
            Path levelDat = root.resolve("level.dat").toAbsolutePath().normalize();
            return Files.isRegularFile(levelDat) ? levelDat : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    private static boolean hasStandardPresetCached(UUID worldUuid, Path levelDat) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(levelDat, BasicFileAttributes.class);
            long size = attrs.size();
            long mtime = attrs.lastModifiedTime().toMillis();
            CachedPreset cached = PRESET_CACHE.get(worldUuid);
            if (cached != null
                    && cached.levelDat().equals(levelDat)
                    && cached.size() == size
                    && cached.mtimeMillis() == mtime) {
                return cached.standard();
            }
            boolean standard = VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(levelDat);
            PRESET_CACHE.put(worldUuid, new CachedPreset(levelDat, size, mtime, standard));
            return standard;
        } catch (Throwable ex) {
            return false;
        }
    }
}
