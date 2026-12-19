package dev.fugu.life.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeDatabaseTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String PLAYER2 = "00000000-0000-4000-8000-000000000002";

    private long queryLong(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : Long.MIN_VALUE;
        }
    }

    @Test
    void createsAll27TablesAnd6TriggersWithPragmas() throws Exception {
        Path file = tempDir.resolve("life.db");
        try (LifeDatabase db = LifeDatabase.open(file)) {
            Connection conn = db.connection();
            Set<String> tables = new HashSet<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            assertEquals(new HashSet<>(LifeDatabase.TABLE_NAMES), tables);
            assertEquals(27, LifeDatabase.TABLE_NAMES.size());
            assertEquals(33, LifeDatabase.SCHEMA_STATEMENTS.size());
            Set<String> triggers = new HashSet<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type='trigger'")) {
                while (rs.next()) {
                    triggers.add(rs.getString(1));
                }
            }
            assertEquals(new HashSet<>(LifeDatabase.TRIGGER_NAMES), triggers);
            assertEquals(1, LifeDatabase.userVersion(conn));
            assertEquals("wal", queryString(conn, "PRAGMA journal_mode"));
            assertEquals(2, queryLong(conn, "PRAGMA synchronous"));
            assertEquals(1, queryLong(conn, "PRAGMA foreign_keys"));
            assertEquals(1, queryLong(conn, "PRAGMA recursive_triggers"));
            assertEquals(5000, queryLong(conn, "PRAGMA busy_timeout"));
            LifeDatabase.requireIntegrityOk(conn);
            assertFalse(db.isClosed());
        }
    }

    private String queryString(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    @Test
    void rejectsUpperUserVersionAndClosedAccess() throws Exception {
        Path file = tempDir.resolve("life.db");
        try (LifeDatabase db = LifeDatabase.open(file)) {
            try (Statement st = db.connection().createStatement()) {
                st.execute("PRAGMA user_version=2");
            }
        }
        assertThrows(SQLException.class, () -> LifeDatabase.open(file));
        Path file2 = tempDir.resolve("life2.db");
        LifeDatabase db = LifeDatabase.open(file2);
        db.close();
        db.close();
        assertTrue(db.isClosed());
        assertThrows(IllegalStateException.class, db::connection);
    }

    @Test
    void businessKeyChecksBlockBadUuidRealAndNullKeys() throws Exception {
        try (LifeDatabase db = LifeDatabase.open(tempDir.resolve("life.db"))) {
            Connection conn = db.connection();
            // uppercase UUID rejected by hex CHECK
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_profiles(player_uuid, updated_at_ms) VALUES('AAAAAAAA-0000-4000-8000-000000000001',1)"));
            // REAL level rejected by typeof CHECK (profile first)
            exec(conn, "INSERT INTO life_profiles(player_uuid, updated_at_ms) VALUES('" + PLAYER + "',1)");
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_job_progress(player_uuid, job_id, level) VALUES('" + PLAYER + "',0,1.5)"));
            // NULL composite PK element rejected (explicit NOT NULL)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_job_progress(player_uuid, job_id) VALUES(NULL,1)"));
            // FK: job progress without profile rejected
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_job_progress(player_uuid, job_id) VALUES('" + PLAYER2 + "',0)"));
            // main-job ordering CHECK
            assertThrows(SQLException.class, () -> exec(conn,
                    "UPDATE life_profiles SET main_job_0=3, main_job_1=3 WHERE player_uuid='" + PLAYER + "'"));
            // audit_id surrogate: NULL insert auto-assigns monotonic ids
            exec(conn, "INSERT INTO life_audit_log(recorded_at_ms, category, business_or_entity_id, "
                    + "reason_code, detail_json) VALUES(1,'S2_DB_ERROR','b1','R','{}')");
            exec(conn, "INSERT INTO life_audit_log(recorded_at_ms, category, business_or_entity_id, "
                    + "reason_code, detail_json) VALUES(2,'S2_DB_ERROR','b2','R','{}')");
            assertEquals(2, queryLong(conn, "SELECT MAX(audit_id) FROM life_audit_log"));
            assertEquals(2, queryLong(conn, "SELECT COUNT(DISTINCT audit_id) FROM life_audit_log"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "UPDATE life_audit_log SET audit_id=NULL WHERE audit_id=1"));
            // tx_attempt_token UUID v4 CHECK (version nibble)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_request_journal(player_uuid, request_id, request_kind, "
                            + "tx_attempt_token, request_fingerprint_sha256, accepted_at_ms, day_key, "
                            + "result_status, result_payload_json) VALUES('" + PLAYER + "','c2s:x','quest_claim',"
                            + "'00000000-0000-1000-8000-000000000001',"
                            + "'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',"
                            + "1,'2026-12-13','OK','{}')"));
        }
    }

    private void exec(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    @Test
    void clockTriggersBlockRegressDeleteAndRegressInsert() throws Exception {
        try (LifeDatabase db = LifeDatabase.open(tempDir.resolve("life.db"))) {
            Connection conn = db.connection();
            LifeDatabase.upsertClock(conn, 1000L, "2026-12-13");
            LifeDatabase.upsertClock(conn, 2000L, "2026-12-13");
            assertEquals(2000L, LifeDatabase.readClock(conn).maxAcceptedAtMs());
            // regressing upsert blocked by trg_life_clock_no_regress
            assertThrows(SQLException.class, () -> LifeDatabase.upsertClock(conn, 1500L, "2026-12-13"));
            // delete blocked
            assertThrows(SQLException.class, () -> exec(conn, "DELETE FROM life_clock_state"));
            // regressing second-row insert blocked by trg_life_clock_no_regress_insert
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_clock_state(singleton_id, max_accepted_at_ms, max_day_key) "
                            + "VALUES(1, 1, '2026-12-12')"));
            // INSERT OR REPLACE regress also blocked (recursive_triggers=ON -> BEFORE DELETE fires;
            // even with triggers off the BEFORE INSERT guard would fire)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT OR REPLACE INTO life_clock_state(singleton_id, max_accepted_at_ms, max_day_key) "
                            + "VALUES(1, 1, '2026-12-12')"));
            assertEquals(2000L, LifeDatabase.readClock(conn).maxAcceptedAtMs());
            assertTrue(LifeDatabase.isClockRegressed(conn, 1999L, "2026-12-13"));
            assertFalse(LifeDatabase.isClockRegressed(conn, 2000L, "2026-12-13"));
        }
    }

    @Test
    void bootEpochsAreMonotonicAppendOnlyAndNeverReused() throws Exception {
        try (LifeDatabase db = LifeDatabase.open(tempDir.resolve("life.db"))) {
            Connection conn = db.connection();
            assertEquals(1, LifeDatabase.allocateBootEpoch(conn, 100L));
            assertEquals(2, LifeDatabase.allocateBootEpoch(conn, 200L));
            assertEquals(3, LifeDatabase.allocateBootEpoch(conn, 300L));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_boot_epochs(boot_epoch, started_at_diag_ms) VALUES(2,400)"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_boot_epochs(boot_epoch, started_at_diag_ms) VALUES(1,400)"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "UPDATE life_boot_epochs SET started_at_diag_ms=999 WHERE boot_epoch=1"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "DELETE FROM life_boot_epochs WHERE boot_epoch=1"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT OR REPLACE INTO life_boot_epochs(boot_epoch, started_at_diag_ms) VALUES(1,400)"));
            assertEquals(3, LifeDatabase.maxBootEpoch(conn));
        }
    }

    @Test
    void questAndAcceptanceChecksEnforceDayShapeAndForeignKeys() throws Exception {
        try (LifeDatabase db = LifeDatabase.open(tempDir.resolve("life.db"))) {
            Connection conn = db.connection();
            String fp = "a".repeat(64);
            // day_key shape: month 13 rejected
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_daily_quest_sets(player_uuid, day_key, quest_def_version, "
                            + "catalog_fingerprint_sha256, tax_policy_version, bonus_target_job) VALUES('"
                            + PLAYER + "','2026-13-01',1,'" + fp + "','v1',0)"));
            exec(conn, "INSERT INTO life_daily_quest_sets(player_uuid, day_key, quest_def_version, "
                    + "catalog_fingerprint_sha256, tax_policy_version, bonus_target_job) VALUES('"
                    + PLAYER + "','2026-12-13',1,'" + fp + "','v1',0)");
            // child without parent rejected (FK)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, job_id, "
                            + "initial_template_id, template_id, goal, reward_minor, reward_xp, status) "
                            + "VALUES('" + PLAYER + "','2026-12-14',0,0,0,'t1','t1',1,0,0,0)"));
            // tier must equal slot
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, job_id, "
                            + "initial_template_id, template_id, goal, reward_minor, reward_xp, status) "
                            + "VALUES('" + PLAYER + "','2026-12-13',0,1,0,'t1','t1',1,0,0,0)"));
            // first discovery without activity parent rejected (FK)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_first_discovery_chunks(player_uuid, world_uuid, chunk_x, chunk_z, "
                            + "canonical_parent_id, discovered_at_ms) VALUES('" + PLAYER + "','"
                            + PLAYER2 + "',0,0,'life:solo:v1:1:1/a',1)"));
        }
    }

    @Test
    void masteryTablesEnforceRankChoiceStatusSlotAndRangeChecks() throws Exception {
        try (LifeDatabase db = LifeDatabase.open(tempDir.resolve("life.db"))) {
            Connection conn = db.connection();
            String hex = "a".repeat(64);
            exec(conn, "INSERT INTO life_profiles(player_uuid, updated_at_ms) VALUES('" + PLAYER + "',1)");
            String week = "'2026-12-07'";
            // valid baseline rows
            exec(conn, "INSERT INTO life_mastery_progress(player_uuid, job_id, mastery_xp, "
                    + "mastery_rank, proof_count, updated_at_ms) VALUES('" + PLAYER + "',0,25000,1,0,1)");
            exec(conn, "INSERT INTO life_mastery_ledger(player_uuid, job_id, entry_kind, source_key, "
                    + "week_key, earned_job_xp, mastery_xp_delta, proof_delta, recorded_at_ms, "
                    + "evidence_sha256) VALUES('" + PLAYER + "',0,'JOB_XP','job_xp:p1'," + week
                    + ",100,100,0,1,'" + hex + "')");
            // rank must equal rankForXp(xp)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_progress(player_uuid, job_id, mastery_xp, mastery_rank, "
                            + "updated_at_ms) VALUES('" + PLAYER + "',1,25000,0,1)"));
            // mastery xp range
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_progress(player_uuid, job_id, mastery_xp, mastery_rank, "
                            + "updated_at_ms) VALUES('" + PLAYER + "',1,250001,10,1)"));
            // FK: mastery row without profile rejected
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_progress(player_uuid, job_id, mastery_xp, mastery_rank, "
                            + "updated_at_ms) VALUES('" + PLAYER2 + "',0,0,0,1)"));
            // ledger: JOB_XP requires earned>=1 and proof_delta=0
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_ledger(player_uuid, job_id, entry_kind, source_key, "
                            + "week_key, earned_job_xp, mastery_xp_delta, proof_delta, recorded_at_ms, "
                            + "evidence_sha256) VALUES('" + PLAYER + "',0,'JOB_XP','job_xp:p2'," + week
                            + ",0,0,0,1,'" + hex + "')"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_ledger(player_uuid, job_id, entry_kind, source_key, "
                            + "week_key, earned_job_xp, mastery_xp_delta, proof_delta, recorded_at_ms, "
                            + "evidence_sha256) VALUES('" + PLAYER + "',0,'WEEKLY_TRIAL','weekly_claim:x:0',"
                            + week + ",5,5000,1,1,'" + hex + "')"));
            // ledger: duplicate source_key rejected (UNIQUE)
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_ledger(player_uuid, job_id, entry_kind, source_key, "
                            + "week_key, earned_job_xp, mastery_xp_delta, proof_delta, recorded_at_ms, "
                            + "evidence_sha256) VALUES('" + PLAYER + "',0,'JOB_XP','job_xp:p1'," + week
                            + ",100,100,0,1,'" + hex + "')"));
            // weekly trials: BOSS_ITEM requires delivered_kind + COMPLETED/CLAIMED + completed_at
            exec(conn, "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                    + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms, claimed_at_ms) "
                    + "VALUES('" + PLAYER + "'," + week + ",0,'BOSS_ITEM','COMPLETED',1,0,1,2,NULL)");
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms) VALUES('"
                            + PLAYER + "'," + week + ",1,'BOSS_ITEM','ACTIVE',1,0,1,NULL)"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms) VALUES('"
                            + PLAYER + "'," + week + ",1,'BOSS_ITEM','COMPLETED',NULL,0,1,2)"));
            // weekly trials: JOB_XP ACTIVE must be <2000 with no completed_at; COMPLETED exactly 2000
            exec(conn, "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                    + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms, claimed_at_ms) "
                    + "VALUES('" + PLAYER + "'," + week + ",1,'JOB_XP','ACTIVE',NULL,1999,1,NULL,NULL)");
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms) VALUES('"
                            + PLAYER + "'," + week + ",2,'JOB_XP','ACTIVE',NULL,2000,1,NULL)"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms) VALUES('"
                            + PLAYER + "'," + week + ",2,'JOB_XP','COMPLETED',NULL,1999,1,2)"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms) VALUES('"
                            + PLAYER + "'," + week + ",2,'JOB_XP','ACTIVE',0,10,1,NULL)"));
            // CLAIMED requires claimed_at_ms
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms, claimed_at_ms) "
                            + "VALUES('" + PLAYER + "'," + week + ",2,'JOB_XP','CLAIMED',NULL,2000,1,2,NULL)"));
            // collection: slot/entry_kind pairing is fixed
            exec(conn, "INSERT INTO life_mastery_collection(player_uuid, job_id, slot, entry_kind, "
                    + "unlocked_at_ms) VALUES('" + PLAYER + "',0,0,'BOSS_POTION',1)");
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_collection(player_uuid, job_id, slot, entry_kind, "
                            + "unlocked_at_ms) VALUES('" + PLAYER + "',0,1,'BOSS_POTION',1)"));
            assertThrows(SQLException.class, () -> exec(conn,
                    "INSERT INTO life_mastery_collection(player_uuid, job_id, slot, entry_kind, "
                            + "unlocked_at_ms) VALUES('" + PLAYER + "',0,5,'WEEKLY_DELIVERY',1)"));
            // existing tables untouched by the new rows
            assertEquals(1, queryLong(conn,
                    "SELECT COUNT(*) FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
        }
    }
}
