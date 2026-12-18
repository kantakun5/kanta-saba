package dev.fugu.life.quest;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;

/**
 * N1 completion-bonus reservation reconciliation (spec 3.2.3, R1 addendum).
 *
 * <p>The single common function {@link #reconcileInTx} is invoked at all four trigger
 * points — reservation creation, any slot reaching a terminal state, boot recovery, and
 * same-process recovery from MAINTENANCE/clock-regression <em>before</em> new acceptance
 * resumes — always inside the caller's single SQLite transaction. It confronts the three
 * immutable {@code life_quest_claim_acceptances} against the frozen daily set row
 * (quest-def version, tax policy, bonus target) and decides exactly one of:
 * any slot quarantined → {@code VOIDED} (terminal); any slot unsettled → {@code WAITING};
 * all three CONFIRMED and core ACTIVE + clock healthy → one atomic {@code OUTBOX_ENQUEUED}
 * with the frozen old-day tax/target/business-id (enqueue at most once).
 */
public final class QuestBonusReconciler {

    public enum Outcome {
        NOT_CREATED,
        WAITING,
        VOIDED,
        ENQUEUED,
        ALREADY_ENQUEUED,
        ALREADY_VOIDED
    }

    public record ReconcileResult(Outcome outcome, String bonusBusinessId) {
        public ReconcileResult {
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    private record Acceptance(int slot, int questDefVersion, long acceptedAtMs,
                              String taxPolicyVersion, int bonusTargetJob, String payoutBusinessId) {
    }

    private final LifeSingleWriterSqliteEngine engine;

    public QuestBonusReconciler(LifeSingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    public static String bonusBusinessId(String playerUuid, String dayKey) {
        return "life_quest_bonus:" + dayKey + ":" + playerUuid;
    }

    /** Standalone transactional reconcile (boot recovery / post-maintenance re-evaluation). */
    public ReconcileResult reconcile(String playerUuid, String dayKey, boolean healthy,
                                     long diagNowMs) {
        try {
            return engine.execute(conn -> reconcileInTx(conn, playerUuid, dayKey, healthy, diagNowMs));
        } catch (Exception e) {
            throw new IllegalStateException("quest bonus reconcile failed", e);
        }
    }

    private record PlayerDay(String playerUuid, String dayKey) {
    }

    /**
     * Standalone sweep over every durable WAITING reservation (plus any complete three-acceptance
     * set whose reservation row is missing) in one transaction. Boot recovery and same-process
     * MAINTENANCE/clock-regression return paths call this before new acceptance resumes;
     * {@code healthy=false} still permits durable VOIDED preservation but defers the one-time
     * bonus enqueue (the common {@link #reconcileInTx} gate).
     */
    public List<ReconcileResult> reconcileAllWaiting(boolean healthy, long diagNowMs) {
        try {
            return engine.execute(conn -> reconcileAllWaitingInTx(conn, healthy, diagNowMs));
        } catch (Exception e) {
            throw new IllegalStateException("quest bonus waiting sweep failed", e);
        }
    }

    /** In-transaction form of {@link #reconcileAllWaiting}; the caller owns the transaction. */
    public static List<ReconcileResult> reconcileAllWaitingInTx(Connection conn, boolean healthy,
                                                                 long diagNowMs) throws SQLException {
        Set<PlayerDay> targets = new LinkedHashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT player_uuid, day_key FROM life_quest_bonus_reservations "
                        + "WHERE status='WAITING_SLOT_SETTLEMENT'")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    targets.add(new PlayerDay(rs.getString(1), rs.getString(2)));
                }
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT player_uuid, day_key FROM life_quest_claim_acceptances "
                        + "GROUP BY player_uuid, day_key HAVING COUNT(*)>=3")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    targets.add(new PlayerDay(rs.getString(1), rs.getString(2)));
                }
            }
        }
        List<ReconcileResult> results = new ArrayList<>();
        for (PlayerDay target : targets) {
            results.add(reconcileInTx(conn, target.playerUuid(), target.dayKey(), healthy, diagNowMs));
        }
        return List.copyOf(results);
    }

    /** Creates the WAITING reservation if all three acceptances exist (idempotent insert-or-ignore). */
    public static void createReservationIfCompleteInTx(Connection conn, String playerUuid, String dayKey,
                                                       int triggerSlot, long reservedAtMs)
            throws SQLException {
        QuestSetIntegrityEvaluator.SetRow set = QuestSetRepository.loadSetRowInTx(conn, playerUuid, dayKey);
        if (set == null) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_quest_bonus_reservations(player_uuid, day_key, "
                        + "quest_def_version, bonus_target_job, bonus_business_id, tax_policy_version, "
                        + "reserved_at_ms, trigger_slot, status) VALUES(?,?,?,?,?,?,?,?,"
                        + "'WAITING_SLOT_SETTLEMENT')")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            ps.setInt(3, set.questDefVersion());
            ps.setInt(4, set.bonusTargetJob());
            ps.setString(5, bonusBusinessId(playerUuid, dayKey));
            ps.setString(6, set.taxPolicyVersion());
            ps.setLong(7, reservedAtMs);
            ps.setInt(8, triggerSlot);
            ps.executeUpdate();
        }
    }

    public static ReconcileResult reconcileInTx(Connection conn, String playerUuid, String dayKey,
                                                boolean healthy, long diagNowMs) throws SQLException {
        String bonusId = bonusBusinessId(playerUuid, dayKey);
        QuestSetIntegrityEvaluator.SetRow set = QuestSetRepository.loadSetRowInTx(conn, playerUuid, dayKey);
        if (set == null) {
            return new ReconcileResult(Outcome.NOT_CREATED, bonusId);
        }
        List<Acceptance> acceptances = loadAcceptances(conn, playerUuid, dayKey);
        String reservationStatus = loadReservationStatus(conn, playerUuid, dayKey);
        if (reservationStatus == null) {
            if (acceptances.size() < 3) {
                return new ReconcileResult(Outcome.NOT_CREATED, bonusId);
            }
            int triggerSlot = acceptances.stream()
                    .max(java.util.Comparator.comparingLong(Acceptance::acceptedAtMs)
                            .thenComparingInt(Acceptance::slot))
                    .map(Acceptance::slot).orElse(0);
            createReservationIfCompleteInTx(conn, playerUuid, dayKey, triggerSlot, diagNowMs);
            reservationStatus = loadReservationStatus(conn, playerUuid, dayKey);
            if (reservationStatus == null) {
                return new ReconcileResult(Outcome.NOT_CREATED, bonusId);
            }
        }
        if ("VOIDED".equals(reservationStatus)) {
            return new ReconcileResult(Outcome.ALREADY_VOIDED, bonusId);
        }
        if ("OUTBOX_ENQUEUED".equals(reservationStatus)) {
            return new ReconcileResult(Outcome.ALREADY_ENQUEUED, bonusId);
        }
        // WAITING_SLOT_SETTLEMENT: confront all three immutable acceptances with the frozen set.
        if (acceptances.size() != 3 || !allAcceptancesMatchSet(acceptances, set)) {
            updateReservationStatus(conn, playerUuid, dayKey, "VOIDED");
            return new ReconcileResult(Outcome.VOIDED, bonusId);
        }
        boolean anyQuarantined = false;
        boolean allConfirmed = true;
        for (Acceptance acceptance : acceptances) {
            String status = loadOutboxStatus(conn, acceptance.payoutBusinessId());
            if ("UNPROVABLE_QUARANTINED".equals(status)) {
                anyQuarantined = true;
            }
            if (!"CONFIRMED".equals(status)) {
                allConfirmed = false;
            }
        }
        if (anyQuarantined) {
            updateReservationStatus(conn, playerUuid, dayKey, "VOIDED");
            return new ReconcileResult(Outcome.VOIDED, bonusId);
        }
        if (!allConfirmed) {
            return new ReconcileResult(Outcome.WAITING, bonusId);
        }
        if (!healthy) {
            // MAINTENANCE / clock regression: only durable preservation (VOIDED / already-applied
            // facts) is allowed; the one-time enqueue waits for healthy re-evaluation (R1).
            return new ReconcileResult(Outcome.WAITING, bonusId);
        }
        enqueueBonusOutbox(conn, set, bonusId, diagNowMs);
        updateReservationStatus(conn, playerUuid, dayKey, "OUTBOX_ENQUEUED");
        return new ReconcileResult(Outcome.ENQUEUED, bonusId);
    }

    private static boolean allAcceptancesMatchSet(List<Acceptance> acceptances,
                                                  QuestSetIntegrityEvaluator.SetRow set) {
        boolean[] seen = new boolean[3];
        for (Acceptance acceptance : acceptances) {
            if (acceptance.slot() < 0 || acceptance.slot() > 2 || seen[acceptance.slot()]) {
                return false;
            }
            seen[acceptance.slot()] = true;
            String acceptedDay = LifePayoutCalculator.dayKey(
                    Instant.ofEpochMilli(acceptance.acceptedAtMs()));
            if (acceptance.questDefVersion() != set.questDefVersion()
                    || !acceptance.taxPolicyVersion().equals(set.taxPolicyVersion())
                    || acceptance.bonusTargetJob() != set.bonusTargetJob()
                    || !acceptedDay.equals(set.dayKey())) {
                return false;
            }
        }
        return seen[0] && seen[1] && seen[2];
    }

    private static void enqueueBonusOutbox(Connection conn, QuestSetIntegrityEvaluator.SetRow set,
                                           String bonusId, long diagNowMs) throws SQLException {
        long grossBefore = 0L;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(SUM(gross_minor),0) FROM life_payout_outbox "
                        + "WHERE player_uuid=? AND day_key=? AND business_id<>?")) {
            ps.setString(1, set.playerUuid());
            ps.setString(2, set.dayKey());
            ps.setString(3, bonusId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    grossBefore = rs.getLong(1);
                }
            }
        }
        LifePayoutCalculator.TaxBreakdown tax =
                LifePayoutCalculator.applyTax(grossBefore, LifePayoutCalculator.QUEST_BONUS_REWARD_MINOR);
        long originStateVersion = set.stateVersion();
        long acceptedAtMs = acceptedAtOfLastSlot(conn, set);
        String amountHash = LedgerSqlSupport.sha256Hex(
                bonusId + ":" + tax.grossMinor() + ":" + tax.netMinor() + ":" + tax.taxDeltaMinor()
                        + ":" + tax.treasuryMinor() + ":" + tax.burnMinor());
        String fingerprint = LedgerSqlSupport.sha256Hex(amountHash + ":" + set.playerUuid() + ":LIFE_QUEST_BONUS");
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_payout_outbox(business_id, payout_kind, player_uuid, source_event_id, "
                        + "idempotency_key, day_key, accepted_at_ms, tax_policy_version, deployment_id, "
                        + "control_epoch, origin_state_version, gross_minor, net_minor, tax_delta_minor, "
                        + "treasury_minor, burn_minor, amount_set_hash, fingerprint_sha256, status) "
                        + "VALUES(?, 'LIFE_QUEST_BONUS', ?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, "
                        + "'PENDING_SEND')")) {
            ps.setString(1, bonusId);
            ps.setString(2, set.playerUuid());
            ps.setString(3, bonusId);
            ps.setString(4, bonusId);
            ps.setString(5, set.dayKey());
            ps.setLong(6, acceptedAtMs);
            ps.setString(7, set.taxPolicyVersion());
            ps.setString(8, LedgerSqlSupport.SANDBOX_DEPLOYMENT_ID);
            ps.setLong(9, LedgerSqlSupport.SANDBOX_CONTROL_EPOCH);
            ps.setLong(10, originStateVersion);
            ps.setLong(11, tax.grossMinor());
            ps.setLong(12, tax.netMinor());
            ps.setLong(13, tax.taxDeltaMinor());
            ps.setLong(14, tax.treasuryMinor());
            ps.setLong(15, tax.burnMinor());
            ps.setString(16, amountHash);
            ps.setString(17, fingerprint);
            ps.executeUpdate();
        }
    }

    private static long acceptedAtOfLastSlot(Connection conn, QuestSetIntegrityEvaluator.SetRow set)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT MAX(accepted_at_ms) FROM life_quest_claim_acceptances "
                        + "WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, set.playerUuid());
            ps.setString(2, set.dayKey());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static List<Acceptance> loadAcceptances(Connection conn, String playerUuid, String dayKey)
            throws SQLException {
        List<Acceptance> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT slot, quest_def_version, accepted_at_ms, tax_policy_version, bonus_target_job, "
                        + "payout_business_id FROM life_quest_claim_acceptances "
                        + "WHERE player_uuid=? AND day_key=? ORDER BY slot")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Acceptance(rs.getInt(1), rs.getInt(2), rs.getLong(3),
                            rs.getString(4), rs.getInt(5), rs.getString(6)));
                }
            }
        }
        return List.copyOf(out);
    }

    private static String loadReservationStatus(Connection conn, String playerUuid, String dayKey)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String loadOutboxStatus(Connection conn, String businessId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT status FROM life_payout_outbox WHERE business_id=?")) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static void updateReservationStatus(Connection conn, String playerUuid, String dayKey,
                                                String status) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_quest_bonus_reservations SET status=? "
                        + "WHERE player_uuid=? AND day_key=? AND status='WAITING_SLOT_SETTLEMENT'")) {
            ps.setString(1, status);
            ps.setString(2, playerUuid);
            ps.setString(3, dayKey);
            ps.executeUpdate();
        }
    }
}
