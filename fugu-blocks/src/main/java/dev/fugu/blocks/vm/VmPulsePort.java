package dev.fugu.blocks.vm;

import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import java.util.Objects;
import java.util.Optional;

/**
 * Redstone-pulse effect port (design 4.3 PULSE three-system separation). The VM only
 * ever <em>requests</em> start/extend/restore here; all durable pulse boundaries
 * ({@code pls-s} start, {@code pls-e} extend, {@code pls-r} restore with a fresh
 * restore-only {@code mirror_gen}), cell reservations and anchor sync belong to the
 * B4 plugin/anchor lanes behind this port.
 *
 * <ul>
 *   <li>START: live {@code REDSTONE_BLOCK} only; it does <em>not</em> promote the
 *       confirmed world inventory and does not lift the cell closure.</li>
 *   <li>EXTEND: extends an existing {@code POWERED} row on its own boundary,
 *       mutually exclusive with RESTORE; new expiry timers arm only after anchor
 *       confirmation in the plugin lane.</li>
 *   <li>RESTORE: physically restores the original block data, stamps a restore-only
 *       new {@code mirror_gen} and lifts the closure only after the .mca 3-point
 *       proof. The VM delegates restore requests verbatim and reports the port's
 *       {@code mirrorGen} back to its caller.</li>
 * </ul>
 */
public interface VmPulsePort {

    enum PulseRequestKind { START, EXTEND, RESTORE }

    enum PulseOutcome { STARTED, EXTENDED, RESTORED, REJECTED_CONFLICT, REJECTED_PHYSICS, UNKNOWN }

    /** Live powered-pulse row observed by the plugin lane for extend decisions. */
    record ActivePulse(
            String pulseId, long pulseGen, String placementId, long placementGen,
            String pulseState, long expiresTick) {
        public ActivePulse {
            Objects.requireNonNull(pulseId, "pulseId");
            Objects.requireNonNull(placementId, "placementId");
            Objects.requireNonNull(pulseState, "pulseState");
        }
    }

    record PulseRequest(
            PulseRequestKind kind,
            String worldUuid,
            int x,
            int y,
            int z,
            String placementId,
            long placementGen,
            String blockDefId,
            int durationTicks,
            String causeOriginId,
            int chainDepth,
            String existingPulseId,
            Long existingPulseGen,
            long currentTick,
            BlockPhysicsSpec physics) {

        public PulseRequest {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(worldUuid, "worldUuid");
            Objects.requireNonNull(placementId, "placementId");
            Objects.requireNonNull(blockDefId, "blockDefId");
            Objects.requireNonNull(causeOriginId, "causeOriginId");
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
            if (chainDepth < 0 || chainDepth > 3) {
                throw new IllegalArgumentException("chainDepth must be in 0..3");
            }
            if ((kind == PulseRequestKind.START || kind == PulseRequestKind.EXTEND) && durationTicks < 1) {
                throw new IllegalArgumentException(kind + " requires durationTicks >= 1");
            }
            if (kind == PulseRequestKind.EXTEND && (existingPulseId == null || existingPulseGen == null)) {
                throw new IllegalArgumentException("EXTEND requires the existing pulse id/gen");
            }
        }
    }

    record PulseResult(PulseOutcome outcome, String pulseId, long pulseGen, long mirrorGen, String detail) {
        public PulseResult {
            Objects.requireNonNull(outcome, "outcome");
        }

        public static PulseResult started(String pulseId, long pulseGen) {
            return new PulseResult(PulseOutcome.STARTED, pulseId, pulseGen, 0L, "");
        }

        public static PulseResult extended(String pulseId, long pulseGen) {
            return new PulseResult(PulseOutcome.EXTENDED, pulseId, pulseGen, 0L, "");
        }

        public static PulseResult restored(String pulseId, long pulseGen, long mirrorGen) {
            return new PulseResult(PulseOutcome.RESTORED, pulseId, pulseGen, mirrorGen, "");
        }

        public static PulseResult rejected(PulseOutcome outcome, String detail) {
            if (outcome != PulseOutcome.REJECTED_CONFLICT && outcome != PulseOutcome.REJECTED_PHYSICS) {
                throw new IllegalArgumentException("rejected() requires a REJECTED_* outcome");
            }
            return new PulseResult(outcome, null, 0L, 0L, detail == null ? "" : detail);
        }

        public static PulseResult unknown(String detail) {
            return new PulseResult(PulseOutcome.UNKNOWN, null, 0L, 0L, detail == null ? "" : detail);
        }

        public boolean isSuccess() {
            return outcome == PulseOutcome.STARTED || outcome == PulseOutcome.EXTENDED
                    || outcome == PulseOutcome.RESTORED;
        }
    }

    Optional<ActivePulse> findActivePulse(
            String worldUuid, int x, int y, int z, String placementId, long placementGen);

    PulseResult requestStart(PulseRequest request);

    PulseResult requestExtend(PulseRequest request);

    PulseResult requestRestore(PulseRequest request);
}
