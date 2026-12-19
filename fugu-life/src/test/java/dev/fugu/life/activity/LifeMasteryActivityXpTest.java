package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.skill.LifeSkillService.BackfillRequest;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeActivityEvent;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.activity.ActionPricingTable.Pricing;

/**
 * B-283: JOB_XP branch claims feed mastery only with the post-Lv100 overflow
 * (Lv99 crossing = overflow only, Lv100 = 1:1, below Lv100 = nothing), in the
 * same transaction as the job-progress update and without coin outbox rows.
 */
class LifeMasteryActivityXpTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private LifeActivityService service;

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        ActionPricingTable table = new ActionPricingTable();
        // B-284: non-main work XP is 50% (xpBps 5,000), so the base values are doubled
        // here to keep the observed gains at 10,000 / 3,000 for the mastery assertions.
        table.register("bigxp", Pricing.of(0L, 20_000L, 64, 1, Set.of(RewardBranch.JOB_XP)));
        table.register("smallxp", Pricing.of(0L, 1_000L, 64, 1, Set.of(RewardBranch.JOB_XP)));
        table.register("coinxp", Pricing.of(500L, 6_000L, 64, 1,
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP)));
        AtomicBoolean maintenance = new AtomicBoolean(false);
        clock = new LifeClock(T0);
        service = new LifeActivityService(engine, RegisteredSourceRegistry.createDefault(), table,
                clock, version -> Optional.empty(), maintenance::get);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private long queryLong(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private void seedJob(LifeJobKey job, int level, long totalXp) throws Exception {
        int slot1 = level >= 25 ? 0 : 0;
        int slot2 = level >= 25 ? 1 : 0;
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT OR IGNORE INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + PLAYER + "',1,0,"
                        + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_job_progress(player_uuid, job_id, level, "
                        + "xp_in_level, total_xp, xp_carry_rem, slot1_skill_ord, slot2_skill_ord, "
                        + "skill_assign_version) VALUES('" + PLAYER + "'," + job.stableId() + ","
                        + level + ",0," + totalXp + ",0," + slot1 + "," + slot2 + ",0)");
            }
            return null;
        });
    }

    private LifeActivityEvent event(String operation, LifeJobKey job, String action) {
        return event(operation, job, action, Set.of(RewardBranch.JOB_XP));
    }

    private LifeActivityEvent event(String operation, LifeJobKey job, String action,
                                    Set<RewardBranch> requested) {
        return new LifeActivityEvent("fugu_life", operation,
                new CanonicalParentId("life", "solo", List.of("fugu_life", operation)),
                requested, PLAYER, job, action, 1, T0, 1,
                LedgerSqlSupport.sha256Hex("digest-" + operation));
    }

    private long masteryXp(int jobId) throws Exception {
        return queryLong("SELECT mastery_xp FROM life_mastery_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=" + jobId);
    }

    private long masteryLedgerCount(int jobId) throws Exception {
        return queryLong("SELECT COUNT(*) FROM life_mastery_ledger WHERE player_uuid='" + PLAYER
                + "' AND job_id=" + jobId + " AND entry_kind='JOB_XP'");
    }

    @Test
    void lv99CrossingCreditsOnlyOverflowAndLv100CreditsOneToOne() throws Exception {
        long total99 = LifeXpCurve.cumulativeXpToLevel(99);
        long gapTo100 = LifeXpCurve.TOTAL_XP_LV1_TO_LV100 - total99;
        seedJob(LifeJobKey.MINER, 99, total99);

        // 10,000 XP gained crosses Lv100: only the overflow beyond the cutoff is mastery.
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(event("cross-1", LifeJobKey.MINER, "bigxp")).status());
        long overflow = 10_000L - gapTo100;
        assertEquals(overflow, masteryXp(0));
        assertEquals(1L, masteryLedgerCount(0));
        // The ledger earned amount is the credited overflow (not the full gain).
        assertEquals(overflow, queryLong("SELECT earned_job_xp FROM life_mastery_ledger "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(overflow, queryLong("SELECT mastery_xp_delta FROM life_mastery_ledger "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(100, queryLong("SELECT level FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=0"));

        // At Lv100 the full gain is mastery XP 1:1.
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(event("cross-2", LifeJobKey.MINER, "bigxp")).status());
        assertEquals(overflow + 10_000L, masteryXp(0));
        assertEquals(2L, masteryLedgerCount(0));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void belowLv100AndBelowCrossingCreditNothing() throws Exception {
        // Lv1 job gaining 10,000 XP: still far below Lv100, mastery untouched.
        seedJob(LifeJobKey.HARVESTER_CHEF, 1, 0L);
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(event("low-1", LifeJobKey.HARVESTER_CHEF, "bigxp")).status());
        assertEquals(-1L, masteryXp(1));
        assertEquals(0L, masteryLedgerCount(1));

        // Lv99 job gaining only 1,000 XP (gap is 8,352): no crossing, no mastery.
        seedJob(LifeJobKey.ANGLER, 99, LifeXpCurve.cumulativeXpToLevel(99));
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(event("low-2", LifeJobKey.ANGLER, "smallxp")).status());
        assertEquals(-1L, masteryXp(2));
        assertEquals(0L, masteryLedgerCount(2));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void coinAndJobXpParentAtLv100PaysCoinOnceAndCreditsMasteryOnce() throws Exception {
        seedJob(LifeJobKey.MINER, 100, LifeXpCurve.TOTAL_XP_LV1_TO_LV100);
        LifeActivityEvent coinXp = event("coinxp-1", LifeJobKey.MINER, "coinxp",
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP));
        ActivityRecordResult result = service.recordActivity(coinXp);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        // Coin paid exactly once through the existing outbox path...
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "' AND gross_minor>0"));
        // ...and mastery/ledger exactly once for the JOB_XP branch (3,000 at Lv100).
        assertEquals(3_000L, masteryXp(0));
        assertEquals(1L, masteryLedgerCount(0));
        assertEquals(3_000L, queryLong("SELECT earned_job_xp FROM life_mastery_ledger "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(2L, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims "
                + "WHERE canonical_parent_id='" + coinXp.parentId().canonicalString() + "'"));

        // Exact resend and a redundant backfill both report DUPLICATE without
        // paying coin or crediting mastery a second time.
        assertEquals(ActivityRecordStatus.DUPLICATE, service.recordActivity(coinXp).status());
        ActivityRecordResult backfilled = service.backfillReservedBranches(new BackfillRequest(
                "fugu_life", coinXp.parentId(), Set.of(RewardBranch.COIN_PAYOUT,
                        RewardBranch.JOB_XP), PLAYER, coinXp.evidenceDigest()));
        assertEquals(ActivityRecordStatus.DUPLICATE, backfilled.status());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(3_000L, masteryXp(0));
        assertEquals(1L, masteryLedgerCount(0));
    }

    @Test
    void backfilledJobXpUsesParentAcceptedWeekNotBackfillWeek() throws Exception {
        seedJob(LifeJobKey.MINER, 100, LifeXpCurve.TOTAL_XP_LV1_TO_LV100);
        // Parent accepted in week 2026-12-07 (T0), requesting only the coin branch:
        // JOB_XP stays reserved, so no mastery credit yet.
        LifeActivityEvent coinOnly = event("coinxp-bf-1", LifeJobKey.MINER, "coinxp",
                Set.of(RewardBranch.COIN_PAYOUT));
        ActivityRecordResult created = service.recordActivity(coinOnly);
        assertEquals(ActivityRecordStatus.ACCEPTED, created.status());
        assertEquals(BranchState.RESERVED_UNFINISHED,
                created.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(-1L, masteryXp(0));
        assertEquals(0L, masteryLedgerCount(0));

        // Backfill happens in the next business week (2026-12-21), but the frozen
        // parent's accepted_at_ms governs the ledger week/recorded time.
        clock.set(Instant.parse("2026-12-21T10:00:00+09:00"));
        ActivityRecordResult filled = service.backfillReservedBranches(new BackfillRequest(
                "fugu_life", coinOnly.parentId(), Set.of(RewardBranch.JOB_XP), PLAYER,
                coinOnly.evidenceDigest()));
        assertEquals(ActivityRecordStatus.ACCEPTED, filled.status());
        assertEquals(3_000L, masteryXp(0));
        assertEquals(1L, masteryLedgerCount(0));
        String weekKey = engine.read(conn -> {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT week_key || '/' || recorded_at_ms "
                         + "FROM life_mastery_ledger WHERE player_uuid='" + PLAYER
                         + "' AND job_id=0")) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get();
        assertEquals("2026-12-07/" + T0.toEpochMilli(), weekKey);
        // Coin was paid once at creation and is not re-applied by the backfill.
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "'"));
    }
}
