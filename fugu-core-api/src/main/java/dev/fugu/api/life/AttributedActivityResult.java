package dev.fugu.api.life;

import java.util.Map;
import java.util.Objects;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.BranchOutcome;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Result of {@code LifeSkillService.recordAttributedActivity}. This is a separate type from
 * {@link ActivityRecordResult} so the closed 20-code {@link ActivityRecordResult#REASON_CODES}
 * set stays unchanged: the day-mismatch outcome is expressed by {@link Status#DAY_MISMATCH}. For
 * {@code CONFIRMED} and duplicate outcomes {@code acceptedDayKey} is the day the provider durably
 * accepted the parent (the saved parent's {@code day_key} for duplicates); for {@code
 * DAY_MISMATCH} it is the provider-side accepted day computed at decision time (which differs
 * from the requested attribution day; nothing was accepted or written); it is {@code null} when
 * no parent was accepted under the requested canonical parent (rejections, temporary blocks,
 * lookup failures).
 *
 * <p>Top-level (not nested in {@code LifeSkillService}) so the SPI's fixed set of ten nested
 * types stays unchanged.
 */
public record AttributedActivityResult(
        Status status,
        String reasonCode,
        String canonicalParentId,
        String acceptedDayKey,
        Map<RewardBranch, BranchOutcome> branchOutcomes) {

    /** Top-level outcome of a strict attributed recording. */
    public enum Status {
        CONFIRMED,
        DUPLICATE,
        DUPLICATE_CROSS_SOURCE,
        DAY_MISMATCH,
        REJECTED,
        TEMPORARILY_BLOCKED,
        LOOKUP_UNAVAILABLE,
        PENDING_OUTCOME_UNKNOWN,
        QUARANTINED_CONFLICT,
        UNKNOWN_QUARANTINED,
        UNSUPPORTED
    }

    public AttributedActivityResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(canonicalParentId, "canonicalParentId");
        branchOutcomes = Map.copyOf(Objects.requireNonNull(branchOutcomes, "branchOutcomes"));
        if (reasonCode.isEmpty()) {
            throw new IllegalArgumentException("reasonCode must be non-empty");
        }
        if (canonicalParentId.isEmpty()
                || canonicalParentId.length() > CanonicalParentId.MAX_CANONICAL_LENGTH) {
            throw new IllegalArgumentException(
                    "canonicalParentId length must be 1..326: " + canonicalParentId.length());
        }
        if (acceptedDayKey != null && acceptedDayKey.isEmpty()) {
            throw new IllegalArgumentException("acceptedDayKey must be non-empty when present");
        }
        for (Map.Entry<RewardBranch, BranchOutcome> entry : branchOutcomes.entrySet()) {
            if (entry.getKey() != entry.getValue().branch()) {
                throw new IllegalArgumentException(
                        "branchOutcomes key must equal outcome branch: " + entry.getKey());
            }
        }
    }
}
