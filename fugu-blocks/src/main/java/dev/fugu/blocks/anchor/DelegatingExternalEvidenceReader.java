package dev.fugu.blocks.anchor;

import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.contracts.codec.Sha256;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@link ExternalEvidenceReader} composed from per-area {@link AreaProbe}s.
 * Probes run here, lock-out; a missing or throwing probe becomes an
 * {@code UNREADABLE_UNKNOWN} capture (never a previous value, never a throw
 * that callers could mistake for a boundary rejection).
 */
public final class DelegatingExternalEvidenceReader implements ExternalEvidenceReader {

    private final Map<IndependentEvidenceArea, AreaProbe> probes;
    private final Set<IndependentEvidenceArea> requiredAreas;

    /**
     * Default reader: all four independent areas are required. An area without
     * a probe is captured as {@code UNREADABLE_UNKNOWN} (never omitted).
     */
    public DelegatingExternalEvidenceReader(Map<IndependentEvidenceArea, AreaProbe> probes) {
        this(probes, EnumSet.allOf(IndependentEvidenceArea.class));
    }

    /** Reader with an explicit required-area set (must cover every probed area). */
    public DelegatingExternalEvidenceReader(
            Map<IndependentEvidenceArea, AreaProbe> probes,
            Set<IndependentEvidenceArea> requiredAreas) {
        Objects.requireNonNull(probes, "probes");
        Objects.requireNonNull(requiredAreas, "requiredAreas");
        if (requiredAreas.isEmpty()) {
            throw new IllegalArgumentException("requiredAreas must not be empty");
        }
        for (IndependentEvidenceArea required : requiredAreas) {
            if (required == null) {
                throw new IllegalArgumentException("requiredAreas must not contain nulls");
            }
        }
        Map<IndependentEvidenceArea, AreaProbe> copy = new EnumMap<>(IndependentEvidenceArea.class);
        copy.putAll(probes);
        this.probes = Map.copyOf(copy);
        this.requiredAreas = Set.copyOf(EnumSet.copyOf(requiredAreas));
    }

    /** Partial single-area reader for unit probes: only that area is required. */
    public static DelegatingExternalEvidenceReader of(
            IndependentEvidenceArea area, AreaProbe probe) {
        Map<IndependentEvidenceArea, AreaProbe> probes = new EnumMap<>(IndependentEvidenceArea.class);
        probes.put(area, probe);
        return new DelegatingExternalEvidenceReader(probes, Set.of(area));
    }

    public DelegatingExternalEvidenceReader with(
            IndependentEvidenceArea area, AreaProbe probe) {
        Map<IndependentEvidenceArea, AreaProbe> copy = new EnumMap<>(IndependentEvidenceArea.class);
        copy.putAll(probes);
        copy.put(area, probe);
        return new DelegatingExternalEvidenceReader(copy, requiredAreas);
    }

    /** Areas this reader is required to capture conclusively. */
    public Set<IndependentEvidenceArea> requiredAreas() {
        return requiredAreas;
    }

    @Override
    public CapturedEvidence capture(EvidenceRequest request) {
        Objects.requireNonNull(request, "request");
        Map<IndependentEvidenceArea, AreaEvidence> areas = new EnumMap<>(IndependentEvidenceArea.class);
        Set<String> unresolved = new HashSet<>();
        for (Map.Entry<IndependentEvidenceArea, AreaProbe> e : probes.entrySet()) {
            AreaEvidence evidence;
            try {
                evidence = e.getValue().probe(request);
            } catch (RuntimeException ex) {
                evidence = unreadable(e.getKey(), request);
            }
            if (evidence == null || evidence.area() != e.getKey()) {
                // Missing or mislabelled probe output is unreadable evidence for
                // that area, never a silent substitution from another area.
                evidence = unreadable(e.getKey(), request);
            }
            areas.put(e.getKey(), evidence);
            unresolved.addAll(evidence.unresolvedIds());
        }
        // Required areas without any probe are captured as UNREADABLE_UNKNOWN:
        // omission must never read as a clean capture (P2-6).
        for (IndependentEvidenceArea required : requiredAreas) {
            if (!areas.containsKey(required)) {
                AreaEvidence evidence = unreadable(required, request);
                areas.put(required, evidence);
                unresolved.addAll(evidence.unresolvedIds());
            }
        }
        return new CapturedEvidence(
                request.capturedBaseAnchorSeq(),
                request.capturedRestoreGen(),
                targetObservedGen(areas, request.expectedTargetObservedGen()),
                areas,
                unresolved,
                requiredAreas);
    }

    /**
     * N-9: the capture target generation. When every captured area is
     * readable, a single area (or all-equal generations) keeps its real
     * observed generation unchanged, while independently-observed differing
     * generations (the real 4-area reader) are synthesised into one
     * deterministic composite generation, so a change in any single area
     * still moves the CAS value. When some area is unreadable the legacy
     * rule is kept (first readable generation, or the sentinel on readable
     * disagreement): the publish gate halts on unreadable evidence before
     * the generation CAS is ever consulted.
     */
    private static long targetObservedGen(
            Map<IndependentEvidenceArea, AreaEvidence> areas, long expectedGen) {
        boolean allReadable = !areas.isEmpty();
        for (AreaEvidence evidence : areas.values()) {
            if (!evidence.readable() || "UNREADABLE_UNKNOWN".equals(evidence.probeState())) {
                allReadable = false;
                break;
            }
        }
        long firstGen = expectedGen;
        boolean genConflict = false;
        boolean seenReadable = false;
        for (AreaEvidence evidence : areas.values()) {
            if (!evidence.readable()) {
                continue;
            }
            if (!seenReadable) {
                firstGen = evidence.targetObservedGen();
                seenReadable = true;
            } else if (evidence.targetObservedGen() != firstGen) {
                genConflict = true;
            }
        }
        if (!genConflict) {
            return firstGen;
        }
        return allReadable ? compositeObservedGen(areas) : Long.MAX_VALUE - 1;
    }

    /**
     * Deterministic composite generation in {@code 0 .. (1L<<60)-1}: SHA-256
     * over the name-sorted {@code (area, targetObservedGen, digest)} tuples,
     * first 60 bits. Any single-area generation or digest change changes
     * the composite, which is exactly what the publish-gate CAS needs.
     */
    private static long compositeObservedGen(Map<IndependentEvidenceArea, AreaEvidence> areas) {
        java.util.List<AreaEvidence> sorted = new java.util.ArrayList<>(areas.values());
        sorted.sort(java.util.Comparator.comparing(evidence -> evidence.area().name()));
        StringBuilder input = new StringBuilder();
        for (AreaEvidence evidence : sorted) {
            input.append(evidence.area().name()).append('|')
                    .append(evidence.targetObservedGen()).append('|')
                    .append(evidence.evidenceDigestSha256() == null
                            ? "" : evidence.evidenceDigestSha256())
                    .append(';');
        }
        byte[] hash = Sha256.digestUtf8(input.toString());
        long bits = 0L;
        for (int i = 0; i < 8; i++) {
            bits = (bits << 8) | (hash[i] & 0xffL);
        }
        return bits >>> 4;
    }

    private static AreaEvidence unreadable(IndependentEvidenceArea area, EvidenceRequest request) {
        return new AreaEvidence(
                area, false, "UNREADABLE_UNKNOWN", request.expectedTargetObservedGen(),
                Sha256.hexOfUtf8("UNREADABLE_UNKNOWN|" + area.name() + "|" + request.targetId()),
                Set.of("UNREADABLE_UNKNOWN:" + area.name() + ":" + request.targetId()));
    }
}
