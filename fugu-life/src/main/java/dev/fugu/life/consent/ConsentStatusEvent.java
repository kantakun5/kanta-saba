package dev.fugu.life.consent;

import java.util.Objects;
import java.util.UUID;

/**
 * Caster-directed FLF1 0x04 CONSENT_STATUS supply event (spec 3.6.5): the sole
 * legitimate source of (consentId, consentGen, effectBindingEpoch) a caster may
 * present. Emitted on every confirmed transition; replaying an old event never
 * re-issues rights because the server-side record state is authoritative.
 */
public record ConsentStatusEvent(String consentId, long consentGen, long effectBindingEpoch,
                                 int consentState, UUID casterUuid, UUID beneficiaryUuid,
                                 int jobId, int slot, int resolvedSkillId,
                                 long skillAssignVersion, long casterSessionGen,
                                 long casterWorldTransitionGen,
                                 long expiresAtMs, long effectExpiresAtMs) {

    public ConsentStatusEvent {
        Objects.requireNonNull(consentId, "consentId");
        Objects.requireNonNull(casterUuid, "casterUuid");
        Objects.requireNonNull(beneficiaryUuid, "beneficiaryUuid");
        if (casterUuid.equals(beneficiaryUuid)) {
            throw new IllegalArgumentException("caster and beneficiary must differ");
        }
    }

    public static ConsentStatusEvent of(ConsentRecord record) {
        return new ConsentStatusEvent(record.consentId(), record.consentGen(),
            record.effectBindingEpoch(), record.state().wireState(),
            record.casterUuid(), record.beneficiaryUuid(), record.jobId(), record.slot(),
            record.resolvedSkillId(), record.skillAssignVersion(),
            record.casterSessionGen(), record.casterWorldTransitionGen(),
            record.expiresAtMs(), record.effectExpiresAtMs());
    }
}
