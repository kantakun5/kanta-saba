package dev.fugu.core.reward;

import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite state for daily challenges (D-033). */
public final class DailyChallengeCore {
    public static final String SLOT_SHARED = "shared";
    public static final String SLOT_PERSONAL0 = "personal0";
    public static final String SLOT_PERSONAL1 = "personal1";
    public static final String CLAIM_BONUS = "bonus_all3";

    private final SingleWriterSqliteEngine engine;

    public DailyChallengeCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    public void ensureAssignments(
            String periodId,
            String playerId,
            String secret,
            Instant nowUtc) {
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(nowUtc, "nowUtc");
        engine.submitAndJoin(
                () -> {
                    ensureAssignmentsLocked(periodId, playerId, secret, nowUtc);
                    return null;
                });
    }

    public PlayerDay loadDay(String periodId, String playerId) {
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        return engine.submitAndJoin(() -> loadDayLocked(periodId, playerId));
    }

    /** Returns new progress after increment (capped at target). */
    public ProgressRow addProgress(
            String periodId, String playerId, String slot, int delta, int targetN, Instant nowUtc) {
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(nowUtc, "nowUtc");
        if (delta <= 0) {
            return loadProgress(periodId, playerId, slot).orElse(ProgressRow.empty(periodId, playerId, slot));
        }
        return engine.submitAndJoin(
                () -> addProgressLocked(periodId, playerId, slot, delta, targetN, nowUtc));
    }

    /** Absolute write used by the in-memory day cache (no read-back each objective). */
    public ProgressRow setProgress(
            String periodId,
            String playerId,
            String slot,
            int progress,
            int targetN,
            Instant nowUtc) {
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(nowUtc, "nowUtc");
        int capped = Math.max(0, Math.min(targetN, progress));
        String completed = capped >= targetN ? nowUtc.toString() : null;
        engine.submitAndJoin(
                () -> {
                    upsertProgressLocked(periodId, playerId, slot, capped, completed);
                    return null;
                });
        return new ProgressRow(periodId, playerId, slot, capped, completed);
    }

    public Optional<ProgressRow> loadProgress(String periodId, String playerId, String slot) {
        return engine.submitAndJoin(() -> loadProgressLocked(periodId, playerId, slot));
    }

    public boolean isClaimed(String periodId, String playerId, String claimKey) {
        return engine.submitAndJoin(() -> isClaimedLocked(periodId, playerId, claimKey));
    }

    /** Insert claim row; returns false if already claimed. */
    public boolean tryRecordClaim(
            String periodId, String playerId, String claimKey, String idempotencyKey, Instant nowUtc) {
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(claimKey, "claimKey");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(nowUtc, "nowUtc");
        return engine.submitAndJoin(
                () -> tryRecordClaimLocked(periodId, playerId, claimKey, idempotencyKey, nowUtc));
    }

    /** OP smoke: set progress to target and mark completed. */
    public void smokeComplete(
            String periodId, String playerId, String slot, int targetN, Instant nowUtc) {
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(nowUtc, "nowUtc");
        engine.submitAndJoin(
                () -> {
                    upsertProgressLocked(
                            periodId, playerId, slot, targetN, nowUtc.toString());
                    return null;
                });
    }

    private void ensureAssignmentsLocked(
            String periodId, String playerId, String secret, Instant nowUtc) throws Exception {
        Connection c = engine.connection();
        String at = nowUtc.toString();
        DailyChallengeAssignment.ObjectiveDef shared = DailyChallengeAssignment.shared();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT OR IGNORE INTO daily_shared_assignment(
                          period_id, objective_key, target_n, assigned_at_utc)
                        VALUES (?, ?, ?, ?)
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, shared.key());
            ps.setInt(3, shared.targetN());
            ps.setString(4, at);
            ps.executeUpdate();
        }
        for (int slot = 0; slot <= 1; slot++) {
            DailyChallengeAssignment.ObjectiveDef def =
                    DailyChallengeAssignment.personal(secret, periodId, playerId, slot);
            try (PreparedStatement ps =
                    c.prepareStatement(
                            """
                            INSERT OR IGNORE INTO daily_personal_assignment(
                              period_id, player_id, slot_index, objective_key, target_n, assigned_at_utc)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """)) {
                ps.setString(1, periodId);
                ps.setString(2, playerId);
                ps.setInt(3, slot);
                ps.setString(4, def.key());
                ps.setInt(5, def.targetN());
                ps.setString(6, at);
                ps.executeUpdate();
            }
        }
        for (String slot : List.of(SLOT_SHARED, SLOT_PERSONAL0, SLOT_PERSONAL1)) {
            try (PreparedStatement ps =
                    c.prepareStatement(
                            """
                            INSERT OR IGNORE INTO daily_progress(
                              period_id, player_id, slot, progress, completed_at_utc)
                            VALUES (?, ?, ?, 0, NULL)
                            """)) {
                ps.setString(1, periodId);
                ps.setString(2, playerId);
                ps.setString(3, slot);
                ps.executeUpdate();
            }
        }
    }

    private PlayerDay loadDayLocked(String periodId, String playerId) throws Exception {
        Connection c = engine.connection();
        AssignmentRow shared;
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT objective_key, target_n FROM daily_shared_assignment
                        WHERE period_id = ?
                        """)) {
            ps.setString(1, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("missing shared assignment for " + periodId);
                }
                shared = new AssignmentRow(SLOT_SHARED, rs.getString(1), rs.getInt(2));
            }
        }
        List<AssignmentRow> personal = new ArrayList<>(2);
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT slot_index, objective_key, target_n FROM daily_personal_assignment
                        WHERE period_id = ? AND player_id = ?
                        ORDER BY slot_index
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int idx = rs.getInt(1);
                    String slot = idx == 0 ? SLOT_PERSONAL0 : SLOT_PERSONAL1;
                    personal.add(new AssignmentRow(slot, rs.getString(2), rs.getInt(3)));
                }
            }
        }
        if (personal.size() != 2) {
            throw new IllegalStateException(
                    "missing personal assignments for " + periodId + "/" + playerId);
        }
        ProgressRow pShared =
                loadProgressLocked(periodId, playerId, SLOT_SHARED)
                        .orElse(ProgressRow.empty(periodId, playerId, SLOT_SHARED));
        ProgressRow p0 =
                loadProgressLocked(periodId, playerId, SLOT_PERSONAL0)
                        .orElse(ProgressRow.empty(periodId, playerId, SLOT_PERSONAL0));
        ProgressRow p1 =
                loadProgressLocked(periodId, playerId, SLOT_PERSONAL1)
                        .orElse(ProgressRow.empty(periodId, playerId, SLOT_PERSONAL1));
        boolean cShared = isClaimedLocked(periodId, playerId, SLOT_SHARED);
        boolean c0 = isClaimedLocked(periodId, playerId, SLOT_PERSONAL0);
        boolean c1 = isClaimedLocked(periodId, playerId, SLOT_PERSONAL1);
        boolean cBonus = isClaimedLocked(periodId, playerId, CLAIM_BONUS);
        return new PlayerDay(periodId, playerId, shared, personal.get(0), personal.get(1), pShared, p0, p1, cShared, c0, c1, cBonus);
    }

    private ProgressRow addProgressLocked(
            String periodId, String playerId, String slot, int delta, int targetN, Instant nowUtc)
            throws Exception {
        ProgressRow current =
                loadProgressLocked(periodId, playerId, slot)
                        .orElse(ProgressRow.empty(periodId, playerId, slot));
        if (current.completedAtUtc() != null || delta <= 0) {
            return current;
        }
        int next = (int) Math.min((long) targetN, Math.max(0L, (long) current.progress() + (long) delta));
        String completed = next >= targetN ? nowUtc.toString() : null;
        upsertProgressLocked(periodId, playerId, slot, next, completed);
        return new ProgressRow(periodId, playerId, slot, next, completed);
    }

    private void upsertProgressLocked(
            String periodId, String playerId, String slot, int progress, String completedAtUtc)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO daily_progress(
                          period_id, player_id, slot, progress, completed_at_utc)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT(period_id, player_id, slot) DO UPDATE SET
                          progress = excluded.progress,
                          completed_at_utc = COALESCE(
                            daily_progress.completed_at_utc, excluded.completed_at_utc)
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            ps.setString(3, slot);
            ps.setInt(4, progress);
            ps.setString(5, completedAtUtc);
            ps.executeUpdate();
        }
    }

    private Optional<ProgressRow> loadProgressLocked(String periodId, String playerId, String slot)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT progress, completed_at_utc FROM daily_progress
                        WHERE period_id = ? AND player_id = ? AND slot = ?
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            ps.setString(3, slot);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new ProgressRow(
                                periodId, playerId, slot, rs.getInt(1), rs.getString(2)));
            }
        }
    }

    private boolean isClaimedLocked(String periodId, String playerId, String claimKey)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT 1 FROM daily_claims
                        WHERE period_id = ? AND player_id = ? AND claim_key = ?
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            ps.setString(3, claimKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean tryRecordClaimLocked(
            String periodId,
            String playerId,
            String claimKey,
            String idempotencyKey,
            Instant nowUtc)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT OR IGNORE INTO daily_claims(
                          period_id, player_id, claim_key, idempotency_key, claimed_at_utc)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
            ps.setString(1, periodId);
            ps.setString(2, playerId);
            ps.setString(3, claimKey);
            ps.setString(4, idempotencyKey);
            ps.setString(5, nowUtc.toString());
            return ps.executeUpdate() == 1;
        }
    }

    public record AssignmentRow(String slot, String objectiveKey, int targetN) {}

    public record ProgressRow(
            String periodId, String playerId, String slot, int progress, String completedAtUtc) {
        static ProgressRow empty(String periodId, String playerId, String slot) {
            return new ProgressRow(periodId, playerId, slot, 0, null);
        }

        public boolean completed() {
            return completedAtUtc != null;
        }
    }

    public record PlayerDay(
            String periodId,
            String playerId,
            AssignmentRow shared,
            AssignmentRow personal0,
            AssignmentRow personal1,
            ProgressRow progressShared,
            ProgressRow progress0,
            ProgressRow progress1,
            boolean claimedShared,
            boolean claimedPersonal0,
            boolean claimedPersonal1,
            boolean claimedBonus) {
        public boolean allCompleted() {
            return progressShared.completed()
                    && progress0.completed()
                    && progress1.completed();
        }
    }
}
