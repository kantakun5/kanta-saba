package dev.fugu.life.activity;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.skill.LifeSkillService.BranchOutcome;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;

/**
 * Read-only {@link LifeActivityAcceptanceQuery} over the durable acceptance records (B-302
 * R5-F): answers through the single-writer engine's read path, joining the parent row with its
 * frozen branch reservations and claims, and never writes. A completed lookup with no parent row
 * for the {@code (sourceId, operationId)} pair is {@code NOT_FOUND}; any failure to run the
 * lookup (closed/poisoned engine, SQL error, interruption) is {@code LOOKUP_UNAVAILABLE} so
 * callers keep their reservation instead of treating the activity as unaccepted.
 */
public final class LifeActivityAcceptanceQueryImpl implements LifeActivityAcceptanceQuery {

    private final LifeSingleWriterSqliteEngine engine;

    public LifeActivityAcceptanceQueryImpl(LifeSingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    @Override
    public LookupResult find(String sourceId, String operationId) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(operationId, "operationId");
        try {
            AcceptanceReceipt receipt = engine.read(conn -> findInRead(conn, sourceId, operationId)).get();
            return receipt == null ? LookupResult.notFound() : LookupResult.found(receipt);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return LookupResult.unavailable();
        } catch (Exception failure) {
            return LookupResult.unavailable();
        }
    }

    private AcceptanceReceipt findInRead(Connection conn, String sourceId, String operationId)
            throws SQLException {
        String canon;
        String playerUuid;
        int jobId;
        String actionKey;
        int count;
        String evidenceDigest;
        String acceptedDayKey;
        String parentStatus;
        String frozenCsv;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT canonical_parent_id, player_uuid, job_id, action_key, count, "
                        + "evidence_digest, day_key, parent_status, frozen_eligible_branches_csv "
                        + "FROM life_activity_parents WHERE source_id=? AND operation_id=?")) {
            ps.setString(1, sourceId);
            ps.setString(2, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                canon = rs.getString(1);
                playerUuid = rs.getString(2);
                jobId = rs.getInt(3);
                actionKey = rs.getString(4);
                count = rs.getInt(5);
                evidenceDigest = rs.getString(6);
                acceptedDayKey = rs.getString(7);
                parentStatus = rs.getString(8);
                frozenCsv = rs.getString(9);
            }
        }
        Map<RewardBranch, BranchOutcome> outcomes = new EnumMap<>(RewardBranch.class);
        if (frozenCsv != null && !frozenCsv.isEmpty()) {
            for (String name : frozenCsv.split(",")) {
                RewardBranch branch = RewardBranch.valueOf(name.trim());
                outcomes.put(branch,
                        new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null));
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT reward_branch, result_id FROM life_activity_branch_claims "
                        + "WHERE canonical_parent_id=?")) {
            ps.setString(1, canon);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    RewardBranch branch = RewardBranch.valueOf(rs.getString(1));
                    outcomes.put(branch,
                            new BranchOutcome(branch, BranchState.COMPLETED, rs.getString(2)));
                }
            }
        }
        return new AcceptanceReceipt(canon, sourceId, operationId, UUID.fromString(playerUuid),
                LifeJobKey.fromStableId(jobId), actionKey, count, evidenceDigest, acceptedDayKey,
                parentStatus, outcomes);
    }
}
