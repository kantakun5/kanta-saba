package dev.fugu.blocks.model;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.Objects;

/**
 * One Gateway real-disk observation (B-233b design 2.2.2): the probe state plus the
 * primary real-disk values only. Blocks-derived management values (expiry elections,
 * observed storage generations) deliberately do not belong here.
 *
 * <p>Field discipline per state: {@code PRESENT_VERIFIED} requires byte size, SHA-256
 * and PNG strip dimensions ({@code 6W x W}, {@code W} in 16/32/64); draft observations
 * additionally carry the full meta triple (owner UUID, created, expires) — all three or
 * none (world observations carry none). {@code ABSENT_PROVED} and
 * {@code UNREADABLE_UNKNOWN} carry no file facts at all.
 */
public record GatewayDiskProbeEvidence(
        GatewayDiskProbeState state,
        String relPath,
        long diskBytes,
        String diskSha256,
        int pngWidth,
        int pngHeight,
        String metaOwnerUuid,
        Long metaCreatedEpochSec,
        Long metaExpiresEpochSec) {

    public GatewayDiskProbeEvidence {
        Objects.requireNonNull(state, "state");
        if (relPath == null || relPath.isBlank() || relPath.length() > 1024) {
            throw new IllegalArgumentException("relPath must be non-blank and <= 1024 chars");
        }
        if (diskBytes < 0) {
            throw new IllegalArgumentException("diskBytes must be >= 0");
        }
        boolean hasMeta = metaOwnerUuid != null || metaCreatedEpochSec != null || metaExpiresEpochSec != null;
        boolean fullMeta = metaOwnerUuid != null && metaCreatedEpochSec != null && metaExpiresEpochSec != null;
        if (hasMeta && !fullMeta) {
            throw new IllegalArgumentException("draft meta must be all-or-none");
        }
        if (fullMeta && (!CustomBlockContract.isValidCanonicalUuid(metaOwnerUuid)
                || metaCreatedEpochSec < 0 || metaExpiresEpochSec < 0)) {
            throw new IllegalArgumentException("draft meta values are invalid");
        }
        switch (state) {
            case ABSENT_PROVED, UNREADABLE_UNKNOWN -> {
                if (diskBytes != 0 || diskSha256 != null || pngWidth != 0 || pngHeight != 0 || hasMeta) {
                    throw new IllegalArgumentException(state + " must not carry file facts");
                }
            }
            case PRESENT_VERIFIED -> {
                if (diskBytes < 1 || diskBytes > 65_536) {
                    throw new IllegalArgumentException("verified diskBytes must be in 1..65536");
                }
                if (!CustomBlockContract.isValidSha256(diskSha256)) {
                    throw new IllegalArgumentException("verified diskSha256 must be 64 lowercase hex");
                }
                if (!isStripDimensions(pngWidth, pngHeight)) {
                    throw new IllegalArgumentException("verified PNG dimensions must be a 6W x W strip (W=16/32/64)");
                }
            }
            case PRESENT_CORRUPT_OR_MISMATCH -> {
                if (diskSha256 != null && !CustomBlockContract.isValidSha256(diskSha256)) {
                    throw new IllegalArgumentException("diskSha256 must be 64 lowercase hex when present");
                }
                if (pngWidth < 0 || pngHeight < 0) {
                    throw new IllegalArgumentException("png dimensions must be >= 0");
                }
            }
        }
    }

    private static boolean isStripDimensions(int width, int height) {
        return (height == 16 || height == 32 || height == 64) && width == 6 * height;
    }

    public static GatewayDiskProbeEvidence absentProved(String relPath) {
        return new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.ABSENT_PROVED, relPath, 0L, null, 0, 0, null, null, null);
    }

    public static GatewayDiskProbeEvidence unreadableUnknown(String relPath) {
        return new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.UNREADABLE_UNKNOWN, relPath, 0L, null, 0, 0, null, null, null);
    }

    /** Verified world observation (no draft meta). */
    public static GatewayDiskProbeEvidence presentVerifiedWorld(
            String relPath, long diskBytes, String diskSha256, int pngWidth, int pngHeight) {
        return new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.PRESENT_VERIFIED, relPath, diskBytes, diskSha256,
                pngWidth, pngHeight, null, null, null);
    }

    /** Verified draft observation (meta triple mandatory). */
    public static GatewayDiskProbeEvidence presentVerifiedDraft(
            String relPath, long diskBytes, String diskSha256, int pngWidth, int pngHeight,
            String metaOwnerUuid, long metaCreatedEpochSec, long metaExpiresEpochSec) {
        return new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.PRESENT_VERIFIED, relPath, diskBytes, diskSha256,
                pngWidth, pngHeight, metaOwnerUuid, metaCreatedEpochSec, metaExpiresEpochSec);
    }

    public static GatewayDiskProbeEvidence presentCorruptOrMismatch(
            String relPath, long diskBytes, String diskSha256, int pngWidth, int pngHeight) {
        return new GatewayDiskProbeEvidence(
                GatewayDiskProbeState.PRESENT_CORRUPT_OR_MISMATCH, relPath, diskBytes, diskSha256,
                pngWidth, pngHeight, null, null, null);
    }

    public boolean isClass0Halt() {
        return state.requiresClass0Halt();
    }
}
