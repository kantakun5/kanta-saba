package dev.fugu.life.consent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Append-only safety-revocation authority (spec 3.6.5, N2): the durable counterpart
 * of {@code life_consent_safety_revocations}, keyed by a monotone revocation sequence
 * and deliberately independent of any wall clock.
 */
public interface SafetyRevocationStore {

    record SafetyRevocation(String consentId, long revocationSeq, UUID playerUuid,
                            String bindingKey, SafetyTrigger triggerKind,
                            String terminatedState, long revokedEffectBindingEpoch) {
        public SafetyRevocation {
            Objects.requireNonNull(consentId, "consentId");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(bindingKey, "bindingKey");
            Objects.requireNonNull(triggerKind, "triggerKind");
            Objects.requireNonNull(terminatedState, "terminatedState");
            if (revocationSeq < 1 || revokedEffectBindingEpoch < 1) {
                throw new IllegalArgumentException("seq/epoch must be >= 1");
            }
        }
    }

    /** Appends one revocation and returns the stored row (with its assigned sequence). */
    SafetyRevocation append(String consentId, UUID playerUuid, String bindingKey,
                            SafetyTrigger triggerKind, String terminatedState,
                            long revokedEffectBindingEpoch);

    List<SafetyRevocation> all();

    /** Minimal in-memory store used by isolated fixtures. */
    final class InMemory implements SafetyRevocationStore {
        private final List<SafetyRevocation> rows = new ArrayList<>();
        private long nextSeq = 1L;

        @Override
        public synchronized SafetyRevocation append(String consentId, UUID playerUuid, String bindingKey,
                                                    SafetyTrigger triggerKind, String terminatedState,
                                                    long revokedEffectBindingEpoch) {
            SafetyRevocation row = new SafetyRevocation(consentId, nextSeq++, playerUuid, bindingKey,
                triggerKind, terminatedState, revokedEffectBindingEpoch);
            rows.add(row);
            return row;
        }

        @Override
        public synchronized List<SafetyRevocation> all() {
            return List.copyOf(rows);
        }
    }
}
