package dev.fugu.blocks.model;

import java.util.Objects;

/**
 * Pure disposition of a {@link PlayerDatProbeState} given the committed generation and
 * the probe context (B-233b design 3.3, R01).
 *
 * <p>The generation-zero {@code READABLE_WITH_CUSTOM_MARKERS} case is deliberately not
 * a blanket quarantine: at startup/phase 1 it is a generation contradiction, after the
 * current attempt's SUBMIT it is a possible legitimate post-save image (only when the
 * 1-to-1 lineage bijection holds and exactly one SUBMITTED attempt matches the durable
 * evidence on every field), and after HALTED it is a read-only observation that must
 * never rewrite business state.
 */
public final class PlayerDatProbeEvaluation {
    private PlayerDatProbeEvaluation() {}

    public enum Disposition {
        /** Clean markers absent at generation 0 in a phase-1 context: genesis may proceed (lineage permitting). */
        GENESIS_ACCEPTED,
        /** Markers present with a committed generation: normal lineage comparison target. */
        WITH_MARKERS_NORMAL,
        /** Markers present (or clean absence after a commit) contradicting generation 0 / committed state. */
        GENESIS_CONTRADICTION,
        /** Phase-2 post-save image matching the single SUBMITTED attempt exactly: may be confirmed. */
        PHASE2_LINEAGE_CANDIDATE,
        /** Readable state observed while HALTED (or Step-3 residual): facts only, never a business confirmation. */
        READONLY_OBSERVATION_ONLY,
        /** State is not usable as genesis or confirmation evidence in this context. */
        NOT_GENESIS_REJECT,
        /** Committed generation exists but the file is not the expected with-markers lineage image. */
        ANOMALY_REJECT
    }

    /**
     * @param state probe outcome (never null)
     * @param minCommittedGen durable committed generation for the actor ({@code >= 0})
     * @param context interpretation context (never null)
     * @param phase2SingleSubmittedExactMatch true only when the ActorLineageBijection
     *        holds and exactly one SUBMITTED attempt matches every durable evidence field;
     *        passed as {@code false} outside phase 2
     */
    public static Disposition evaluate(
            PlayerDatProbeState state, long minCommittedGen, DatProbeContext context,
            boolean phase2SingleSubmittedExactMatch) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(context, "context");
        if (minCommittedGen < 0) {
            throw new IllegalArgumentException("minCommittedGen must be >= 0");
        }
        if (context == DatProbeContext.HALTED_OR_STEP3_OBSERVATION_ONLY) {
            return state.isReadableOwnerMatched()
                    ? Disposition.READONLY_OBSERVATION_ONLY
                    : Disposition.NOT_GENESIS_REJECT;
        }
        if (minCommittedGen == 0) {
            return switch (state) {
                case READABLE_CLEAN_NO_CUSTOM_MARKERS -> context == DatProbeContext.STARTUP_OR_PHASE1
                        ? Disposition.GENESIS_ACCEPTED
                        : Disposition.NOT_GENESIS_REJECT;
                case READABLE_WITH_CUSTOM_MARKERS -> {
                    if (context == DatProbeContext.RUNNING_PHASE2_AFTER_SUBMIT
                            && phase2SingleSubmittedExactMatch) {
                        yield Disposition.PHASE2_LINEAGE_CANDIDATE;
                    }
                    yield Disposition.GENESIS_CONTRADICTION;
                }
                case FILE_ABSENT, OWNER_MISMATCH, MULTIPLE_OR_CORRUPT_OR_UNREADABLE ->
                        Disposition.NOT_GENESIS_REJECT;
            };
        }
        // minCommittedGen >= 1: only the with-markers lineage image is normal.
        return state == PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                ? Disposition.WITH_MARKERS_NORMAL
                : Disposition.ANOMALY_REJECT;
    }
}
