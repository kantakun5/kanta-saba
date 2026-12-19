package dev.fugu.chatai.data;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Read-only FuguLife SQLite reader ({@code life.db}): life jobs and the daily quest set.
 *
 * <p>Schema source: {@code LifeDatabase} (fugu-life) — {@code life_job_progress(player_uuid,
 * job_id, level, xp_in_level, total_xp, ...)}, {@code life_daily_quest_sets(player_uuid,
 * day_key, ..., quarantined)}, {@code life_daily_quests(player_uuid, day_key, slot, tier,
 * job_id, initial_template_id, template_id, goal, progress, reward_minor, reward_xp, status,
 * quest_slot_version)} and the append-only {@code life_quest_claim_acceptances(player_uuid,
 * day_key, slot, ...)}. Status codes follow {@code QuestSlotStatus} (0=ACTIVE, 1=COMPLETED,
 * 2=CLAIMING, 3=CLAIMED, 4=UNKNOWN_PENDING, 5=QUARANTINED).
 *
 * <p>The connection is opened read-only ({@code mode=ro} on the absolute {@code toUri()}
 * path, plus {@code PRAGMA query_only=ON}; no read-write fallback) and never writes. A
 * missing/unreadable DB yields empty
 * results; a readable DB without today's set yields an empty-slot set (rendered as
 * unconfirmed), never a fabricated today's set. Structurally inconsistent slots (wrong
 * slot/tier/job, template outside the production catalog or tuple mismatch, out-of-range
 * progress/rewards, or a claim-acceptance contradiction) are downgraded to
 * {@code UNCONFIRMED}; a set whose slot ids are not exactly {0,1,2} has every slot forced to
 * {@code UNCONFIRMED}.
 */
public final class LifeDataReader {

    /** Life job display names by DB ordinal (mirrors {@code LifeJobId} declaration order). */
    static final List<String> JOB_NAMES =
            List.of("採掘師", "農林料理師", "漁師", "鍛冶職人", "錬金術師", "建築士", "探検家");

    private static final List<String> TIER_NAMES = List.of("初級", "中級", "上級");

    private record TemplateTuple(int tier, int jobOrdinal, int goal, long rewardMinor, long rewardXp) {}

    /** Production catalog v1 tuples (mirrors {@code LifeCompanionUiService.productionCatalog()}). */
    private static final Map<String, TemplateTuple> PRODUCTION_TUPLES = buildProductionTuples();

    private static Map<String, TemplateTuple> buildProductionTuples() {
        Map<String, TemplateTuple> tuples = new HashMap<>();
        tuples.put("b_miner_coal", new TemplateTuple(0, 0, 10, 100_000L, 250L));
        tuples.put("b_miner_stone", new TemplateTuple(0, 0, 10, 100_000L, 250L));
        tuples.put("b_chef_wheat", new TemplateTuple(0, 1, 10, 100_000L, 250L));
        tuples.put("b_fish_perch", new TemplateTuple(0, 2, 10, 100_000L, 250L));
        tuples.put("b_smith_coal", new TemplateTuple(0, 3, 10, 100_000L, 250L));
        tuples.put("b_alch_herb", new TemplateTuple(0, 4, 10, 100_000L, 250L));
        tuples.put("b_arch_stone", new TemplateTuple(0, 5, 10, 100_000L, 250L));
        tuples.put("b_explore_map", new TemplateTuple(0, 6, 10, 100_000L, 250L));
        tuples.put("i_miner_iron", new TemplateTuple(1, 0, 5, 250_000L, 600L));
        tuples.put("i_chef_feast", new TemplateTuple(1, 1, 5, 250_000L, 600L));
        tuples.put("i_fish_koi", new TemplateTuple(1, 2, 5, 250_000L, 600L));
        tuples.put("i_smith_anvil", new TemplateTuple(1, 3, 5, 250_000L, 600L));
        tuples.put("i_smith_iron", new TemplateTuple(1, 3, 5, 250_000L, 600L));
        tuples.put("i_smith_repair", new TemplateTuple(1, 3, 5, 250_000L, 600L));
        tuples.put("i_alch_elixir", new TemplateTuple(1, 4, 5, 250_000L, 600L));
        tuples.put("i_arch_bridge", new TemplateTuple(1, 5, 5, 250_000L, 600L));
        tuples.put("i_explore_relic", new TemplateTuple(1, 6, 5, 250_000L, 600L));
        tuples.put("e_miner_diamond", new TemplateTuple(2, 0, 3, 400_000L, 1_200L));
        tuples.put("e_chef_golden", new TemplateTuple(2, 1, 3, 400_000L, 1_200L));
        tuples.put("e_fish_leviathan", new TemplateTuple(2, 2, 3, 400_000L, 1_200L));
        tuples.put("e_smith_meteor", new TemplateTuple(2, 3, 3, 400_000L, 1_200L));
        tuples.put("e_alch_brew", new TemplateTuple(2, 4, 3, 400_000L, 1_200L));
        tuples.put("e_arch_build", new TemplateTuple(2, 5, 3, 400_000L, 1_200L));
        tuples.put("e_explore_abyss", new TemplateTuple(2, 6, 3, 400_000L, 1_200L));
        return Map.copyOf(tuples);
    }

    private final Path lifeDb;
    private final LifeQuestTemplateNames templateNames;

    public LifeDataReader(Path lifeDb) {
        this.lifeDb = lifeDb;
        this.templateNames = LifeQuestTemplateNames.productionCatalog();
    }

    LifeDataReader(Path lifeDb, LifeQuestTemplateNames templateNames) {
        this.lifeDb = lifeDb;
        this.templateNames = templateNames == null
                ? LifeQuestTemplateNames.productionCatalog()
                : templateNames;
    }

    public List<PlayerDataSnapshot.JobLevel> readJobs(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        Connection conn = openReadOnly();
        if (conn == null) {
            return List.of();
        }
        try {
            List<PlayerDataSnapshot.JobLevel> jobs = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT job_id, level, xp_in_level FROM life_job_progress "
                            + "WHERE player_uuid=? ORDER BY job_id ASC")) {
                ps.setString(1, playerId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int jobId = rs.getInt(1);
                        long level = rs.getLong(2);
                        long xpInLevel = rs.getLong(3);
                        if (jobId < 0 || jobId >= JOB_NAMES.size()
                                || level < 1L || level > 100L || xpInLevel < 0L) {
                            continue;
                        }
                        Long remaining = null;
                        if (level < 100L) {
                            long curve = xpToNextLevel(level);
                            long left = curve - xpInLevel;
                            remaining = left >= 0L ? left : null;
                        }
                        jobs.add(new PlayerDataSnapshot.JobLevel(
                                JOB_NAMES.get(jobId), level, xpInLevel, remaining));
                    }
                }
            }
            return List.copyOf(jobs);
        } catch (SQLException | RuntimeException ex) {
            return List.of();
        } finally {
            closeQuietly(conn);
        }
    }

    /** The acceptance-day set only; a crossed 02:00 boundary is never re-dated to today. */
    public Optional<PlayerDataSnapshot.LifeQuestSet> readDailyQuests(UUID playerId, String dayKey) {
        if (playerId == null || !isRealDayKey(dayKey)) {
            return Optional.empty();
        }
        Connection conn = openReadOnly();
        if (conn == null) {
            return Optional.empty();
        }
        try {
            String player = playerId.toString();
            boolean quarantined = false;
            boolean setFound = false;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT quarantined FROM life_daily_quest_sets "
                            + "WHERE player_uuid=? AND day_key=?")) {
                ps.setString(1, player);
                ps.setString(2, dayKey);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        setFound = true;
                        quarantined = rs.getInt(1) != 0;
                    }
                }
            }
            if (!setFound) {
                // Not generated yet: an empty-slot set renders as unconfirmed, never as today's quests.
                return Optional.of(new PlayerDataSnapshot.LifeQuestSet(dayKey, List.of(), false));
            }
            Set<Integer> acceptedSlots = readAcceptanceSlots(conn, player, dayKey);
            List<PlayerDataSnapshot.LifeQuestSlot> slots = new ArrayList<>();
            Set<Integer> slotIds = new HashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT slot, tier, job_id, template_id, goal, progress, reward_minor, "
                            + "reward_xp, status FROM life_daily_quests "
                            + "WHERE player_uuid=? AND day_key=? ORDER BY slot ASC")) {
                ps.setString(1, player);
                ps.setString(2, dayKey);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int slot = rs.getInt(1);
                        int tier = rs.getInt(2);
                        int jobId = rs.getInt(3);
                        String templateId = rs.getString(4);
                        long goal = rs.getLong(5);
                        long progress = rs.getLong(6);
                        long rewardMinor = rs.getLong(7);
                        long rewardXp = rs.getLong(8);
                        int statusCode = rs.getInt(9);
                        slotIds.add(slot);
                        slots.add(toSlot(
                                slot, tier, jobId, templateId, goal, progress,
                                rewardMinor, rewardXp, statusCode, acceptedSlots));
                    }
                }
            }
            boolean regularSet = slots.size() == 3 && slotIds.equals(Set.of(0, 1, 2));
            if (!regularSet) {
                List<PlayerDataSnapshot.LifeQuestSlot> forced = new ArrayList<>();
                for (PlayerDataSnapshot.LifeQuestSlot slot : slots) {
                    forced.add(withStatus(slot, PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED));
                }
                slots = forced;
            }
            return Optional.of(new PlayerDataSnapshot.LifeQuestSet(
                    dayKey, List.copyOf(slots), quarantined));
        } catch (SQLException | RuntimeException ex) {
            return Optional.empty();
        } finally {
            closeQuietly(conn);
        }
    }

    /** Raw recent-history row including the day key (ordering day_key DESC, slot ASC). */
    private record RawHistoryRow(
            String dayKey,
            int slot,
            int tier,
            int jobId,
            String templateId,
            long goal,
            long progress,
            long rewardMinor,
            long rewardXp,
            int statusCode) {}

    /** Recent (up to 7 days) quest history slots for locally permitted questions. */
    public List<PlayerDataSnapshot.LifeQuestSlot> readRecentHistory(UUID playerId, String todayDayKey) {
        if (playerId == null || !isRealDayKey(todayDayKey)) {
            return List.of();
        }
        Connection conn = openReadOnly();
        if (conn == null) {
            return List.of();
        }
        try {
            List<PlayerDataSnapshot.LifeQuestSlot> out = new ArrayList<>();
            for (RawHistoryRow row : queryRecentHistory(conn, playerId, todayDayKey)) {
                if (!isValidHistoryRow(row)) {
                    continue;
                }
                PlayerDataSnapshot.LifeQuestStatus status = mapStatus(row.statusCode());
                out.add(new PlayerDataSnapshot.LifeQuestSlot(
                        JOB_NAMES.get(row.jobId()),
                        TIER_NAMES.get(row.tier()),
                        templateNames.displayName(row.templateId()),
                        row.progress(),
                        row.goal(),
                        row.rewardMinor(),
                        row.rewardXp(),
                        status));
            }
            return List.copyOf(out);
        } catch (SQLException | RuntimeException ex) {
            return List.of();
        } finally {
            closeQuietly(conn);
        }
    }

    /**
     * Recent-history entries for the snapshot's local-only history section: day key, job
     * catalog name, template catalog name and status only (additional-design section 2.1).
     * Same window/order/limit as {@link #readRecentHistory}. An empty {@link Optional} means
     * the store could not be read (unavailable); a present empty list means readable with no
     * completed/claimed history in the window.
     */
    public Optional<List<PlayerDataSnapshot.LifeHistoryEntry>> readRecentHistoryEntries(
            UUID playerId, String todayDayKey) {
        if (playerId == null || !isRealDayKey(todayDayKey)) {
            return Optional.empty();
        }
        Connection conn = openReadOnly();
        if (conn == null) {
            return Optional.empty();
        }
        try {
            List<PlayerDataSnapshot.LifeHistoryEntry> out = new ArrayList<>();
            for (RawHistoryRow row : queryRecentHistory(conn, playerId, todayDayKey)) {
                if (!isValidHistoryRow(row)) {
                    continue;
                }
                out.add(new PlayerDataSnapshot.LifeHistoryEntry(
                        row.dayKey(),
                        JOB_NAMES.get(row.jobId()),
                        templateNames.displayName(row.templateId()),
                        mapStatus(row.statusCode())));
            }
            return Optional.of(List.copyOf(out));
        } catch (SQLException | RuntimeException ex) {
            return Optional.empty();
        } finally {
            closeQuietly(conn);
        }
    }

    private static List<RawHistoryRow> queryRecentHistory(
            Connection conn, UUID playerId, String todayDayKey) throws SQLException {
        String fromDay = LocalDate.parse(todayDayKey).minusDays(7L).toString();
        List<RawHistoryRow> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT day_key, slot, tier, job_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status FROM life_daily_quests "
                        + "WHERE player_uuid=? AND day_key>=? AND day_key<? "
                        + "AND status IN (1,3) ORDER BY day_key DESC, slot ASC LIMIT 21")) {
            ps.setString(1, playerId.toString());
            ps.setString(2, fromDay);
            ps.setString(3, todayDayKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new RawHistoryRow(
                            rs.getString(1),
                            rs.getInt(2),
                            rs.getInt(3),
                            rs.getInt(4),
                            rs.getString(5),
                            rs.getLong(6),
                            rs.getLong(7),
                            rs.getLong(8),
                            rs.getLong(9),
                            rs.getInt(10)));
                }
            }
        }
        return rows;
    }

    private static boolean isValidHistoryRow(RawHistoryRow row) {
        if (row.slot() < 0 || row.slot() > 2 || row.tier() != row.slot()
                || row.jobId() < 0 || row.jobId() >= JOB_NAMES.size()
                || row.templateId() == null || row.templateId().isBlank()
                || row.goal() < 1L || row.progress() < 0L || row.progress() > row.goal()
                || row.rewardMinor() < 0L || row.rewardXp() < 0L
                || !isRealDayKey(row.dayKey())) {
            return false;
        }
        PlayerDataSnapshot.LifeQuestStatus status = mapStatus(row.statusCode());
        return status == PlayerDataSnapshot.LifeQuestStatus.COMPLETED
                || status == PlayerDataSnapshot.LifeQuestStatus.CLAIMED;
    }

    public Path lifeDb() {
        return lifeDb;
    }

    /** Mirrors {@code LifeXpCurve.xpToNextLevel} (120 + n*35 + n*n/2, n=level-1); 0 at Lv100. */
    static long xpToNextLevel(long level) {
        if (level >= 100L) {
            return 0L;
        }
        long n = Math.max(0L, level - 1L);
        return 120L + n * 35L + (n * n) / 2L;
    }

    static PlayerDataSnapshot.LifeQuestStatus mapStatus(int code) {
        return switch (code) {
            case 0 -> PlayerDataSnapshot.LifeQuestStatus.ACTIVE;
            case 1 -> PlayerDataSnapshot.LifeQuestStatus.COMPLETED;
            case 2 -> PlayerDataSnapshot.LifeQuestStatus.CLAIMING;
            case 3 -> PlayerDataSnapshot.LifeQuestStatus.CLAIMED;
            case 4 -> PlayerDataSnapshot.LifeQuestStatus.UNKNOWN_PENDING;
            case 5 -> PlayerDataSnapshot.LifeQuestStatus.QUARANTINED;
            default -> PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED;
        };
    }

    private PlayerDataSnapshot.LifeQuestSlot toSlot(
            int slot,
            int tier,
            int jobId,
            String templateId,
            long goal,
            long progress,
            long rewardMinor,
            long rewardXp,
            int statusCode,
            Set<Integer> acceptedSlots) {
        String jobName = jobId >= 0 && jobId < JOB_NAMES.size() ? JOB_NAMES.get(jobId) : "";
        String tierName = slot >= 0 && slot < TIER_NAMES.size() ? TIER_NAMES.get(slot) : "";
        String templateName = templateNames.displayName(templateId == null ? "" : templateId);
        PlayerDataSnapshot.LifeQuestStatus status = mapStatus(statusCode);
        boolean structurallyRegular =
                slot >= 0 && slot <= 2
                        && tier == slot
                        && jobId >= 0 && jobId < JOB_NAMES.size()
                        && templateId != null
                        && templateTupleMatches(templateId, tier, jobId, goal, rewardMinor, rewardXp)
                        && goal >= 1L
                        && progress >= 0L && progress <= goal
                        && rewardMinor >= 0L && rewardXp >= 0L
                        && statusCode >= 0 && statusCode <= 5;
        if (!structurallyRegular) {
            status = PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED;
        } else if (status == PlayerDataSnapshot.LifeQuestStatus.CLAIMING
                || status == PlayerDataSnapshot.LifeQuestStatus.CLAIMED) {
            if (!acceptedSlots.contains(slot)) {
                status = PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED;
            }
        } else if (status == PlayerDataSnapshot.LifeQuestStatus.ACTIVE
                || status == PlayerDataSnapshot.LifeQuestStatus.COMPLETED) {
            if (acceptedSlots.contains(slot)) {
                status = PlayerDataSnapshot.LifeQuestStatus.UNCONFIRMED;
            }
        }
        return new PlayerDataSnapshot.LifeQuestSlot(
                jobName,
                tierName,
                templateName,
                Math.max(0L, progress),
                Math.max(0L, goal),
                Math.max(0L, rewardMinor),
                Math.max(0L, rewardXp),
                status);
    }

    private static PlayerDataSnapshot.LifeQuestSlot withStatus(
            PlayerDataSnapshot.LifeQuestSlot slot, PlayerDataSnapshot.LifeQuestStatus status) {
        return new PlayerDataSnapshot.LifeQuestSlot(
                slot.jobCatalogName(),
                slot.tierCatalogName(),
                slot.templateCatalogName(),
                slot.progress(),
                slot.goal(),
                slot.rewardMinor(),
                slot.rewardXp(),
                status);
    }

    private static boolean templateTupleMatches(
            String templateId, int tier, int jobId, long goal, long rewardMinor, long rewardXp) {
        TemplateTuple tuple = PRODUCTION_TUPLES.get(templateId);
        return tuple != null
                && tuple.tier() == tier
                && tuple.jobOrdinal() == jobId
                && tuple.goal() == goal
                && tuple.rewardMinor() == rewardMinor
                && tuple.rewardXp() == rewardXp;
    }

    private static Set<Integer> readAcceptanceSlots(Connection conn, String player, String dayKey)
            throws SQLException {
        Set<Integer> slots = new HashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT slot FROM life_quest_claim_acceptances WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, player);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    slots.add(rs.getInt(1));
                }
            }
        }
        return slots;
    }

    private static boolean isRealDayKey(String dayKey) {
        if (dayKey == null || dayKey.length() != 10) {
            return false;
        }
        try {
            LocalDate.parse(dayKey);
            return true;
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    private Connection openReadOnly() {
        if (lifeDb == null || !Files.isRegularFile(lifeDb)) {
            return null;
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException | LinkageError ex) {
            return null;
        }
        // Same construction as the Fishing/Cooking readers: absolute file URI + mode=ro.
        // There is deliberately no read-write fallback: if the read-only open fails
        // (for example a WAL database whose writer is gone and whose -shm/-wal cannot be
        // read), the caller reports unavailable instead of risking a write-capable handle.
        String url = "jdbc:sqlite:" + lifeDb.toAbsolutePath().toUri() + "?mode=ro";
        try {
            Connection conn = DriverManager.getConnection(url);
            applyReadPragmas(conn);
            return conn;
        } catch (SQLException | RuntimeException ex) {
            return null;
        }
    }

    private static void applyReadPragmas(Connection conn) throws SQLException {
        try (java.sql.Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout=2000");
            st.execute("PRAGMA query_only=ON");
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (SQLException | RuntimeException ignored) {
            // Read-only connection cleanup; nothing to surface.
        }
    }

}
