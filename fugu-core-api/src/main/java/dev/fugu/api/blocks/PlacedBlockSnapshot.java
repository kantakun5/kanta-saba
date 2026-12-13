package dev.fugu.api.blocks;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.regex.Pattern;

/**
 * Immutable snapshot of one placed custom block cell. Chunk coordinates must agree with the
 * cell coordinates ({@code chunkX == floorDiv(x,16)}), so a snapshot can never straddle chunks.
 */
public record PlacedBlockSnapshot(
        String worldUuid,
        String worldKey,
        int chunkX,
        int chunkZ,
        long chunkGen,
        int x,
        int y,
        int z,
        String blockDefId,
        long revision,
        String hostMaterialKey,
        int stateIndex) {

    /** Namespaced key format: {@code [a-z0-9_.-]+:[a-z0-9_./-]+} (e.g. minecraft:overworld). */
    private static final Pattern NAMESPACED_KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public PlacedBlockSnapshot {
        if (!CustomBlockContract.isValidCanonicalUuid(worldUuid)) {
            throw new IllegalArgumentException("invalid worldUuid: " + worldUuid);
        }
        if (worldKey == null || !NAMESPACED_KEY.matcher(worldKey).matches()) {
            throw new IllegalArgumentException(
                    "worldKey must match [a-z0-9_.-]+:[a-z0-9_./-]+ : " + worldKey);
        }
        if (Math.floorDiv(x, 16) != chunkX || Math.floorDiv(z, 16) != chunkZ) {
            throw new IllegalArgumentException(
                    "chunk coords (" + chunkX + "," + chunkZ + ") do not contain cell (" + x + "," + z + ")");
        }
        if (chunkGen < 0) {
            throw new IllegalArgumentException("chunkGen must be >= 0");
        }
        if (y < -64 || y > 319) {
            throw new IllegalArgumentException("y must be in -64..319: " + y);
        }
        if (!CustomBlockContract.isValidBlockDefId(blockDefId)) {
            throw new IllegalArgumentException("invalid blockDefId: " + blockDefId);
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (hostMaterialKey == null || !NAMESPACED_KEY.matcher(hostMaterialKey).matches()) {
            throw new IllegalArgumentException(
                    "hostMaterialKey must match [a-z0-9_.-]+:[a-z0-9_./-]+ : " + hostMaterialKey);
        }
        if (stateIndex < 0) {
            throw new IllegalArgumentException("stateIndex must be >= 0");
        }
    }
}
