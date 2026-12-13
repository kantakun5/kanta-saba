package dev.fugu.api.blocks;

import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockVisibility;
import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Management / owner-facing summary of a custom block definition. This type may describe
 * private and tombstoned blocks; it must never be reused as the public-catalog projection
 * (see {@link PublicCatalogBlockView}).
 */
public record CustomBlockSummary(
        String blockDefId,
        String displayName,
        String creatorUuid,
        String textureSha256,
        String hostMaterialKey,
        BlockResolution resolution,
        BlockPhysicsSpec physics,
        BlockVisibility visibility,
        BlockLifecycleState lifecycleState,
        long revision,
        long publicPriceMinor,
        long createdEpochSec,
        long updatedEpochSec) {

    /** Namespaced key format: {@code [a-z0-9_.-]+:[a-z0-9_./-]+} (e.g. minecraft:white_concrete). */
    private static final Pattern NAMESPACED_KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public CustomBlockSummary {
        if (!CustomBlockContract.isValidBlockDefId(blockDefId)) {
            throw new IllegalArgumentException("invalid blockDefId: " + blockDefId);
        }
        if (displayName == null || displayName.isBlank()
                || displayName.codePointCount(0, displayName.length()) > CustomBlockContract.MAX_DISPLAY_NAME_CHARS) {
            throw new IllegalArgumentException("displayName must be non-blank and <=64 chars");
        }
        if (!CustomBlockContract.isValidCanonicalUuid(creatorUuid)) {
            throw new IllegalArgumentException("invalid creatorUuid: " + creatorUuid);
        }
        if (!CustomBlockContract.isValidSha256(textureSha256)) {
            throw new IllegalArgumentException("invalid textureSha256");
        }
        if (hostMaterialKey == null || !NAMESPACED_KEY.matcher(hostMaterialKey).matches()) {
            throw new IllegalArgumentException(
                    "hostMaterialKey must match [a-z0-9_.-]+:[a-z0-9_./-]+ : " + hostMaterialKey);
        }
        Objects.requireNonNull(resolution, "resolution");
        Objects.requireNonNull(physics, "physics");
        Objects.requireNonNull(visibility, "visibility");
        Objects.requireNonNull(lifecycleState, "lifecycleState");
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        CustomBlockContract.validatePublicStackPriceMinor(publicPriceMinor);
        if (createdEpochSec < 0 || updatedEpochSec < 0) {
            throw new IllegalArgumentException("created/updated epoch seconds must be >= 0");
        }
        if (updatedEpochSec < createdEpochSec) {
            throw new IllegalArgumentException("updatedEpochSec must be >= createdEpochSec");
        }
    }

    public boolean isPublicActive() {
        return visibility == BlockVisibility.PUBLIC && lifecycleState == BlockLifecycleState.ACTIVE;
    }

    public boolean isDeletedTombstone() {
        return lifecycleState == BlockLifecycleState.DELETED_TOMBSTONE;
    }
}
