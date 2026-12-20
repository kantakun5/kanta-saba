package dev.fugu.api.life;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeActivityEvent;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;

/**
 * Strict attributed-activity request (B-302 R4-F/R5-F): like {@link LifeActivityEvent} but the
 * caller additionally fixes the {@code attributionDayKey} (the Tokyo 02:00 business day the
 * activity belongs to). The provider must accept only inside the single transaction that also
 * grants the XP, and only when its own accepted day equals {@code attributionDayKey}; a delayed
 * resend landing on another day is refused with {@code DAY_MISMATCH} and writes nothing. {@code
 * requestedBranches} is fixed to {@code {JOB_XP}} by this API (there is no branch field).
 * Structural fields are non-null, but semantic validity ({@code count} in {@code 1..500}, {@code
 * evidenceVersion >= 1}, 64-char lowercase hex {@code evidenceDigest}, day-key format, source
 * registration and the source's (actionKey, job) allow-list) is the service layer's decision:
 * implementations report it as {@code REJECTED} instead of the carrier rejecting construction,
 * mirroring {@link LifeActivityEvent}.
 *
 * <p>Top-level (not nested in {@code LifeSkillService}) so the SPI's fixed set of ten nested
 * types stays unchanged.
 */
public record AttributedActivityRequest(
        String sourceId,
        String operationId,
        CanonicalParentId parentId,
        UUID playerId,
        LifeJobKey job,
        String actionKey,
        int count,
        Instant completedAt,
        int evidenceVersion,
        String evidenceDigest,
        String attributionDayKey) {
    public AttributedActivityRequest {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(parentId, "parentId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(job, "job");
        Objects.requireNonNull(actionKey, "actionKey");
        Objects.requireNonNull(completedAt, "completedAt");
        Objects.requireNonNull(evidenceDigest, "evidenceDigest");
        Objects.requireNonNull(attributionDayKey, "attributionDayKey");
    }
}
