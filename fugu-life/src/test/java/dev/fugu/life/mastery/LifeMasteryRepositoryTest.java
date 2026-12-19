package dev.fugu.life.mastery;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import dev.fugu.life.db.LifeDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-283: mastery ledger idempotency, cap clamp, weekly progress and claim grants. */
class LifeMasteryRepositoryTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String PLAYER2 = "00000000-0000-4000-8000-000000000002";
    private static final String WEEK = "2026-12-07";
    private static final long NOW = 1_769_000_000_000L;

    private LifeDatabase db;
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        db = LifeDatabase.open(tempDir.resolve("life.db"));
        conn = db.connection();
        exec("INSERT INTO life_profiles(player_uuid, updated_at_ms) VALUES('" + PLAYER + "',1)");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (db != null) {
            db.close();
        }
    }

    private void exec(String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    private long queryLong(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    private String queryString(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private void insertTrial(int jobId, String choice, String status, Integer deliveredKind,
                             int progress, Long completedAtMs) throws SQLException {
        insertTrialFor(PLAYER, jobId, choice, status, deliveredKind, progress, completedAtMs);
    }

    private void insertTrialFor(String playerUuid, int jobId, String choice, String status,
                                Integer deliveredKind, int progress, Long completedAtMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                        + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms, claimed_at_ms) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,NULL)")) {
            ps.setString(1, playerUuid);
            ps.setString(2, WEEK);
            ps.setInt(3, jobId);
            ps.setString(4, choice);
            ps.setString(5, status);
            if (deliveredKind == null) {
                ps.setNull(6, java.sql.Types.INTEGER);
            } else {
                ps.setInt(6, deliveredKind.intValue());
            }
            ps.setInt(7, progress);
            ps.setLong(8, NOW);
            if (completedAtMs == null) {
                ps.setNull(9, java.sql.Types.INTEGER);
            } else {
                ps.setLong(9, completedAtMs.longValue());
            }
            ps.executeUpdate();
        }
    }

    @Test
    void creditAccumulatesClampsAtCapIsIdempotentAndAlwaysRecordsLedger() throws Exception {
        LifeMasteryRepository.MasteryState first = LifeMasteryRepository.creditJobXp(
                conn, PLAYER, 0, 30_000L, WEEK, "parent-a", NOW);
        assertEquals(30_000L, first.masteryXp());
        assertEquals(1, first.rank());

        // Same canonical parent again: no progress change, no second ledger row.
        LifeMasteryRepository.MasteryState replay = LifeMasteryRepository.creditJobXp(
                conn, PLAYER, 0, 30_000L, WEEK, "parent-a", NOW);
        assertEquals(30_000L, replay.masteryXp());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger WHERE player_uuid='"
                + PLAYER + "'"));

        // Crossing the cap: progress clamps at 250000/rank10, ledger keeps full earned.
        LifeMasteryRepository.MasteryState capped = LifeMasteryRepository.creditJobXp(
                conn, PLAYER, 0, 300_000L, WEEK, "parent-b", NOW);
        assertEquals(250_000L, capped.masteryXp());
        assertEquals(10, capped.rank());
        assertEquals(300_000L, queryLong("SELECT earned_job_xp FROM life_mastery_ledger "
                + "WHERE source_key='job_xp:parent-b'"));
        assertEquals(220_000L, queryLong("SELECT mastery_xp_delta FROM life_mastery_ledger "
                + "WHERE source_key='job_xp:parent-b'"));

        // Past the cap: delta 0 but the earned amount is still ledgered for weekly progress.
        LifeMasteryRepository.creditJobXp(conn, PLAYER, 0, 5_000L, WEEK, "parent-c", NOW);
        assertEquals(0L, queryLong("SELECT mastery_xp_delta FROM life_mastery_ledger "
                + "WHERE source_key='job_xp:parent-c'"));
        assertEquals(5_000L, queryLong("SELECT earned_job_xp FROM life_mastery_ledger "
                + "WHERE source_key='job_xp:parent-c'"));
        assertEquals("JOB_XP", queryString("SELECT entry_kind FROM life_mastery_ledger "
                + "WHERE source_key='job_xp:parent-c'"));
        assertEquals(335_000L, LifeMasteryRepository.weekJobXp(conn, PLAYER, 0, WEEK));
        assertEquals(0L, LifeMasteryRepository.weekJobXp(conn, PLAYER, 1, WEEK));

        // Ledger evidence is a deterministic hex64.
        String evidence = queryString("SELECT evidence_sha256 FROM life_mastery_ledger "
                + "WHERE source_key='job_xp:parent-a'");
        assertEquals(64, evidence.length());
        assertEquals(evidence, LifeMasteryRepository.evidenceSha256(
                "job_xp:v1:" + PLAYER + ":0:job_xp:parent-a:30000:30000:" + WEEK + ":" + NOW));

        // Zero/negative credit is a no-op.
        LifeMasteryRepository.creditJobXp(conn, PLAYER, 0, 0L, WEEK, "parent-zero", NOW);
        assertEquals(3L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger WHERE player_uuid='"
                + PLAYER + "'"));
    }

    @Test
    void creditRefreshesActiveJobXpTrialAndUnlocksM8Collection() throws Exception {
        insertTrial(1, "JOB_XP", "ACTIVE", null, 0, null);
        LifeMasteryRepository.creditJobXp(conn, PLAYER, 1, 1_200L, WEEK, "parent-jobxp-1", NOW);
        LifeMasteryRepository.TrialRow active = LifeMasteryRepository.loadTrial(
                conn, PLAYER, WEEK, 1);
        assertEquals("ACTIVE", active.status());
        assertEquals(1_200, active.progressXp());

        LifeMasteryRepository.creditJobXp(conn, PLAYER, 1, 200_000L, WEEK, "parent-jobxp-2", NOW);
        LifeMasteryRepository.TrialRow completed = LifeMasteryRepository.loadTrial(
                conn, PLAYER, WEEK, 1);
        assertEquals("COMPLETED", completed.status());
        assertEquals(2_000, completed.progressXp());
        assertEquals(Long.valueOf(NOW), completed.completedAtMs());
        // Rank 8 (201200 xp) unlocks the M8 collection slot 3.
        int[] masks = LifeMasteryRepository.loadCollectionMasks(conn, PLAYER);
        assertEquals(1 << 3, masks[1]);
        assertEquals(0, masks[0]);
    }

    @Test
    void weeklyClaimGrants5000ProofAndSlot4Once() throws Exception {
        LifeMasteryRepository.adminSetMasteryXp(conn, PLAYER, 0, 248_000L, NOW);
        insertTrial(0, "BOSS_ITEM", "COMPLETED", 0, 0, NOW);
        insertTrial(2, "JOB_XP", "ACTIVE", null, 100, null);

        assertTrue(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER, 0, WEEK, NOW));
        LifeMasteryRepository.MasteryState claimed = LifeMasteryRepository.masteryRowOrZero(
                conn, PLAYER, 0);
        assertEquals(250_000L, claimed.masteryXp());
        assertEquals(10, claimed.rank());
        assertEquals(1, claimed.proofCount());
        // Ledger: WEEKLY_TRIAL, earned 0, clamped delta 2000, proof_delta 1.
        assertEquals(2_000L, queryLong("SELECT mastery_xp_delta FROM life_mastery_ledger "
                + "WHERE source_key='weekly_claim:" + PLAYER + ":" + WEEK + ":0'"));
        assertEquals(0L, queryLong("SELECT earned_job_xp FROM life_mastery_ledger "
                + "WHERE source_key='weekly_claim:" + PLAYER + ":" + WEEK + ":0'"));
        assertEquals(1L, queryLong("SELECT proof_delta FROM life_mastery_ledger "
                + "WHERE source_key='weekly_claim:" + PLAYER + ":" + WEEK + ":0'"));
        LifeMasteryRepository.TrialRow trial = LifeMasteryRepository.loadTrial(conn, PLAYER, WEEK, 0);
        assertEquals("CLAIMED", trial.status());
        assertEquals(Long.valueOf(NOW), trial.claimedAtMs());
        int[] masks = LifeMasteryRepository.loadCollectionMasks(conn, PLAYER);
        assertEquals((1 << 3) | (1 << 4), masks[0]);

        // Second claim and claims on non-completed/missing trials write nothing.
        assertFalse(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER, 0, WEEK, NOW));
        assertFalse(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER, 2, WEEK, NOW));
        assertFalse(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER, 3, WEEK, NOW));
        assertEquals(1, LifeMasteryRepository.masteryRowOrZero(conn, PLAYER, 0).proofCount());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger "
                + "WHERE entry_kind='WEEKLY_TRIAL'"));
    }

    @Test
    void twoPlayersCanEachClaimSameWeekAndJob() throws Exception {
        // Regression (patrol P0): the weekly-claim ledger source_key includes the
        // player, so the second player in the same week/job is not locked out.
        exec("INSERT INTO life_profiles(player_uuid, updated_at_ms) VALUES('" + PLAYER2 + "',1)");
        LifeMasteryRepository.adminSetMasteryXp(conn, PLAYER, 0, 248_000L, NOW);
        LifeMasteryRepository.adminSetMasteryXp(conn, PLAYER2, 0, 1_000L, NOW);
        insertTrialFor(PLAYER, 0, "BOSS_ITEM", "COMPLETED", 0, 0, NOW);
        insertTrialFor(PLAYER2, 0, "BOSS_ITEM", "COMPLETED", 0, 0, NOW);

        assertTrue(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER, 0, WEEK, NOW));
        assertTrue(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER2, 0, WEEK, NOW));

        LifeMasteryRepository.MasteryState first = LifeMasteryRepository.masteryRowOrZero(
                conn, PLAYER, 0);
        LifeMasteryRepository.MasteryState second = LifeMasteryRepository.masteryRowOrZero(
                conn, PLAYER2, 0);
        assertEquals(250_000L, first.masteryXp());
        assertEquals(1, first.proofCount());
        assertEquals(6_000L, second.masteryXp());
        assertEquals(1, second.proofCount());

        assertEquals(2L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger "
                + "WHERE entry_kind='WEEKLY_TRIAL'"));
        assertEquals(2_000L, queryLong("SELECT mastery_xp_delta FROM life_mastery_ledger "
                + "WHERE source_key='weekly_claim:" + PLAYER + ":" + WEEK + ":0'"));
        assertEquals(5_000L, queryLong("SELECT mastery_xp_delta FROM life_mastery_ledger "
                + "WHERE source_key='weekly_claim:" + PLAYER2 + ":" + WEEK + ":0'"));
        assertEquals(1 << 4, LifeMasteryRepository.loadCollectionMasks(conn, PLAYER2)[0]
                & (1 << 4));
        assertTrue(LifeMasteryRepository.loadCollectionMasks(conn, PLAYER)[0] >> 4 == 1);
        assertEquals("CLAIMED", LifeMasteryRepository.loadTrial(conn, PLAYER, WEEK, 0).status());
        assertEquals("CLAIMED", LifeMasteryRepository.loadTrial(conn, PLAYER2, WEEK, 0).status());

        assertFalse(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER, 0, WEEK, NOW));
        assertFalse(LifeMasteryRepository.applyWeeklyClaim(conn, PLAYER2, 0, WEEK, NOW));
    }

    @Test
    void adminSeedGrantAndResetTouchOnlyTheFourNewTables() throws Exception {
        LifeMasteryRepository.MasteryState seeded = LifeMasteryRepository.adminSetMasteryXp(
                conn, PLAYER, 3, 200_000L, NOW);
        assertEquals(8, seeded.rank());
        assertArrayEquals(new int[] {0, 0, 0, 1 << 3, 0, 0, 0},
                LifeMasteryRepository.loadCollectionMasks(conn, PLAYER));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger"));

        LifeMasteryRepository.adminGrantXp(conn, PLAYER, 3, 3_000L, WEEK, NOW);
        assertEquals(203_000L, LifeMasteryRepository.masteryRowOrZero(conn, PLAYER, 3).masteryXp());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger "
                + "WHERE entry_kind='JOB_XP' AND earned_job_xp=3000"));
        assertTrue(queryString("SELECT source_key FROM life_mastery_ledger")
                .startsWith("admin_grant:" + PLAYER + ":"));
        assertEquals(1, LifeMasteryRepository.loadMasteryRows(conn, PLAYER).size());

        // Existing tables keep their rows; reset removes only the new-table rows.
        exec("INSERT INTO life_job_progress(player_uuid, job_id) VALUES('" + PLAYER + "',3)");
        LifeMasteryRepository.adminResetPlayer(conn, PLAYER);
        for (String table : new String[] {"life_mastery_progress", "life_mastery_ledger",
                "life_weekly_trials", "life_mastery_collection"}) {
            assertEquals(0L, queryLong("SELECT COUNT(*) FROM " + table
                    + " WHERE player_uuid='" + PLAYER + "'"), table);
        }
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "'"));
    }
}
