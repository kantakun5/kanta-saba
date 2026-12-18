package dev.fugu.life.ledger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.quest.QuestBonusReconciler;
import dev.fugu.life.quest.QuestSlotStatus;

/**
 * Sandbox mock ledger port implementing the S2 single-transaction fence procedures A/B/C,
 * the two distinct cancels, FOUND_COMMITTED local apply (incl. zero-net and branch-2
 * quarantine), the three quarantine branches, boot-epoch / unpersisted-expiry blocking,
 * {@code MAINTENANCE} local-operation gating and clock-regression gating (spec 3.2.4,
 * 3.2.1). Life and mock-authority tables live in the same disposable SQLite file, so every
 * procedure is one {@code BEGIN IMMEDIATE} transaction on the single writer connection.
 * No real currency/core service is ever touched.
 */
public final class MockLifeLedgerPort {

    public enum ProcedureAResult {
        DISPATCH_RIGHT_ACQUIRED, EXPIRED_PERSISTED, BLOCKED_BOOT_MISMATCH,
        BLOCKED_UNPERSISTED_EXPIRY, BLOCKED_MAINTENANCE, BLOCKED_CLOCK_REGRESSION,
        NOT_PENDING_SEND, ROW_NOT_FOUND
    }

    public enum ProcedureBResult {
        COMMITTED, FENCED_REJECTED, FENCED_REJECTED_EXPIRED, BLOCKED_MAINTENANCE,
        BLOCKED_CLOCK_REGRESSION, FENCE_NOT_FOUND, ROW_NOT_FOUND
    }

    public enum ProcedureCMode {
        RETRY, CANCEL_PROVEN
    }

    public enum ProcedureCResult {
        RETRY_RESERVED, CANCELLED_PROVEN_UNCHARGED, LATE_COMMIT_FOUND,
        QUARANTINED_BRANCH_1A, QUARANTINED_BRANCH_1B, QUARANTINED_BRANCH_3,
        BLOCKED_MAINTENANCE, BLOCKED_CLOCK_REGRESSION, NOT_UNKNOWN_PENDING,
        INVALID_MODE_FOR_KIND, ROW_NOT_FOUND
    }

    public enum CancelResult {
        CANCELLED_NEVER_DISPATCHED, BLOCKED_MAINTENANCE, BLOCKED_CLOCK_REGRESSION,
        CONDITIONS_NOT_MET, ROW_NOT_FOUND
    }

    public enum FoundApplyResult {
        APPLIED, ALREADY_APPLIED, QUARANTINED_BRANCH_2, ROW_NOT_FOUND, ENTRY_NOT_FOUND
    }

    public enum BoundaryClassification {
        APPLIED_COMPLETE, UNAPPLIED_COMPLETE, UNKNOWN_BLOCKED
    }

    /** Sandbox fixture row for {@code life_pending_switches} (initial PENDING_SEND). */
    public record PendingSwitchSeed(
            String businessId, String playerUuid, long switchSeq, String idempotencyKey,
            String targetMainJobsCsv, String quoteDayKey, int quoteBootEpoch, long acceptedAtMs,
            long expiresAtMs, long quotedMinor, String deploymentId, long controlEpoch,
            long originStateVersion, long expectedMainJobsVersion,
            String amountSetHash, String fingerprintSha256) {
    }

    /** Sandbox fixture row for {@code life_payout_outbox} (initial PENDING_SEND). */
    public record PayoutSeed(
            String businessId, String payoutKind, String playerUuid, String sourceEventId,
            String idempotencyKey, String dayKey, long acceptedAtMs, String taxPolicyVersion,
            String deploymentId, long controlEpoch, long originStateVersion,
            long grossMinor, long netMinor, long taxDeltaMinor, long treasuryMinor, long burnMinor,
            String amountSetHash, String fingerprintSha256) {
    }

    private final LifeSingleWriterSqliteEngine engine;
    private final LifeClock clock;
    private volatile CoreLocalState coreState = CoreLocalState.ACTIVE;
    private final AtomicBoolean transientQueryFailure = new AtomicBoolean(false);

    public MockLifeLedgerPort(LifeSingleWriterSqliteEngine engine, LifeClock clock) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.clock = Objects.requireNonNull(clock, "clock");
        // Boot/POISONED recovery wiring: after the engine reopens a clean connection, the
        // durable WAITING quest-bonus sweep runs as the B1..B5 reconcile step and again as the
        // post-normalization B5 re-check, so no terminal trigger is lost across a restart.
        engine.setRecoveryReconciler(new LifeSingleWriterSqliteEngine.RecoveryReconciler() {
            @Override
            public void reconcileB1B5(Connection connection) throws Exception {
                sweepQuestBonusesInRecovery(connection);
            }

            @Override
            public void recheckB5(Connection connection) throws Exception {
                sweepQuestBonusesInRecovery(connection);
            }
        });
    }

    /**
     * Recovery-reconciler sweep on the writer thread with a bare (non-transactional) connection:
     * wrap the common quest-bonus re-evaluation in its own immediate transaction.
     */
    private void sweepQuestBonusesInRecovery(Connection conn) throws Exception {
        Instant now = clock.now();
        try (java.sql.Statement st = conn.createStatement()) {
            st.execute("BEGIN IMMEDIATE");
            try {
                boolean healthy = coreState == CoreLocalState.ACTIVE && !clockRegressed(conn, now);
                QuestBonusReconciler.reconcileAllWaitingInTx(conn, healthy, now.toEpochMilli());
                st.execute("COMMIT");
            } catch (Exception e) {
                try {
                    st.execute("ROLLBACK");
                } catch (Exception rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            }
        }
    }

    /**
     * Same-process recovery path (MAINTENANCE / clock-regression return, before new acceptance
     * resumes): re-evaluate every durable WAITING quest-bonus reservation in one transaction.
     * Unhealthy sweeps still apply durable VOIDED preservation but defer the bonus enqueue.
     */
    public void recoverQuestBonuses(Instant diagNow) throws Exception {
        Objects.requireNonNull(diagNow, "diagNow");
        engine.execute(conn -> {
            boolean healthy = coreState == CoreLocalState.ACTIVE && !clockRegressed(conn, diagNow);
            QuestBonusReconciler.reconcileAllWaitingInTx(conn, healthy, diagNow.toEpochMilli());
            return null;
        });
    }

    public CoreLocalState coreLocalState() {
        return coreState;
    }

    public void setCoreLocalState(CoreLocalState state) {
        this.coreState = Objects.requireNonNull(state, "state");
    }

    /** Test hook: the next {@link #queryByBusinessId} reports a transient failure (+audit). */
    public void failNextQueryTransient() {
        transientQueryFailure.set(true);
    }

    private boolean clockRegressed(Connection conn, Instant diagNow) throws SQLException {
        return LifeDatabase.isClockRegressed(
                conn, diagNow.toEpochMilli(), LifeClock.dayKey(diagNow));
    }

    private void persistUnsentBlock(Connection conn, String businessId, int quoteBootEpoch,
                                    String reason, long diagMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_unsent_switch_blocks(business_id, quote_boot_epoch, "
                        + "block_reason, recorded_at_diag_ms) VALUES(?,?,?,?)")) {
            ps.setString(1, businessId);
            ps.setInt(2, quoteBootEpoch);
            ps.setString(3, reason);
            ps.setLong(4, diagMs);
            ps.executeUpdate();
        }
    }

    private boolean hasUnsentSwitchBlock(Connection conn, String businessId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_unsent_switch_blocks WHERE business_id=?")) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private boolean phaseExists(Connection conn, String businessId, String phase, int attemptNo,
                                int fenceEpoch) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_tx_phase_evidence WHERE business_id=? AND phase=? "
                        + "AND attempt_no=? AND fence_epoch=?")) {
            ps.setString(1, businessId);
            ps.setString(2, phase);
            ps.setInt(3, attemptNo);
            ps.setInt(4, fenceEpoch);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private boolean questHealthy(Connection conn, Instant diagNow) throws SQLException {
        return coreState == CoreLocalState.ACTIVE && !clockRegressed(conn, diagNow);
    }

    private String payoutKindOf(Connection conn, UnifiedRow row) throws SQLException {
        if (row.isPaidSwitchSink()) {
            return null;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT payout_kind FROM life_payout_outbox WHERE business_id=?")) {
            ps.setString(1, row.businessId());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Common N1 re-evaluation for quest payouts, inside the caller's transaction. */
    private void reconcileQuestBonusIfQuestPayout(Connection conn, UnifiedRow row, Instant diagNow)
            throws SQLException {
        String kind = payoutKindOf(conn, row);
        if ("LIFE_QUEST".equals(kind) || "LIFE_QUEST_BONUS".equals(kind)) {
            QuestBonusReconciler.reconcileInTx(conn, row.playerUuid(), row.dayKey(),
                    questHealthy(conn, diagNow), diagNow.toEpochMilli());
        }
    }

    private void grantQuestXpInTx(Connection conn, String playerUuid, int jobId, long gainedXp,
                                  long diagMs) throws SQLException {
        if (gainedXp <= 0L) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_profiles(player_uuid, state_version, main_jobs_version, "
                        + "payout_carry_rem, updated_at_ms) VALUES(?,0,0,0,?)")) {
            ps.setString(1, playerUuid);
            ps.setLong(2, diagMs);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_job_progress(player_uuid, job_id) VALUES(?,?)")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.executeUpdate();
        }
        int level = 1;
        long xpInLevel = 0L;
        long totalXp = 0L;
        long xpCarryRem = 0L;
        int slot1 = 0;
        int slot2 = 0;
        long skillAssignVersion = 0L;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT level, xp_in_level, total_xp, xp_carry_rem, slot1_skill_ord, slot2_skill_ord, "
                        + "skill_assign_version FROM life_job_progress "
                        + "WHERE player_uuid=? AND job_id=?")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                level = rs.getInt(1);
                xpInLevel = rs.getLong(2);
                totalXp = rs.getLong(3);
                xpCarryRem = rs.getLong(4);
                slot1 = rs.getInt(5);
                slot2 = rs.getInt(6);
                skillAssignVersion = rs.getLong(7);
            }
        }
        LifeXpCurve.LevelUpResult result = LifeXpCurve.applyGainedXp(
                level, xpInLevel, totalXp, gainedXp, xpCarryRem);
        int newLevel = result.level();
        long newXpInLevel = newLevel >= 100 ? 0L : result.xpInLevel();
        long newCarryRem = newLevel >= 100 ? 0L : result.xpCarryRem();
        boolean crossesLv25 = level < 25 && newLevel >= 25;
        boolean crossesLv40 = level < 40 && newLevel >= 40;
        if (newLevel >= 25 && slot1 == slot2) {
            // Same UPDATE as the level transition: a differing assignment is preserved.
            slot1 = 0;
            slot2 = 1;
        }
        long newSkillAssignVersion = skillAssignVersion
                + ((crossesLv25 || crossesLv40) ? 1L : 0L);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_job_progress SET level=?, xp_in_level=?, total_xp=?, xp_carry_rem=?, "
                        + "slot1_skill_ord=?, slot2_skill_ord=?, skill_assign_version=? "
                        + "WHERE player_uuid=? AND job_id=?")) {
            ps.setInt(1, newLevel);
            ps.setLong(2, newXpInLevel);
            ps.setLong(3, result.totalXp());
            ps.setLong(4, newCarryRem);
            ps.setInt(5, slot1);
            ps.setInt(6, slot2);
            ps.setLong(7, newSkillAssignVersion);
            ps.setString(8, playerUuid);
            ps.setInt(9, jobId);
            ps.executeUpdate();
        }
    }

    /**
     * N1 terminal effects of a B5 CONFIRMED payout, in the same transaction as the CONFIRMED
     * transition: a quest slot moves CLAIMING -&gt; CLAIMED and grants its job XP exactly once,
     * the completion-bonus payout grants the frozen-target 500 XP exactly once, and the common
     * bonus re-evaluation runs (all-confirmed enqueue / quarantined-slot VOIDED).
     */
    private void applyQuestTerminalEffectsInTx(Connection conn, UnifiedRow row, Instant diagNow)
            throws SQLException {
        String kind = payoutKindOf(conn, row);
        long diagMs = diagNow.toEpochMilli();
        if ("LIFE_QUEST".equals(kind)) {
            Integer slot = null;
            Integer jobId = null;
            Long rewardXp = null;
            Integer slotStatus = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT a.slot, q.job_id, q.reward_xp, q.status "
                            + "FROM life_quest_claim_acceptances a "
                            + "JOIN life_daily_quests q ON q.player_uuid=a.player_uuid "
                            + "AND q.day_key=a.day_key AND q.slot=a.slot "
                            + "WHERE a.payout_business_id=?")) {
                ps.setString(1, row.businessId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        slot = rs.getInt(1);
                        jobId = rs.getInt(2);
                        rewardXp = rs.getLong(3);
                        slotStatus = rs.getInt(4);
                    }
                }
            }
            if (slot != null && slotStatus != null
                    && slotStatus == QuestSlotStatus.CLAIMING.code()) {
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_daily_quests SET status=?, quest_slot_version=quest_slot_version+1 "
                                + "WHERE player_uuid=? AND day_key=? AND slot=? AND status=?")) {
                    ps.setInt(1, QuestSlotStatus.CLAIMED.code());
                    ps.setString(2, row.playerUuid());
                    ps.setString(3, row.dayKey());
                    ps.setInt(4, slot);
                    ps.setInt(5, QuestSlotStatus.CLAIMING.code());
                    updated = ps.executeUpdate();
                }
                if (updated == 1 && jobId != null && rewardXp != null) {
                    grantQuestXpInTx(conn, row.playerUuid(), jobId, rewardXp, diagMs);
                }
            }
            // CLAIMED slots were already granted in their single B5 transaction: never re-grant.
        } else if ("LIFE_QUEST_BONUS".equals(kind)) {
            Integer targetJob = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT bonus_target_job FROM life_quest_bonus_reservations "
                            + "WHERE bonus_business_id=?")) {
                ps.setString(1, row.businessId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        targetJob = rs.getInt(1);
                    }
                }
            }
            if (targetJob == null) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT bonus_target_job FROM life_daily_quest_sets "
                                + "WHERE player_uuid=? AND day_key=?")) {
                    ps.setString(1, row.playerUuid());
                    ps.setString(2, row.dayKey());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            targetJob = rs.getInt(1);
                        }
                    }
                }
            }
            if (targetJob != null) {
                grantQuestXpInTx(conn, row.playerUuid(), targetJob,
                        LifePayoutCalculator.QUEST_BONUS_REWARD_XP, diagMs);
            }
        }
        if ("LIFE_QUEST".equals(kind) || "LIFE_QUEST_BONUS".equals(kind)) {
            QuestBonusReconciler.reconcileInTx(conn, row.playerUuid(), row.dayKey(),
                    questHealthy(conn, diagNow), diagMs);
        }
    }

    /**
     * Branch-2 quarantine write shared by every FOUND_COMMITTED mismatch path: audit always,
     * life-row transition only when the DB CHECK shape legally admits UNPROVABLE_QUARANTINED
     * (attempt/fence/in-flight present). Attempt-0 rows keep their status (audit-only) instead
     * of crashing the transaction on a CHECK violation; already-quarantined rows are never
     * re-transitioned and never re-record the B4 phase (UNIQUE-guarded).
     */
    private FoundApplyResult quarantineBranch2(Connection conn, UnifiedRow row, String reasonCode,
                                               String detailJson, Instant diagNow) throws SQLException {
        LedgerSqlSupport.insertAudit(conn, "S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT",
                row.businessId(), row.playerUuid(), reasonCode, detailJson, clock.diagnosticNowMs());
        String prevStatus = row.status();
        boolean canQuarantine = row.attemptCount() >= 1 && row.fenceEpoch() >= 1
                && row.inFlightRecordedAtMs() != null;
        if (canQuarantine && !"UNPROVABLE_QUARANTINED".equals(prevStatus)) {
            if (row.isPaidSwitchSink() && "CONFIRMED".equals(prevStatus)) {
                // Non-CONFIRMED switch rows must carry null committed versions (DB CHECK);
                // the mock committed evidence itself is never altered.
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_pending_switches SET status='UNPROVABLE_QUARANTINED', "
                                + "committed_prev_main_jobs_version=NULL, "
                                + "committed_post_main_jobs_version=NULL WHERE business_id=?")) {
                    ps.setString(1, row.businessId());
                    ps.executeUpdate();
                }
            } else {
                LedgerSqlSupport.updateLifeStatus(conn, row, "UNPROVABLE_QUARANTINED",
                        row.attemptNo(), row.fenceEpoch(), row.inFlightRecordedAtMs(),
                        row.dispatchedAtMs());
            }
            if (!phaseExists(conn, row.businessId(), "B4_QUARANTINE", row.attemptNo(),
                    row.fenceEpoch())) {
                LedgerSqlSupport.recordPhase(conn, row.businessId(), "B4_QUARANTINE",
                        row.attemptNo(), row.fenceEpoch(), prevStatus, "UNPROVABLE_QUARANTINED",
                        null, null, clock.diagnosticNowMs());
            }
        }
        LedgerSqlSupport.voidQuestBonusIfQuestPayout(conn, row);
        reconcileQuestBonusIfQuestPayout(conn, row, diagNow);
        return FoundApplyResult.QUARANTINED_BRANCH_2;
    }

    // ---- Procedure A (dispatch right / unsent expiry mark) ----

    public ProcedureAResult acquireDispatchRight(String businessId, Instant diagNow) throws Exception {
        Objects.requireNonNull(businessId, "businessId");
        Objects.requireNonNull(diagNow, "diagNow");
        ProcedureAResult result = engine.execute(conn -> {
            UnifiedRow row = LedgerSqlSupport.loadUnifiedRow(conn, businessId);
            if (row == null) {
                return ProcedureAResult.ROW_NOT_FOUND;
            }
            if (coreState != CoreLocalState.ACTIVE) {
                return ProcedureAResult.BLOCKED_MAINTENANCE;
            }
            if (clockRegressed(conn, diagNow)) {
                return ProcedureAResult.BLOCKED_CLOCK_REGRESSION;
            }
            if (!"PENDING_SEND".equals(row.status()) || row.attemptCount() != 0 || row.fenceEpoch() != 0) {
                return ProcedureAResult.NOT_PENDING_SEND;
            }
            long diagMs = diagNow.toEpochMilli();
            if (row.isPaidSwitchSink()) {
                int quoteBoot = row.quoteBootEpoch() == null ? -1 : row.quoteBootEpoch();
                if (quoteBoot != engine.currentBootEpoch()) {
                    engine.registerUnpersistedExpiry(businessId);
                    persistUnsentBlock(conn, businessId, Math.max(1, quoteBoot),
                            "BOOT_EPOCH_MISMATCH", clock.diagnosticNowMs());
                    return ProcedureAResult.BLOCKED_BOOT_MISMATCH;
                }
                boolean expiredByClock = diagMs >= row.expiresAtMs()
                        || !LifeClock.dayKey(diagNow).equals(row.dayKey());
                if (expiredByClock) {
                    // Expiry persistence precedes the unpersisted-expiry block so a retry
                    // after OUTCOME_UNKNOWN (still expired) durably reaches
                    // EXPIRED_PENDING_CANCEL; a rewound clock falls through to the block.
                    engine.registerUnpersistedExpiry(businessId);
                    persistUnsentBlock(conn, businessId, quoteBoot,
                            "EXPIRY_OBSERVATION_UNPERSISTED", clock.diagnosticNowMs());
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE life_pending_switches SET status='EXPIRED_PENDING_CANCEL', "
                                    + "expired_observed_at_ms=? WHERE business_id=?")) {
                        ps.setLong(1, diagMs);
                        ps.setString(2, businessId);
                        ps.executeUpdate();
                    }
                    LedgerSqlSupport.insertAudit(conn, "S2_EXPIRED_OBSERVED", businessId, row.playerUuid(),
                            "EXPIRED_OBSERVED", "{}", clock.diagnosticNowMs());
                    LedgerSqlSupport.recordPhase(conn, businessId, "B2_UNSENT_EXPIRE", 0, 0,
                            "PENDING_SEND", "EXPIRED_PENDING_CANCEL", null, null, clock.diagnosticNowMs());
                    return ProcedureAResult.EXPIRED_PERSISTED;
                }
                if (engine.isUnpersistedExpiryObserved(businessId)
                        || hasUnsentSwitchBlock(conn, businessId)) {
                    // In-memory observation or a block row persisted by an earlier tx both block.
                    persistUnsentBlock(conn, businessId, quoteBoot,
                            "EXPIRY_OBSERVATION_UNPERSISTED", clock.diagnosticNowMs());
                    return ProcedureAResult.BLOCKED_UNPERSISTED_EXPIRY;
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mock_fence_registry(business_id, entry_kind, idempotency_key, "
                            + "beneficiary_uuid, active_fence_epoch, active_attempt_no, day_key, expires_at_ms, "
                            + "expired_observed_at_ms, tax_policy_version, deployment_id, control_epoch, "
                            + "origin_state_version, expected_main_jobs_version, amount_set_hash, "
                            + "fingerprint_sha256, state) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, row.businessId());
                ps.setString(2, row.entryKind());
                ps.setString(3, row.idempotencyKey());
                ps.setString(4, row.playerUuid());
                ps.setInt(5, 1);
                ps.setInt(6, 1);
                ps.setString(7, row.dayKey());
                if (row.expiresAtMs() == null) {
                    ps.setNull(8, java.sql.Types.INTEGER);
                } else {
                    ps.setLong(8, row.expiresAtMs());
                }
                ps.setNull(9, java.sql.Types.INTEGER);
                ps.setString(10, row.taxPolicyVersion());
                ps.setString(11, row.deploymentId());
                ps.setLong(12, row.controlEpoch());
                ps.setLong(13, row.originStateVersion());
                if (row.expectedMainJobsVersion() == null) {
                    ps.setNull(14, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(14, row.expectedMainJobsVersion());
                }
                ps.setString(15, row.amountSetHash());
                ps.setString(16, row.fingerprintSha256());
                ps.setString(17, "OPEN");
                ps.executeUpdate();
            }
            LedgerSqlSupport.updateLifeStatus(conn, row, "IN_FLIGHT", 1, 1, diagMs, null);
            LedgerSqlSupport.recordPhase(conn, businessId, "B2_DISPATCH_RIGHT", 1, 1,
                    "PENDING_SEND", "IN_FLIGHT", null, null, clock.diagnosticNowMs());
            return ProcedureAResult.DISPATCH_RIGHT_ACQUIRED;
        });
        // engine.execute returned only on COMMITTED: the expiry/block rows are durable now,
        // so the in-memory block can be cleared. On rollback/outcome-unknown it throws above
        // and the in-memory block remains.
        if (result == ProcedureAResult.EXPIRED_PERSISTED
                || result == ProcedureAResult.BLOCKED_BOOT_MISMATCH
                || result == ProcedureAResult.BLOCKED_UNPERSISTED_EXPIRY) {
            engine.clearUnpersistedExpiry(businessId);
        }
        return result;
    }

    // ---- Procedure B (fenced mock commit / post-dispatch expiry mark) ----

    public ProcedureBResult commitAttempt(String businessId, int attemptNo, int fenceEpoch,
                                          Instant now) throws Exception {
        Objects.requireNonNull(businessId, "businessId");
        Objects.requireNonNull(now, "now");
        // Set only when this transaction itself durably expires the fence (see clear gate below).
        boolean[] persistedExpiryInTx = new boolean[1];
        ProcedureBResult result = engine.execute(conn -> {
            UnifiedRow row = LedgerSqlSupport.loadUnifiedRow(conn, businessId);
            if (row == null) {
                return ProcedureBResult.ROW_NOT_FOUND;
            }
            if (coreState != CoreLocalState.ACTIVE) {
                return ProcedureBResult.BLOCKED_MAINTENANCE;
            }
            if (clockRegressed(conn, now)) {
                return ProcedureBResult.BLOCKED_CLOCK_REGRESSION;
            }
            FenceRecord fence = LedgerSqlSupport.loadFence(conn, businessId);
            if (fence == null) {
                return ProcedureBResult.FENCE_NOT_FOUND;
            }
            if (!"IN_FLIGHT".equals(row.status())) {
                // Normalized (UNKNOWN_PENDING) or otherwise non-dispatched rows can never be
                // (re-)committed through procedure B; late commits surface via query/C step 1.
                return ProcedureBResult.FENCED_REJECTED;
            }
            long nowMs = now.toEpochMilli();
            if (engine.isUnpersistedExpiryObserved(businessId)
                    || hasUnsentSwitchBlock(conn, businessId)
                    || "EXPIRED_NO_NEW_CHARGE".equals(fence.state())) {
                // Expiry already observed/persisted: block any retry or re-charge exactly
                // like procedure A, whatever the current clock says. The durable fence
                // state keeps blocking after the in-memory observation is cleared post-commit.
                if (row.isPaidSwitchSink() && "OPEN".equals(fence.state())) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE mock_fence_registry SET state='EXPIRED_NO_NEW_CHARGE', "
                                    + "expired_observed_at_ms=? WHERE business_id=?")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, businessId);
                        ps.executeUpdate();
                    }
                    persistedExpiryInTx[0] = true;
                    LedgerSqlSupport.insertAudit(conn, "S2_EXPIRED_OBSERVED", businessId,
                            row.playerUuid(), "EXPIRED_OBSERVED", "{}", clock.diagnosticNowMs());
                    if (!phaseExists(conn, businessId, "B3_MOCK_EXPIRE", fence.activeAttemptNo(),
                            fence.activeFenceEpoch())) {
                        LedgerSqlSupport.recordPhase(conn, businessId, "B3_MOCK_EXPIRE",
                                fence.activeAttemptNo(), fence.activeFenceEpoch(),
                                "OPEN", "EXPIRED_NO_NEW_CHARGE", null, null,
                                clock.diagnosticNowMs());
                    }
                }
                return ProcedureBResult.FENCED_REJECTED_EXPIRED;
            }
            if (row.isPaidSwitchSink() && "OPEN".equals(fence.state())) {
                LifeDatabase.ClockWatermark watermark = LifeDatabase.readClock(conn);
                boolean expired = nowMs >= fence.expiresAtMs()
                        || !LifeClock.dayKey(now).equals(fence.dayKey())
                        || (watermark != null && watermark.maxAcceptedAtMs() >= fence.expiresAtMs())
                        || (watermark != null && !watermark.maxDayKey().equals(fence.dayKey()));
                if (expired) {
                    engine.registerUnpersistedExpiry(businessId);
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE mock_fence_registry SET state='EXPIRED_NO_NEW_CHARGE', "
                                    + "expired_observed_at_ms=? WHERE business_id=?")) {
                        ps.setLong(1, nowMs);
                        ps.setString(2, businessId);
                        ps.executeUpdate();
                    }
                    persistedExpiryInTx[0] = true;
                    LedgerSqlSupport.insertAudit(conn, "S2_EXPIRED_OBSERVED", businessId, row.playerUuid(),
                            "EXPIRED_OBSERVED", "{}", clock.diagnosticNowMs());
                    if (!phaseExists(conn, businessId, "B3_MOCK_EXPIRE", fence.activeAttemptNo(),
                            fence.activeFenceEpoch())) {
                        LedgerSqlSupport.recordPhase(conn, businessId, "B3_MOCK_EXPIRE",
                                fence.activeAttemptNo(), fence.activeFenceEpoch(),
                                "OPEN", "EXPIRED_NO_NEW_CHARGE", null, null, clock.diagnosticNowMs());
                    }
                    return ProcedureBResult.FENCED_REJECTED_EXPIRED;
                }
            }
            boolean allowed = fence.activeFenceEpoch() == fenceEpoch
                    && fence.activeAttemptNo() == attemptNo
                    && "OPEN".equals(fence.state());
            if (!allowed) {
                return ProcedureBResult.FENCED_REJECTED;
            }
            boolean paid = row.isPaidSwitchSink();
            String confirmId = "life_confirm:" + businessId;
            String playerOp;
            int zeroNet;
            if (paid) {
                playerOp = "life_op:" + businessId;
                zeroNet = 0;
            } else if (row.netMinor() > 0) {
                playerOp = "life_op:" + businessId;
                zeroNet = 0;
            } else {
                playerOp = null;
                zeroNet = 1;
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mock_ledger_entries(business_id, entry_kind, business_confirm_id, "
                            + "player_operation_id, zero_net_confirm, committed_attempt_no, committed_fence_epoch, "
                            + "idempotency_key, beneficiary_uuid, day_key, tax_policy_version, deployment_id, "
                            + "control_epoch, origin_state_version, expected_main_jobs_version, gross_minor, "
                            + "net_minor, tax_delta_minor, treasury_minor, burn_minor, quoted_minor, "
                            + "amount_set_hash, fingerprint_sha256, operation_status) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, row.businessId());
                ps.setString(2, row.entryKind());
                ps.setString(3, confirmId);
                if (playerOp == null) {
                    ps.setNull(4, java.sql.Types.VARCHAR);
                } else {
                    ps.setString(4, playerOp);
                }
                ps.setInt(5, zeroNet);
                ps.setInt(6, attemptNo);
                ps.setInt(7, fenceEpoch);
                ps.setString(8, row.idempotencyKey());
                ps.setString(9, row.playerUuid());
                ps.setString(10, row.dayKey());
                ps.setString(11, row.taxPolicyVersion());
                ps.setString(12, row.deploymentId());
                ps.setLong(13, row.controlEpoch());
                ps.setLong(14, row.originStateVersion());
                if (row.expectedMainJobsVersion() == null) {
                    ps.setNull(15, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(15, row.expectedMainJobsVersion());
                }
                ps.setLong(16, row.grossMinor());
                ps.setLong(17, row.netMinor());
                ps.setLong(18, row.taxDeltaMinor());
                ps.setLong(19, row.treasuryMinor());
                ps.setLong(20, row.burnMinor());
                if (row.quotedMinor() == null) {
                    ps.setNull(21, java.sql.Types.INTEGER);
                } else {
                    ps.setLong(21, row.quotedMinor());
                }
                ps.setString(22, row.amountSetHash());
                ps.setString(23, row.fingerprintSha256());
                ps.setString(24, "COMMITTED");
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE mock_fence_registry SET state='COMMITTED' WHERE business_id=?")) {
                ps.setString(1, businessId);
                ps.executeUpdate();
            }
            LedgerSqlSupport.recordPhase(conn, businessId, "B3_MOCK_COMMIT", attemptNo, fenceEpoch,
                    "OPEN", "COMMITTED", null, null, clock.diagnosticNowMs());
            return ProcedureBResult.COMMITTED;
        });
        // Only after COMMITTED (execute threw otherwise) and only when this transaction
        // itself persisted the expiry: the EXPIRED_NO_NEW_CHARGE fence state is then
        // durable, so clear the in-memory block; rollback keeps it, and non-persisting
        // rejections (e.g. PAYOUT rows) never erase an unrelated observation.
        if (result == ProcedureBResult.FENCED_REJECTED_EXPIRED && persistedExpiryInTx[0]) {
            engine.clearUnpersistedExpiry(businessId);
        }
        return result;
    }

    // ---- read-only query ----

    public MockQueryResult queryByBusinessId(String businessId) {
        Objects.requireNonNull(businessId, "businessId");
        if (transientQueryFailure.compareAndSet(true, false)) {
            try {
                engine.execute(conn -> {
                    LedgerSqlSupport.insertAudit(conn, "S2_QUERY_UNAVAILABLE", businessId, null,
                            "TRANSIENT_QUERY_UNAVAILABLE", "{}", clock.diagnosticNowMs());
                    return null;
                });
            } catch (Exception auditFailure) {
                // Diagnostic audit failure never changes the business outcome.
            }
            return new MockQueryResult.TransientError("TRANSIENT_QUERY_UNAVAILABLE");
        }
        try {
            return engine.read(conn -> {
                LedgerEntryRecord entry = LedgerSqlSupport.loadLedgerEntry(conn, businessId);
                if (entry != null) {
                    return new MockQueryResult.FoundCommitted(entry);
                }
                FenceRecord fence = LedgerSqlSupport.loadFence(conn, businessId);
                if (fence != null && "COMMITTED".equals(fence.state())) {
                    return new MockQueryResult.CorruptOrUnknown("FENCE_COMMITTED_WITHOUT_ENTRY");
                }
                return new MockQueryResult.NotFound();
            }).get();
        } catch (Exception e) {
            return new MockQueryResult.CorruptOrUnknown("QUERY_FAILED:" + e.getClass().getSimpleName());
        }
    }

    // ---- Procedure C (fence advance + AbsentProof + 6-item check) ----

    public ProcedureCResult procedureC(String businessId, ProcedureCMode mode, Instant diagNow)
            throws Exception {
        Objects.requireNonNull(businessId, "businessId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(diagNow, "diagNow");
        return engine.execute(conn -> {
            UnifiedRow row = LedgerSqlSupport.loadUnifiedRow(conn, businessId);
            if (row == null) {
                return ProcedureCResult.ROW_NOT_FOUND;
            }
            if (coreState != CoreLocalState.ACTIVE) {
                return ProcedureCResult.BLOCKED_MAINTENANCE;
            }
            if (clockRegressed(conn, diagNow)) {
                return ProcedureCResult.BLOCKED_CLOCK_REGRESSION;
            }
            if (!"UNKNOWN_PENDING".equals(row.status())) {
                return ProcedureCResult.NOT_UNKNOWN_PENDING;
            }
            if (mode == ProcedureCMode.CANCEL_PROVEN && !row.isPaidSwitchSink()) {
                return ProcedureCResult.INVALID_MODE_FOR_KIND;
            }
            if (mode == ProcedureCMode.RETRY && row.isPaidSwitchSink()) {
                // A paid switch is only ever closed by the proven-uncharged cancel once every
                // attempt is proven uncharged; a retry would re-quote/re-charge it.
                return ProcedureCResult.INVALID_MODE_FOR_KIND;
            }
            int epoch = row.fenceEpoch();
            int attempt = row.attemptNo();
            if (LedgerSqlSupport.loadLedgerEntry(conn, businessId) != null) {
                // Late-arrival race (step 1): no fence advance, no proof; caller goes FOUND_COMMITTED.
                return ProcedureCResult.LATE_COMMIT_FOUND;
            }
            FenceRecord fenceBefore = LedgerSqlSupport.loadFence(conn, businessId);
            int updated;
            try (PreparedStatement ps = conn.prepareStatement(
                    mode == ProcedureCMode.RETRY
                            ? "UPDATE mock_fence_registry SET active_fence_epoch=? WHERE business_id=? "
                                    + "AND active_fence_epoch=? AND active_attempt_no=? AND state='OPEN'"
                            : "UPDATE mock_fence_registry SET active_fence_epoch=? WHERE business_id=? "
                                    + "AND active_fence_epoch=? AND active_attempt_no=? "
                                    + "AND state IN ('OPEN','EXPIRED_NO_NEW_CHARGE')")) {
                ps.setInt(1, epoch + 1);
                ps.setString(2, businessId);
                ps.setInt(3, epoch);
                ps.setInt(4, attempt);
                updated = ps.executeUpdate();
            }
            if (updated == 0) {
                // Quarantine branch 1: no proof row is ever created here. Strict classification:
                // a present fence row is branch 1a even when its (epoch, attempt) has moved on;
                // only a genuinely missing fence row is branch 1b / FENCE_ROW_MISSING.
                if (fenceBefore == null) {
                    LedgerSqlSupport.insertAudit(conn, "S2_QUARANTINE_BRANCH_1B_FENCE_MISSING", businessId,
                            row.playerUuid(), "FENCE_ROW_MISSING", "{}", clock.diagnosticNowMs());
                    LedgerSqlSupport.updateLifeStatus(conn, row, "UNPROVABLE_QUARANTINED",
                            attempt, epoch, row.inFlightRecordedAtMs(), row.dispatchedAtMs());
                    LedgerSqlSupport.voidQuestBonusIfQuestPayout(conn, row);
                    if (!phaseExists(conn, businessId, "B4_QUARANTINE", attempt, epoch)) {
                        LedgerSqlSupport.recordPhase(conn, businessId, "B4_QUARANTINE", attempt, epoch,
                                "UNKNOWN_PENDING", "UNPROVABLE_QUARANTINED", null, null,
                                clock.diagnosticNowMs());
                    }
                    reconcileQuestBonusIfQuestPayout(conn, row, diagNow);
                    return ProcedureCResult.QUARANTINED_BRANCH_1B;
                }
                boolean generationMatches = fenceBefore.activeFenceEpoch() == epoch
                        && fenceBefore.activeAttemptNo() == attempt;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE mock_fence_registry SET state='QUARANTINED_FENCED' WHERE business_id=? "
                                + "AND active_fence_epoch=? AND active_attempt_no=? "
                                + "AND state IN ('OPEN','EXPIRED_NO_NEW_CHARGE')")) {
                    ps.setString(1, businessId);
                    ps.setInt(2, epoch);
                    ps.setInt(3, attempt);
                    ps.executeUpdate();
                }
                LedgerSqlSupport.insertAudit(conn, "S2_QUARANTINE_BRANCH_1A", businessId, row.playerUuid(),
                        generationMatches ? "STEP2_CAS_ZERO_ROWS" : "FENCE_GENERATION_MISMATCH",
                        "{}", clock.diagnosticNowMs());
                LedgerSqlSupport.updateLifeStatus(conn, row, "UNPROVABLE_QUARANTINED",
                        attempt, epoch, row.inFlightRecordedAtMs(), row.dispatchedAtMs());
                LedgerSqlSupport.voidQuestBonusIfQuestPayout(conn, row);
                if (!phaseExists(conn, businessId, "B4_QUARANTINE", attempt, epoch)) {
                    LedgerSqlSupport.recordPhase(conn, businessId, "B4_QUARANTINE", attempt, epoch,
                            "UNKNOWN_PENDING", "UNPROVABLE_QUARANTINED", null, null,
                            clock.diagnosticNowMs());
                }
                reconcileQuestBonusIfQuestPayout(conn, row, diagNow);
                return ProcedureCResult.QUARANTINED_BRANCH_1A;
            }
            // Step 3: issue the absent proof from the frozen fence columns (still ISSUED/0).
            String proofId = "proof:" + businessId + ":" + epoch + ":" + attempt;
            AbsentProofRecord proof = new AbsentProofRecord(
                    proofId, "MockLedgerAuthority", fenceBefore.businessId(), fenceBefore.entryKind(),
                    fenceBefore.idempotencyKey(), fenceBefore.beneficiaryUuid(),
                    fenceBefore.activeAttemptNo(), fenceBefore.activeFenceEpoch(),
                    fenceBefore.activeFenceEpoch() + 1, fenceBefore.dayKey(), fenceBefore.taxPolicyVersion(),
                    fenceBefore.deploymentId(), fenceBefore.controlEpoch(), fenceBefore.originStateVersion(),
                    fenceBefore.expectedMainJobsVersion(), fenceBefore.amountSetHash(),
                    fenceBefore.fingerprintSha256(), "ISSUED", false);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mock_absent_proofs(proof_id, issuer, business_id, entry_kind, "
                            + "idempotency_key, beneficiary_uuid, terminated_attempt_no, fenced_epoch, "
                            + "next_fence_epoch, day_key, tax_policy_version, deployment_id, control_epoch, "
                            + "origin_state_version, expected_main_jobs_version, amount_set_hash, "
                            + "fingerprint_sha256, proof_state, consumed) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, proof.proofId());
                ps.setString(2, proof.issuer());
                ps.setString(3, proof.businessId());
                ps.setString(4, proof.entryKind());
                ps.setString(5, proof.idempotencyKey());
                ps.setString(6, proof.beneficiaryUuid());
                ps.setInt(7, proof.terminatedAttemptNo());
                ps.setInt(8, proof.fencedEpoch());
                ps.setInt(9, proof.nextFenceEpoch());
                ps.setString(10, proof.dayKey());
                ps.setString(11, proof.taxPolicyVersion());
                ps.setString(12, proof.deploymentId());
                ps.setLong(13, proof.controlEpoch());
                ps.setLong(14, proof.originStateVersion());
                if (proof.expectedMainJobsVersion() == null) {
                    ps.setNull(15, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(15, proof.expectedMainJobsVersion());
                }
                ps.setString(16, proof.amountSetHash());
                ps.setString(17, proof.fingerprintSha256());
                ps.setString(18, "ISSUED");
                ps.setInt(19, 0);
                ps.executeUpdate();
            }
            // Step 4: mandatory 6-item proof check against the life row.
            List<String> mismatches = matchesAbsentProof(row, proof);
            if (!mismatches.isEmpty()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE mock_absent_proofs SET proof_state='REJECTED_QUARANTINED', consumed=0 "
                                + "WHERE proof_id=?")) {
                    ps.setString(1, proofId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE mock_fence_registry SET state='QUARANTINED_FENCED' WHERE business_id=?")) {
                    ps.setString(1, businessId);
                    ps.executeUpdate();
                }
                LedgerSqlSupport.insertAudit(conn, "S2_QUARANTINE_BRANCH_3_PROOF_CONFLICT", businessId,
                        row.playerUuid(), "PROOF_SIX_ITEM_MISMATCH",
                        "{\"mismatches\":\"" + String.join(",", mismatches) + "\"}", clock.diagnosticNowMs());
                LedgerSqlSupport.updateLifeStatus(conn, row, "UNPROVABLE_QUARANTINED",
                        attempt, epoch, row.inFlightRecordedAtMs(), row.dispatchedAtMs());
                LedgerSqlSupport.voidQuestBonusIfQuestPayout(conn, row);
                if (!phaseExists(conn, businessId, "B4_QUARANTINE", attempt, epoch)) {
                    LedgerSqlSupport.recordPhase(conn, businessId, "B4_QUARANTINE", attempt, epoch,
                            "UNKNOWN_PENDING", "UNPROVABLE_QUARANTINED", null, null,
                            clock.diagnosticNowMs());
                }
                reconcileQuestBonusIfQuestPayout(conn, row, diagNow);
                return ProcedureCResult.QUARANTINED_BRANCH_3;
            }
            // Step 5: consume proof, then reserve next attempt or cancel proven-uncharged.
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE mock_absent_proofs SET proof_state='CONSUMED', consumed=1 WHERE proof_id=?")) {
                ps.setString(1, proofId);
                ps.executeUpdate();
            }
            long diagMs = diagNow.toEpochMilli();
            if (mode == ProcedureCMode.RETRY) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE mock_fence_registry SET active_fence_epoch=?, active_attempt_no=?, "
                                + "state='OPEN' WHERE business_id=?")) {
                    ps.setInt(1, epoch + 1);
                    ps.setInt(2, attempt + 1);
                    ps.setString(3, businessId);
                    ps.executeUpdate();
                }
                LedgerSqlSupport.updateLifeStatus(conn, row, "IN_FLIGHT",
                        attempt + 1, epoch + 1, diagMs, null);
                LedgerSqlSupport.recordPhase(conn, businessId, "B4_FENCE_RETRY", attempt + 1, epoch + 1,
                        "UNKNOWN_PENDING", "IN_FLIGHT", null, null, clock.diagnosticNowMs());
                return ProcedureCResult.RETRY_RESERVED;
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE mock_fence_registry SET state='CANCELLED_FENCED' WHERE business_id=?")) {
                ps.setString(1, businessId);
                ps.executeUpdate();
            }
            LedgerSqlSupport.updateLifeStatus(conn, row, "CANCELLED_PROVEN_UNCHARGED",
                    attempt, epoch, row.inFlightRecordedAtMs(), row.dispatchedAtMs());
            LedgerSqlSupport.recordPhase(conn, businessId, "B4_FENCE_CANCEL", attempt, epoch,
                    "UNKNOWN_PENDING", "CANCELLED_PROVEN_UNCHARGED", null, null, clock.diagnosticNowMs());
            return ProcedureCResult.CANCELLED_PROVEN_UNCHARGED;
        });
    }

    // ---- Cancel never dispatched (5-condition sentinel) ----

    public CancelResult cancelNeverDispatched(String businessId, Instant diagNow) throws Exception {
        Objects.requireNonNull(businessId, "businessId");
        Objects.requireNonNull(diagNow, "diagNow");
        return engine.execute(conn -> {
            UnifiedRow row = LedgerSqlSupport.loadUnifiedRow(conn, businessId);
            if (row == null) {
                return CancelResult.ROW_NOT_FOUND;
            }
            if (coreState != CoreLocalState.ACTIVE) {
                return CancelResult.BLOCKED_MAINTENANCE;
            }
            if (clockRegressed(conn, diagNow)) {
                return CancelResult.BLOCKED_CLOCK_REGRESSION;
            }
            boolean statusOk = "PENDING_SEND".equals(row.status())
                    || "EXPIRED_PENDING_CANCEL".equals(row.status());
            boolean conditions = row.isPaidSwitchSink() && statusOk
                    && row.attemptCount() == 0 && row.fenceEpoch() == 0
                    && LedgerSqlSupport.loadLedgerEntry(conn, businessId) == null
                    && LedgerSqlSupport.loadFence(conn, businessId) == null;
            if (!conditions) {
                return CancelResult.CONDITIONS_NOT_MET;
            }
            Long expiredObserved = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT expired_observed_at_ms FROM life_pending_switches WHERE business_id=?")) {
                ps.setString(1, businessId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        expiredObserved = LedgerSqlSupport.getNullableLong(rs, 1);
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO mock_fence_registry(business_id, entry_kind, idempotency_key, "
                            + "beneficiary_uuid, active_fence_epoch, active_attempt_no, day_key, expires_at_ms, "
                            + "expired_observed_at_ms, tax_policy_version, deployment_id, control_epoch, "
                            + "origin_state_version, expected_main_jobs_version, amount_set_hash, "
                            + "fingerprint_sha256, state) VALUES(?,?,?,?,0,0,?,?,?,'NONE',?,?,?,?,?,?"
                            + ",'CANCELLED_NEVER_DISPATCHED')")) {
                ps.setString(1, row.businessId());
                ps.setString(2, "PAID_SWITCH_SINK");
                ps.setString(3, row.idempotencyKey());
                ps.setString(4, row.playerUuid());
                ps.setString(5, row.dayKey());
                ps.setLong(6, row.expiresAtMs());
                if (expiredObserved == null) {
                    ps.setNull(7, java.sql.Types.INTEGER);
                } else {
                    ps.setLong(7, expiredObserved);
                }
                ps.setString(8, row.deploymentId());
                ps.setLong(9, row.controlEpoch());
                ps.setLong(10, row.originStateVersion());
                ps.setInt(11, row.expectedMainJobsVersion());
                ps.setString(12, row.amountSetHash());
                ps.setString(13, row.fingerprintSha256());
                ps.executeUpdate();
            }
            String prevStatus = row.status();
            LedgerSqlSupport.updateLifeStatus(conn, row, "CANCELLED_NEVER_DISPATCHED", 0, 0, null, null);
            LedgerSqlSupport.recordPhase(conn, businessId, "B2_UNSENT_CANCEL", 0, 0,
                    prevStatus, "CANCELLED_NEVER_DISPATCHED", null, null, clock.diagnosticNowMs());
            return CancelResult.CANCELLED_NEVER_DISPATCHED;
        });
    }

    // ---- FOUND_COMMITTED local apply / branch 2 ----

    /**
     * Applies a committed mock entry locally after the full 6-item check (spec 3.2.4 item 1).
     * Allowed under MAINTENANCE and clock regression (already-committed local completion only).
     * For not-yet-applied PAID_SWITCH rows the profile is read inside this transaction and
     * {@code entry.expectedMainJobsVersion == row.expectedMainJobsVersion ==
     * currentProfile.mainJobsVersion} is enforced by a version-bound CAS update (a non-null
     * caller-supplied version must also agree); CONFIRMED rows use the immutable-evidence
     * re-check only, so later main-version advances never re-apply. On any mismatch: branch 2
     * — committed evidence untouched, life row quarantined + audit (when the attempt shape
     * legally admits UNPROVABLE_QUARANTINED). Quest payouts additionally apply their N1
     * terminal effects (CLAIMED + slot XP, bonus 500 XP, common bonus re-evaluation) in this
     * same transaction.
     */
    public FoundApplyResult applyFoundCommitted(String businessId, LedgerEntryRecord entry,
                                                Integer currentMainJobsVersionOrNull,
                                                Instant diagNow) throws Exception {
        Objects.requireNonNull(businessId, "businessId");
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(diagNow, "diagNow");
        return engine.execute(conn -> {
            UnifiedRow row = LedgerSqlSupport.loadUnifiedRow(conn, businessId);
            if (row == null) {
                return FoundApplyResult.ROW_NOT_FOUND;
            }
            String prevStatus = row.status();
            if ("UNPROVABLE_QUARANTINED".equals(prevStatus)) {
                // Terminal already: never re-transition, never re-record the B4 phase.
                return FoundApplyResult.QUARANTINED_BRANCH_2;
            }
            if ("CONFIRMED".equals(row.status())) {
                boolean alreadyOk = matchesFoundCommitted(row, entry, null).isEmpty()
                        && committedVersionsMatch(conn, row, entry);
                if (alreadyOk) {
                    return FoundApplyResult.ALREADY_APPLIED;
                }
                return quarantineBranch2(conn, row, "ALREADY_CONFIRMED_EVIDENCE_MISMATCH", "{}",
                        diagNow);
            }
            // Paid-switch generation check reads the profile inside this transaction: entry,
            // row and the durable current profile must agree on main_jobs_version exactly.
            Long currentProfileMain = null;
            long stateBefore = 0L;
            if (row.isPaidSwitchSink()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT state_version, main_jobs_version FROM life_profiles "
                                + "WHERE player_uuid=?")) {
                    ps.setString(1, row.playerUuid());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            stateBefore = rs.getLong(1);
                            currentProfileMain = rs.getLong(2);
                        }
                    }
                }
                Integer profileMainInt = currentProfileMain != null
                        && currentProfileMain >= Integer.MIN_VALUE
                        && currentProfileMain <= Integer.MAX_VALUE
                        ? Integer.valueOf(currentProfileMain.intValue()) : null;
                List<String> mismatches = new ArrayList<>(
                        matchesFoundCommitted(row, entry, profileMainInt));
                boolean tripleMatches = profileMainInt != null
                        && Objects.equals(entry.expectedMainJobsVersion(),
                                row.expectedMainJobsVersion())
                        && Objects.equals(profileMainInt, row.expectedMainJobsVersion());
                if (!tripleMatches && !mismatches.contains("GENERATIONS")) {
                    mismatches.add("GENERATIONS");
                }
                if (currentMainJobsVersionOrNull != null
                        && !Objects.equals(currentMainJobsVersionOrNull, profileMainInt)
                        && !mismatches.contains("GENERATIONS")) {
                    mismatches.add("GENERATIONS");
                }
                if (!mismatches.isEmpty()) {
                    return quarantineBranch2(conn, row, "FOUND_COMMITTED_SIX_ITEM_MISMATCH",
                            "{\"mismatches\":\"" + String.join(",", mismatches) + "\"}", diagNow);
                }
            } else {
                List<String> mismatches = matchesFoundCommitted(
                        row, entry, currentMainJobsVersionOrNull);
                if (!mismatches.isEmpty()) {
                    return quarantineBranch2(conn, row, "FOUND_COMMITTED_SIX_ITEM_MISMATCH",
                            "{\"mismatches\":\"" + String.join(",", mismatches) + "\"}", diagNow);
                }
                stateBefore = profileStateVersion(conn, row.playerUuid());
            }
            if (row.isPaidSwitchSink()) {
                String csv = null;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT target_main_jobs_csv FROM life_pending_switches WHERE business_id=?")) {
                    ps.setString(1, businessId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            csv = rs.getString(1);
                        }
                    }
                }
                Integer main0 = null;
                Integer main1 = null;
                if (csv != null && !csv.isEmpty()) {
                    String[] parts = csv.split(",");
                    main0 = Integer.valueOf(parts[0]);
                    if (parts.length == 2) {
                        main1 = Integer.valueOf(parts[1]);
                    }
                }
                int profileUpdated;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_profiles SET main_job_0=?, main_job_1=?, state_version=state_version+1, "
                                + "main_jobs_version=main_jobs_version+1, updated_at_ms=? "
                                + "WHERE player_uuid=? AND main_jobs_version=?")) {
                    if (main0 == null) {
                        ps.setNull(1, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(1, main0);
                    }
                    if (main1 == null) {
                        ps.setNull(2, java.sql.Types.INTEGER);
                    } else {
                        ps.setInt(2, main1);
                    }
                    ps.setLong(3, diagNow.toEpochMilli());
                    ps.setString(4, row.playerUuid());
                    ps.setLong(5, row.expectedMainJobsVersion());
                    profileUpdated = ps.executeUpdate();
                }
                if (profileUpdated != 1) {
                    return quarantineBranch2(conn, row, "MAIN_JOBS_VERSION_CAS_MISMATCH",
                            "{\"mismatches\":\"MAIN_JOBS_VERSION_CAS\"}", diagNow);
                }
                int switchUpdated;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_pending_switches SET status='CONFIRMED', "
                                + "committed_prev_main_jobs_version=?, committed_post_main_jobs_version=? "
                                + "WHERE business_id=? AND status=?")) {
                    ps.setInt(1, row.expectedMainJobsVersion());
                    ps.setInt(2, row.expectedMainJobsVersion() + 1);
                    ps.setString(3, businessId);
                    ps.setString(4, prevStatus);
                    switchUpdated = ps.executeUpdate();
                }
                if (switchUpdated != 1) {
                    throw new SQLException("pending switch CONFIRMED transition lost its status CAS");
                }
                LedgerSqlSupport.recordPhase(conn, businessId, "B5_LOCAL_APPLY",
                        entry.committedAttemptNo(), entry.committedFenceEpoch(), prevStatus, "CONFIRMED",
                        stateBefore, stateBefore + 1, clock.diagnosticNowMs());
            } else {
                LedgerSqlSupport.updateLifeStatus(conn, row, "CONFIRMED",
                        row.attemptNo(), row.fenceEpoch(), row.inFlightRecordedAtMs(), row.dispatchedAtMs());
                LedgerSqlSupport.recordPhase(conn, businessId, "B5_LOCAL_APPLY",
                        entry.committedAttemptNo(), entry.committedFenceEpoch(), prevStatus, "CONFIRMED",
                        null, null, clock.diagnosticNowMs());
                applyQuestTerminalEffectsInTx(conn, row, diagNow);
            }
            return FoundApplyResult.APPLIED;
        });
    }

    private boolean committedVersionsMatch(Connection conn, UnifiedRow row, LedgerEntryRecord entry)
            throws SQLException {
        if (!row.isPaidSwitchSink()) {
            return true;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT committed_prev_main_jobs_version, committed_post_main_jobs_version "
                        + "FROM life_pending_switches WHERE business_id=?")) {
            ps.setString(1, row.businessId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                Integer prev = LedgerSqlSupport.getNullableInt(rs, 1);
                Integer post = LedgerSqlSupport.getNullableInt(rs, 2);
                return prev != null && post != null
                        && prev.equals(entry.expectedMainJobsVersion())
                        && post == prev + 1;
            }
        }
    }

    private long profileStateVersion(Connection conn, String playerUuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT state_version FROM life_profiles WHERE player_uuid=?")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    /**
     * Local normalization only; safe under MAINTENANCE / clock regression (no external write).
     * Also the startup / same-process recovery trigger for the common quest-bonus
     * re-evaluation: after IN_FLIGHT normalization, every durable WAITING reservation is
     * reconciled in this transaction (enqueue deferred while maintenance/clock-regressed).
     */
    public void normalizeInFlight() throws Exception {
        // Runs inside the engine transaction: plain UPDATEs only (no nested BEGIN).
        engine.execute(conn -> {
            try (java.sql.Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_pending_switches SET status='UNKNOWN_PENDING' "
                        + "WHERE status='IN_FLIGHT'");
                st.executeUpdate("UPDATE life_payout_outbox SET status='UNKNOWN_PENDING' "
                        + "WHERE status='IN_FLIGHT'");
            }
            Instant now = clock.now();
            QuestBonusReconciler.reconcileAllWaitingInTx(conn, questHealthy(conn, now),
                    now.toEpochMilli());
            return null;
        });
    }

    // ---- 6-item checks (spec 3.2.4) ----

    public static List<String> matchesFoundCommitted(UnifiedRow row, LedgerEntryRecord entry,
                                                     Integer currentMainJobsVersionOrNull) {
        Objects.requireNonNull(row, "row");
        Objects.requireNonNull(entry, "entry");
        List<String> mismatches = new ArrayList<>();
        if (entry.committedAttemptNo() != row.attemptNo()
                || entry.committedAttemptNo() < 1
                || entry.committedAttemptNo() > row.attemptCount()) {
            mismatches.add("ORIGINAL_ATTEMPT");
        }
        boolean identity = entry.entryKind().equals(row.entryKind())
                && entry.businessId().equals(row.businessId())
                && entry.idempotencyKey().equals(row.idempotencyKey())
                && entry.businessConfirmId() != null && !entry.businessConfirmId().isEmpty();
        if (!identity) {
            mismatches.add("IDENTITY");
        }
        boolean exclusivity;
        if (row.isPaidSwitchSink()) {
            exclusivity = entry.quotedMinor() != null && entry.quotedMinor() > 0
                    && entry.grossMinor() == 0 && entry.netMinor() == 0 && entry.taxDeltaMinor() == 0
                    && entry.treasuryMinor() == 0 && entry.burnMinor() == 0
                    && !entry.zeroNetConfirm()
                    && entry.playerOperationId() != null && !entry.playerOperationId().isEmpty()
                    && "COMMITTED".equals(entry.operationStatus());
        } else if (entry.netMinor() > 0) {
            exclusivity = entry.grossMinor() > 0 && !entry.zeroNetConfirm()
                    && entry.playerOperationId() != null && !entry.playerOperationId().isEmpty()
                    && "COMMITTED".equals(entry.operationStatus());
        } else {
            exclusivity = entry.grossMinor() > 0 && entry.taxDeltaMinor() > 0
                    && entry.zeroNetConfirm() && entry.playerOperationId() == null
                    && "COMMITTED".equals(entry.operationStatus());
        }
        if (!exclusivity) {
            mismatches.add("ENTRY_EXCLUSIVITY");
        }
        boolean generations = entry.committedFenceEpoch() == row.fenceEpoch()
                && entry.dayKey().equals(row.dayKey())
                && entry.taxPolicyVersion().equals(row.taxPolicyVersion())
                && entry.deploymentId().equals(row.deploymentId())
                && entry.controlEpoch() == row.controlEpoch()
                && entry.originStateVersion() == row.originStateVersion();
        if (row.isPaidSwitchSink()) {
            generations = generations && entry.expectedMainJobsVersion() != null
                    && entry.expectedMainJobsVersion().equals(row.expectedMainJobsVersion())
                    && (currentMainJobsVersionOrNull == null
                            || entry.expectedMainJobsVersion().equals(currentMainJobsVersionOrNull));
        }
        if (!generations) {
            mismatches.add("GENERATIONS");
        }
        boolean amounts = entry.amountSetHash().equals(row.amountSetHash());
        if (row.isPaidSwitchSink()) {
            amounts = amounts && Objects.equals(entry.quotedMinor(), row.quotedMinor());
        } else {
            amounts = amounts && entry.grossMinor() == row.grossMinor()
                    && entry.netMinor() == row.netMinor()
                    && entry.taxDeltaMinor() == row.taxDeltaMinor()
                    && entry.treasuryMinor() == row.treasuryMinor()
                    && entry.burnMinor() == row.burnMinor();
        }
        if (!amounts) {
            mismatches.add("AMOUNTS");
        }
        if (!entry.beneficiaryUuid().equals(row.playerUuid())) {
            mismatches.add("BENEFICIARY");
        }
        if (!entry.fingerprintSha256().equals(row.fingerprintSha256())) {
            mismatches.add("FINGERPRINT");
        }
        return List.copyOf(mismatches);
    }

    public static List<String> matchesAbsentProof(UnifiedRow row, AbsentProofRecord proof) {
        Objects.requireNonNull(row, "row");
        Objects.requireNonNull(proof, "proof");
        List<String> mismatches = new ArrayList<>();
        if (proof.terminatedAttemptNo() != row.attemptNo()) {
            mismatches.add("ORIGINAL_ATTEMPT");
        }
        if (!proof.entryKind().equals(row.entryKind())
                || !proof.businessId().equals(row.businessId())
                || !proof.idempotencyKey().equals(row.idempotencyKey())) {
            mismatches.add("IDENTITY");
        }
        boolean generations = proof.fencedEpoch() == row.fenceEpoch()
                && proof.nextFenceEpoch() == row.fenceEpoch() + 1
                && proof.dayKey().equals(row.dayKey())
                && proof.taxPolicyVersion().equals(row.taxPolicyVersion())
                && proof.deploymentId().equals(row.deploymentId())
                && proof.controlEpoch() == row.controlEpoch()
                && proof.originStateVersion() == row.originStateVersion();
        if (row.isPaidSwitchSink()) {
            generations = generations
                    && Objects.equals(proof.expectedMainJobsVersion(), row.expectedMainJobsVersion());
        }
        if (!generations) {
            mismatches.add("GENERATIONS");
        }
        if (!proof.amountSetHash().equals(row.amountSetHash())) {
            mismatches.add("AMOUNT_HASH");
        }
        if (!proof.beneficiaryUuid().equals(row.playerUuid())) {
            mismatches.add("BENEFICIARY");
        }
        if (!proof.fingerprintSha256().equals(row.fingerprintSha256())) {
            mismatches.add("FINGERPRINT");
        }
        return List.copyOf(mismatches);
    }

    // ---- B1..B5 boundary classification (read-only, durable facts only) ----

    public BoundaryClassification classifyBusiness(String businessId) {
        Objects.requireNonNull(businessId, "businessId");
        try {
            return engine.read(conn -> {
                UnifiedRow row = LedgerSqlSupport.loadUnifiedRow(conn, businessId);
                if (row == null) {
                    return BoundaryClassification.UNKNOWN_BLOCKED;
                }
                if ("UNPROVABLE_QUARANTINED".equals(row.status())) {
                    // A quarantined local row is never APPLIED_COMPLETE, even if the mock
                    // entry happens to match (branch-2 evidence was conflicted).
                    return BoundaryClassification.UNKNOWN_BLOCKED;
                }
                LedgerEntryRecord entry = LedgerSqlSupport.loadLedgerEntry(conn, businessId);
                FenceRecord fence = LedgerSqlSupport.loadFence(conn, businessId);
                if (entry != null) {
                    return matchesFoundCommitted(row, entry, null).isEmpty()
                            ? BoundaryClassification.APPLIED_COMPLETE
                            : BoundaryClassification.UNKNOWN_BLOCKED;
                }
                if ("PENDING_SEND".equals(row.status()) && row.attemptCount() == 0
                        && fence == null) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) FROM life_unsent_switch_blocks WHERE business_id=?")) {
                        ps.setString(1, businessId);
                        try (ResultSet rs = ps.executeQuery()) {
                            long blocks = rs.next() ? rs.getLong(1) : 0L;
                            return blocks > 0
                                    ? BoundaryClassification.UNKNOWN_BLOCKED
                                    : BoundaryClassification.UNAPPLIED_COMPLETE;
                        }
                    }
                }
                if ("UNKNOWN_PENDING".equals(row.status()) && fence != null
                        && fence.activeFenceEpoch() == row.fenceEpoch()
                        && fence.activeAttemptNo() == row.attemptNo()
                        && ("OPEN".equals(fence.state()) || "EXPIRED_NO_NEW_CHARGE".equals(fence.state()))) {
                    return BoundaryClassification.UNAPPLIED_COMPLETE;
                }
                return BoundaryClassification.UNKNOWN_BLOCKED;
            }).get();
        } catch (Exception e) {
            return BoundaryClassification.UNKNOWN_BLOCKED;
        }
    }

    // ---- sandbox fixture seeding ----

    public void seedPendingSwitch(PendingSwitchSeed seed) throws Exception {
        Objects.requireNonNull(seed, "seed");
        engine.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_pending_switches(business_id, player_uuid, switch_seq, "
                            + "idempotency_key, target_main_jobs_csv, quote_day_key, quote_boot_epoch, "
                            + "accepted_at_ms, expires_at_ms, quoted_minor, tax_policy_version, deployment_id, "
                            + "control_epoch, origin_state_version, expected_main_jobs_version, "
                            + "amount_set_hash, fingerprint_sha256, status) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,'NONE',?,?,?,?,?,?,'PENDING_SEND')")) {
                ps.setString(1, seed.businessId());
                ps.setString(2, seed.playerUuid());
                ps.setLong(3, seed.switchSeq());
                ps.setString(4, seed.idempotencyKey());
                ps.setString(5, seed.targetMainJobsCsv());
                ps.setString(6, seed.quoteDayKey());
                ps.setInt(7, seed.quoteBootEpoch());
                ps.setLong(8, seed.acceptedAtMs());
                ps.setLong(9, seed.expiresAtMs());
                ps.setLong(10, seed.quotedMinor());
                ps.setString(11, seed.deploymentId());
                ps.setLong(12, seed.controlEpoch());
                ps.setLong(13, seed.originStateVersion());
                ps.setLong(14, seed.expectedMainJobsVersion());
                ps.setString(15, seed.amountSetHash());
                ps.setString(16, seed.fingerprintSha256());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void seedPayout(PayoutSeed seed) throws Exception {
        Objects.requireNonNull(seed, "seed");
        engine.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_payout_outbox(business_id, payout_kind, player_uuid, source_event_id, "
                            + "idempotency_key, day_key, accepted_at_ms, tax_policy_version, deployment_id, "
                            + "control_epoch, origin_state_version, gross_minor, net_minor, tax_delta_minor, "
                            + "treasury_minor, burn_minor, amount_set_hash, fingerprint_sha256, status) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING_SEND')")) {
                ps.setString(1, seed.businessId());
                ps.setString(2, seed.payoutKind());
                ps.setString(3, seed.playerUuid());
                ps.setString(4, seed.sourceEventId());
                ps.setString(5, seed.idempotencyKey());
                ps.setString(6, seed.dayKey());
                ps.setLong(7, seed.acceptedAtMs());
                ps.setString(8, seed.taxPolicyVersion());
                ps.setString(9, seed.deploymentId());
                ps.setLong(10, seed.controlEpoch());
                ps.setLong(11, seed.originStateVersion());
                ps.setLong(12, seed.grossMinor());
                ps.setLong(13, seed.netMinor());
                ps.setLong(14, seed.taxDeltaMinor());
                ps.setLong(15, seed.treasuryMinor());
                ps.setLong(16, seed.burnMinor());
                ps.setString(17, seed.amountSetHash());
                ps.setString(18, seed.fingerprintSha256());
                ps.executeUpdate();
            }
            return null;
        });
    }
}
