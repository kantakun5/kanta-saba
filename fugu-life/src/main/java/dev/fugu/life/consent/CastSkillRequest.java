package dev.fugu.life.consent;

import dev.fugu.api.combat.CombatModeQuerySpi;
import dev.fugu.life.skill.ProtectionQueryResult;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side CAST_SKILL entry input (spec 3.6.5). For other-player casts the
 * consent triple must be exactly the one last supplied through a caster-directed
 * consent-status event; the service re-verifies every bound condition atomically.
 */
public record CastSkillRequest(UUID casterUuid, String requestId,
                               UUID targetPlayerOrNull, boolean hasConsent,
                               String consentIdOrNull, long consentGen,
                               long expectedEffectBindingEpoch,
                               int jobId, int slot, int expectedSkillId,
                               long expectedSkillAssignVersion,
                               long casterWorldTransitionGen, long beneficiaryWorldTransitionGen,
                               boolean serverEvolved, int targetKind, String targetRef,
                               String currentMembershipSnapshotHash,
                               boolean sameParty,
                               List<CombatModeQuerySpi> combatProviders,
                               ProtectionQueryResult protection,
                               Set<UUID> allowedWorlds, UUID casterWorldId) {

    public CastSkillRequest {
        Objects.requireNonNull(casterUuid, "casterUuid");
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isEmpty() || requestId.length() > 64) {
            throw new IllegalArgumentException("requestId must be 1..64 chars");
        }
        if (jobId < 0 || jobId > 6 || slot < 1 || slot > 2
            || expectedSkillId < 0 || expectedSkillId > 13
            || expectedSkillAssignVersion < 0
            || casterWorldTransitionGen < 1
            || beneficiaryWorldTransitionGen < 0) {
            throw new IllegalArgumentException("cast fields out of range");
        }
        if (!hasConsent && targetPlayerOrNull == null) {
            // Self-cast without consent: consent triple fields are ignored (0/empty).
        } else if (hasConsent) {
            // A null target with consent is representable so the service can return
            // REJECT_CONSENT_WITHOUT_TARGET instead of failing construction.
            if (consentIdOrNull == null || consentIdOrNull.isEmpty()
                || consentGen < 1 || expectedEffectBindingEpoch < 1) {
                throw new IllegalArgumentException("consented cast requires a consent triple");
            }
        } else if (targetPlayerOrNull != null) {
            // Other-player cast without consent: service must reject before any effect.
            Objects.requireNonNull(targetRef, "targetRef");
        }
        combatProviders = combatProviders == null ? null : List.copyOf(combatProviders);
    }

    public boolean hasTargetPlayer() {
        return targetPlayerOrNull != null;
    }
}
