package dev.fugu.blocks.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure {@code .mca} section-tag verifier (B-233b design 2.4): chunk NBT {@code sections} carry
 * a signed {@code BYTE} tag {@code Y == Math.floorDiv(blockY, 16)} per section. The tag for a
 * block's section must match <em>uniquely</em> — duplicates, gaps, missing sections, or a
 * non-BYTE tag are immediate quarantine evidence, never a best-effort match. Negative-Y
 * sections are first-class: {@code y=-64 -> Y=-4}, {@code y=-17 -> Y=-2},
 * {@code y=-16 -> Y=-1}, {@code y=-1 -> Y=-1}, {@code y=0 -> Y=0}, {@code y=319 -> Y=19}.
 *
 * <p>The Paper lane reads the raw {@code .mca} bytes off-thread (bounded reader) and feeds the
 * observed tags here; this class performs no I/O and needs no Paper/NBT types.
 */
public final class McaSectionVerifier {
    private McaSectionVerifier() {}

    /** One observed section header: its signed Y tag and whether the tag had BYTE type. */
    public record TagObservation(int sectionY, boolean byteTyped) {
    }

    /** Verification outcome with every violation spelled out (never a bare boolean guess). */
    public record SectionVerification(boolean proved, List<String> violations) {

        public SectionVerification {
            violations = List.copyOf(violations);
            if (proved && !violations.isEmpty()) {
                throw new IllegalArgumentException("proved verification must carry no violations");
            }
            if (!proved && violations.isEmpty()) {
                throw new IllegalArgumentException("failed verification must explain itself");
            }
        }

        public static SectionVerification ok() {
            return new SectionVerification(true, List.of());
        }

        public static SectionVerification failed(List<String> violations) {
            return new SectionVerification(false, violations);
        }
    }

    /** Signed section-Y tag for a block Y: always {@code Math.floorDiv(y, 16)}. */
    public static int sectionYForBlockY(int blockY) {
        return Math.floorDiv(blockY, 16);
    }

    /** Local Y inside its section: always {@code Math.floorMod(y, 16)} (0..15, negatives exact). */
    public static int localY(int blockY) {
        return Math.floorMod(blockY, 16);
    }

    /**
     * Verifies that exactly one section tag equals {@code sectionYForBlockY(blockY)}.
     * Duplicates, absence, or a non-BYTE tag for that section fail closed.
     */
    public static SectionVerification verifyUniqueSectionTag(
            List<TagObservation> observedSections, int blockY) {
        Objects.requireNonNull(observedSections, "observedSections");
        int expected = sectionYForBlockY(blockY);
        List<String> violations = new ArrayList<>();
        int matches = 0;
        for (TagObservation observed : observedSections) {
            if (observed.sectionY() == expected) {
                matches++;
                if (!observed.byteTyped()) {
                    violations.add("section Y=" + expected + " tag is not BYTE typed");
                }
            }
        }
        if (matches == 0) {
            violations.add("missing section tag Y=" + expected + " for blockY=" + blockY);
        } else if (matches > 1) {
            violations.add("duplicate section tags Y=" + expected + ": count=" + matches);
        }
        return violations.isEmpty() ? SectionVerification.ok() : SectionVerification.failed(violations);
    }

    /**
     * Verifies a whole chunk: the observed BYTE-typed section tags must be exactly the
     * expected set (no duplicates, no missing, no extras, no wrong-typed tags).
     */
    public static SectionVerification verifyChunkSections(
            List<TagObservation> observedSections, Collection<Integer> expectedSectionYs) {
        Objects.requireNonNull(observedSections, "observedSections");
        Objects.requireNonNull(expectedSectionYs, "expectedSectionYs");
        Set<Integer> expected = new LinkedHashSet<>(expectedSectionYs);
        List<String> violations = new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();
        for (TagObservation observed : observedSections) {
            if (!observed.byteTyped()) {
                violations.add("section tag Y=" + observed.sectionY() + " is not BYTE typed");
                continue;
            }
            if (!seen.add(observed.sectionY())) {
                violations.add("duplicate section tag Y=" + observed.sectionY());
            }
            if (!expected.contains(observed.sectionY())) {
                violations.add("unexpected section tag Y=" + observed.sectionY());
            }
        }
        for (int missing : expected) {
            if (!seen.contains(missing)) {
                violations.add("missing section tag Y=" + missing);
            }
        }
        return violations.isEmpty() ? SectionVerification.ok() : SectionVerification.failed(violations);
    }

    /** Convenience over raw tag values (assumes BYTE typing already established by the reader). */
    public static SectionVerification verifyChunkSectionTags(
            Collection<Integer> observedSectionYTags, Collection<Integer> expectedSectionYs) {
        Objects.requireNonNull(observedSectionYTags, "observedSectionYTags");
        List<TagObservation> observations = new ArrayList<>(observedSectionYTags.size());
        for (int tag : observedSectionYTags) {
            observations.add(new TagObservation(tag, true));
        }
        return verifyChunkSections(observations, expectedSectionYs);
    }

    /** The six measured block-Y probes from the design (negative Y included), as section tags. */
    public static List<Integer> measuredSectionTags() {
        return List.of(
                sectionYForBlockY(-64),
                sectionYForBlockY(-17),
                sectionYForBlockY(-16),
                sectionYForBlockY(-1),
                sectionYForBlockY(0),
                sectionYForBlockY(319));
    }
}
