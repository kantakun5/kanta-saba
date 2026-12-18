package dev.fugu.life.quest;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;

/**
 * DB access for daily quest sets (spec 3.2.3 S6): snapshot loading for the pure evaluator
 * and the separate, CAS-bound local quarantine command. Quarantine binds the exact
 * {@code (player, day, quest_def_version, catalog_fingerprint, profile state_version)}
 * snapshot; a stale snapshot updates zero rows and writes no audit.
 */
public final class QuestSetRepository {

    public record Snapshot(
            QuestSetIntegrityEvaluator.SetRow set,
            List<QuestSetIntegrityEvaluator.SlotRow> slots,
            QuestSetIntegrityEvaluator.JournalSnapshot qgenJournal,
            List<QuestSetIntegrityEvaluator.JournalSnapshot> rerollJournals) {
    }

    private QuestSetRepository() {
    }

    public static QuestSetIntegrityEvaluator.SetRow loadSetRowInTx(
            Connection conn, String playerUuid, String dayKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT s.player_uuid, s.day_key, s.quest_def_version, s.catalog_fingerprint_sha256, "
                        + "s.tax_policy_version, s.initial_main_job_0, s.initial_main_job_1, "
                        + "s.bonus_target_job, s.reroll_used, s.rerolled_slot, s.reroll_used_at_ms, "
                        + "s.quarantined, COALESCE((SELECT p.state_version FROM life_profiles p "
                        + "WHERE p.player_uuid=s.player_uuid), 0) "
                        + "FROM life_daily_quest_sets s WHERE s.player_uuid=? AND s.day_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new QuestSetIntegrityEvaluator.SetRow(
                        rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getString(5),
                        LedgerSqlSupport.getNullableInt(rs, 6), LedgerSqlSupport.getNullableInt(rs, 7),
                        rs.getInt(8), rs.getInt(9), LedgerSqlSupport.getNullableInt(rs, 10),
                        LedgerSqlSupport.getNullableLong(rs, 11), rs.getInt(12), rs.getLong(13));
            }
        }
    }

    public static List<QuestSetIntegrityEvaluator.SlotRow> loadSlotRowsInTx(
            Connection conn, String playerUuid, String dayKey) throws SQLException {
        List<QuestSetIntegrityEvaluator.SlotRow> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT player_uuid, day_key, slot, tier, job_id, initial_template_id, template_id, "
                        + "goal, progress, reward_minor, reward_xp, status, quest_slot_version "
                        + "FROM life_daily_quests WHERE player_uuid=? AND day_key=? ORDER BY slot")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new QuestSetIntegrityEvaluator.SlotRow(
                            rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                            rs.getString(6), rs.getString(7), rs.getInt(8), rs.getInt(9),
                            rs.getLong(10), rs.getLong(11), rs.getInt(12), rs.getLong(13)));
                }
            }
        }
        return List.copyOf(out);
    }

    public static Snapshot loadSnapshotInTx(Connection conn, String playerUuid, String dayKey)
            throws SQLException {
        QuestSetIntegrityEvaluator.SetRow set = loadSetRowInTx(conn, playerUuid, dayKey);
        if (set == null) {
            return null;
        }
        List<QuestSetIntegrityEvaluator.SlotRow> slots = loadSlotRowsInTx(conn, playerUuid, dayKey);
        QuestSetIntegrityEvaluator.JournalSnapshot qgen = null;
        List<QuestSetIntegrityEvaluator.JournalSnapshot> rerolls = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT request_id, request_kind, result_payload_json FROM life_request_journal "
                        + "WHERE player_uuid=? AND (request_id=? OR request_kind='quest_reroll')")) {
            ps.setString(1, playerUuid);
            ps.setString(2, "qgen:" + dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String requestId = rs.getString(1);
                    String kind = rs.getString(2);
                    String payload = rs.getString(3);
                    if (requestId.equals("qgen:" + dayKey)) {
                        qgen = new QuestSetIntegrityEvaluator.JournalSnapshot(kind, payload);
                    } else if (dayKey.equals(QuestPayloadJson.extractString(payload, "dayKey"))) {
                        rerolls.add(new QuestSetIntegrityEvaluator.JournalSnapshot(kind, payload));
                    }
                }
            }
        }
        return new Snapshot(set, slots, qgen, List.copyOf(rerolls));
    }

    public static Snapshot loadSnapshot(LifeSingleWriterSqliteEngine engine, String playerUuid,
                                        String dayKey) {
        try {
            return engine.read(conn -> loadSnapshotInTx(conn, playerUuid, dayKey)).get();
        } catch (Exception e) {
            throw new IllegalStateException("quest set snapshot load failed", e);
        }
    }

    /**
     * Local quarantine command (separate from the pure evaluator): CAS-binds
     * {@code (quest_def_version, catalog_fingerprint_sha256, profile state_version)} and, only
     * on exactly one updated row, writes the {@code S6_CORRUPT_QUEST_SET_QUARANTINED} audit.
     */
    public static boolean quarantineInTx(Connection conn, String playerUuid, String dayKey,
                                         int expectedQuestDefVersion, String expectedCatalogFingerprint,
                                         long expectedStateVersion, String auditDetail,
                                         long diagNowMs) throws SQLException {
        int updated;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_daily_quest_sets SET quarantined=1 WHERE player_uuid=? AND day_key=? "
                        + "AND quest_def_version=? AND catalog_fingerprint_sha256=? AND quarantined=0 "
                        + "AND EXISTS (SELECT 1 FROM life_profiles p WHERE p.player_uuid=? "
                        + "AND p.state_version=?)")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            ps.setInt(3, expectedQuestDefVersion);
            ps.setString(4, expectedCatalogFingerprint);
            ps.setString(5, playerUuid);
            ps.setLong(6, expectedStateVersion);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            return false;
        }
        String detail = auditDetail == null ? "{}" : auditDetail.replace("\\", "\\\\").replace("\"", "\\\"");
        LedgerSqlSupport.insertAudit(conn, "S6_CORRUPT_QUEST_SET_QUARANTINED",
                "quest_set:" + playerUuid + ":" + dayKey, playerUuid,
                "CORRUPT_CONFIRMED", "{\"detail\":\"" + detail + "\"}", diagNowMs);
        return true;
    }

    public static boolean quarantineQuestSet(LifeSingleWriterSqliteEngine engine, String playerUuid,
                                             String dayKey, int expectedQuestDefVersion,
                                             String expectedCatalogFingerprint, long expectedStateVersion,
                                             String auditDetail, long diagNowMs) {
        try {
            return engine.execute(conn -> quarantineInTx(conn, playerUuid, dayKey, expectedQuestDefVersion,
                    expectedCatalogFingerprint, expectedStateVersion, auditDetail, diagNowMs));
        } catch (Exception e) {
            throw new IllegalStateException("quest set quarantine failed", e);
        }
    }
}
