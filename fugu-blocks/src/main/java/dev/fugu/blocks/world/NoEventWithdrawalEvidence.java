package dev.fugu.blocks.world;

import dev.fugu.contracts.codec.CanonicalJson;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * No-event withdrawal evidence (design 2.4 B): the continuation event never fired (expiry,
 * abandonment, or player departure won the atomic claim-vs-withdraw race), so no
 * HIGHEST/MONITOR evidence may be fabricated. Closure requires all five sealed points:
 * suppression tick/token observed, continuation token atomically
 * {@code UNUSED -> WITHDRAWN_UNEXERCISED}, target identity/generation unchanged, chunk-mirror
 * precondition (contract II), and the post-withdrawal disk proof. Any missing point keeps the
 * attempt in {@code UNKNOWN} quarantine instead of closing it.
 */
public record NoEventWithdrawalEvidence(
        long reservationSuppressionTick,
        String admissionBlockToken,
        boolean unusedContinuationTokenSealed,
        boolean targetIdentityAndGenerationUnchanged,
        boolean chunkMirrorPreconditionProved,
        boolean diskProofAfterWithdrawalProved,
        String playerDatProofDigest,
        MonotonicOrder order) implements PhysicalEvidence, TimingEvidence {

    public NoEventWithdrawalEvidence {
        Objects.requireNonNull(order, "order");
        if (reservationSuppressionTick < 0) {
            throw new IllegalArgumentException("reservationSuppressionTick must be >= 0");
        }
        if (admissionBlockToken == null || admissionBlockToken.isBlank()) {
            throw new IllegalArgumentException("admissionBlockToken must not be blank");
        }
    }

    @Override
    public String evidenceKind() {
        return "NO_EVENT_WITHDRAWAL";
    }

    @Override
    public String timingKind() {
        return "NO_EVENT_WITHDRAWAL";
    }

    /** All five sealed points present — the only state that may close as ABORTED. */
    @Override
    public boolean isValid() {
        return unusedContinuationTokenSealed
                && targetIdentityAndGenerationUnchanged
                && chunkMirrorPreconditionProved
                && diskProofAfterWithdrawalProved
                && admissionBlockToken != null
                && !admissionBlockToken.isBlank();
    }

    /** Overrides both superinterfaces' defaults (identical fail-closed semantics). */
    @Override
    public void validate() {
        if (!isValid()) {
            throw new IllegalStateException(
                    "incomplete NoEventWithdrawalEvidence: sealedPoints=" + sealedPointCount() + "/4");
        }
    }

    public int sealedPointCount() {
        int count = 0;
        if (unusedContinuationTokenSealed) {
            count++;
        }
        if (targetIdentityAndGenerationUnchanged) {
            count++;
        }
        if (chunkMirrorPreconditionProved) {
            count++;
        }
        if (diskProofAfterWithdrawalProved) {
            count++;
        }
        return count;
    }

    @Override
    public Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("timingKind", timingKind());
        map.put("evidenceKind", evidenceKind());
        map.put("reservationSuppressionTick", reservationSuppressionTick);
        map.put("admissionBlockToken", admissionBlockToken);
        map.put("unusedContinuationTokenSealed", unusedContinuationTokenSealed);
        map.put("targetIdentityAndGenerationUnchanged", targetIdentityAndGenerationUnchanged);
        map.put("chunkMirrorPreconditionProved", chunkMirrorPreconditionProved);
        map.put("diskProofAfterWithdrawalProved", diskProofAfterWithdrawalProved);
        map.put("playerDatProofDigest", playerDatProofDigest);
        map.put("order", order.toJsonMap());
        return map;
    }

    @Override
    public String toJson() {
        return CanonicalJson.encode(toJsonMap());
    }
}
