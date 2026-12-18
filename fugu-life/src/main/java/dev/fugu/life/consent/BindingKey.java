package dev.fugu.life.consent;

import java.util.Objects;
import java.util.UUID;

/** Unique management key for one effect binding: (caster, beneficiary, jobId, slot). */
public record BindingKey(UUID casterUuid, UUID beneficiaryUuid, int jobId, int slot) {

    public BindingKey {
        Objects.requireNonNull(casterUuid, "casterUuid");
        Objects.requireNonNull(beneficiaryUuid, "beneficiaryUuid");
        if (jobId < 0 || jobId > 6) {
            throw new IllegalArgumentException("jobId must be 0..6: " + jobId);
        }
        if (slot < 1 || slot > 2) {
            throw new IllegalArgumentException("slot must be 1..2: " + slot);
        }
        if (casterUuid.equals(beneficiaryUuid)) {
            throw new IllegalArgumentException("caster and beneficiary must differ");
        }
    }

    public boolean involves(UUID playerId) {
        return casterUuid.equals(playerId) || beneficiaryUuid.equals(playerId);
    }

    /** Canonical text form stored in the safety-revocation record's binding_key column. */
    public String canonicalString() {
        return casterUuid.toString().toLowerCase(java.util.Locale.ROOT) + "|"
            + beneficiaryUuid.toString().toLowerCase(java.util.Locale.ROOT)
            + "|" + jobId + "|" + slot;
    }
}
