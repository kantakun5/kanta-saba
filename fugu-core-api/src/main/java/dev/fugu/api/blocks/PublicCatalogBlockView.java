package dev.fugu.api.blocks;

import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.Objects;

/**
 * Public-catalog-only projection of a custom block.
 *
 * <p>Structural separation: the only construction path is {@link #fromSummary}, which requires
 * {@code visibility == PUBLIC && lifecycleState == ACTIVE}. The constructor is private and the
 * class is not a record, so there is no canonical-constructor bypass. Private blocks' names and
 * texture hashes can therefore never enter this type through the service layer, and the creator
 * UUID is deliberately not exposed here. Management/owner views use {@link CustomBlockSummary}.
 */
public final class PublicCatalogBlockView {
    private final String blockDefId;
    private final String displayName;
    private final String textureSha256;
    private final String hostMaterialKey;
    private final BlockResolution resolution;
    private final long priceMinor;
    private final long revision;

    private PublicCatalogBlockView(
            String blockDefId,
            String displayName,
            String textureSha256,
            String hostMaterialKey,
            BlockResolution resolution,
            long priceMinor,
            long revision) {
        this.blockDefId = blockDefId;
        this.displayName = displayName;
        this.textureSha256 = textureSha256;
        this.hostMaterialKey = hostMaterialKey;
        this.resolution = resolution;
        this.priceMinor = priceMinor;
        this.revision = revision;
    }

    /**
     * Sole factory. Throws unless the summary is PUBLIC and ACTIVE.
     *
     * @throws IllegalArgumentException if the summary is private or tombstoned
     */
    public static PublicCatalogBlockView fromSummary(CustomBlockSummary summary) {
        Objects.requireNonNull(summary, "summary");
        if (!summary.isPublicActive()) {
            throw new IllegalArgumentException(
                    "PublicCatalogBlockView requires PUBLIC + ACTIVE, got "
                            + summary.visibility() + " / " + summary.lifecycleState());
        }
        // Re-validate the price at the projection boundary even though the summary already did.
        CustomBlockContract.validatePublicStackPriceMinor(summary.publicPriceMinor());
        return new PublicCatalogBlockView(
                summary.blockDefId(),
                summary.displayName(),
                summary.textureSha256(),
                summary.hostMaterialKey(),
                summary.resolution(),
                summary.publicPriceMinor(),
                summary.revision());
    }

    /** Convenience conversion used by default service methods; empty for non-public-active. */
    public static java.util.Optional<PublicCatalogBlockView> tryFromSummary(CustomBlockSummary summary) {
        if (summary == null || !summary.isPublicActive()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(fromSummary(summary));
    }

    public String blockDefId() {
        return blockDefId;
    }

    public String displayName() {
        return displayName;
    }

    public String textureSha256() {
        return textureSha256;
    }

    public String hostMaterialKey() {
        return hostMaterialKey;
    }

    public BlockResolution resolution() {
        return resolution;
    }

    public long priceMinor() {
        return priceMinor;
    }

    /** Alias matching the summary field name. */
    public long publicPriceMinor() {
        return priceMinor;
    }

    public long revision() {
        return revision;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PublicCatalogBlockView that)) {
            return false;
        }
        return priceMinor == that.priceMinor
                && revision == that.revision
                && blockDefId.equals(that.blockDefId)
                && displayName.equals(that.displayName)
                && textureSha256.equals(that.textureSha256)
                && hostMaterialKey.equals(that.hostMaterialKey)
                && resolution == that.resolution;
    }

    @Override
    public int hashCode() {
        return Objects.hash(blockDefId, displayName, textureSha256, hostMaterialKey, resolution, priceMinor, revision);
    }

    @Override
    public String toString() {
        return "PublicCatalogBlockView[blockDefId=" + blockDefId + ", revision=" + revision + "]";
    }
}
