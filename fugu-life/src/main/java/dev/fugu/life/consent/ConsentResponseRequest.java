package dev.fugu.life.consent;

import java.util.Objects;
import java.util.UUID;

/** One beneficiary/caster consent response. Envelope generations never enter its fingerprint. */
public record ConsentResponseRequest(UUID callerUuid, String requestId, String consentId,
                                     long consentGen, long expectedEffectBindingEpoch,
                                     ConsentDecision decision) {

    public ConsentResponseRequest {
        Objects.requireNonNull(callerUuid, "callerUuid");
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(consentId, "consentId");
        Objects.requireNonNull(decision, "decision");
        if (requestId.isEmpty() || requestId.length() > 64
            || consentId.isEmpty() || consentId.length() > 64
            || consentGen < 1 || expectedEffectBindingEpoch < 1) {
            throw new IllegalArgumentException("response request fields invalid");
        }
    }
}
