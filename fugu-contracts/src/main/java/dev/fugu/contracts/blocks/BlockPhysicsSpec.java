package dev.fugu.contracts.blocks;

import java.util.Objects;

/**
 * Mandatory physical requirements of a custom block. Archetype selection must match every
 * field exactly; relaxing a requirement to find a colour match is forbidden (fail-closed).
 */
public record BlockPhysicsSpec(
        BlockRenderLayer renderLayer,
        int lightLevel,
        boolean redstoneConductive,
        BlockToolKind toolKind,
        BlockHardnessTier hardnessTier,
        BlockBlastTier blastTier,
        BlockPistonPolicy pistonPolicy) {

    public BlockPhysicsSpec {
        Objects.requireNonNull(renderLayer, "renderLayer");
        Objects.requireNonNull(toolKind, "toolKind");
        Objects.requireNonNull(hardnessTier, "hardnessTier");
        Objects.requireNonNull(blastTier, "blastTier");
        Objects.requireNonNull(pistonPolicy, "pistonPolicy");
        if (lightLevel < 0 || lightLevel > 15) {
            throw new IllegalArgumentException("lightLevel must be in 0..15: " + lightLevel);
        }
    }

    /** Exact (no-relaxation) match of every mandatory physical field. */
    public boolean matchesExactly(BlockPhysicsSpec other) {
        return other != null && equals(other);
    }
}
