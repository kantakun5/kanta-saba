package dev.fugu.life.consent;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Server-side issuance input for one consent (spec 3.6.5, ten bound conditions).
 * Epochs are not supplied here: the service captures the current pair/target
 * epochs itself. {@code effectDurationMs} is required only for continuous effects.
 */
public record ConsentIssueRequest(BindingKey bindingKey, String consentId,
                                  long casterSessionGen, long beneficiarySessionGen,
                                  long casterWorldTransitionGen, long beneficiaryWorldTransitionGen,
                                  int resolvedSkillId, boolean evolved, long skillAssignVersion,
                                  int targetKind, String targetRef, UUID worldId,
                                  PartyMembershipSnapshot party, long ttlMs,
                                  boolean continuous, long effectDurationMs) {

    public ConsentIssueRequest {
        Objects.requireNonNull(bindingKey, "bindingKey");
        Objects.requireNonNull(consentId, "consentId");
        Objects.requireNonNull(targetRef, "targetRef");
        Objects.requireNonNull(worldId, "worldId");
        Objects.requireNonNull(party, "party");
        int consentIdUtf8Bytes = consentId.getBytes(StandardCharsets.UTF_8).length;
        if (consentIdUtf8Bytes < 1 || consentIdUtf8Bytes > 64) {
            throw new IllegalArgumentException("consentId must be 1..64 UTF-8 bytes");
        }
        if (casterSessionGen < 1 || beneficiarySessionGen < 1
            || casterWorldTransitionGen < 1 || beneficiaryWorldTransitionGen < 1) {
            throw new IllegalArgumentException("session/world generations must be >= 1");
        }
        int expectedResolvedSkillId = bindingKey.jobId() * 2 + (bindingKey.slot() - 1);
        if (resolvedSkillId != expectedResolvedSkillId) {
            throw new IllegalArgumentException(
                "resolvedSkillId must be jobId*2+(slot-1): expected " + expectedResolvedSkillId);
        }
        if (skillAssignVersion < 0) {
            throw new IllegalArgumentException("skillAssignVersion must be >= 0");
        }
        if (targetKind != 1 && targetKind != 2) {
            throw new IllegalArgumentException("targetKind must be 1 or 2");
        }
        int targetRefUtf8Bytes = targetRef.getBytes(StandardCharsets.UTF_8).length;
        if (targetRefUtf8Bytes < 1 || targetRefUtf8Bytes > 128 || targetRef.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("targetRef must be 1..128 UTF-8 bytes without NUL");
        }
        if (ttlMs < 1 || ttlMs > 60_000L) {
            throw new IllegalArgumentException("ttlMs must be 1..60000");
        }
        if (!party.members().contains(bindingKey.casterUuid())
            || !party.members().contains(bindingKey.beneficiaryUuid())) {
            throw new IllegalArgumentException("party snapshot must contain caster and beneficiary");
        }
        if (continuous) {
            if (effectDurationMs <= 0) {
                throw new IllegalArgumentException("continuous effects require effectDurationMs > 0");
            }
        } else if (effectDurationMs != 0) {
            throw new IllegalArgumentException("single-shot effects require effectDurationMs == 0");
        }
    }
}
