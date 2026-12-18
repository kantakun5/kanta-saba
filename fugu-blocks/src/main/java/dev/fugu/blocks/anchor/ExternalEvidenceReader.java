package dev.fugu.blocks.anchor;

import dev.fugu.blocks.model.IndependentEvidenceArea;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Lock-out external evidence reader (B-233b design 2.2.1/2.2.2): the four
 * independent areas (Core / Gateway / World / Players) are read directly from
 * their primary sources WITHOUT holding any thread-occupying lock or the
 * {@link AnchorPublishGate}; the durable logical reservation alone protects
 * the target. The captured tuple binds the evidence to one candidate
 * generation: {@code (capturedBaseAnchorSeq, capturedRestoreGen,
 * targetObservedGen, probeResult)}.
 *
 * <p>Implementations must never throw for an unreadable area and never reuse a
 * previous value: an unreadable area is captured as
 * {@code readable=false} / {@code UNREADABLE_UNKNOWN} (class-0 head stop at
 * the publish gate). Core evidence may only come from approved read-only
 * routes (quiescence-proved immutable original or approved same-generation
 * inspection copy set -- see SqliteReadOnlyOpener); world/player probes are
 * supplied by the world lane through {@link AreaProbe}.
 */
public interface ExternalEvidenceReader {

    /** One area's captured observation (primary-source facts only). */
    record AreaEvidence(
            IndependentEvidenceArea area,
            boolean readable,
            String probeState,
            long targetObservedGen,
            String evidenceDigestSha256,
            Set<String> unresolvedIds) {

        public AreaEvidence {
            Objects.requireNonNull(area, "area");
            if (probeState == null || probeState.isBlank()) {
                throw new IllegalArgumentException("probeState must not be blank");
            }
            if (targetObservedGen < 0) {
                throw new IllegalArgumentException("targetObservedGen must be >= 0");
            }
            if (evidenceDigestSha256 != null
                    && !evidenceDigestSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("evidenceDigestSha256 must be 64 lowercase hex");
            }
            unresolvedIds = unresolvedIds == null ? Set.of() : Set.copyOf(unresolvedIds);
        }
    }

    /** What to capture for one target under one candidate base. */
    record EvidenceRequest(
            String targetId,
            long capturedBaseAnchorSeq,
            long capturedRestoreGen,
            long expectedTargetObservedGen) {

        public EvidenceRequest {
            if (targetId == null || targetId.isBlank()) {
                throw new IllegalArgumentException("targetId must not be blank");
            }
            if (capturedBaseAnchorSeq < 0 || capturedRestoreGen < 0 || expectedTargetObservedGen < 0) {
                throw new IllegalArgumentException("captured generations must be >= 0");
            }
        }
    }

    /**
     * All four areas captured together for one candidate generation, plus the
     * explicit set of areas this capture was required to cover. A required area
     * with no capture at all is missing evidence (treated exactly like an
     * {@code UNREADABLE_UNKNOWN} area), never silently skipped.
     */
    record CapturedEvidence(
            long capturedBaseAnchorSeq,
            long capturedRestoreGen,
            long targetObservedGen,
            Map<IndependentEvidenceArea, AreaEvidence> areas,
            Set<String> unresolvedIds,
            Set<IndependentEvidenceArea> requiredAreas) {

        public CapturedEvidence {
            Objects.requireNonNull(areas, "areas");
            Map<IndependentEvidenceArea, AreaEvidence> copy = new EnumMap<>(IndependentEvidenceArea.class);
            copy.putAll(areas);
            areas = Map.copyOf(copy);
            if (capturedBaseAnchorSeq < 0 || capturedRestoreGen < 0 || targetObservedGen < 0) {
                throw new IllegalArgumentException("captured generations must be >= 0");
            }
            unresolvedIds = unresolvedIds == null ? Set.of() : Set.copyOf(unresolvedIds);
            if (requiredAreas == null) {
                requiredAreas = EnumSet.allOf(IndependentEvidenceArea.class);
            } else {
                if (requiredAreas.isEmpty()) {
                    throw new IllegalArgumentException("requiredAreas must not be empty");
                }
                for (IndependentEvidenceArea required : requiredAreas) {
                    if (required == null) {
                        throw new IllegalArgumentException("requiredAreas must not contain nulls");
                    }
                }
                requiredAreas = Set.copyOf(EnumSet.copyOf(requiredAreas));
            }
        }

        /**
         * Legacy constructor (no explicit required set): defaults to all four
         * independent areas, so captures that omit an area are unreadable.
         */
        public CapturedEvidence(
                long capturedBaseAnchorSeq,
                long capturedRestoreGen,
                long targetObservedGen,
                Map<IndependentEvidenceArea, AreaEvidence> areas,
                Set<String> unresolvedIds) {
            this(capturedBaseAnchorSeq, capturedRestoreGen, targetObservedGen, areas, unresolvedIds,
                    EnumSet.allOf(IndependentEvidenceArea.class));
        }

        /** Observation for one area, or null when that area was not captured. */
        public AreaEvidence area(IndependentEvidenceArea area) {
            return areas.get(area);
        }

        /** Required areas with no capture at all (missing evidence). */
        public Set<IndependentEvidenceArea> missingRequiredAreas() {
            EnumSet<IndependentEvidenceArea> missing = EnumSet.noneOf(IndependentEvidenceArea.class);
            for (IndependentEvidenceArea required : requiredAreas) {
                if (!areas.containsKey(required)) {
                    missing.add(required);
                }
            }
            return Set.copyOf(missing);
        }

        /**
         * True only when every required area was captured AND every captured
         * area was read conclusively (class-0 stop otherwise). Missing required
         * areas block exactly like unreadable ones.
         */
        public boolean allReadable() {
            if (!missingRequiredAreas().isEmpty()) {
                return false;
            }
            for (AreaEvidence evidence : areas.values()) {
                if (!evidence.readable()
                        || "UNREADABLE_UNKNOWN".equals(evidence.probeState())) {
                    return false;
                }
            }
            return true;
        }

        public boolean hasUnreadableArea() {
            return !allReadable();
        }
    }

    /** Per-area probe seam; world/player lanes provide their own probes. */
    @FunctionalInterface
    interface AreaProbe {
        AreaEvidence probe(EvidenceRequest request);
    }

    /** Captures all areas for the request. Must not throw for unreadable areas. */
    CapturedEvidence capture(EvidenceRequest request);
}
