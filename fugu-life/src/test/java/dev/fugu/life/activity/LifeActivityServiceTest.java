package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeQuestDrawer;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxFault;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.ledger.RequestJournalService;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.CatalogResolver;
import dev.fugu.life.activity.ActionPricingTable.Pricing;

class LifeActivityServiceTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private AtomicBoolean maintenance;
    private LifeActivityService service;
    private CatalogResolver catalogResolver = version -> Optional.empty();

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(T0);
        maintenance = new AtomicBoolean(false);
        service = newService(pricingTable(), catalogResolver);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private LifeActivityService newService(ActionPricingTable table, CatalogResolver resolver) {
        return new LifeActivityService(engine, RegisteredSourceRegistry.createDefault(), table,
                clock, resolver, maintenance::get);
    }

    private static ActionPricingTable pricingTable() {
        ActionPricingTable table = new ActionPricingTable();
        table.register("stone", Pricing.of(300L, 4L, 64, 1,
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP)));
        table.register("ore", Pricing.of(1000L, 14L, 64, 1,
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP,
                        RewardBranch.QUEST_PROGRESS, RewardBranch.RUNE_XP)));
        table.register("disc", new Pricing(1500L, 20L, 1, 1,
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP),
                "sandbox-tax-v1", null, true));
        return table;
    }

    private static String digest(String seed) {
        return LedgerSqlSupport.sha256Hex("digest-" + seed);
    }

    private LifeActivityEvent event(String source, String operation, CanonicalParentId parent,
                                    Set<RewardBranch> requested, UUID player, LifeJobKey job,
                                    String action, int count, String digestSeed) {
        return new LifeActivityEvent(source, operation, parent, requested, player, job, action,
                count, T0, 1, digest(digestSeed));
    }

    private LifeActivityEvent stoneEvent(String operation, UUID player) {
        return event("fugu_life", operation,
                new CanonicalParentId("life", "solo", List.of("fugu_life", operation)),
                Set.of(RewardBranch.COIN_PAYOUT), player, LifeJobKey.MINER, "stone", 1, operation);
    }

    private long queryLong(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private String queryString(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get();
    }

    private void seedJobProgress(UUID player, int level, long xpInLevel, long totalXp, long xpCarryRem,
                                 int slot1, int slot2, long skillAssignVersion) throws Exception {
        int jobId = LifeJobKey.MINER.stableId();
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT OR IGNORE INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + player + "',1,0,"
                        + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_job_progress(player_uuid, job_id, level, xp_in_level, "
                        + "total_xp, xp_carry_rem, slot1_skill_ord, slot2_skill_ord, skill_assign_version) "
                        + "VALUES('" + player + "'," + jobId + "," + level + "," + xpInLevel + ","
                        + totalXp + "," + xpCarryRem + "," + slot1 + "," + slot2 + ","
                        + skillAssignVersion + ")");
            }
            return null;
        });
    }

    private static String minerJobSql(UUID player) {
        return " WHERE player_uuid='" + player + "' AND job_id=" + LifeJobKey.MINER.stableId();
    }

    @Test
    void acceptedFreezesAllEligibleBranchesAndAppliesOnlyRequested() throws Exception {
        ActivityRecordResult result = service.recordActivity(stoneEvent("op1", PLAYER));
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(BranchState.COMPLETED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertTrue(result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).resultId().startsWith("life_pay:"));
        assertEquals(BranchState.RESERVED_UNFINISHED,
                result.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertNull(result.branchOutcomes().get(RewardBranch.JOB_XP).resultId());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(2, queryLong("SELECT COUNT(*) FROM life_activity_branch_reservations"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(300L, queryLong("SELECT gross_minor FROM life_payout_outbox"));
        // exact resend: DUPLICATE with the original result id, no double grant
        ActivityRecordResult again = service.recordActivity(stoneEvent("op1", PLAYER));
        assertEquals(ActivityRecordStatus.DUPLICATE, again.status());
        assertEquals(result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).resultId(),
                again.branchOutcomes().get(RewardBranch.COIN_PAYOUT).resultId());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
    }

    @Test
    void mixedAndBackfillPathAndCrossSourceDuplicate() throws Exception {
        CanonicalParentId cast = new CanonicalParentId("fishing", "cast", List.of("cast-1"));
        LifeActivityEvent first = event("fugu_life", "op-a", cast,
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.ANGLER, "stone", 2, "cast-digest");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(first).status());
        // recordActivity resend with a reserved branch -> MIXED (zero diff), never implicit completion
        LifeActivityEvent mixedReq = event("fugu_life", "op-a", cast,
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP), PLAYER,
                LifeJobKey.ANGLER, "stone", 2, "cast-digest");
        ActivityRecordResult mixed = service.recordActivity(mixedReq);
        assertEquals(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES, mixed.status());
        assertEquals(BranchState.COMPLETED, mixed.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(BranchState.RESERVED_UNFINISHED,
                mixed.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
        // single reserved branch via recordActivity -> USE_BACKFILL_PATH
        LifeActivityEvent reservedOnly = event("fugu_life", "op-a", cast,
                Set.of(RewardBranch.JOB_XP), PLAYER, LifeJobKey.ANGLER, "stone", 2, "cast-digest");
        ActivityRecordResult redirected = service.recordActivity(reservedOnly);
        assertEquals(ActivityRecordStatus.REJECTED, redirected.status());
        assertEquals("USE_BACKFILL_PATH", redirected.reasonCode());
        // explicit backfill by the other registered source completes the frozen branch
        BackfillRequest backfill = new BackfillRequest("fugu_fishing", cast,
                Set.of(RewardBranch.JOB_XP), PLAYER, digest("cast-digest"));
        ActivityRecordResult filled = service.backfillReservedBranches(backfill);
        assertEquals(ActivityRecordStatus.ACCEPTED, filled.status());
        assertEquals(BranchState.COMPLETED, filled.branchOutcomes().get(RewardBranch.JOB_XP).state());
        // Non-main backfill (B-284): frozen base 8 XP (4 x 2) halved to 4 gained.
        assertEquals(4L, queryLong("SELECT total_xp FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=2"));
        // backfill again by the original source -> cross-source duplicate of the frozen result
        BackfillRequest again = new BackfillRequest("fugu_life", cast,
                Set.of(RewardBranch.JOB_XP), PLAYER, digest("cast-digest"));
        assertEquals(ActivityRecordStatus.DUPLICATE_CROSS_SOURCE,
                service.backfillReservedBranches(again).status());
    }

    @Test
    void entryValidationRejectsWithoutWrites() throws Exception {
        CanonicalParentId parent = new CanonicalParentId("life", "solo", List.of("fugu_life", "op-x"));
        // empty branches
        assertEquals("EMPTY_BRANCHES", service.recordActivity(event("fugu_life", "op-x", parent,
                Set.of(), PLAYER, LifeJobKey.MINER, "stone", 1, "op-x")).reasonCode());
        // unregistered source
        assertEquals("SOURCE_NOT_REGISTERED", service.recordActivity(event("unknown_src", "op-x", parent,
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "stone", 1, "op-x")).reasonCode());
        // invalid payloads: count 0, short digest, unknown action
        assertEquals("INVALID_EVENT_PAYLOAD", service.recordActivity(event("fugu_life", "op-x", parent,
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "stone", 0, "op-x")).reasonCode());
        LifeActivityEvent badDigest = new LifeActivityEvent("fugu_life", "op-x", parent,
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "stone", 1, T0, 1, "short");
        assertEquals("INVALID_EVENT_PAYLOAD", service.recordActivity(badDigest).reasonCode());
        assertEquals("INVALID_EVENT_PAYLOAD", service.recordActivity(event("fugu_life", "op-x", parent,
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "nope", 1, "op-x")).reasonCode());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void ineligibleBranchRejectsWholeRequest() throws Exception {
        LifeActivityEvent req = event("fugu_life", "op-ne", stoneEvent("op-ne", PLAYER).parentId(),
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.RUNE_XP), PLAYER,
                LifeJobKey.MINER, "stone", 1, "op-ne");
        ActivityRecordResult result = service.recordActivity(req);
        assertEquals(ActivityRecordStatus.REJECTED, result.status());
        assertEquals("BRANCH_NOT_ELIGIBLE", result.reasonCode());
        assertEquals(BranchState.REJECTED_NOT_ELIGIBLE,
                result.branchOutcomes().get(RewardBranch.RUNE_XP).state());
        assertEquals(BranchState.PENDING_NOT_APPLIED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
    }

    @Test
    void parentConflictQuarantinesWithoutLeakingResultIds() throws Exception {
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(stoneEvent("op-c", PLAYER)).status());
        ActivityRecordResult conflict = service.recordActivity(stoneEvent("op-c", OTHER));
        assertEquals(ActivityRecordStatus.QUARANTINED_CONFLICT, conflict.status());
        assertEquals("PARENT_CONFLICT", conflict.reasonCode());
        assertNull(conflict.branchOutcomes().get(RewardBranch.COIN_PAYOUT).resultId());
        assertEquals(BranchState.QUARANTINED_CONFLICT,
                conflict.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log WHERE category='S4_PARENT_QUARANTINE'"));
        assertEquals("QUARANTINED_CONFLICT", queryString(
                "SELECT parent_status FROM life_activity_parents"));
        // step 0 preservation: even the correct owner now gets ALREADY_QUARANTINED, zero diff
        ActivityRecordResult preserved = service.recordActivity(stoneEvent("op-c", PLAYER));
        assertEquals(ActivityRecordStatus.QUARANTINED_CONFLICT, preserved.status());
        assertEquals("ALREADY_QUARANTINED", preserved.reasonCode());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void backfillNotFoundAndDigestMismatchQuarantine() throws Exception {
        CanonicalParentId parent = new CanonicalParentId("life", "solo", List.of("fugu_life", "op-bf"));
        BackfillRequest missing = new BackfillRequest("fugu_life", parent,
                Set.of(RewardBranch.JOB_XP), PLAYER, digest("op-bf"));
        assertEquals("PARENT_NOT_FOUND", service.backfillReservedBranches(missing).reasonCode());
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(
                event("fugu_life", "op-bf", parent, Set.of(RewardBranch.COIN_PAYOUT), PLAYER,
                        LifeJobKey.MINER, "stone", 1, "op-bf")).status());
        BackfillRequest wrongDigest = new BackfillRequest("fugu_life", parent,
                Set.of(RewardBranch.JOB_XP), PLAYER, digest("different"));
        ActivityRecordResult quarantined = service.backfillReservedBranches(wrongDigest);
        assertEquals(ActivityRecordStatus.QUARANTINED_CONFLICT, quarantined.status());
        assertEquals("QUARANTINED_CONFLICT", queryString("SELECT parent_status FROM life_activity_parents"));
    }

    @Test
    void clockRegressionAndMaintenanceGates() throws Exception {
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(stoneEvent("op-g1", PLAYER)).status());
        clock.set(T0.minusSeconds(3600));
        ActivityRecordResult blocked = service.recordActivity(stoneEvent("op-g2", PLAYER));
        assertEquals(ActivityRecordStatus.TEMPORARILY_BLOCKED, blocked.status());
        assertEquals("CLOCK_REGRESSION_BLOCKED", blocked.reasonCode());
        assertEquals(BranchState.PENDING_NOT_APPLIED,
                blocked.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        clock.set(T0.plusSeconds(10));
        maintenance.set(true);
        // new parent under maintenance: blocked with zero diff
        ActivityRecordResult maintNew = service.recordActivity(stoneEvent("op-g3", PLAYER));
        assertEquals(ActivityRecordStatus.TEMPORARILY_BLOCKED, maintNew.status());
        assertEquals("CORE_MAINTENANCE_BLOCKED", maintNew.reasonCode());
        // existing-parent duplicate is maintenance-exempt (read-only replay)
        assertEquals(ActivityRecordStatus.DUPLICATE,
                service.recordActivity(stoneEvent("op-g1", PLAYER)).status());
        // backfill completion is not maintenance-exempt (external outbox may follow)
        CanonicalParentId parent = stoneEvent("op-g1", PLAYER).parentId();
        BackfillRequest backfill = new BackfillRequest("fugu_life", parent,
                Set.of(RewardBranch.JOB_XP), PLAYER, digest("op-g1"));
        assertEquals("CORE_MAINTENANCE_BLOCKED",
                service.backfillReservedBranches(backfill).reasonCode());
        maintenance.set(false);
        assertEquals(ActivityRecordStatus.ACCEPTED, service.backfillReservedBranches(backfill).status());
    }

    @Test
    void temporaryUnavailableAndOutcomeUnknownStayPending() throws Exception {
        service.setTemporaryUnavailable(true);
        ActivityRecordResult unavailable = service.recordActivity(stoneEvent("op-u1", PLAYER));
        assertEquals(ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN, unavailable.status());
        assertEquals("TEMPORARY_QUERY_UNAVAILABLE", unavailable.reasonCode());
        service.setTemporaryUnavailable(false);
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        ActivityRecordResult unknown = service.recordActivity(stoneEvent("op-u2", PLAYER));
        assertEquals(ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN, unknown.status());
        assertEquals("LOCAL_COMMIT_OUTCOME_UNKNOWN", unknown.reasonCode());
        assertEquals(BranchState.PENDING_OUTCOME_UNKNOWN,
                unknown.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        // clean retry after recovery succeeds exactly once
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(stoneEvent("op-u2", PLAYER)).status());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
    }

    // ---- quest-progress integration ----

    private static List<LifeQuestDrawer.QuestCandidate> questCatalog() {
        return List.of(
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.BEGINNER,
                        LifeJobId.MINER, "b_miner_coal", 10, 100_000L, 250L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.BEGINNER,
                        LifeJobId.MINER, "b_miner_stone", 10, 100_000L, 250L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.BEGINNER,
                        LifeJobId.HARVESTER_CHEF, "b_chef_wheat", 10, 100_000L, 250L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.INTERMEDIATE,
                        LifeJobId.BLACKSMITH, "i_smith_anvil", 5, 250_000L, 600L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.INTERMEDIATE,
                        LifeJobId.BLACKSMITH, "i_smith_iron", 5, 250_000L, 600L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.INTERMEDIATE,
                        LifeJobId.BLACKSMITH, "i_smith_repair", 5, 250_000L, 600L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.EXPERT,
                        LifeJobId.MINER, "e_miner_diamond", 3, 400_000L, 1_200L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.EXPERT,
                        LifeJobId.ALCHEMIST, "e_alch_brew", 3, 400_000L, 1_200L),
                new LifeQuestDrawer.QuestCandidate(LifeQuestDrawer.QuestTier.EXPERT,
                        LifeJobId.ARCHITECT, "e_arch_build", 3, 400_000L, 1_200L));
    }

    private void seedQuestSet(String fingerprint, int slot0Progress, int slot0Status) throws Exception {
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + PLAYER + "',1,0,"
                        + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_daily_quest_sets(player_uuid, day_key, "
                        + "quest_def_version, catalog_fingerprint_sha256, tax_policy_version, "
                        + "initial_main_job_0, initial_main_job_1, bonus_target_job) VALUES('"
                        + PLAYER + "','" + DAY + "',1,'" + fingerprint + "','v1',0,3,0)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',0,0,0,'b_miner_coal','b_miner_coal',10," + slot0Progress
                        + ",100000,250," + slot0Status + ")");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',1,1,3,'i_smith_repair','i_smith_repair',5,0,250000,600,0)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',2,2,4,'e_alch_brew','e_alch_brew',3,0,400000,1200,0)");
            }
            String payload = "{\"dayKey\":\"" + DAY + "\",\"questDefVersion\":1,"
                    + "\"catalogFingerprintSha256\":\"" + fingerprint + "\","
                    + "\"taxPolicyVersion\":\"v1\","
                    + "\"initialTemplateIds\":[\"b_miner_coal\",\"i_smith_repair\",\"e_alch_brew\"],"
                    + "\"bonusTargetJob\":0}";
            RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                    PLAYER.toString(), "qgen:" + DAY, "quest_generate", UUID.randomUUID().toString(),
                    LedgerSqlSupport.sha256Hex("qgen-seed-act"), 0L, 1L, T0.toEpochMilli(), DAY,
                    "ACCEPTED", payload));
            return null;
        });
    }

    private CatalogResolver questResolver() {
        return version -> version == 1 ? Optional.of(questCatalog()) : Optional.empty();
    }

    @Test
    void questProgressAppliesFrozenItemsAndCompletesSlot() throws Exception {
        String fp = LifeQuestDrawer.catalogFingerprintSha256(1, questCatalog());
        seedQuestSet(fp, 8, 0);
        service = newService(pricingTable(), questResolver());
        LifeActivityEvent req = event("fugu_life", "op-q1",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-q1")),
                Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, LifeJobKey.MINER, "ore", 3, "op-q1");
        ActivityRecordResult result = service.recordActivity(req);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals("quest_applied:" + req.parentId().canonicalString(),
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).resultId());
        assertEquals(10, queryLong("SELECT progress FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND slot=0"));
        assertEquals(1, queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND slot=0"));
        assertEquals(1, queryLong("SELECT quest_slot_version FROM life_daily_quests WHERE player_uuid='"
                + PLAYER + "' AND slot=0"));
    }

    @Test
    void questCatalogUnavailableBlocksNonDestructively() throws Exception {
        String fp = LifeQuestDrawer.catalogFingerprintSha256(1, questCatalog());
        seedQuestSet(fp, 0, 0);
        // service still has the empty resolver from setUp
        LifeActivityEvent req = event("fugu_life", "op-q2",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-q2")),
                Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, LifeJobKey.MINER, "ore", 1, "op-q2");
        ActivityRecordResult result = service.recordActivity(req);
        assertEquals(ActivityRecordStatus.TEMPORARILY_BLOCKED, result.status());
        assertEquals("QUEST_CATALOG_VERSION_UNAVAILABLE", result.reasonCode());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0, queryLong("SELECT quarantined FROM life_daily_quest_sets"));
    }

    @Test
    void questSetCorruptReturnsUnifiedQuarantinedShapeOnRecordAndBackfill() throws Exception {
        seedQuestSet("0".repeat(64), 0, 0);
        service = newService(pricingTable(), questResolver());
        LifeActivityEvent req = event("fugu_life", "op-q3",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-q3")),
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.QUEST_PROGRESS), PLAYER,
                LifeJobKey.MINER, "ore", 1, "op-q3");
        ActivityRecordResult result = service.recordActivity(req);
        assertEquals(ActivityRecordStatus.UNKNOWN_QUARANTINED, result.status());
        assertEquals("QUEST_SET_QUARANTINED", result.reasonCode());
        assertEquals(BranchState.UNKNOWN_QUARANTINED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        assertEquals(BranchState.PENDING_NOT_APPLIED,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertNull(result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).resultId());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(1, queryLong("SELECT quarantined FROM life_daily_quest_sets"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S6_CORRUPT_QUEST_SET_QUARANTINED'"));

    }

    @Test
    void questSetCorruptBackfillKeepsParentActiveAndQuestBranchReserved() throws Exception {
        String fp = LifeQuestDrawer.catalogFingerprintSha256(1, questCatalog());
        seedQuestSet(fp, 0, 0);
        service = newService(pricingTable(), questResolver());
        LifeActivityEvent req = event("fugu_life", "op-q4",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-q4")),
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "ore", 1, "op-q4");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        // corrupt the frozen fingerprint after the parent froze its quest reservation
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_daily_quest_sets SET catalog_fingerprint_sha256='"
                        + "0".repeat(64) + "'");
            }
            return null;
        });
        BackfillRequest backfill = new BackfillRequest("fugu_life", req.parentId(),
                Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, digest("op-q4"));
        ActivityRecordResult result = service.backfillReservedBranches(backfill);
        assertEquals(ActivityRecordStatus.UNKNOWN_QUARANTINED, result.status());
        assertEquals("QUEST_SET_QUARANTINED", result.reasonCode());
        assertEquals(BranchState.UNKNOWN_QUARANTINED,
                result.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        // parent itself is untouched (still ACTIVE) and the quest branch remains reserved-only
        assertEquals("ACTIVE", queryString("SELECT parent_status FROM life_activity_parents"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims "
                + "WHERE reward_branch='QUEST_PROGRESS'"));
        assertEquals(1, queryLong("SELECT quarantined FROM life_daily_quest_sets"));
    }

    // ---- first discovery ----

    private LifeActivityEvent discoveryEvent(String op, int chunkX, int chunkZ) {
        return event("fugu_life", op,
                new CanonicalParentId("explorer", "chunk",
                        List.of("11111111-1111-4111-8111-111111111111", chunkX + "_" + chunkZ)),
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP), PLAYER,
                LifeJobKey.EXPLORER, "disc", 1, op);
    }

    @Test
    void firstDiscoveryWritesChunkRowInSameTransactionAndDeduplicates() throws Exception {
        UUID world = UUID.fromString("11111111-1111-4111-8111-111111111111");
        LifeActivityEvent first = discoveryEvent("op-d1", 3, 4);
        ActivityRecordResult result = service.recordFirstDiscovery(first, world, 3, 4);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_first_discovery_chunks WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(first.parentId().canonicalString(), queryString(
                "SELECT canonical_parent_id FROM life_first_discovery_chunks"));
        // same chunk under a different parent: DUPLICATE with the original completed
        // results handed back and zero new parent/claim/outbox rows
        LifeActivityEvent second = discoveryEvent("op-d2", 3, 4);
        ActivityRecordResult dup = service.recordFirstDiscovery(second, world, 3, 4);
        assertEquals(ActivityRecordStatus.DUPLICATE, dup.status());
        assertEquals(BranchState.COMPLETED,
                dup.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).resultId(),
                dup.branchOutcomes().get(RewardBranch.COIN_PAYOUT).resultId());
        assertEquals(BranchState.COMPLETED,
                dup.branchOutcomes().get(RewardBranch.JOB_XP).state());
        assertEquals(result.branchOutcomes().get(RewardBranch.JOB_XP).resultId(),
                dup.branchOutcomes().get(RewardBranch.JOB_XP).resultId());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(2, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_first_discovery_chunks"));
    }

    @Test
    void firstDiscoveryRateCapRejectsSixteenthWithinMinute() throws Exception {
        UUID world = UUID.fromString("11111111-1111-4111-8111-111111111111");
        for (int i = 0; i < 15; i++) {
            ActivityRecordResult r = service.recordFirstDiscovery(discoveryEvent("op-cap" + i, i, 0), world, i, 0);
            assertEquals(ActivityRecordStatus.ACCEPTED, r.status(), "chunk " + i);
        }
        ActivityRecordResult over = service.recordFirstDiscovery(discoveryEvent("op-cap15", 99, 0), world, 99, 0);
        assertEquals(ActivityRecordStatus.REJECTED, over.status());
        assertEquals(15, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(15, queryLong("SELECT COUNT(*) FROM life_first_discovery_chunks"));
    }

    // F2-P2: a frozen parent priced under another pricing version stops the 60s window
    // reconstruction BEFORE ensureProfile/ensureJob can leave partial writes behind.
    @Test
    void pricingVersionMismatchStopsWindowWithoutPartialWrites() throws Exception {
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(stoneEvent("op-w1", PLAYER)).status());
        ActionPricingTable tableV2 = new ActionPricingTable();
        tableV2.register("stone", Pricing.of(300L, 4L, 64, 2,
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP)));
        LifeActivityService serviceV2 = newService(tableV2, catalogResolver);
        LifeActivityEvent second = event("fugu_life", "op-w2",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-w2")),
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.HARVESTER_CHEF,
                "stone", 1, "op-w2");
        ActivityRecordResult stopped = serviceV2.recordActivity(second);
        assertEquals(ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN, stopped.status());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "' AND job_id=1"));
    }

    // F2-P2: same (source, operation) bound to a different canonical parent is a definite
    // conflict quarantined in-tx, never a unique-violation mapped to temporary unavailable.
    @Test
    void sourceOperationBoundToOtherCanonicalParentQuarantines() throws Exception {
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(stoneEvent("op-s1", PLAYER)).status());
        LifeActivityEvent conflicting = event("fugu_life", "op-s1",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-s1-other")),
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "stone", 1, "op-s1");
        ActivityRecordResult result = service.recordActivity(conflicting);
        assertEquals(ActivityRecordStatus.QUARANTINED_CONFLICT, result.status());
        assertEquals("PARENT_CONFLICT", result.reasonCode());
        assertEquals(BranchState.QUARANTINED_CONFLICT,
                result.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_activity_parents"));
        assertEquals("QUARANTINED_CONFLICT", queryString("SELECT parent_status FROM life_activity_parents"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log WHERE category='S4_PARENT_QUARANTINE'"));
    }

    // F2-P2: a frozen branch whose reservation row vanished is definite corruption -> quarantine.
    @Test
    void backfillMissingReservationQuarantinesParent() throws Exception {
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(
                event("fugu_life", "op-mr",
                        new CanonicalParentId("life", "solo", List.of("fugu_life", "op-mr")),
                        Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER,
                        "stone", 1, "op-mr")).status());
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("DELETE FROM life_activity_branch_reservations "
                        + "WHERE reward_branch='JOB_XP'");
            }
            return null;
        });
        BackfillRequest backfill = new BackfillRequest("fugu_life",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-mr")),
                Set.of(RewardBranch.JOB_XP), PLAYER, digest("op-mr"));
        ActivityRecordResult result = service.backfillReservedBranches(backfill);
        assertEquals(ActivityRecordStatus.QUARANTINED_CONFLICT, result.status());
        assertEquals("QUARANTINED_CONFLICT", queryString("SELECT parent_status FROM life_activity_parents"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims "
                + "WHERE reward_branch='JOB_XP'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log WHERE category='S4_PARENT_QUARANTINE'"));
    }

    // F2-P2: QUEST_PROGRESS that applies nothing stays RESERVED_UNFINISHED (no claim row)
    // on both the record and backfill paths, and repeated backfill stays idempotent.
    @Test
    void unappliedQuestProgressStaysReservedUnfinished() throws Exception {
        String fp = LifeQuestDrawer.catalogFingerprintSha256(1, questCatalog());
        seedQuestSet(fp, 10, 1);
        service = newService(pricingTable(), questResolver());
        LifeActivityEvent req = event("fugu_life", "op-qskip",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-qskip")),
                Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, LifeJobKey.MINER, "ore", 1, "op-qskip");
        ActivityRecordResult created = service.recordActivity(req);
        assertEquals(ActivityRecordStatus.ACCEPTED, created.status());
        assertEquals(BranchState.RESERVED_UNFINISHED,
                created.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        assertNull(created.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).resultId());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims "
                + "WHERE reward_branch='QUEST_PROGRESS'"));
        assertEquals(1L, queryLong("SELECT state_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
    }

    @Test
    void unappliedQuestProgressBackfillStaysReservedUnfinished() throws Exception {
        String fp = LifeQuestDrawer.catalogFingerprintSha256(1, questCatalog());
        seedQuestSet(fp, 0, 0);
        service = newService(pricingTable(), questResolver());
        LifeActivityEvent req = event("fugu_life", "op-qskip",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-qskip")),
                Set.of(RewardBranch.COIN_PAYOUT), PLAYER, LifeJobKey.MINER, "ore", 1, "op-qskip");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        // slot completes externally between freeze and backfill
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_daily_quests SET status=1, progress=10 "
                        + "WHERE player_uuid='" + PLAYER + "' AND slot=0");
            }
            return null;
        });
        BackfillRequest backfill = new BackfillRequest("fugu_life", req.parentId(),
                Set.of(RewardBranch.QUEST_PROGRESS), PLAYER, digest("op-qskip"));
        ActivityRecordResult filled = service.backfillReservedBranches(backfill);
        assertEquals(ActivityRecordStatus.ACCEPTED, filled.status());
        assertEquals(BranchState.RESERVED_UNFINISHED,
                filled.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_activity_branch_claims "
                + "WHERE reward_branch='QUEST_PROGRESS'"));
        assertEquals("ACTIVE", queryString("SELECT parent_status FROM life_activity_parents"));
        // repeated backfill re-evaluates cleanly (no journal/claim duplicate crash)
        ActivityRecordResult again = service.backfillReservedBranches(backfill);
        assertEquals(BranchState.RESERVED_UNFINISHED,
                again.branchOutcomes().get(RewardBranch.QUEST_PROGRESS).state());
    }

    // P1-4: crossing Lv25 in the JOB_XP claim assigns slot2 (0,1) atomically with the
    // level-up UPDATE (real DDL CHECK) and bumps skill_assign_version by 1.
    @Test
    void lv25CrossingAssignsSlot2AtomicallyAndBumpsSkillAssignVersion() throws Exception {
        // Stone x3 = base 12 XP; non-main gained is halved to 6 (B-284), so seed
        // 2 XP short of the threshold to land at xpInLevel=4 after crossing.
        long xpInLevel = LifeXpCurve.xpToNextLevel(24) - 2L;
        long totalXp = LifeXpCurve.cumulativeXpToLevel(24) + xpInLevel;
        seedJobProgress(PLAYER, 24, xpInLevel, totalXp, 123L, 0, 0, 0L);
        LifeActivityEvent req = event("fugu_life", "op-lv25",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-lv25")),
                Set.of(RewardBranch.JOB_XP), PLAYER, LifeJobKey.MINER, "stone", 3, "op-lv25");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        String where = minerJobSql(PLAYER);
        assertEquals(25, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(4, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(123, queryLong("SELECT xp_carry_rem FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }

    // P1-4: crossing Lv40 preserves an already-differing (swapped) assignment and bumps version.
    @Test
    void lv40CrossingPreservesSwappedSlotsAndBumpsSkillAssignVersion() throws Exception {
        // Stone x1 = base 4 XP; non-main gained is halved to 2 (B-284), so seed
        // 2 XP short of the threshold to land exactly on Lv40.
        long xpInLevel = LifeXpCurve.xpToNextLevel(39) - 2L;
        long totalXp = LifeXpCurve.cumulativeXpToLevel(39) + xpInLevel;
        seedJobProgress(PLAYER, 39, xpInLevel, totalXp, 0L, 1, 0, 7L);
        LifeActivityEvent req = event("fugu_life", "op-lv40",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-lv40")),
                Set.of(RewardBranch.JOB_XP), PLAYER, LifeJobKey.MINER, "stone", 1, "op-lv40");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        String where = minerJobSql(PLAYER);
        assertEquals(40, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(totalXp + 2L, queryLong("SELECT total_xp FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(8, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }

    // P1-4: one grant crossing both Lv25 and Lv40 assigns slot2 and bumps the version monotonically.
    @Test
    void lv25AndLv40DoubleCrossingAssignsSlot2AndBumpsSkillAssignVersion() throws Exception {
        long needed = LifeXpCurve.cumulativeXpToLevel(40) - LifeXpCurve.cumulativeXpToLevel(24) + 5L;
        ActionPricingTable table = pricingTable();
        // Non-main gained XP is halved (B-284): register double base XP so the
        // gained amount still lands exactly at Lv40 + 5 xpInLevel.
        table.register("mega", Pricing.of(300L, needed * 2L, 1, 1, Set.of(RewardBranch.JOB_XP)));
        service = newService(table, catalogResolver);
        seedJobProgress(PLAYER, 24, 0L, LifeXpCurve.cumulativeXpToLevel(24), 0L, 0, 0, 0L);
        LifeActivityEvent req = event("fugu_life", "op-lv2540",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-lv2540")),
                Set.of(RewardBranch.JOB_XP), PLAYER, LifeJobKey.MINER, "mega", 1, "op-lv2540");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        String where = minerJobSql(PLAYER);
        assertEquals(40, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(5, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }

    // P1-3: reaching Lv100 stores xp_in_level=0 and xp_carry_rem=0 (real DDL CHECK).
    @Test
    void lv100ReachedByXpGrantStoresZeroInLevelAndCarry() throws Exception {
        // Stone x1 = base 4 XP; non-main gained is halved to 2 (B-284), so seed
        // 2 XP short of the threshold to land exactly on Lv100.
        long xpInLevel = LifeXpCurve.xpToNextLevel(99) - 2L;
        long totalXp = LifeXpCurve.cumulativeXpToLevel(99) + xpInLevel;
        seedJobProgress(PLAYER, 99, xpInLevel, totalXp, 777L, 0, 1, 3L);
        LifeActivityEvent req = event("fugu_life", "op-lv100",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-lv100")),
                Set.of(RewardBranch.JOB_XP), PLAYER, LifeJobKey.MINER, "stone", 1, "op-lv100");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        String where = minerJobSql(PLAYER);
        assertEquals(100, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_carry_rem FROM life_job_progress" + where));
        assertEquals(totalXp + 2L, queryLong("SELECT total_xp FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(3, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }

    // P1-3: freezing a new parent for an already-maxed main job (12,000bps carry would be
    // non-zero) must store xp_carry_rem=0 instead of violating the Lv100 CHECK at freeze time.
    @Test
    void alreadyMaxedLv100FreezeStoresZeroCarry() throws Exception {
        long totalXp = LifeXpCurve.cumulativeXpToLevel(100);
        seedJobProgress(OTHER, 100, 0L, totalXp, 0L, 0, 1, 2L);
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_profiles SET main_job_0=" + LifeJobKey.MINER.stableId()
                        + " WHERE player_uuid='" + OTHER + "'");
            }
            return null;
        });
        LifeActivityEvent req = event("fugu_life", "op-lv100max",
                new CanonicalParentId("life", "solo", List.of("fugu_life", "op-lv100max")),
                Set.of(RewardBranch.JOB_XP), OTHER, LifeJobKey.MINER, "stone", 1, "op-lv100max");
        assertEquals(ActivityRecordStatus.ACCEPTED, service.recordActivity(req).status());
        String where = minerJobSql(OTHER);
        assertEquals(100, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_carry_rem FROM life_job_progress" + where));
        assertEquals(totalXp + 4L, queryLong("SELECT total_xp FROM life_job_progress" + where));
        assertEquals(2, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }

    @Test
    void profileQueriesReadPersistedState() throws Exception {
        assertEquals(1, service.getJobLevel(PLAYER, LifeJobKey.MINER));
        assertEquals(List.of(), service.getMainJobs(PLAYER));
        assertEquals(ActivityRecordStatus.ACCEPTED,
                service.recordActivity(stoneEvent("op-p1", PLAYER)).status());
        BackfillRequest backfill = new BackfillRequest("fugu_life",
                stoneEvent("op-p1", PLAYER).parentId(), Set.of(RewardBranch.JOB_XP), PLAYER, digest("op-p1"));
        assertEquals(ActivityRecordStatus.ACCEPTED, service.backfillReservedBranches(backfill).status());
        // Non-main stone (B-284): base 4 XP halved to 2 gained.
        assertEquals(2L, service.getProfile(PLAYER).totalXp().get(LifeJobKey.MINER));
        assertTrue(Map.of(RewardBranch.COIN_PAYOUT, 1).size() == 1);
    }

    // B-268 verification conduit: adminSetJobLevel aligns level/total and
    // satisfies the Lv25 slot CHECK in both directions.
    @Test
    void adminSetJobLevelAlignsLevelAndTotalXp() throws Exception {
        assertTrue(service.adminSetJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF, 10));
        assertEquals(10, service.getJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF));
        assertEquals(LifeXpCurve.cumulativeXpToLevel(10),
                service.getProfile(PLAYER).totalXp().get(LifeJobKey.HARVESTER_CHEF));
        assertTrue(service.adminSetJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF, 30));
        assertEquals(30, service.getJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF));
        assertEquals(LifeXpCurve.cumulativeXpToLevel(30),
                service.getProfile(PLAYER).totalXp().get(LifeJobKey.HARVESTER_CHEF));
        // Downgrade back below 25 must reset both skill slots (DDL CHECK).
        assertTrue(service.adminSetJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF, 9));
        assertEquals(9, service.getJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF));
        assertEquals(LifeXpCurve.cumulativeXpToLevel(9),
                service.getProfile(PLAYER).totalXp().get(LifeJobKey.HARVESTER_CHEF));
        String where = " WHERE player_uuid='" + PLAYER + "' AND job_id="
                + LifeJobKey.HARVESTER_CHEF.stableId();
        assertEquals(0, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_carry_rem FROM life_job_progress" + where));
    }
}
