package dev.fugu.life.quest;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.OutcomeUnknownException;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.ledger.RequestJournalService;

/**
 * Sandbox quest-slot claim acceptance (spec 3.2.3 + 3.2.1 evaluation order):
 * 0) {@code c2s:} journal idempotency first; 0.5) pure integrity evaluation (corruption →
 * separate quarantine command in this transaction, catalog-unavailable → hold);
 * 0.8) clock-regression gate; then deadline/CAS. A successful claim atomically writes
 * {@code COMPLETED→CLAIMING}, the immutable N1 acceptance row, the PENDING_SEND outbox, the
 * profile state increment, the journal ({@code quest_claim}, incl. {@code bonusReservationId}
 * on the third slot) and the clock watermark. The third acceptance creates the WAITING bonus
 * reservation and immediately runs the common N1 reconciliation in the same transaction.
 */
public final class QuestClaimService {

    public enum Outcome {
        ACCEPTED,
        DUPLICATE_REPLAY,
        REQUEST_ID_CONFLICT,
        QUEST_SET_QUARANTINED,
        CATALOG_UNAVAILABLE,
        CLOCK_REGRESSION_BLOCKED,
        EXPIRED_DAY_ROLLOVER,
        SLOT_NOT_COMPLETED,
        PENDING_UNKNOWN,
        SET_NOT_FOUND,
        MAINTENANCE_BLOCKED,
        INVALID_SLOT,
        STALE_STATE_VERSION,
        STALE_QUEST_DEF_VERSION,
        STALE_QUEST_SLOT_VERSION
    }

    /**
     * Claim verdict. {@code rewardXp} is the claimed slot's frozen
     * {@code reward_xp} (0 unless accepted/replayed); {@code postStateVersion}
     * is the profile {@code state_version} after this claim (-1 when unknown),
     * letting the UI layer answer version checks without a second read.
     */
    public record ClaimResult(Outcome outcome, String payoutBusinessId, String bonusReservationId,
                              long rewardXp, long postStateVersion) {
        public ClaimResult {
            Objects.requireNonNull(outcome, "outcome");
        }

        /** Legacy three-field shape kept for existing callers/tests. */
        public ClaimResult(Outcome outcome, String payoutBusinessId, String bonusReservationId) {
            this(outcome, payoutBusinessId, bonusReservationId, 0L, -1L);
        }
    }

    private final LifeSingleWriterSqliteEngine engine;
    private final LifeClock clock;
    private final QuestSetIntegrityEvaluator.CatalogResolver catalogResolver;
    private final BooleanSupplier maintenance;

    public QuestClaimService(LifeSingleWriterSqliteEngine engine, LifeClock clock,
                             QuestSetIntegrityEvaluator.CatalogResolver catalogResolver,
                             BooleanSupplier maintenance) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.catalogResolver = Objects.requireNonNull(catalogResolver, "catalogResolver");
        this.maintenance = Objects.requireNonNull(maintenance, "maintenance");
    }

    public ClaimResult claimSlot(String playerUuid, String dayKey, int slot, String flk1RequestId) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(flk1RequestId, "flk1RequestId");
        if (slot < 0 || slot > 2) {
            return new ClaimResult(Outcome.INVALID_SLOT, null, null);
        }
        try {
            return engine.execute(conn -> claimInTx(conn, playerUuid, dayKey, slot, flk1RequestId,
                    false, 0L, 1, 0L));
        } catch (OutcomeUnknownException e) {
            // Local commit outcome unknown: never a blind retry permission; the caller must
            // reconcile durable facts (acceptance/outbox may or may not have landed).
            return new ClaimResult(Outcome.PENDING_UNKNOWN, null, null);
        } catch (Exception e) {
            throw new IllegalStateException("quest claim failed: " + e.getMessage(), e);
        }
    }

    /**
     * Version-checked overload (B-245b, FLK1 {@code QUEST_CLAIM}): after the
     * journal/integrity/clock gates it verifies, in fixed order,
     * {@code expectedVersion == profile.state_version}, then
     * {@code questDefVersion == set.quest_def_version}, then
     * {@code targetVersion == slot.quest_slot_version}, then the deadline day
     * and {@code COMPLETED} status, before the same atomic acceptance as
     * {@link #claimSlot}. The journal fingerprint binds day/slot/questDefVersion/
     * targetVersion, so a replay with changed content is a request-id conflict.
     */
    public ClaimResult claimSlotVersioned(String playerUuid, String dayKey, int slot,
                                          String flk1RequestId, long expectedVersion,
                                          int questDefVersion, long targetVersion) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(flk1RequestId, "flk1RequestId");
        if (slot < 0 || slot > 2) {
            return new ClaimResult(Outcome.INVALID_SLOT, null, null);
        }
        try {
            return engine.execute(conn -> claimInTx(conn, playerUuid, dayKey, slot, flk1RequestId,
                    true, expectedVersion, questDefVersion, targetVersion));
        } catch (OutcomeUnknownException e) {
            return new ClaimResult(Outcome.PENDING_UNKNOWN, null, null);
        } catch (Exception e) {
            throw new IllegalStateException("quest claim failed: " + e.getMessage(), e);
        }
    }

    /**
     * In-transaction form of {@link #claimSlotVersioned} for callers that already
     * own the single-writer transaction (the Companion UI service). Must be
     * called on the writer thread inside that caller's transaction; it never
     * submits a nested engine transaction.
     */
    public ClaimResult claimSlotInTx(Connection conn, String playerUuid, String dayKey, int slot,
                                     String flk1RequestId, long expectedVersion,
                                     int questDefVersion, long targetVersion) throws Exception {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(flk1RequestId, "flk1RequestId");
        if (slot < 0 || slot > 2) {
            return new ClaimResult(Outcome.INVALID_SLOT, null, null);
        }
        return claimInTx(conn, playerUuid, dayKey, slot, flk1RequestId,
                true, expectedVersion, questDefVersion, targetVersion);
    }

    private ClaimResult claimInTx(Connection conn, String playerUuid, String dayKey, int slot,
                                  String flk1RequestId, boolean versioned, long expectedVersion,
                                  int questDefVersion, long targetVersion) throws Exception {
        Instant acceptedAt = clock.now();
        long acceptedMs = acceptedAt.toEpochMilli();
        String acceptedDay = LifeClock.dayKey(acceptedAt);
        long diagMs = clock.diagnosticNowMs();
        String prefixed = RequestJournalService.c2sRequestId(flk1RequestId);
        String fingerprint = versioned
                ? LedgerSqlSupport.sha256Hex("quest_claim:v1:" + playerUuid + ":" + dayKey + ":"
                        + slot + ":" + questDefVersion + ":" + targetVersion)
                : LedgerSqlSupport.sha256Hex(
                        "quest_claim:" + playerUuid + ":" + dayKey + ":" + slot);

        // 0) idempotency first.
        RequestJournalService.JournalRow existing =
                RequestJournalService.loadInTx(conn, playerUuid, prefixed);
        RequestJournalService.JournalMatch match =
                RequestJournalService.classify(existing, "quest_claim", fingerprint);
        if (match == RequestJournalService.JournalMatch.MATCH) {
            String payout = QuestPayloadJson.extractString(existing.resultPayloadJson(), "payoutBusinessId");
            String bonus = QuestPayloadJson.extractString(existing.resultPayloadJson(), "bonusReservationId");
            Long replayReward = QuestPayloadJson.extractLong(existing.resultPayloadJson(), "rewardXp");
            long replayPost = existing.postStateVersion() != null
                    ? existing.postStateVersion().longValue()
                    : profileStateVersion(conn, playerUuid);
            return new ClaimResult(Outcome.DUPLICATE_REPLAY, payout, bonus,
                    replayReward == null ? 0L : replayReward.longValue(), replayPost);
        }
        if (match == RequestJournalService.JournalMatch.CONFLICT) {
            LedgerSqlSupport.insertAudit(conn, "S3_REQUEST_ID_CONFLICT", prefixed, playerUuid,
                    "REQUEST_ID_CONFLICT", "{}", diagMs);
            return new ClaimResult(Outcome.REQUEST_ID_CONFLICT, null, null, 0L,
                    profileStateVersion(conn, playerUuid));
        }

        QuestSetRepository.Snapshot snapshot = QuestSetRepository.loadSnapshotInTx(conn, playerUuid, dayKey);
        if (snapshot == null) {
            return new ClaimResult(Outcome.SET_NOT_FOUND, null, null, 0L,
                    profileStateVersion(conn, playerUuid));
        }
        long snapshotStateVersion = snapshot.set().stateVersion();
        // 0.5) pure integrity evaluation; quarantine is a separate command.
        QuestSetIntegrityEvaluator.Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                snapshot.set(), snapshot.slots(), snapshot.qgenJournal(), snapshot.rerollJournals(),
                catalogResolver);
        switch (evaluation.status()) {
            case ALREADY_QUARANTINED -> {
                return new ClaimResult(Outcome.QUEST_SET_QUARANTINED, null, null, 0L,
                        snapshotStateVersion);
            }
            case CATALOG_UNAVAILABLE_INDETERMINATE -> {
                return new ClaimResult(Outcome.CATALOG_UNAVAILABLE, null, null, 0L,
                        snapshotStateVersion);
            }
            case CORRUPT_CONFIRMED -> {
                QuestSetRepository.quarantineInTx(conn, playerUuid, dayKey,
                        snapshot.set().questDefVersion(), snapshot.set().catalogFingerprintSha256(),
                        snapshot.set().stateVersion(),
                        String.join(",", evaluation.corruptionReasons()), diagMs);
                return new ClaimResult(Outcome.QUEST_SET_QUARANTINED, null, null, 0L,
                        snapshotStateVersion);
            }
            case VALID -> {
                // proceed
            }
        }
        // 0.8) clock regression gate.
        if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
            return new ClaimResult(Outcome.CLOCK_REGRESSION_BLOCKED, null, null, 0L,
                    snapshotStateVersion);
        }
        if (maintenance.getAsBoolean()) {
            return new ClaimResult(Outcome.MAINTENANCE_BLOCKED, null, null, 0L,
                    snapshotStateVersion);
        }
        QuestSetIntegrityEvaluator.SlotRow slotRow = null;
        for (QuestSetIntegrityEvaluator.SlotRow candidate : snapshot.slots()) {
            if (candidate.slot() == slot) {
                slotRow = candidate;
            }
        }
        if (versioned) {
            // Fixed version order (B-245b): state -> quest-def -> slot target,
            // then deadline day, then COMPLETED status.
            if (slotRow == null) {
                return new ClaimResult(Outcome.SLOT_NOT_COMPLETED, null, null, 0L,
                        snapshotStateVersion);
            }
            if (expectedVersion != snapshotStateVersion) {
                return new ClaimResult(Outcome.STALE_STATE_VERSION, null, null, 0L,
                        snapshotStateVersion);
            }
            if (questDefVersion != snapshot.set().questDefVersion()) {
                return new ClaimResult(Outcome.STALE_QUEST_DEF_VERSION, null, null, 0L,
                        snapshotStateVersion);
            }
            if (targetVersion != slotRow.questSlotVersion()) {
                return new ClaimResult(Outcome.STALE_QUEST_SLOT_VERSION, null, null, 0L,
                        snapshotStateVersion);
            }
            if (!acceptedDay.equals(dayKey)) {
                return new ClaimResult(Outcome.EXPIRED_DAY_ROLLOVER, null, null, 0L,
                        snapshotStateVersion);
            }
            if (slotRow.status() != QuestSlotStatus.COMPLETED.code()) {
                return new ClaimResult(Outcome.SLOT_NOT_COMPLETED, null, null, 0L,
                        snapshotStateVersion);
            }
        } else {
            if (!acceptedDay.equals(dayKey)) {
                return new ClaimResult(Outcome.EXPIRED_DAY_ROLLOVER, null, null, 0L,
                        snapshotStateVersion);
            }
            if (slotRow == null || slotRow.status() != QuestSlotStatus.COMPLETED.code()) {
                return new ClaimResult(Outcome.SLOT_NOT_COMPLETED, null, null, 0L,
                        snapshotStateVersion);
            }
        }
        ensureProfile(conn, playerUuid, acceptedMs);
        long stateBefore = profileStateVersion(conn, playerUuid);
        int updated;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_daily_quests SET status=?, quest_slot_version=quest_slot_version+1 "
                        + "WHERE player_uuid=? AND day_key=? AND slot=? AND status=? "
                        + "AND quest_slot_version=?")) {
            ps.setInt(1, QuestSlotStatus.CLAIMING.code());
            ps.setString(2, playerUuid);
            ps.setString(3, dayKey);
            ps.setInt(4, slot);
            ps.setInt(5, QuestSlotStatus.COMPLETED.code());
            ps.setLong(6, slotRow.questSlotVersion());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            // Snapshot showed COMPLETED but the version-bound CAS lost: the slot changed under
            // the snapshot, so the outcome is unknown/stale rather than a proven not-completed.
            return new ClaimResult(Outcome.PENDING_UNKNOWN, null, null, 0L, stateBefore);
        }
        String payoutBusinessId = "life_quest:" + dayKey + ":" + playerUuid + ":" + slot;
        long grossBefore = grossBeforeDay(conn, playerUuid, dayKey);
        LifePayoutCalculator.TaxBreakdown tax =
                LifePayoutCalculator.applyTax(grossBefore, slotRow.rewardMinor());
        String amountHash = LedgerSqlSupport.sha256Hex(payoutBusinessId + ":" + tax.grossMinor()
                + ":" + tax.netMinor() + ":" + tax.taxDeltaMinor() + ":" + tax.treasuryMinor()
                + ":" + tax.burnMinor());
        String fingerprintHash = LedgerSqlSupport.sha256Hex(amountHash + ":" + playerUuid + ":LIFE_QUEST");
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_payout_outbox(business_id, payout_kind, player_uuid, source_event_id, "
                        + "idempotency_key, day_key, accepted_at_ms, tax_policy_version, deployment_id, "
                        + "control_epoch, origin_state_version, gross_minor, net_minor, tax_delta_minor, "
                        + "treasury_minor, burn_minor, amount_set_hash, fingerprint_sha256, status) "
                        + "VALUES(?, 'LIFE_QUEST', ?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, "
                        + "'PENDING_SEND')")) {
            ps.setString(1, payoutBusinessId);
            ps.setString(2, playerUuid);
            ps.setString(3, payoutBusinessId);
            ps.setString(4, payoutBusinessId);
            ps.setString(5, dayKey);
            ps.setLong(6, acceptedMs);
            ps.setString(7, snapshot.set().taxPolicyVersion());
            ps.setString(8, LedgerSqlSupport.SANDBOX_DEPLOYMENT_ID);
            ps.setLong(9, LedgerSqlSupport.SANDBOX_CONTROL_EPOCH);
            ps.setLong(10, stateBefore);
            ps.setLong(11, tax.grossMinor());
            ps.setLong(12, tax.netMinor());
            ps.setLong(13, tax.taxDeltaMinor());
            ps.setLong(14, tax.treasuryMinor());
            ps.setLong(15, tax.burnMinor());
            ps.setString(16, amountHash);
            ps.setString(17, fingerprintHash);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_quest_claim_acceptances(player_uuid, day_key, slot, "
                        + "quest_def_version, template_id, quest_slot_version, claim_request_id, "
                        + "payout_business_id, accepted_at_ms, tax_policy_version, bonus_target_job) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            ps.setInt(3, slot);
            ps.setInt(4, snapshot.set().questDefVersion());
            ps.setString(5, slotRow.templateId());
            ps.setLong(6, slotRow.questSlotVersion() + 1);
            ps.setString(7, prefixed);
            ps.setString(8, payoutBusinessId);
            ps.setLong(9, acceptedMs);
            ps.setString(10, snapshot.set().taxPolicyVersion());
            ps.setInt(11, snapshot.set().bonusTargetJob());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_profiles SET state_version=state_version+1, updated_at_ms=? "
                        + "WHERE player_uuid=?")) {
            ps.setLong(1, acceptedMs);
            ps.setString(2, playerUuid);
            ps.executeUpdate();
        }
        String bonusReservationId = null;
        long acceptanceCount;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_quest_claim_acceptances WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                acceptanceCount = rs.next() ? rs.getLong(1) : 0L;
            }
        }
        if (acceptanceCount == 3) {
            QuestBonusReconciler.createReservationIfCompleteInTx(
                    conn, playerUuid, dayKey, slot, acceptedMs);
            QuestBonusReconciler.reconcileInTx(conn, playerUuid, dayKey, true, diagMs);
            bonusReservationId = QuestBonusReconciler.bonusBusinessId(playerUuid, dayKey);
        }
        String payload = "{\"dayKey\":\"" + QuestPayloadJson.escape(dayKey)
                + "\",\"slot\":" + slot
                + ",\"payoutBusinessId\":\"" + QuestPayloadJson.escape(payoutBusinessId)
                + "\",\"bonusReservationId\":"
                + (bonusReservationId == null ? "null" : "\"" + QuestPayloadJson.escape(bonusReservationId) + "\"")
                + (versioned
                        ? ",\"outcome\":1,\"reasonCode\":\"OK\",\"postVersion\":" + (stateBefore + 1)
                                + ",\"rewardXp\":" + slotRow.rewardXp()
                        : "")
                + "}";
        RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                playerUuid, prefixed, "quest_claim", LedgerSqlSupport.newTxAttemptToken(),
                fingerprint, stateBefore, stateBefore + 1, acceptedMs, dayKey, "ACCEPTED", payload));
        LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
        return new ClaimResult(Outcome.ACCEPTED, payoutBusinessId, bonusReservationId,
                slotRow.rewardXp(), stateBefore + 1);
    }

    private static void ensureProfile(Connection conn, String playerUuid, long acceptedMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_profiles(player_uuid, state_version, main_jobs_version, "
                        + "payout_carry_rem, updated_at_ms) VALUES(?,0,0,0,?)")) {
            ps.setString(1, playerUuid);
            ps.setLong(2, acceptedMs);
            ps.executeUpdate();
        }
    }

    private static long profileStateVersion(Connection conn, String playerUuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT state_version FROM life_profiles WHERE player_uuid=?")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static long grossBeforeDay(Connection conn, String playerUuid, String dayKey)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(SUM(gross_minor),0) FROM life_payout_outbox "
                        + "WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }
}
