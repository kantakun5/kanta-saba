package dev.fugu.life.consent;

import java.util.Objects;
import java.util.UUID;

/**
 * One consent record immutably bound to a single effectBindingEpoch across the
 * ten conditions of spec 3.6.5. Only the service mutates state/expiry fields.
 */
public final class ConsentRecord {

    private final BindingKey bindingKey;
    private final String consentId;
    private final long consentGen;
    private final long effectBindingEpoch;
    private final long casterSessionGen;
    private final long beneficiarySessionGen;
    private final long casterWorldTransitionGen;
    private final long beneficiaryWorldTransitionGen;
    private final int resolvedSkillId;
    private final boolean evolved;
    private final long skillAssignVersion;
    private final int targetKind;
    private final String targetRef;
    private final UUID worldId;
    private final UUID partyId;
    private final long partyCreatedAtMs;
    private final long casterJoinIncarnation;
    private final long beneficiaryJoinIncarnation;
    private final long membershipEpoch;
    private final String membershipSnapshotHash;
    private final long eligibilityEpoch;
    private final long protectionEpoch;
    private final long issuedAtMs;
    private final long expiresAtMs;
    private final boolean continuous;
    private final long effectDurationMs;

    private ConsentState state;
    private long effectExpiresAtMs;

    public ConsentRecord(BindingKey bindingKey, String consentId, long consentGen,
                         long effectBindingEpoch, long casterSessionGen, long beneficiarySessionGen,
                         long casterWorldTransitionGen, long beneficiaryWorldTransitionGen,
                         int resolvedSkillId, boolean evolved, long skillAssignVersion,
                         int targetKind, String targetRef, UUID worldId,
                         UUID partyId, long partyCreatedAtMs,
                         long casterJoinIncarnation, long beneficiaryJoinIncarnation,
                         long membershipEpoch, String membershipSnapshotHash,
                         long eligibilityEpoch, long protectionEpoch,
                         long issuedAtMs, long expiresAtMs,
                         boolean continuous, long effectDurationMs) {
        this.bindingKey = Objects.requireNonNull(bindingKey, "bindingKey");
        this.consentId = Objects.requireNonNull(consentId, "consentId");
        this.effectBindingEpoch = effectBindingEpoch;
        this.consentGen = consentGen;
        this.casterSessionGen = casterSessionGen;
        this.beneficiarySessionGen = beneficiarySessionGen;
        this.casterWorldTransitionGen = casterWorldTransitionGen;
        this.beneficiaryWorldTransitionGen = beneficiaryWorldTransitionGen;
        this.resolvedSkillId = resolvedSkillId;
        this.evolved = evolved;
        this.skillAssignVersion = skillAssignVersion;
        this.targetKind = targetKind;
        this.targetRef = Objects.requireNonNull(targetRef, "targetRef");
        this.worldId = Objects.requireNonNull(worldId, "worldId");
        this.partyId = Objects.requireNonNull(partyId, "partyId");
        this.partyCreatedAtMs = partyCreatedAtMs;
        this.casterJoinIncarnation = casterJoinIncarnation;
        this.beneficiaryJoinIncarnation = beneficiaryJoinIncarnation;
        this.membershipEpoch = membershipEpoch;
        this.membershipSnapshotHash = Objects.requireNonNull(membershipSnapshotHash, "membershipSnapshotHash");
        this.eligibilityEpoch = eligibilityEpoch;
        this.protectionEpoch = protectionEpoch;
        this.issuedAtMs = issuedAtMs;
        this.expiresAtMs = expiresAtMs;
        this.continuous = continuous;
        this.effectDurationMs = effectDurationMs;
        this.state = ConsentState.PENDING;
        this.effectExpiresAtMs = 0L;
    }

    void transitionTo(ConsentState newState) {
        this.state = Objects.requireNonNull(newState, "newState");
    }

    void setEffectExpiresAtMs(long effectExpiresAtMs) {
        this.effectExpiresAtMs = effectExpiresAtMs;
    }

    public BindingKey bindingKey() { return bindingKey; }
    public UUID casterUuid() { return bindingKey.casterUuid(); }
    public UUID beneficiaryUuid() { return bindingKey.beneficiaryUuid(); }
    public int jobId() { return bindingKey.jobId(); }
    public int slot() { return bindingKey.slot(); }
    public String consentId() { return consentId; }
    public long consentGen() { return consentGen; }
    public long effectBindingEpoch() { return effectBindingEpoch; }
    public long casterSessionGen() { return casterSessionGen; }
    public long beneficiarySessionGen() { return beneficiarySessionGen; }
    public long casterWorldTransitionGen() { return casterWorldTransitionGen; }
    public long beneficiaryWorldTransitionGen() { return beneficiaryWorldTransitionGen; }
    public int resolvedSkillId() { return resolvedSkillId; }
    public boolean evolved() { return evolved; }
    public long skillAssignVersion() { return skillAssignVersion; }
    public int targetKind() { return targetKind; }
    public String targetRef() { return targetRef; }
    public UUID worldId() { return worldId; }
    public UUID partyId() { return partyId; }
    public long partyCreatedAtMs() { return partyCreatedAtMs; }
    public long casterJoinIncarnation() { return casterJoinIncarnation; }
    public long beneficiaryJoinIncarnation() { return beneficiaryJoinIncarnation; }
    public long membershipEpoch() { return membershipEpoch; }
    public String membershipSnapshotHash() { return membershipSnapshotHash; }
    public long eligibilityEpoch() { return eligibilityEpoch; }
    public long protectionEpoch() { return protectionEpoch; }
    public long issuedAtMs() { return issuedAtMs; }
    public long expiresAtMs() { return expiresAtMs; }
    public boolean continuous() { return continuous; }
    public long effectDurationMs() { return effectDurationMs; }
    public ConsentState state() { return state; }
    public long effectExpiresAtMs() { return effectExpiresAtMs; }
    public boolean isNonTerminal() { return state.isNonTerminal(); }
}
