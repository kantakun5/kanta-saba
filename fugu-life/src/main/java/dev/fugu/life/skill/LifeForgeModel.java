package dev.fugu.life.skill;

import dev.fugu.life.core.LifeForgeBonusTable;
import dev.fugu.life.core.LifeJobId;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure forge preview plus frozen reservation snapshot (spec 3.3). Display values
 * come from {@link LifeForgeBonusTable}; a reservation freezes its bonus snapshot
 * so later level or main-slot changes never alter an in-flight trial.
 */
public final class LifeForgeModel {

    /** Immutable preview computed from one (level, main, buff) snapshot. */
    public record ForgePreview(int level, boolean main, boolean soulTemperingActive,
                               LifeForgeBonusTable.ForgeBonusBps bonusBps) {

        public static ForgePreview of(int level, boolean isMain, boolean soulTemperingActive) {
            return new ForgePreview(LifeForgeBonusTable.getSmithingLevel(level), isMain,
                soulTemperingActive, LifeForgeBonusTable.bonusBps(level, isMain, soulTemperingActive));
        }

        public double successBonusPct() {
            return bonusBps.successBps() / 100.0;
        }

        public double greatSuccessBonusPct() {
            return bonusBps.greatSuccessBps() / 100.0;
        }

        public double critFailReductionPct() {
            return bonusBps.critFailReductionBps() / 100.0;
        }

        public double curseResistFactor() {
            return bonusBps.curseResistBps() / 10_000.0;
        }
    }

    /** Frozen trial reservation: payment/buff/quote facts are fixed before confirmation. */
    public record ForgeReservation(String trialId, UUID playerId, LifeJobId job,
                                   String equipmentFingerprint, String buffId,
                                   long estimateVersion, ForgePreview preview,
                                   long reservedAtMs, long expiresAtMs) {

        public ForgeReservation {
            Objects.requireNonNull(trialId, "trialId");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(equipmentFingerprint, "equipmentFingerprint");
            Objects.requireNonNull(buffId, "buffId");
            Objects.requireNonNull(preview, "preview");
            if (trialId.isEmpty() || equipmentFingerprint.isEmpty() || buffId.isEmpty()) {
                throw new IllegalArgumentException("trial/equipment/buff ids must be non-empty");
            }
            if (estimateVersion < 0 || reservedAtMs < 0 || expiresAtMs <= reservedAtMs) {
                throw new IllegalArgumentException("reservation window invalid");
            }
        }

        public boolean isWithinWindow(long nowMs) {
            return nowMs >= reservedAtMs && nowMs < expiresAtMs;
        }
    }

    private LifeForgeModel() {
    }

    public static ForgePreview preview(int level, boolean isMain, boolean soulTemperingActive) {
        return ForgePreview.of(level, isMain, soulTemperingActive);
    }

    public static ForgeReservation reserve(String trialId, UUID playerId, LifeJobId job,
                                           String equipmentFingerprint, String buffId,
                                           long estimateVersion, int level, boolean isMain,
                                           boolean soulTemperingActive,
                                           long reservedAtMs, long expiresAtMs) {
        return new ForgeReservation(trialId, playerId, job, equipmentFingerprint, buffId,
            estimateVersion, ForgePreview.of(level, isMain, soulTemperingActive),
            reservedAtMs, expiresAtMs);
    }

    /**
     * Confirmation always reads the frozen snapshot, never a re-query. Returns the
     * snapshot only while the reservation window holds; otherwise {@code null}.
     */
    public static LifeForgeBonusTable.ForgeBonusBps confirmSnapshot(ForgeReservation reservation,
                                                                    long nowMs) {
        Objects.requireNonNull(reservation, "reservation");
        if (!reservation.isWithinWindow(nowMs)) {
            return null;
        }
        return reservation.preview().bonusBps();
    }
}
