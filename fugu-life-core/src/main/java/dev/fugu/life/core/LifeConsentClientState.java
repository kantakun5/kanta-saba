package dev.fugu.life.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * FLF1 0x03/0x04 consent receiver (spec 3.6.3 item 5): display map separated from
 * the cross-world monotone tombstone map. BindingKey =
 * (casterUuid, beneficiaryUuid, jobId, slot); state ranks
 * PENDING(1) &lt; APPROVED(2) &lt; ACTIVE_CONTINUOUS(3) &lt; terminal six (4).
 */
public final class LifeConsentClientState {
    public record BindingKey(UUID casterUuid, UUID beneficiaryUuid, int jobId, int slot) {
        public BindingKey {
            Objects.requireNonNull(casterUuid, "casterUuid");
            Objects.requireNonNull(beneficiaryUuid, "beneficiaryUuid");
        }
    }

    public record TrackedConsentEntry(String consentId, long consentGen, long effectBindingEpoch,
                                      int consentState, int stateRank, long expiresAtMs,
                                      long effectExpiresAtMs) {
    }

    public record ConsentMonotonicMark(long effectBindingEpoch, long consentGen, String consentId,
                                       int stateRank) {
    }

    private long currentSessionGen = 0L;
    private long currentWorldTransitionGen = 0L;
    private UUID activeWorldId = null;
    private final Map<BindingKey, TrackedConsentEntry> activeByBindingKey = new LinkedHashMap<>();
    private final Map<BindingKey, ConsentMonotonicMark> tombstoneByBindingKey = new LinkedHashMap<>();

    public static int stateRank(int consentState) {
        return switch (consentState) {
            case 1 -> 1; // PENDING
            case 2 -> 2; // APPROVED
            case 8 -> 3; // ACTIVE_CONTINUOUS
            case 3, 4, 5, 6, 7, 9 -> 4; // DENIED, REVOKED, REVOKED_STOPPED, EXPIRED, CONSUMED, COMPLETED_EXPIRED
            default -> throw new IllegalArgumentException("consentState: " + consentState);
        };
    }

    public static boolean isTerminalState(int consentState) {
        return stateRank(consentState) == 4;
    }

    public static BindingKey bindingKeyOf(LifeWireCodec.ConsentPrompt message) {
        return new BindingKey(message.casterUuid(), message.beneficiaryUuid(), message.jobId(), message.slot());
    }

    public static BindingKey bindingKeyOf(LifeWireCodec.ConsentStatus message) {
        return new BindingKey(message.casterUuid(), message.beneficiaryUuid(), message.jobId(), message.slot());
    }

    public void onWorldChanged(long targetSessionGen, UUID newWorldId, long newWorldTransitionGen) {
        if (targetSessionGen < currentSessionGen) {
            return;
        }
        if (targetSessionGen > currentSessionGen) {
            currentSessionGen = targetSessionGen;
            currentWorldTransitionGen = newWorldTransitionGen;
            activeWorldId = newWorldId;
            activeByBindingKey.clear();
            tombstoneByBindingKey.clear();
            return;
        }
        boolean accepted = newWorldTransitionGen > currentWorldTransitionGen
                || (newWorldTransitionGen == currentWorldTransitionGen && activeWorldId == null);
        if (!accepted) {
            return;
        }
        currentWorldTransitionGen = newWorldTransitionGen;
        activeWorldId = newWorldId;
        activeByBindingKey.clear();
        // Tombstones survive same-session world changes.
    }

    /** CONSENT_PROMPT is treated as state PENDING (rank 1) with no effect expiry. */
    public boolean onConsentPrompt(LifeWireCodec.ConsentPrompt message) {
        Objects.requireNonNull(message, "message");
        TrackedConsentEntry entry = new TrackedConsentEntry(message.consentId(), message.consentGen(),
                message.effectBindingEpoch(), 1, 1, message.expiresAtMs(), 0L);
        return accept(bindingKeyOf(message), entry, message.sessionGen(), message.worldTransitionGen());
    }

    public boolean onConsentStatus(LifeWireCodec.ConsentStatus message) {
        Objects.requireNonNull(message, "message");
        int rank = stateRank(message.consentState());
        TrackedConsentEntry entry = new TrackedConsentEntry(message.consentId(), message.consentGen(),
                message.effectBindingEpoch(), message.consentState(), rank,
                message.expiresAtMs(), message.effectExpiresAtMs());
        return accept(bindingKeyOf(message), entry, message.sessionGen(), message.worldTransitionGen());
    }

    private boolean accept(BindingKey key, TrackedConsentEntry entry, long sessionGen, long worldTransitionGen) {
        if (sessionGen < currentSessionGen) {
            return false;
        }
        if (sessionGen > currentSessionGen) {
            // SESSION switch: both maps cleared, generation replaced, world forced
            // unknown; this frame is recorded on the tombstone side only.
            currentSessionGen = sessionGen;
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            activeByBindingKey.clear();
            tombstoneByBindingKey.clear();
            tombstoneByBindingKey.put(key, new ConsentMonotonicMark(
                    entry.effectBindingEpoch(), entry.consentGen(), entry.consentId(), entry.stateRank()));
            return false;
        }
        if (worldTransitionGen < currentWorldTransitionGen) {
            return false;
        }
        if (worldTransitionGen > currentWorldTransitionGen) {
            currentWorldTransitionGen = worldTransitionGen;
            activeWorldId = null;
            activeByBindingKey.clear();
            // Tombstone-only advancement below while the new world is unconfirmed.
            if (isStrictAdvance(key, entry)) {
                putTombstone(key, entry);
            }
            return false;
        }
        if (!isStrictAdvance(key, entry)) {
            return false;
        }
        putTombstone(key, entry);
        if (activeWorldId != null) {
            if (entry.stateRank() == 4) {
                activeByBindingKey.remove(key);
            } else {
                activeByBindingKey.put(key, entry);
            }
        }
        return true;
    }

    private boolean isStrictAdvance(BindingKey key, TrackedConsentEntry entry) {
        ConsentMonotonicMark mark = tombstoneByBindingKey.get(key);
        if (mark == null) {
            return true;
        }
        if (entry.effectBindingEpoch() < mark.effectBindingEpoch()
                || entry.consentGen() < mark.consentGen()) {
            return false;
        }
        if (entry.effectBindingEpoch() == mark.effectBindingEpoch()
                && entry.consentGen() == mark.consentGen()) {
            return entry.consentId().equals(mark.consentId()) && entry.stateRank() > mark.stateRank();
        }
        // (epoch, gen) lexicographically larger with neither component regressed.
        return entry.effectBindingEpoch() > mark.effectBindingEpoch()
                || entry.consentGen() > mark.consentGen();
    }

    private void putTombstone(BindingKey key, TrackedConsentEntry entry) {
        tombstoneByBindingKey.put(key, new ConsentMonotonicMark(
                entry.effectBindingEpoch(), entry.consentGen(), entry.consentId(), entry.stateRank()));
    }

    public boolean isOpen() {
        return currentSessionGen > 0L && activeWorldId != null;
    }

    public long currentSessionGen() { return currentSessionGen; }
    public long currentWorldTransitionGen() { return currentWorldTransitionGen; }
    public UUID activeWorldId() { return activeWorldId; }
    public Map<BindingKey, TrackedConsentEntry> activeByBindingKey() { return Map.copyOf(activeByBindingKey); }
    public Map<BindingKey, ConsentMonotonicMark> tombstoneByBindingKey() { return Map.copyOf(tombstoneByBindingKey); }
    public TrackedConsentEntry activeEntry(BindingKey key) { return activeByBindingKey.get(key); }
    public ConsentMonotonicMark tombstone(BindingKey key) { return tombstoneByBindingKey.get(key); }
}
